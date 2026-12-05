package com.seohamin.github_proxy.config;

import java.time.Duration;
import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.util.unit.DataSize;

@ConfigurationProperties("proxy")
public record ProxyProperties(
		@DefaultValue Github github,
		@DefaultValue Cache cache,
		@DefaultValue Cors cors) {

	public record Github(
			@DefaultValue("https://api.github.com") String apiBaseUrl,
			String token,
			@DefaultValue("5s") Duration connectTimeout,
			@DefaultValue("15s") Duration readTimeout,
			// 시작할 때 토큰이 비공개 저장소에 접근할 수 있으면 서버를 띄우지 않는다
			@DefaultValue("true") boolean requirePublicOnlyToken) {

		public boolean hasToken() {
			return token != null && !token.isBlank();
		}
	}

	public record Cache(
			@DefaultValue("60s") Duration freshTtl,
			@DefaultValue("1h") Duration maxAge,
			@DefaultValue("1000") long maxEntries,
			// REST 응답 캐시의 최대 크기 (README 본문처럼 큰 응답이 있으므로 바이트 기준)
			@DefaultValue("64MB") DataSize maxBytes,
			@DefaultValue("10m") Duration graphqlFreshTtl) {
	}

	public record Cors(
			@DefaultValue("http://localhost:5173") List<String> allowedOrigins) {
	}
}
