package com.seohamin.github_proxy.graphql;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.Year;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.stereotype.Service;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.seohamin.github_proxy.config.ProxyProperties;
import com.seohamin.github_proxy.github.GithubApiException;
import com.seohamin.github_proxy.github.GithubNames;
import com.seohamin.github_proxy.github.InvalidRequestException;
import com.seohamin.github_proxy.github.ProxyResult.CacheStatus;
import com.seohamin.github_proxy.graphql.GithubInsights.ContributionBreakdown;
import com.seohamin.github_proxy.graphql.GithubInsights.ContributionDay;
import com.seohamin.github_proxy.graphql.GithubInsights.ContributionWeek;
import com.seohamin.github_proxy.graphql.GithubInsights.Contributions;
import com.seohamin.github_proxy.graphql.GithubInsights.LanguageInfo;
import com.seohamin.github_proxy.graphql.GithubInsights.LanguageStat;
import com.seohamin.github_proxy.graphql.GithubInsights.Languages;
import com.seohamin.github_proxy.graphql.GithubInsights.PinnedRepositories;
import com.seohamin.github_proxy.graphql.GithubInsights.PinnedRepository;
import com.seohamin.github_proxy.graphql.GithubInsights.Profile;
import com.seohamin.github_proxy.graphql.GithubInsights.RepositoryStats;
import com.seohamin.github_proxy.graphql.GraphqlTypes.ContributionsCollection;
import com.seohamin.github_proxy.graphql.GraphqlTypes.ContributionsData;
import com.seohamin.github_proxy.graphql.GraphqlTypes.GraphqlResponse;
import com.seohamin.github_proxy.graphql.GraphqlTypes.LanguageEdge;
import com.seohamin.github_proxy.graphql.GraphqlTypes.Owner;
import com.seohamin.github_proxy.graphql.GraphqlTypes.OwnerData;
import com.seohamin.github_proxy.graphql.GraphqlTypes.PinnedData;
import com.seohamin.github_proxy.graphql.GraphqlTypes.RepositoriesData;
import com.seohamin.github_proxy.graphql.GraphqlTypes.RepositoriesOwner;
import com.seohamin.github_proxy.graphql.GraphqlTypes.RepositoryConnection;
import com.seohamin.github_proxy.graphql.GraphqlTypes.RepositoryNode;

/**
 * GitHub GraphQL로만 얻을 수 있거나, REST로는 여러 번 호출해야 하는 데이터를 조회한다.
 * 결과는 graphql-fresh-ttl 동안 캐시하고, GitHub 장애 시 max-age 이내의 오래된 캐시로 응답한다.
 */
@Service
public class GithubInsightsService {

	private static final Logger log = LoggerFactory.getLogger(GithubInsightsService.class);

	/** 저장소 100개씩 최대 10페이지(1,000개)까지만 집계 */
	static final int MAX_REPOSITORY_PAGES = 10;
	private static final int TOP_LANGUAGES = 5;

	static final String OWNER_QUERY = """
			query($login: String!) {
			  repositoryOwner(login: $login) {
			    __typename login avatarUrl url
			    ... on ProfileOwner { name location websiteUrl }
			    ... on User { bio company createdAt followers { totalCount } following { totalCount } }
			    ... on Organization { description createdAt }
			  }
			}""";

	static final String REPOSITORIES_QUERY = """
			query($login: String!, $after: String) {
			  repositoryOwner(login: $login) {
			    login
			    repositories(first: 100, after: $after, ownerAffiliations: [OWNER], privacy: PUBLIC,
			                 orderBy: {field: PUSHED_AT, direction: DESC}) {
			      totalCount
			      pageInfo { hasNextPage endCursor }
			      nodes {
			        name isFork stargazerCount forkCount
			        languages(first: 100, orderBy: {field: SIZE, direction: DESC}) { edges { size node { name color } } }
			      }
			    }
			  }
			}""";

	static final String PINNED_QUERY = """
			query($login: String!) {
			  repositoryOwner(login: $login) {
			    login
			    ... on ProfileOwner {
			      pinnedItems(first: 6, types: [REPOSITORY]) {
			        nodes {
			          ... on Repository {
			            name nameWithOwner description url stargazerCount forkCount
			            primaryLanguage { name color } pushedAt updatedAt
			          }
			        }
			      }
			    }
			  }
			}""";

