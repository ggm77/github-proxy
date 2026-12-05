package com.seohamin.github_proxy.graphql;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;

import org.hamcrest.Matchers;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.util.unit.DataSize;
import org.springframework.web.client.RestClient;

import com.seohamin.github_proxy.config.GithubClientConfig;
import com.seohamin.github_proxy.config.ProxyProperties;
import com.seohamin.github_proxy.github.GithubApiException;
import com.seohamin.github_proxy.github.InvalidRequestException;
import com.seohamin.github_proxy.github.ProxyResult.CacheStatus;
import com.seohamin.github_proxy.graphql.GithubInsights.Contributions;
import com.seohamin.github_proxy.graphql.GithubInsights.LanguageStat;
import com.seohamin.github_proxy.graphql.GithubInsights.Languages;
import com.seohamin.github_proxy.graphql.GithubInsights.PinnedRepositories;
import com.seohamin.github_proxy.graphql.GithubInsights.Profile;

class GithubInsightsServiceTest {

	private static final String GRAPHQL = "https://api.github.com/graphql";

	private MockRestServiceServer server;
	private MutableClock clock;
	private GithubInsightsService service;

	private void setUp(String token) {
		ProxyProperties properties = new ProxyProperties(
				new ProxyProperties.Github("https://api.github.com", token, Duration.ofSeconds(5), Duration.ofSeconds(15), true),
				new ProxyProperties.Cache(Duration.ofSeconds(60), Duration.ofHours(1), 100, DataSize.ofMegabytes(64), Duration.ofMinutes(10)),
				new ProxyProperties.Cors(List.of()));
		RestClient.Builder builder = RestClient.builder();
		server = MockRestServiceServer.bindTo(builder).build();
		GithubClientConfig.applyGithubDefaults(builder, properties.github());
		clock = new MutableClock(Instant.parse("2026-12-05T10:00:00.123456Z"));
		service = new GithubInsightsService(new GithubGraphqlClient(builder.build(), properties), properties, clock);
	}

	@Test
	void contributionsForLastYearAreMappedAndCached() {
		setUp("test-token");
		server.expect(once(), requestTo(GRAPHQL))
				.andExpect(method(HttpMethod.POST))
				.andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer test-token"))
				.andExpect(jsonPath("$.query", Matchers.containsString("contributionCalendar")))
				.andExpect(jsonPath("$.variables.login").value("octocat"))
				.andExpect(jsonPath("$.variables.from").doesNotExist())
				.andRespond(json("""
						{"data":{"user":{"login":"octocat","contributionsCollection":{
						  "startedAt":"2025-12-05T00:00:00Z","endedAt":"2026-12-05T23:59:59Z",
						  "totalCommitContributions":10,"totalIssueContributions":2,"totalPullRequestContributions":3,
						  "totalPullRequestReviewContributions":1,"totalRepositoryContributions":1,"restrictedContributionsCount":4,
						  "contributionYears":[2026,2025],
						  "contributionCalendar":{"totalContributions":21,"weeks":[
						    {"contributionDays":[
						      {"date":"2026-11-29","contributionCount":0,"contributionLevel":"NONE","color":"#ebedf0","weekday":0},
						      {"date":"2026-11-30","contributionCount":5,"contributionLevel":"FOURTH_QUARTILE","color":"#216e39","weekday":1}]}]}}}}}
						"""));

		GithubInsightsService.Result<Contributions> first = service.getContributions("octocat", null);
		GithubInsightsService.Result<Contributions> second = service.getContributions("OctoCat", null);

		Contributions c = first.body();
		assertThat(first.cacheStatus()).isEqualTo(CacheStatus.MISS);
		assertThat(c.totalContributions()).isEqualTo(21);
		assertThat(c.breakdown().commits()).isEqualTo(10);
		assertThat(c.breakdown().restricted()).isEqualTo(4);
		assertThat(c.contributionYears()).containsExactly(2026, 2025);
		assertThat(c.weeks()).hasSize(1);
		assertThat(c.weeks().getFirst().days().get(1).count()).isEqualTo(5);
		assertThat(c.weeks().getFirst().days().get(1).level()).isEqualTo("FOURTH_QUARTILE");
		// 대소문자만 다른 요청도 같은 캐시
		assertThat(second.cacheStatus()).isEqualTo(CacheStatus.HIT);
		server.verify();
	}

