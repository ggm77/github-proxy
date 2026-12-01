package com.seohamin.github_proxy.github;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;

import org.springframework.http.MediaType;

/** GitHub에서 받은 응답 한 건. 캐시에 그대로 저장된다. */
public record CachedResponse(
		int status,
		byte[] body,
		MediaType contentType,
		String etag,
		Map<String, String> headers,
		Instant fetchedAt) {

	public boolean isFresh(Instant now, Duration freshTtl) {
		return fetchedAt.plus(freshTtl).isAfter(now);
	}

	/** 304로 재검증되었을 때: 본문은 유지하고 수신 시각과 rate limit 헤더만 갱신. */
	public CachedResponse revalidated(Instant now, Map<String, String> latestHeaders) {
		return new CachedResponse(status, body, contentType, etag, latestHeaders, now);
	}
}
