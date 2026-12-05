package com.seohamin.github_proxy.github;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.headerDoesNotExist;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withResourceNotFound;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.util.unit.DataSize;
import org.springframework.web.client.RestClient;

import com.seohamin.github_proxy.config.GithubClientConfig;
import com.seohamin.github_proxy.config.ProxyProperties;
import com.seohamin.github_proxy.github.ProxyResult.CacheStatus;

class GithubProxyServiceTest {

	private static final String API = "https://api.github.com";

	private MutableClock clock;
	private MockRestServiceServer server;
	private GithubProxyService service;

	@BeforeEach
	void setUp() {
		setUp("test-token");
	}

	private void setUp(String token) {
		ProxyProperties properties = new ProxyProperties(
				new ProxyProperties.Github(API, token, Duration.ofSeconds(5), Duration.ofSeconds(15), true),
				new ProxyProperties.Cache(Duration.ofSeconds(60), Duration.ofHours(1), 100, DataSize.ofMegabytes(64), Duration.ofMinutes(10)),
				new ProxyProperties.Cors(List.of("http://localhost:5173")));
		RestClient.Builder builder = RestClient.builder();
		server = MockRestServiceServer.bindTo(builder).build();
		GithubClientConfig.applyGithubDefaults(builder, properties.github());
		clock = new MutableClock(Instant.parse("2026-12-01T00:00:00Z"));
		service = new GithubProxyService(builder.build(), properties, clock);
	}

	@Test
	void forwardsRequestWithTokenAndCachesResponse() {
		server.expect(once(), requestTo(API + "/users/octocat/repos?direction=desc&per_page=100&sort=updated"))
				.andExpect(method(HttpMethod.GET))
				.andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer test-token"))
				.andExpect(header("X-GitHub-Api-Version", "2022-11-28"))
				.andRespond(withSuccess("[{\"name\":\"hello\"}]", MediaType.APPLICATION_JSON)
						.header("X-RateLimit-Remaining", "4999"));

		ProxyResult first = service.getUserRepos("octocat",
				params("per_page", "100", "sort", "updated", "direction", "desc"));
		// 파라미터 순서가 달라도 같은 캐시 키
		ProxyResult second = service.getUserRepos("octocat",
				params("sort", "updated", "direction", "desc", "per_page", "100"));

		assertThat(first.cacheStatus()).isEqualTo(CacheStatus.MISS);
		assertThat(first.response().status()).isEqualTo(200);
		assertThat(body(first)).isEqualTo("[{\"name\":\"hello\"}]");
		assertThat(first.response().headers()).containsEntry("X-RateLimit-Remaining", "4999");
		assertThat(second.cacheStatus()).isEqualTo(CacheStatus.HIT);
		server.verify();
	}

	@Test
	void sendsNoAuthorizationHeaderWithoutToken() {
		setUp("");
		server.expect(requestTo(API + "/repos/octocat/hello/languages"))
				.andExpect(headerDoesNotExist(HttpHeaders.AUTHORIZATION))
				.andRespond(withSuccess("{\"Java\":100}", MediaType.APPLICATION_JSON));

		assertThat(service.getRepoLanguages("octocat", "hello").response().status()).isEqualTo(200);
		server.verify();
	}

	@Test
	void revalidatesWithEtagAfterFreshTtl() {
		server.expect(requestTo(API + "/repos/octocat/hello"))
				.andRespond(withSuccess("{\"id\":1}", MediaType.APPLICATION_JSON).header(HttpHeaders.ETAG, "\"abc\""));
		server.expect(requestTo(API + "/repos/octocat/hello"))
				.andExpect(header(HttpHeaders.IF_NONE_MATCH, "\"abc\""))
				.andRespond(withStatus(HttpStatus.NOT_MODIFIED).header("X-RateLimit-Remaining", "4990"));

		service.getRepo("octocat", "hello");
		clock.advance(Duration.ofSeconds(61));
		ProxyResult result = service.getRepo("octocat", "hello");

		assertThat(result.cacheStatus()).isEqualTo(CacheStatus.REVALIDATED);
		assertThat(result.response().status()).isEqualTo(200);
		assertThat(body(result)).isEqualTo("{\"id\":1}");
		assertThat(result.response().headers()).containsEntry("X-RateLimit-Remaining", "4990");

		// 재검증 후 다시 신선해짐
		assertThat(service.getRepo("octocat", "hello").cacheStatus()).isEqualTo(CacheStatus.HIT);
		server.verify();
	}