	static final String CONTRIBUTIONS_QUERY = """
			query($login: String!, $from: DateTime, $to: DateTime) {
			  user(login: $login) {
			    login
			    contributionsCollection(from: $from, to: $to) {
			      startedAt endedAt
			      totalCommitContributions totalIssueContributions totalPullRequestContributions
			      totalPullRequestReviewContributions totalRepositoryContributions restrictedContributionsCount
			      contributionYears
			      contributionCalendar {
			        totalContributions
			        weeks { contributionDays { date contributionCount contributionLevel color weekday } }
			      }
			    }
			  }
			}""";

	private static final ParameterizedTypeReference<GraphqlResponse<OwnerData>> OWNER_TYPE =
			new ParameterizedTypeReference<>() { };
	private static final ParameterizedTypeReference<GraphqlResponse<RepositoriesData>> REPOSITORIES_TYPE =
			new ParameterizedTypeReference<>() { };
	private static final ParameterizedTypeReference<GraphqlResponse<PinnedData>> PINNED_TYPE =
			new ParameterizedTypeReference<>() { };
	private static final ParameterizedTypeReference<GraphqlResponse<ContributionsData>> CONTRIBUTIONS_TYPE =
			new ParameterizedTypeReference<>() { };

	private final GithubGraphqlClient client;
	private final ProxyProperties properties;
	private final Clock clock;
	private final Cache<String, Entry> cache;

	public GithubInsightsService(GithubGraphqlClient client, ProxyProperties properties, Clock clock) {
		this.client = client;
		this.properties = properties;
		this.clock = clock;
		this.cache = Caffeine.newBuilder()
				.maximumSize(properties.cache().maxEntries())
				.expireAfterWrite(properties.cache().maxAge())
				.build();
	}

	public record Result<T>(T body, CacheStatus cacheStatus) {
	}

	private record Entry(Object value, Instant fetchedAt) {
	}

	/** 사용자/조직의 공개 저장소 전체 (포크 포함). 언어/스타 집계의 원본 */
	record RepositorySnapshot(String login, int totalCount, List<RepositoryNode> repositories, boolean truncated) {
	}

	// ---------------------------------------------------------------- 기여 캘린더

	public Result<Contributions> getContributions(String username, Integer year) {
		String login = GithubNames.requireOwner(username);
		Instant now = clock.instant();
		Map<String, Object> variables = new HashMap<>();
		variables.put("login", login);
		if (year != null) {
			int currentYear = Year.now(clock.withZone(ZoneOffset.UTC)).getValue();
			if (year < 2008 || year > currentYear) {
				throw new InvalidRequestException("Parameter 'year' must be between 2008 and " + currentYear + ".");
			}
			Instant from = LocalDate.of(year, 1, 1).atStartOfDay().toInstant(ZoneOffset.UTC);
			Instant endOfYear = LocalDate.of(year + 1, 1, 1).atStartOfDay().toInstant(ZoneOffset.UTC).minusSeconds(1);
			Instant to = endOfYear.isAfter(now) ? now.truncatedTo(ChronoUnit.SECONDS) : endOfYear;
			// GitHub DateTime은 초까지 있는 ISO-8601만 받는다 (Instant.toString은 항상 초를 포함)
			variables.put("from", from.toString());
			variables.put("to", to.toString());
		}
		String key = "contributions:" + key(login) + ":" + (year == null ? "last-year" : year);

		return cached(key, () -> {
			ContributionsData data = client.query(CONTRIBUTIONS_QUERY, variables, CONTRIBUTIONS_TYPE);
			if (data.user() == null) {
				throw notFound("GitHub user '" + login + "' not found.");
			}
			return toContributions(data.user().login(), data.user().contributionsCollection());
		});
	}

	private static Contributions toContributions(String login, ContributionsCollection c) {
		List<ContributionWeek> weeks = c.contributionCalendar().weeks().stream()
				.map(week -> new ContributionWeek(week.contributionDays().stream()
						.map(day -> new ContributionDay(day.date(), day.contributionCount(),
								day.contributionLevel(), day.color(), day.weekday()))
						.toList()))
				.toList();
		return new Contributions(
				login,
				c.startedAt(),
				c.endedAt(),
				c.contributionCalendar().totalContributions(),
				new ContributionBreakdown(c.totalCommitContributions(), c.totalIssueContributions(),
						c.totalPullRequestContributions(), c.totalPullRequestReviewContributions(),
						c.totalRepositoryContributions(), c.restrictedContributionsCount()),
				c.contributionYears() == null ? List.of() : c.contributionYears(),
				weeks);
	}