	@Test
	void contributionsForYearSendsRangeClampedToNow() {
		setUp("test-token");
		server.expect(requestTo(GRAPHQL))
				.andExpect(jsonPath("$.variables.from").value("2026-01-01T00:00:00Z"))
				.andExpect(jsonPath("$.variables.to").value("2026-12-05T10:00:00Z"))
				.andRespond(json(emptyContributions()));
		server.expect(requestTo(GRAPHQL))
				.andExpect(jsonPath("$.variables.from").value("2024-01-01T00:00:00Z"))
				.andExpect(jsonPath("$.variables.to").value("2024-12-31T23:59:59Z"))
				.andRespond(json(emptyContributions()));

		service.getContributions("octocat", 2026);
		service.getContributions("octocat", 2024);
		server.verify();

		assertThatThrownBy(() -> service.getContributions("octocat", 2007)).isInstanceOf(InvalidRequestException.class);
		assertThatThrownBy(() -> service.getContributions("octocat", 2027)).isInstanceOf(InvalidRequestException.class);
	}

	@Test
	void contributionsForUnknownUserIsNotFound() {
		setUp("test-token");
		server.expect(requestTo(GRAPHQL)).andRespond(json("""
				{"data":{"user":null},"errors":[{"type":"NOT_FOUND","path":["user"],
				"message":"Could not resolve to a User with the login of 'nobody'."}]}
				"""));

		assertThatThrownBy(() -> service.getContributions("nobody", null))
				.isInstanceOfSatisfying(GithubApiException.class, ex -> {
					assertThat(ex.status()).isEqualTo(404);
					assertThat(ex.getMessage()).contains("Could not resolve to a User");
				});
	}

	@Test
	void pinnedRepositoriesSkipNonRepositoryItems() {
		setUp("test-token");
		server.expect(requestTo(GRAPHQL)).andRespond(json("""
				{"data":{"repositoryOwner":{"login":"octocat","pinnedItems":{"nodes":[
				  {"name":"Hello-World","nameWithOwner":"octocat/Hello-World","description":"My first repo",
				   "url":"https://github.com/octocat/Hello-World","stargazerCount":3000,"forkCount":2000,
				   "primaryLanguage":null,"pushedAt":"2026-01-01T00:00:00Z","updatedAt":"2026-02-01T00:00:00Z"},
				  {"name":"Spoon-Knife","nameWithOwner":"octocat/Spoon-Knife","description":null,
				   "url":"https://github.com/octocat/Spoon-Knife","stargazerCount":12000,"forkCount":150000,
				   "primaryLanguage":{"name":"HTML","color":"#e34c26"},"pushedAt":null,"updatedAt":"2026-02-01T00:00:00Z"},
				  {}]}}}}
				"""));

		PinnedRepositories pinned = service.getPinnedRepositories("octocat").body();

		assertThat(pinned.repositories()).hasSize(2);
		assertThat(pinned.repositories().get(0).fullName()).isEqualTo("octocat/Hello-World");
		assertThat(pinned.repositories().get(0).language()).isNull();
		assertThat(pinned.repositories().get(1).language().name()).isEqualTo("HTML");
		assertThat(pinned.repositories().get(1).forks()).isEqualTo(150000);
	}

