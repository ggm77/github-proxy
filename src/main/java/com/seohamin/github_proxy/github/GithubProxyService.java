package com.seohamin.github_proxy.github;

import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.util.UriComponentsBuilder;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.seohamin.github_proxy.config.ProxyProperties;
import com.seohamin.github_proxy.github.ProxyResult.CacheStatus;

/**
 * 허용된 GitHub REST API GET 요청만 중계하고, 응답을 캐시한다.
 *
 * <ul>
 *   <li>fresh-ttl 이내: 캐시로 즉시 응답 (HIT)</li>
 *   <li>fresh-ttl 이후: ETag로 조건부 요청. 304면 캐시 재사용 (REVALIDATED, GitHub rate limit 차감 없음)</li>
 *   <li>GitHub 5xx / rate limit / 네트워크 오류: 오래된 캐시가 있으면 그걸로 응답 (STALE)</li>
 * </ul>
 */
@Service
public class GithubProxyService {

	private static final Logger log = LoggerFactory.getLogger(GithubProxyService.class);

	/** 클라이언트에 전달할 GitHub 응답 헤더 */
	static final List<String> FORWARDED_HEADERS = List.of(
			"X-RateLimit-Limit", "X-RateLimit-Remaining", "X-RateLimit-Reset",
			"X-RateLimit-Used", "X-RateLimit-Resource", "Retry-After");

	private final RestClient restClient;
	private final Clock clock;
	private final ProxyProperties properties;
	private final Cache<String, CachedResponse> cache;

	public GithubProxyService(RestClient githubRestClient, ProxyProperties properties, Clock clock) {
		this.restClient = githubRestClient;
		this.properties = properties;
		this.clock = clock;
		this.cache = Caffeine.newBuilder()
				.maximumWeight(properties.cache().maxBytes().toBytes())
				.<String, CachedResponse>weigher((key, value) -> key.length() + value.body().length + 512)
				.expireAfterWrite(properties.cache().maxAge())
				.build();
	}

	public ProxyResult getUser(String username) {
		return proxy("/users/{username}", Map.of("username", owner(username)), null, Set.of());
	}

	public ProxyResult getUserRepos(String username, MultiValueMap<String, String> query) {
		return proxy("/users/{username}/repos", Map.of("username", owner(username)),
				query, Set.of("per_page", "page", "sort", "direction", "type"));
	}

	public ProxyResult getUserEvents(String username, MultiValueMap<String, String> query) {
		return proxy("/users/{username}/events", Map.of("username", owner(username)),
				query, Set.of("per_page", "page"));
	}

	public ProxyResult getRepo(String owner, String repo) {
		return proxy("/repos/{owner}/{repo}", Map.of("owner", owner(owner), "repo", repo(repo)),
				null, Set.of());
	}

	public ProxyResult getRepoContributors(String owner, String repo, MultiValueMap<String, String> query) {
		return proxy("/repos/{owner}/{repo}/contributors", Map.of("owner", owner(owner), "repo", repo(repo)),
				query, Set.of("per_page", "page", "anon"));
	}

	/**
	 * README (content는 base64). 프로필 README는 owner와 repo에 같은 사용자명을 넣으면 된다.
	 * README가 없으면 GitHub의 404를 그대로 전달한다.
	 */
	public ProxyResult getRepoReadme(String owner, String repo, MultiValueMap<String, String> query) {
		String ref = query == null ? null : query.getFirst("ref");
		if (ref != null && (ref.isBlank() || ref.length() > 255)) {
			throw new InvalidRequestException("Invalid ref: " + ref);
		}
		return proxy("/repos/{owner}/{repo}/readme", Map.of("owner", owner(owner), "repo", repo(repo)),
				query, Set.of("ref"));
	}

	public ProxyResult getRepoLanguages(String owner, String repo) {
		return proxy("/repos/{owner}/{repo}/languages", Map.of("owner", owner(owner), "repo", repo(repo)),
				null, Set.of());
	}

	public ProxyResult searchRepositories(MultiValueMap<String, String> query) {
		String q = query == null ? null : query.getFirst("q");
		if (q == null || q.isBlank()) {
			throw new InvalidRequestException("Query parameter 'q' is required.");
		}
		if (q.length() > 256) {
			throw new InvalidRequestException("Query parameter 'q' is too long (max 256 characters).");
		}
		return proxy("/search/repositories", Map.of(),
				query, Set.of("q", "per_page", "page", "sort", "order"));
	}