	// ---------------------------------------------------------------- 고정 저장소

	public Result<PinnedRepositories> getPinnedRepositories(String username) {
		String login = GithubNames.requireOwner(username);
		return cached("pinned:" + key(login), () -> {
			PinnedData data = client.query(PINNED_QUERY, Map.of("login", login), PINNED_TYPE);
			if (data.repositoryOwner() == null) {
				throw ownerNotFound(login);
			}
			List<PinnedRepository> repositories = data.repositoryOwner().pinnedItems() == null
					? List.of()
					: data.repositoryOwner().pinnedItems().nodes().stream()
							// Repository가 아닌 항목은 빈 객체로 오므로 걸러낸다
							.filter(node -> node != null && node.nameWithOwner() != null)
							.map(node -> new PinnedRepository(node.name(), node.nameWithOwner(), node.description(),
									node.url(), orZero(node.stargazerCount()), orZero(node.forkCount()),
									node.primaryLanguage() == null ? null
											: new LanguageInfo(node.primaryLanguage().name(), node.primaryLanguage().color()),
									node.pushedAt(), node.updatedAt()))
							.toList();
			return new PinnedRepositories(data.repositoryOwner().login(), repositories);
		});
	}

	// ---------------------------------------------------------------- 프로필 요약

	public Result<Profile> getProfile(String username, boolean includeForks) {
		String login = GithubNames.requireOwner(username);
		Result<Owner> owner = cached("owner:" + key(login), () -> {
			OwnerData data = client.query(OWNER_QUERY, Map.of("login", login), OWNER_TYPE);
			if (data.repositoryOwner() == null) {
				throw ownerNotFound(login);
			}
			return data.repositoryOwner();
		});
		Result<RepositorySnapshot> snapshot = getRepositorySnapshot(login);

		Owner o = owner.body();
		RepositorySnapshot s = snapshot.body();
		List<RepositoryNode> repositories = filter(s, includeForks);
		long stars = repositories.stream().mapToLong(RepositoryNode::stargazerCount).sum();
		long forks = repositories.stream().mapToLong(RepositoryNode::forkCount).sum();
		List<LanguageStat> languages = aggregateLanguages(repositories);

		Profile profile = new Profile(
				o.login(),
				o.typename(),
				o.name(),
				o.avatarUrl(),
				o.url(),
				o.bio() != null ? o.bio() : o.description(),
				o.company(),
				o.location(),
				o.websiteUrl(),
				o.createdAt(),
				o.followers() == null ? null : o.followers().totalCount(),
				o.following() == null ? null : o.following().totalCount(),
				s.totalCount(),
				new RepositoryStats(repositories.size(), includeForks, s.truncated(), stars, forks),
				languages.subList(0, Math.min(TOP_LANGUAGES, languages.size())));
		return new Result<>(profile, combine(owner.cacheStatus(), snapshot.cacheStatus()));
	}

	// ---------------------------------------------------------------- 전체 저장소 언어

	public Result<Languages> getLanguages(String username, boolean includeForks) {
		String login = GithubNames.requireOwner(username);
		Result<RepositorySnapshot> snapshot = getRepositorySnapshot(login);
		RepositorySnapshot s = snapshot.body();
		List<RepositoryNode> repositories = filter(s, includeForks);
		List<LanguageStat> languages = aggregateLanguages(repositories);
		long totalBytes = languages.stream().mapToLong(LanguageStat::bytes).sum();
		return new Result<>(
				new Languages(s.login(), includeForks, repositories.size(), s.truncated(), totalBytes, languages),
				snapshot.cacheStatus());
	}

	private Result<RepositorySnapshot> getRepositorySnapshot(String login) {
		return cached("repositories:" + key(login), () -> loadRepositories(login));
	}