	@Test
	void languagesAggregateAllPagesAndExcludeForksByDefault() {
		setUp("test-token");
		server.expect(requestTo(GRAPHQL))
				.andExpect(jsonPath("$.variables.after").doesNotExist())
				.andRespond(json(repositoriesPage(true, "CURSOR1", """
						{"name":"a","isFork":false,"stargazerCount":10,"forkCount":1,"languages":{"edges":[
						  {"size":700,"node":{"name":"Java","color":"#b07219"}},
						  {"size":100,"node":{"name":"HTML","color":"#e34c26"}}]}},
						{"name":"forked","isFork":true,"stargazerCount":100,"forkCount":50,"languages":{"edges":[
						  {"size":100000,"node":{"name":"C","color":"#555555"}}]}}
						""")));
		server.expect(requestTo(GRAPHQL))
				.andExpect(jsonPath("$.variables.after").value("CURSOR1"))
				.andRespond(json(repositoriesPage(false, null, """
						{"name":"b","isFork":false,"stargazerCount":5,"forkCount":0,"languages":{"edges":[
						  {"size":200,"node":{"name":"Java","color":"#b07219"}}]}},
						{"name":"empty","isFork":false,"stargazerCount":0,"forkCount":0,"languages":{"edges":[]}}
						""")));

		Languages languages = service.getLanguages("octocat", false).body();

		assertThat(languages.analyzedRepositories()).isEqualTo(3);
		assertThat(languages.truncated()).isFalse();
		assertThat(languages.totalBytes()).isEqualTo(1000);
		assertThat(languages.languages()).extracting(LanguageStat::name).containsExactly("Java", "HTML");
		LanguageStat java = languages.languages().getFirst();
		assertThat(java.bytes()).isEqualTo(900);
		assertThat(java.percentage()).isEqualTo(90.0);
		assertThat(java.repositories()).isEqualTo(2);

		// 같은 저장소 스냅샷을 재사용 (GitHub 재호출 없음)
		GithubInsightsService.Result<Languages> withForks = service.getLanguages("octocat", true);
		assertThat(withForks.cacheStatus()).isEqualTo(CacheStatus.HIT);
		assertThat(withForks.body().languages().getFirst().name()).isEqualTo("C");
		assertThat(withForks.body().analyzedRepositories()).isEqualTo(4);
		server.verify();
	}

	@Test
	void repositoryAggregationStopsAtPageLimit() {
		setUp("test-token");
		for (int i = 0; i < GithubInsightsService.MAX_REPOSITORY_PAGES; i++) {
			server.expect(requestTo(GRAPHQL)).andRespond(json(repositoriesPage(true, "C" + i, """
					{"name":"r","isFork":false,"stargazerCount":1,"forkCount":0,"languages":{"edges":[]}}
					""")));
		}

		Languages languages = service.getLanguages("prolific", false).body();

		assertThat(languages.truncated()).isTrue();
		assertThat(languages.analyzedRepositories()).isEqualTo(GithubInsightsService.MAX_REPOSITORY_PAGES);
		server.verify();
	}

	@Test
	void profileCombinesOwnerAndRepositoryStats() {
		setUp("test-token");
		server.expect(requestTo(GRAPHQL))
				.andExpect(jsonPath("$.query", Matchers.containsString("followers")))
				.andRespond(json("""
						{"data":{"repositoryOwner":{"__typename":"User","login":"octocat","avatarUrl":"https://avatars/u",
						 "url":"https://github.com/octocat","name":"The Octocat","location":"San Francisco","websiteUrl":null,
						 "bio":null,"company":"@github","createdAt":"2011-01-25T18:44:36Z",
						 "followers":{"totalCount":20000},"following":{"totalCount":9}}}}
						"""));
		server.expect(requestTo(GRAPHQL))
				.andExpect(jsonPath("$.query", Matchers.containsString("repositories(")))
				.andRespond(json(repositoriesPage(false, null, """
						{"name":"a","isFork":false,"stargazerCount":10,"forkCount":3,"languages":{"edges":[
						  {"size":300,"node":{"name":"Ruby","color":"#701516"}}]}},
						{"name":"f","isFork":true,"stargazerCount":7,"forkCount":1,"languages":{"edges":[]}}
						""")));

		Profile profile = service.getProfile("octocat", false).body();

		assertThat(profile.type()).isEqualTo("User");
		assertThat(profile.name()).isEqualTo("The Octocat");
		assertThat(profile.followers()).isEqualTo(20000);
		assertThat(profile.publicRepositories()).isEqualTo(2);
		assertThat(profile.stats().analyzedRepositories()).isEqualTo(1);
		assertThat(profile.stats().totalStars()).isEqualTo(10);
		assertThat(profile.stats().totalForks()).isEqualTo(3);
		assertThat(profile.topLanguages()).extracting(LanguageStat::name).containsExactly("Ruby");

		assertThat(service.getProfile("octocat", true).body().stats().totalStars()).isEqualTo(17);
		server.verify();
	}

