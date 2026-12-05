package com.seohamin.github_proxy.graphql;

import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.seohamin.github_proxy.github.GithubProxyController;
import com.seohamin.github_proxy.github.InvalidRequestException;

/**
 * GitHub GraphQL 기반 조회. 쿼리는 서버에 고정되어 있고 프론트엔드는 GET으로만 호출한다.
 * {username}에는 사용자와 조직 모두 쓸 수 있다 (기여 캘린더는 사용자만).
 */
@RestController
@RequestMapping("/api/github/graphql/users/{username}")
public class GithubInsightsController {

	private final GithubInsightsService service;

	public GithubInsightsController(GithubInsightsService service) {
		this.service = service;
	}

	/** 기여 캘린더(잔디). year를 생략하면 최근 1년 */
	@GetMapping("/contributions")
	public ResponseEntity<GithubInsights.Contributions> contributions(@PathVariable String username,
			@RequestParam(required = false) Integer year) {
		return toResponse(service.getContributions(username, year));
	}

	/** 프로필에 고정한 저장소 (최대 6개) */
	@GetMapping("/pinned")
	public ResponseEntity<GithubInsights.PinnedRepositories> pinned(@PathVariable String username) {
		return toResponse(service.getPinnedRepositories(username));
	}

	/** 프로필 요약: 팔로워, 전체 스타/포크 수, 상위 5개 언어 */
	@GetMapping("/profile")
	public ResponseEntity<GithubInsights.Profile> profile(@PathVariable String username,
			@RequestParam(name = "include_forks", defaultValue = "false") boolean includeForks) {
		return toResponse(service.getProfile(username, includeForks));
	}

	/**
	 * 공개 저장소 전체에서 사용한 언어 (바이트 기준 비율).
	 * format=map이면 REST /languages와 같은 {"JavaScript": 12345, "CSS": 678} 형태(바이트 내림차순)로 돌려준다.
	 */
	@GetMapping("/languages")
	public ResponseEntity<?> languages(@PathVariable String username,
			@RequestParam(name = "include_forks", defaultValue = "false") boolean includeForks,
			@RequestParam(required = false) String format) {
		GithubInsightsService.Result<GithubInsights.Languages> result = service.getLanguages(username, includeForks);
		if (format == null || format.equals("detail")) {
			return toResponse(result);
		}
		if (!format.equals("map")) {
			throw new InvalidRequestException("Parameter 'format' must be 'map' or 'detail'.");
		}
		Map<String, Long> bytesByLanguage = new LinkedHashMap<>();
		result.body().languages().forEach(language -> bytesByLanguage.put(language.name(), language.bytes()));
		return ResponseEntity.ok()
				.header(GithubProxyController.CACHE_HEADER, result.cacheStatus().name())
				.header(GithubProxyController.TRUNCATED_HEADER, String.valueOf(result.body().truncated()))
				.body(bytesByLanguage);
	}

	private static <T> ResponseEntity<T> toResponse(GithubInsightsService.Result<T> result) {
		return ResponseEntity.ok()
				.header(GithubProxyController.CACHE_HEADER, result.cacheStatus().name())
				.body(result.body());
	}
}