	private RepositorySnapshot loadRepositories(String login) {
		List<RepositoryNode> repositories = new ArrayList<>();
		String canonicalLogin = login;
		int totalCount = 0;
		boolean truncated = false;
		String after = null;
		for (int page = 1; ; page++) {
			Map<String, Object> variables = new HashMap<>();
			variables.put("login", login);
			if (after != null) {
				variables.put("after", after);
			}
			RepositoriesOwner owner = client.query(REPOSITORIES_QUERY, variables, REPOSITORIES_TYPE).repositoryOwner();
			if (owner == null) {
				throw ownerNotFound(login);
			}
			RepositoryConnection connection = owner.repositories();
			canonicalLogin = owner.login();
			totalCount = connection.totalCount();
			connection.nodes().stream().filter(Objects::nonNull).forEach(repositories::add);

			if (connection.pageInfo() == null || !connection.pageInfo().hasNextPage()) {
				break;
			}
			if (page >= MAX_REPOSITORY_PAGES) {
				truncated = true;
				log.info("Repository aggregation for '{}' truncated at {} repositories", login, repositories.size());
				break;
			}
			after = connection.pageInfo().endCursor();
		}
		return new RepositorySnapshot(canonicalLogin, totalCount, List.copyOf(repositories), truncated);
	}

	private static List<RepositoryNode> filter(RepositorySnapshot snapshot, boolean includeForks) {
		return includeForks
				? snapshot.repositories()
				: snapshot.repositories().stream().filter(repository -> !repository.isFork()).toList();
	}

	static List<LanguageStat> aggregateLanguages(List<RepositoryNode> repositories) {
		record Accumulator(String color, long bytes, int repositories) {
		}
		Map<String, Accumulator> byName = new LinkedHashMap<>();
		for (RepositoryNode repository : repositories) {
			if (repository.languages() == null || repository.languages().edges() == null) {
				continue;
			}
			for (LanguageEdge edge : repository.languages().edges()) {
				if (edge == null || edge.node() == null) {
					continue;
				}
				byName.merge(edge.node().name(), new Accumulator(edge.node().color(), edge.size(), 1),
						(a, b) -> new Accumulator(a.color(), a.bytes() + b.bytes(), a.repositories() + 1));
			}
		}
		long total = byName.values().stream().mapToLong(Accumulator::bytes).sum();
		return byName.entrySet().stream()
				.map(e -> new LanguageStat(e.getKey(), e.getValue().color(), e.getValue().bytes(),
						total == 0 ? 0 : Math.round(e.getValue().bytes() * 10000.0 / total) / 100.0,
						e.getValue().repositories()))
				.sorted(Comparator.comparingLong(LanguageStat::bytes).reversed())
				.toList();
	}

	// ---------------------------------------------------------------- 캐시

	@SuppressWarnings("unchecked")
	private <T> Result<T> cached(String key, Supplier<T> loader) {
		Instant now = clock.instant();
		Entry entry = cache.getIfPresent(key);
		if (entry != null && entry.fetchedAt().plus(properties.cache().graphqlFreshTtl()).isAfter(now)) {
			return new Result<>((T) entry.value(), CacheStatus.HIT);
		}
		try {
			T value = loader.get();
			cache.put(key, new Entry(value, now));
			return new Result<>(value, CacheStatus.MISS);
		}
		catch (GithubApiException ex) {
			if (entry != null && ex.isTransient()) {
				log.warn("GitHub GraphQL failed ({}), serving stale cache: {}", ex.getMessage(), key);
				return new Result<>((T) entry.value(), CacheStatus.STALE);
			}
			throw ex;
		}
	}

	private static CacheStatus combine(CacheStatus a, CacheStatus b) {
		if (a == CacheStatus.STALE || b == CacheStatus.STALE) {
			return CacheStatus.STALE;
		}
		if (a == CacheStatus.MISS || b == CacheStatus.MISS) {
			return CacheStatus.MISS;
		}
		return CacheStatus.HIT;
	}

	private static int orZero(Integer value) {
		return value == null ? 0 : value;
	}

	private static String key(String login) {
		// GitHub 로그인은 대소문자를 구분하지 않는다
		return login.toLowerCase(Locale.ROOT);
	}

	private static GithubApiException ownerNotFound(String login) {
		return notFound("GitHub user or organization '" + login + "' not found.");
	}

	private static GithubApiException notFound(String message) {
		return new GithubApiException(404, message, false);
	}
}