	@Test
	void organizationProfileUsesDescriptionAndHasNoFollowers() {
		setUp("test-token");
		server.expect(requestTo(GRAPHQL)).andRespond(json("""
				{"data":{"repositoryOwner":{"__typename":"Organization","login":"github","avatarUrl":"a",
				 "url":"https://github.com/github","name":"GitHub","location":null,"websiteUrl":"https://github.com",
				 "description":"How people build software.","createdAt":"2008-05-11T04:37:31Z"}}}
				"""));
		server.expect(requestTo(GRAPHQL)).andRespond(json(repositoriesPage(false, null, "")));

		Profile profile = service.getProfile("github", false).body();

		assertThat(profile.type()).isEqualTo("Organization");
		assertThat(profile.bio()).isEqualTo("How people build software.");
		assertThat(profile.followers()).isNull();
		assertThat(profile.topLanguages()).isEmpty();
	}

	@Test
	void unknownOwnerIsNotFound() {
		setUp("test-token");
		server.expect(requestTo(GRAPHQL)).andRespond(json("{\"data\":{\"repositoryOwner\":null}}"));

		assertThatThrownBy(() -> service.getPinnedRepositories("nobody"))
				.isInstanceOfSatisfying(GithubApiException.class, ex -> assertThat(ex.status()).isEqualTo(404));
	}

	@Test
	void servesStaleCacheOnRateLimitAndFailsWithoutCache() {
		setUp("test-token");
		server.expect(requestTo(GRAPHQL)).andRespond(json(repositoriesPage(false, null, "")));
		server.expect(requestTo(GRAPHQL)).andRespond(json(
				"{\"errors\":[{\"type\":\"RATE_LIMITED\",\"message\":\"API rate limit exceeded\"}]}"));
		server.expect(requestTo(GRAPHQL)).andRespond(withStatus(HttpStatus.FORBIDDEN));

		service.getLanguages("octocat", false);
		clock.advance(Duration.ofMinutes(11));
		assertThat(service.getLanguages("octocat", false).cacheStatus()).isEqualTo(CacheStatus.STALE);

		assertThatThrownBy(() -> service.getLanguages("someone-else", false))
				.isInstanceOfSatisfying(GithubApiException.class, ex -> assertThat(ex.status()).isEqualTo(403));
		server.verify();
	}

	@Test
	void badTokenIsReportedAsBadGateway() {
		setUp("revoked-token");
		server.expect(requestTo(GRAPHQL)).andRespond(withStatus(HttpStatus.UNAUTHORIZED));

		assertThatThrownBy(() -> service.getPinnedRepositories("octocat"))
				.isInstanceOfSatisfying(GithubApiException.class, ex -> assertThat(ex.status()).isEqualTo(502));
	}

	@Test
	void requiresToken() {
		setUp("");

		assertThatThrownBy(() -> service.getProfile("octocat", false))
				.isInstanceOfSatisfying(GithubApiException.class, ex -> assertThat(ex.status()).isEqualTo(503));
		assertThatThrownBy(() -> service.getLanguages("-bad", false))
				.isInstanceOf(InvalidRequestException.class);
	}

	private static String repositoriesPage(boolean hasNextPage, String endCursor, String nodes) {
		return """
				{"data":{"repositoryOwner":{"login":"octocat","repositories":{"totalCount":%d,
				 "pageInfo":{"hasNextPage":%s,"endCursor":%s},"nodes":[%s]}}}}
				""".formatted(nodes.isBlank() ? 0 : nodes.split("\"isFork\"").length - 1 + (hasNextPage ? 100 : 0),
				hasNextPage, endCursor == null ? "null" : "\"" + endCursor + "\"", nodes);
	}

	private static String emptyContributions() {
		return """
				{"data":{"user":{"login":"octocat","contributionsCollection":{
				  "startedAt":"x","endedAt":"y","totalCommitContributions":0,"totalIssueContributions":0,
				  "totalPullRequestContributions":0,"totalPullRequestReviewContributions":0,
				  "totalRepositoryContributions":0,"restrictedContributionsCount":0,"contributionYears":[],
				  "contributionCalendar":{"totalContributions":0,"weeks":[]}}}}}
				""";
	}

	private static org.springframework.test.web.client.ResponseCreator json(String body) {
		return withSuccess(body, MediaType.APPLICATION_JSON);
	}

	static final class MutableClock extends Clock {

		private Instant now;

		MutableClock(Instant now) {
			this.now = now;
		}

		void advance(Duration duration) {
			now = now.plus(duration);
		}

		@Override
		public ZoneId getZone() {
			return ZoneOffset.UTC;
		}

		@Override
		public Clock withZone(ZoneId zone) {
			return this;
		}

		@Override
		public Instant instant() {
			return now;
		}
	}
}
