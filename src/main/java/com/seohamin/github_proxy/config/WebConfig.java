package com.seohamin.github_proxy.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import com.seohamin.github_proxy.github.GithubProxyController;

@Configuration
public class WebConfig implements WebMvcConfigurer {

	private final ProxyProperties properties;

	public WebConfig(ProxyProperties properties) {
		this.properties = properties;
	}

	@Override
	public void addCorsMappings(CorsRegistry registry) {
		registry.addMapping("/api/**")
				.allowedOriginPatterns(properties.cors().allowedOrigins().stream()
						.map(String::strip)
						// Origin 헤더에는 끝 '/'가 없으므로 "https://example.com/" 형태로 적어도 동작하게 한다
						.map(origin -> origin.replaceAll("/+$", ""))
						.filter(origin -> !origin.isEmpty())
						.toArray(String[]::new))
				.allowedMethods("GET", "HEAD", "OPTIONS")
				.allowedHeaders("*")
				.exposedHeaders(GithubProxyController.EXPOSED_HEADERS.toArray(String[]::new))
				.maxAge(3600);
	}
}