	ProxyResult proxy(String pathTemplate, Map<String, String> pathVariables,
			MultiValueMap<String, String> query, Set<String> allowedParams) {
		URI uri = buildUri(pathTemplate, pathVariables, query, allowedParams);
		String key = uri.toString();
		Instant now = clock.instant();

		CachedResponse cached = cache.getIfPresent(key);
		if (cached != null && cached.isFresh(now, properties.cache().freshTtl())) {
			return new ProxyResult(cached, CacheStatus.HIT);
		}

		CachedResponse fetched;
		try {
			fetched = fetch(uri, cached == null ? null : cached.etag(), now);
		}
		catch (RestClientException ex) {
			if (cached != null) {
				log.warn("GitHub request failed, serving stale cache: {} ({})", key, ex.getMessage());
				return new ProxyResult(cached, CacheStatus.STALE);
			}
			log.warn("GitHub request failed: {} ({})", key, ex.getMessage());
			throw new UpstreamUnavailableException("GitHub API is unreachable. Please try again later.", ex);
		}

		if (fetched.status() == 304 && cached != null) {
			CachedResponse refreshed = cached.revalidated(now, fetched.headers());
			cache.put(key, refreshed);
			return new ProxyResult(refreshed, CacheStatus.REVALIDATED);
		}
		if (cached != null && isTransientFailure(fetched.status())) {
			log.warn("GitHub responded {}, serving stale cache: {}", fetched.status(), key);
			return new ProxyResult(cached, CacheStatus.STALE);
		}
		if (isCacheable(fetched.status())) {
			cache.put(key, fetched);
		}
		return new ProxyResult(fetched, CacheStatus.MISS);
	}

	private CachedResponse fetch(URI uri, String etag, Instant now) {
		return restClient.get()
				.uri(uri)
				.headers(headers -> {
					if (etag != null) {
						headers.setIfNoneMatch(etag);
					}
				})
				// exchange()는 4xx/5xx에서 예외를 던지지 않으므로 상태 코드를 그대로 전달할 수 있다
				.exchange((request, response) -> {
					byte[] body = response.getBody().readAllBytes();
					Map<String, String> forwarded = new LinkedHashMap<>();
					for (String name : FORWARDED_HEADERS) {
						String value = response.getHeaders().getFirst(name);
						if (value != null) {
							forwarded.put(name, value);
						}
					}
					return new CachedResponse(
							response.getStatusCode().value(),
							body,
							response.getHeaders().getContentType(),
							response.getHeaders().getETag(),
							Map.copyOf(forwarded),
							now);
				});
	}

	private URI buildUri(String pathTemplate, Map<String, String> pathVariables,
			MultiValueMap<String, String> query, Set<String> allowedParams) {
		UriComponentsBuilder builder = UriComponentsBuilder
				.fromUriString(properties.github().apiBaseUrl())
				.path(pathTemplate);
		Map<String, String> variables = new LinkedHashMap<>(pathVariables);
		if (query != null) {
			// 정렬해서 같은 요청은 같은 캐시 키를 갖도록 한다
			for (String name : new TreeSet<>(query.keySet())) {
				String value = query.getFirst(name);
				if (allowedParams.contains(name) && value != null) {
					String variable = "q_" + variables.size();
					builder.queryParam(name, "{" + variable + "}");
					variables.put(variable, value);
				}
			}
		}
		// 변수로 확장해야 '+', '&', '#' 같은 문자가 값 안에서 엄격하게 인코딩된다
		return builder.encode().buildAndExpand(variables).toUri();
	}

	private static String owner(String value) {
		return GithubNames.requireOwner(value);
	}

	private static String repo(String value) {
		return GithubNames.requireRepo(value);
	}

	private static boolean isCacheable(int status) {
		// 404도 잠깐 캐시해서 존재하지 않는 사용자를 반복 조회해도 GitHub를 두드리지 않게 한다
		return status == 200 || status == 404;
	}

	private static boolean isTransientFailure(int status) {
		return status >= 500 || status == 403 || status == 429;
	}
}
