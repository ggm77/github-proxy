package com.seohamin.github_proxy;

import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import com.seohamin.github_proxy.config.ProxyProperties;

@RestController
public class HealthController {

	private final ProxyProperties properties;

	public HealthController(ProxyProperties properties) {
		this.properties = properties;
	}

	@GetMapping("/health")
	public Map<String, Object> health() {
		return Map.of("status", "UP", "githubTokenConfigured", properties.github().hasToken());
	}
}
