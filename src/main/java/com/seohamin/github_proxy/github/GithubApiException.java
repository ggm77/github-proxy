package com.seohamin.github_proxy.github;

/** GitHub 호출 결과를 특정 HTTP 상태로 클라이언트에 돌려줘야 할 때 사용. */
public class GithubApiException extends RuntimeException {

	private final int status;
	private final boolean transientFailure;

	public GithubApiException(int status, String message, boolean transientFailure) {
		super(message);
		this.status = status;
		this.transientFailure = transientFailure;
	}

	public int status() {
		return status;
	}

	/** 일시적인 장애(rate limit, GitHub 5xx, 네트워크)라서 오래된 캐시로 대신 응답해도 되는지 */
	public boolean isTransient() {
		return transientFailure;
	}
}
