package com.seohamin.github_proxy.config;

import java.time.Duration;
import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("proxy")
public record ProxyProperties(
		@DefaultValue Github github,
		@DefaultValue Cache cache,
		@DefaultValue Cors cors) {

	public record Github(
			@DefaultValue("https://api.github.com") String apiBaseUrl,
			String token,
			@DefaultValue("5s") Duration connectTimeout,
			@DefaultValue("15s") Duration readTimeout) {

		public boolean hasToken() {
			return token != null && !token.isBlank();
		}
	}

	public record Cache(
			@DefaultValue("60s") Duration freshTtl,
			@DefaultValue("1h") Duration maxAge,
			@DefaultValue("1000") long maxEntries) {
	}

	public record Cors(
			@DefaultValue("http://localhost:5173") List<String> allowedOrigins) {
	}
}
