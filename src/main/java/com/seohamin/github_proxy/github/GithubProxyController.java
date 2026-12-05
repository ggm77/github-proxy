package com.seohamin.github_proxy.github;

import java.util.ArrayList;
import java.util.List;

import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * GitHub REST API와 같은 경로 구조를 {@code /api/github} 아래에 노출한다.
 * 프론트엔드는 axios baseURL만 바꾸면 된다.
 */
@RestController
@RequestMapping("/api/github")
public class GithubProxyController {

	public static final String CACHE_HEADER = "X-Proxy-Cache";
	/** 저장소가 너무 많아 일부만 집계했을 때 GraphQL 집계 응답에 붙는 헤더 */
	public static final String TRUNCATED_HEADER = "X-Repositories-Truncated";
	public static final List<String> EXPOSED_HEADERS;

	static {
		List<String> exposed = new ArrayList<>(GithubProxyService.FORWARDED_HEADERS);
		exposed.add(CACHE_HEADER);
		exposed.add(TRUNCATED_HEADER);
		EXPOSED_HEADERS = List.copyOf(exposed);
	}

	private final GithubProxyService service;

	public GithubProxyController(GithubProxyService service) {
		this.service = service;
	}

	@GetMapping("/users/{username}")
	public ResponseEntity<byte[]> user(@PathVariable String username) {
		return toResponse(service.getUser(username));
	}

	@GetMapping("/users/{username}/repos")
	public ResponseEntity<byte[]> userRepos(@PathVariable String username,
			@RequestParam MultiValueMap<String, String> query) {
		return toResponse(service.getUserRepos(username, query));
	}

	@GetMapping("/users/{username}/events")
	public ResponseEntity<byte[]> userEvents(@PathVariable String username,
			@RequestParam MultiValueMap<String, String> query) {
		return toResponse(service.getUserEvents(username, query));
	}

	@GetMapping("/repos/{owner}/{repo}")
	public ResponseEntity<byte[]> repo(@PathVariable String owner, @PathVariable String repo) {
		return toResponse(service.getRepo(owner, repo));
	}

	@GetMapping("/repos/{owner}/{repo}/contributors")
	public ResponseEntity<byte[]> contributors(@PathVariable String owner, @PathVariable String repo,
			@RequestParam MultiValueMap<String, String> query) {
		return toResponse(service.getRepoContributors(owner, repo, query));
	}

	@GetMapping("/repos/{owner}/{repo}/readme")
	public ResponseEntity<byte[]> readme(@PathVariable String owner, @PathVariable String repo,
			@RequestParam MultiValueMap<String, String> query) {
		return toResponse(service.getRepoReadme(owner, repo, query));
	}

	@GetMapping("/repos/{owner}/{repo}/languages")
	public ResponseEntity<byte[]> languages(@PathVariable String owner, @PathVariable String repo) {
		return toResponse(service.getRepoLanguages(owner, repo));
	}

	@GetMapping("/search/repositories")
	public ResponseEntity<byte[]> searchRepositories(@RequestParam MultiValueMap<String, String> query) {
		return toResponse(service.searchRepositories(query));
	}

	private static ResponseEntity<byte[]> toResponse(ProxyResult result) {
		CachedResponse response = result.response();
		HttpHeaders headers = new HttpHeaders();
		response.headers().forEach(headers::set);
		headers.set(CACHE_HEADER, result.cacheStatus().name());
		if (response.contentType() != null) {
			headers.setContentType(response.contentType());
		}
		return ResponseEntity.status(response.status()).headers(headers).body(response.body());
	}
}
