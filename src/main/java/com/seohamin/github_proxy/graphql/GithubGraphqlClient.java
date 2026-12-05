package com.seohamin.github_proxy.graphql;

import java.net.URI;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.util.UriComponentsBuilder;

import com.seohamin.github_proxy.config.ProxyProperties;
import com.seohamin.github_proxy.github.GithubApiException;
import com.seohamin.github_proxy.graphql.GraphqlTypes.GraphqlError;
import com.seohamin.github_proxy.graphql.GraphqlTypes.GraphqlResponse;

/**
 * GitHub GraphQL API 호출. 쿼리는 서버 코드에 고정된 것만 사용하고, 클라이언트가 보낸 쿼리는 실행하지 않는다.
 * GitHub GraphQL 오류는 HTTP 상태로 바꿔서 {@link GithubApiException}으로 던진다.
 */
@Component
public class GithubGraphqlClient {

	private static final Logger log = LoggerFactory.getLogger(GithubGraphqlClient.class);

	private final RestClient restClient;
	private final URI endpoint;
	private final boolean tokenConfigured;

	public GithubGraphqlClient(RestClient githubRestClient, ProxyProperties properties) {
		this.restClient = githubRestClient;
		this.endpoint = UriComponentsBuilder.fromUriString(properties.github().apiBaseUrl())
				.path("/graphql").build().toUri();
		this.tokenConfigured = properties.github().hasToken();
	}

	<T> T query(String query, Map<String, Object> variables, ParameterizedTypeReference<GraphqlResponse<T>> type) {
		if (!tokenConfigured) {
			throw new GithubApiException(503, "GraphQL API requires GITHUB_TOKEN to be set on the proxy server.", false);
		}

		GraphqlResponse<T> response;
		try {
			response = restClient.post()
					.uri(endpoint)
					.contentType(MediaType.APPLICATION_JSON)
					.body(Map.of("query", query, "variables", variables))
					.exchange((request, httpResponse) -> {
						int status = httpResponse.getStatusCode().value();
						if (status == 401) {
							log.error("GitHub rejected the configured token (401). Check GITHUB_TOKEN.");
							throw new GithubApiException(502, "GitHub rejected the proxy server's token.", false);
						}
						if (status == 403 || status == 429) {
							throw new GithubApiException(status, "GitHub API rate limit exceeded. Please try again later.", true);
						}
						if (status >= 400) {
							throw new GithubApiException(502, "GitHub GraphQL API responded with HTTP " + status + ".", true);
						}
						return httpResponse.bodyTo(type);
					});
		}
		catch (ResourceAccessException ex) {
			log.warn("GitHub GraphQL request failed: {}", ex.getMessage());
			throw new GithubApiException(502, "GitHub API is unreachable. Please try again later.", true);
		}
		catch (RestClientException ex) {
			// 응답 변환 실패 등: 쿼리/타입 불일치일 가능성이 높으므로 원인을 남긴다
			log.error("Unexpected GitHub GraphQL response", ex);
			throw new GithubApiException(502, "Unexpected response from GitHub GraphQL API.", true);
		}

		if (response == null) {
			throw new GithubApiException(502, "GitHub GraphQL API returned an empty response.", true);
		}
		List<GraphqlError> errors = response.errors();
		if (errors != null && !errors.isEmpty()) {
			GraphqlError error = errors.getFirst();
			String type0 = error.type() == null ? "" : error.type();
			switch (type0) {
				case "NOT_FOUND" -> throw new GithubApiException(404, error.message(), false);
				case "RATE_LIMITED" -> throw new GithubApiException(429,
						"GitHub API rate limit exceeded. Please try again later.", true);
				default -> {
					log.warn("GitHub GraphQL error: type={}, message={}", error.type(), error.message());
					throw new GithubApiException(502, "GitHub GraphQL error: " + error.message(), false);
				}
			}
		}
		if (response.data() == null) {
			throw new GithubApiException(502, "GitHub GraphQL API returned no data.", true);
		}
		return response.data();
	}
}
