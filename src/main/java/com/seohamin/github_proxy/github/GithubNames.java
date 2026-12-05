package com.seohamin.github_proxy.github;

import java.util.regex.Pattern;

/** GitHub 사용자/저장소 이름 검증. */
public final class GithubNames {

	/** GitHub 사용자/조직 이름 규칙: 1~39자, 영숫자와 단일 하이픈, 하이픈으로 시작/끝 불가 */
	private static final Pattern OWNER = Pattern.compile("^[A-Za-z\\d](?:[A-Za-z\\d]|-(?=[A-Za-z\\d])){0,38}$");
	/** 저장소 이름: 영숫자, '.', '-', '_' 최대 100자 ('.', '..' 제외) */
	private static final Pattern REPO = Pattern.compile("^[A-Za-z\\d._-]{1,100}$");

	private GithubNames() {
	}

	public static String requireOwner(String value) {
		if (value == null || !OWNER.matcher(value).matches()) {
			throw new InvalidRequestException("Invalid GitHub username: " + value);
		}
		return value;
	}

	public static String requireRepo(String value) {
		if (value == null || !REPO.matcher(value).matches() || value.equals(".") || value.equals("..")) {
			throw new InvalidRequestException("Invalid repository name: " + value);
		}
		return value;
	}
}
