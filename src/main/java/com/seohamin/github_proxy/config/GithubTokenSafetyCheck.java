package com.seohamin.github_proxy.config;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * 프록시 토큰이 비공개 저장소에 접근할 수 있는지 시작 시점에, 웹 서버가 요청을 받기 전에 확인한다.
 * 접근 가능하면 README, 저장소 정보 경로로 비공개 내용이 공개될 수 있으므로 서버를 띄우지 않는다.
 *
 * <ul>
 *   <li>classic 토큰: X-OAuth-Scopes에 {@code repo}가 있으면 비공개 접근 가능</li>
 *   <li>모든 토큰: {@code /user/repos?visibility=private} 결과가 비어 있지 않으면 비공개 접근 가능</li>
 * </ul>
 * 끄려면 {@code proxy.github.require-public-only-token=false}.
 */
@Component
public class GithubTokenSafetyCheck implements SmartInitializingSingleton {

	private static final Logger log = LoggerFactory.getLogger(GithubTokenSafetyCheck.class);
	private static final Pattern EMPTY_ARRAY = Pattern.compile("^\\s*\\[\\s*]\\s*$");

	public enum Status {
		/** 토큰 없음 */
		NO_TOKEN,
		/** 검사를 끔 */
		SKIPPED,
		/** 공개 데이터만 접근 가능 */
		PUBLIC_ONLY,
		/** 비공개 저장소 접근 가능 */
		PRIVATE_ACCESS,
		/** 토큰이 거부됨 (401) */
		INVALID,
		/** GitHub 장애 등으로 확인하지 못함 */
		UNKNOWN
	}

	private final RestClient restClient;
	private final ProxyProperties properties;
	private volatile Status status = Status.UNKNOWN;

	public GithubTokenSafetyCheck(RestClient githubRestClient, ProxyProperties properties) {
		this.restClient = githubRestClient;
		this.properties = properties;
	}

	public Status status() {
		return status;
	}

	@Override
	public void afterSingletonsInstantiated() {
		verify();
	}

	void verify() {
		ProxyProperties.Github github = properties.github();
		if (!github.hasToken()) {
			status = Status.NO_TOKEN;
			return;
		}
		if (!github.requirePublicOnlyToken()) {
			status = Status.SKIPPED;
			log.warn("Token privacy check is disabled (proxy.github.require-public-only-token=false).");
			return;
		}
		status = inspect();
		switch (status) {
			case PUBLIC_ONLY -> log.info("GitHub token check passed: token cannot access private repositories.");
			case PRIVATE_ACCESS -> throw new IllegalStateException(
					"GITHUB_TOKEN can access private repositories, which this public proxy would expose "
							+ "(e.g. via /readme). Use a fine-grained token with 'Public repositories (read-only)' "
							+ "or a classic token without the 'repo' scope. "
							+ "To bypass, set proxy.github.require-public-only-token=false.");
			case INVALID -> log.error("GitHub rejected GITHUB_TOKEN (401). Requests will fail until it is replaced.");
			default -> log.warn("Could not verify GITHUB_TOKEN permissions (GitHub unreachable?). Continuing.");
		}
	}

	Status inspect() {
		String uri = UriComponentsBuilder.fromUriString(properties.github().apiBaseUrl())
				.path("/user/repos")
				.queryParam("visibility", "private")
				.queryParam("per_page", "1")
				.build().toUriString();
		try {
			return restClient.get().uri(uri).exchange((request, response) -> {
				int code = response.getStatusCode().value();
				if (code == 401) {
					return Status.INVALID;
				}
				if (code != 200) {
					return Status.UNKNOWN;
				}
				String scopes = response.getHeaders().getFirst("X-OAuth-Scopes");
				if (scopes != null && Arrays.stream(scopes.split(",")).map(String::strip).anyMatch("repo"::equals)) {
					return Status.PRIVATE_ACCESS;
				}
				String body = new String(response.getBody().readAllBytes(), StandardCharsets.UTF_8);
				return EMPTY_ARRAY.matcher(body).matches() ? Status.PUBLIC_ONLY : Status.PRIVATE_ACCESS;
			});
		}
		catch (RestClientException ex) {
			log.warn("Token check request failed: {}", ex.getMessage());
			return Status.UNKNOWN;
		}
	}
}
