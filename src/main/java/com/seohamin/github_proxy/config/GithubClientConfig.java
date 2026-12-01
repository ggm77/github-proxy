package com.seohamin.github_proxy.config;

import java.net.http.HttpClient;
import java.time.Clock;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

@Configuration
public class GithubClientConfig {

	private static final Logger log = LoggerFactory.getLogger(GithubClientConfig.class);

	@Bean
	RestClient githubRestClient(ProxyProperties properties) {
		ProxyProperties.Github github = properties.github();
		HttpClient httpClient = HttpClient.newBuilder()
				.connectTimeout(github.connectTimeout())
				// 이름이 바뀐 저장소는 GitHub가 301로 안내하므로 따라간다
				.followRedirects(HttpClient.Redirect.NORMAL)
				.build();
		JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
		requestFactory.setReadTimeout(github.readTimeout());

		if (github.hasToken()) {
			log.info("GitHub token configured: requests are authenticated (5,000 req/h).");
		} else {
			log.warn("GITHUB_TOKEN is not set: requests are unauthenticated (60 req/h per server IP).");
		}
		return applyGithubDefaults(RestClient.builder().requestFactory(requestFactory), github).build();
	}

	/** GitHub API 공통 헤더. 테스트에서 MockRestServiceServer에 묶인 builder에도 그대로 쓴다. */
	public static RestClient.Builder applyGithubDefaults(RestClient.Builder builder, ProxyProperties.Github github) {
		return builder.defaultHeaders(headers -> {
			headers.set(HttpHeaders.ACCEPT, "application/vnd.github+json");
			headers.set("X-GitHub-Api-Version", "2022-11-28");
			headers.set(HttpHeaders.USER_AGENT, "github-proxy");
			if (github.hasToken()) {
				headers.setBearerAuth(github.token().strip());
			}
		});
	}

	@Bean
	Clock clock() {
		return Clock.systemUTC();
	}
}
