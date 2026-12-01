package com.seohamin.github_proxy.github;

public record ProxyResult(CachedResponse response, CacheStatus cacheStatus) {

	public enum CacheStatus {
		/** 캐시가 신선해서 GitHub에 요청하지 않음 */
		HIT,
		/** GitHub에서 새로 받아옴 */
		MISS,
		/** ETag 재검증 결과 304 – 캐시 본문 사용 */
		REVALIDATED,
		/** GitHub 오류/장애로 오래된 캐시를 대신 응답 */
		STALE
	}
}
