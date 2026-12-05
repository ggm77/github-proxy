package com.seohamin.github_proxy.graphql;

import java.util.List;

/** 프록시가 프론트엔드에 돌려주는 GraphQL 기반 조회 결과. */
public final class GithubInsights {

	private GithubInsights() {
	}

	public record LanguageInfo(String name, String color) {
	}

	/** 언어별 집계. bytes는 GitHub linguist 기준 코드 크기, repositories는 그 언어를 쓰는 저장소 수 */
	public record LanguageStat(String name, String color, long bytes, double percentage, int repositories) {
	}

	public record Contributions(
			String login,
			String from,
			String to,
			int totalContributions,
			ContributionBreakdown breakdown,
			List<Integer> contributionYears,
			List<ContributionWeek> weeks) {
	}

	public record ContributionBreakdown(int commits, int issues, int pullRequests, int pullRequestReviews,
			int repositories, int restricted) {
	}

	public record ContributionWeek(List<ContributionDay> days) {
	}

	/** level: NONE, FIRST_QUARTILE, SECOND_QUARTILE, THIRD_QUARTILE, FOURTH_QUARTILE / weekday: 0=일요일 */
	public record ContributionDay(String date, int count, String level, String color, int weekday) {
	}

	public record PinnedRepositories(String login, List<PinnedRepository> repositories) {
	}

	public record PinnedRepository(String name, String fullName, String description, String url,
			int stars, int forks, LanguageInfo language, String pushedAt, String updatedAt) {
	}

	public record Profile(
			String login,
			String type,
			String name,
			String avatarUrl,
			String url,
			String bio,
			String company,
			String location,
			String websiteUrl,
			String createdAt,
			Integer followers,
			Integer following,
			int publicRepositories,
			RepositoryStats stats,
			List<LanguageStat> topLanguages) {
	}

	/** analyzedRepositories: 집계에 포함된 저장소 수 / truncated: 저장소가 너무 많아 일부만 집계했는지 */
	public record RepositoryStats(int analyzedRepositories, boolean includeForks, boolean truncated,
			long totalStars, long totalForks) {
	}

	public record Languages(
			String login,
			boolean includeForks,
			int analyzedRepositories,
			boolean truncated,
			long totalBytes,
			List<LanguageStat> languages) {
	}
}