	@Test
	void servesStaleCacheWhenGithubFails() {
		server.expect(requestTo(API + "/users/octocat/events?per_page=30"))
				.andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
		server.expect(requestTo(API + "/users/octocat/events?per_page=30"))
				.andRespond(withServerError());
		server.expect(requestTo(API + "/users/octocat/events?per_page=30"))
				.andRespond(request -> { throw new IOException("connection reset"); });

		service.getUserEvents("octocat", params("per_page", "30"));
		clock.advance(Duration.ofMinutes(2));

		assertThat(service.getUserEvents("octocat", params("per_page", "30")).cacheStatus())
				.isEqualTo(CacheStatus.STALE);
		assertThat(service.getUserEvents("octocat", params("per_page", "30")).cacheStatus())
				.isEqualTo(CacheStatus.STALE);
		server.verify();
	}

	@Test
	void throwsUpstreamUnavailableWhenGithubUnreachableAndNoCache() {
		server.expect(requestTo(API + "/repos/octocat/hello"))
				.andRespond(request -> { throw new IOException("timeout"); });

		assertThatThrownBy(() -> service.getRepo("octocat", "hello"))
				.isInstanceOf(UpstreamUnavailableException.class);
	}

	@Test
	void passesThroughNotFound() {
		server.expect(requestTo(API + "/users/nobody-here/repos"))
				.andRespond(withResourceNotFound().contentType(MediaType.APPLICATION_JSON).body("{\"message\":\"Not Found\"}"));

		ProxyResult result = service.getUserRepos("nobody-here", params());

		assertThat(result.response().status()).isEqualTo(404);
		assertThat(body(result)).contains("Not Found");
	}

	@Test
	void dropsUnknownQueryParamsAndEncodesSearchQuery() {
		server.expect(requestTo(URI.create(API + "/search/repositories?order=desc&q=c%2B%2B%20language%3Acpp&sort=stars")))
				.andRespond(withSuccess("{\"items\":[]}", MediaType.APPLICATION_JSON));

		service.searchRepositories(params("q", "c++ language:cpp", "sort", "stars", "order", "desc",
				"access_token", "leak", "callback", "x"));
		server.verify();
	}

	@Test
	void forwardsUserProfileAsIs() {
		server.expect(requestTo(API + "/users/octocat"))
				.andRespond(withSuccess("{\"login\":\"octocat\",\"avatar_url\":\"https://a\",\"name\":\"The Octocat\",\"bio\":null}",
						MediaType.APPLICATION_JSON));

		ProxyResult result = service.getUser("octocat");

		assertThat(body(result)).contains("\"avatar_url\":\"https://a\"", "\"bio\":null");
		server.verify();
	}

	@Test
	void forwardsReadmeWithRefAndPassesThroughMissingReadme() {
		server.expect(requestTo(API + "/repos/octocat/octocat/readme"))
				.andRespond(withSuccess("{\"encoding\":\"base64\",\"content\":\"SGVsbG8=\\n\",\"download_url\":\"https://raw/README.md\"}",
						MediaType.APPLICATION_JSON).header(HttpHeaders.ETAG, "\"r1\""));
		server.expect(requestTo(API + "/repos/octocat/Hello-World/readme?ref=dev%2Ffeature"))
				.andRespond(withResourceNotFound().contentType(MediaType.APPLICATION_JSON).body("{\"message\":\"Not Found\"}"));

		ProxyResult profileReadme = service.getRepoReadme("octocat", "octocat", params());
		ProxyResult missing = service.getRepoReadme("octocat", "Hello-World", params("ref", "dev/feature", "foo", "bar"));

		assertThat(profileReadme.response().status()).isEqualTo(200);
		assertThat(body(profileReadme)).contains("\"encoding\":\"base64\"", "download_url");
		assertThat(missing.response().status()).isEqualTo(404);
		// README 없음(404)도 캐시되어 반복 요청이 GitHub로 가지 않는다
		assertThat(service.getRepoReadme("octocat", "Hello-World", params("ref", "dev/feature")).cacheStatus())
				.isEqualTo(CacheStatus.HIT);
		server.verify();

		assertThatThrownBy(() -> service.getRepoReadme("octocat", "x", params("ref", "")))
				.isInstanceOf(InvalidRequestException.class);
	}

	@Test
	void rejectsInvalidInput() {
		assertThatThrownBy(() -> service.getUserRepos("-bad", params()))
				.isInstanceOf(InvalidRequestException.class);
		assertThatThrownBy(() -> service.getUserRepos("a/b", params()))
				.isInstanceOf(InvalidRequestException.class);
		assertThatThrownBy(() -> service.getRepo("octocat", ".."))
				.isInstanceOf(InvalidRequestException.class);
		assertThatThrownBy(() -> service.searchRepositories(params()))
				.isInstanceOf(InvalidRequestException.class);
	}

	private static MultiValueMap<String, String> params(String... keyValues) {
		MultiValueMap<String, String> map = new LinkedMultiValueMap<>();
		for (int i = 0; i < keyValues.length; i += 2) {
			map.add(keyValues[i], keyValues[i + 1]);
		}
		return map;
	}

	private static String body(ProxyResult result) {
		return new String(result.response().body(), StandardCharsets.UTF_8);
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
