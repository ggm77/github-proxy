package com.seohamin.github_proxy.graphql;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * GitHub GraphQL 응답을 그대로 받는 타입들 (요청한 필드만 매핑).
 * Jackson 3은 primitive 필드에 null/누락 값이 오면 실패하므로, 빠질 수 있는 숫자는 박싱 타입을 쓴다.
 */
final class GraphqlTypes {

	private GraphqlTypes() {
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	record GraphqlResponse<T>(T data, List<GraphqlError> errors) {
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	record GraphqlError(String type, String message) {
	}

	record Count(int totalCount) {
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	record Language(String name, String color) {
	}

	// ---- 프로필 ----

	record OwnerData(Owner repositoryOwner) {
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	record Owner(
			@JsonProperty("__typename") String typename,
			String login, String name, String avatarUrl, String url,
			String bio, String description, String company, String location, String websiteUrl,
			String createdAt, Count followers, Count following) {
	}

	// ---- 저장소 전체 (언어/스타 집계) ----

	record RepositoriesData(RepositoriesOwner repositoryOwner) {
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	record RepositoriesOwner(String login, RepositoryConnection repositories) {
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	record RepositoryConnection(int totalCount, PageInfo pageInfo, List<RepositoryNode> nodes) {
	}

	record PageInfo(boolean hasNextPage, String endCursor) {
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	record RepositoryNode(String name, boolean isFork, int stargazerCount, int forkCount, LanguageConnection languages) {
	}

	record LanguageConnection(List<LanguageEdge> edges) {
	}

	record LanguageEdge(long size, Language node) {
	}

	// ---- 고정 저장소 ----

	record PinnedData(PinnedOwner repositoryOwner) {
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	record PinnedOwner(String login, PinnedConnection pinnedItems) {
	}

	record PinnedConnection(List<PinnedRepository> nodes) {
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	record PinnedRepository(String name, String nameWithOwner, String description, String url,
			Integer stargazerCount, Integer forkCount, Language primaryLanguage, String pushedAt, String updatedAt) {
	}

	// ---- 기여 캘린더 ----

	record ContributionsData(ContributionsUser user) {
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	record ContributionsUser(String login, ContributionsCollection contributionsCollection) {
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	record ContributionsCollection(
			String startedAt, String endedAt,
			int totalCommitContributions, int totalIssueContributions, int totalPullRequestContributions,
			int totalPullRequestReviewContributions, int totalRepositoryContributions, int restrictedContributionsCount,
			List<Integer> contributionYears, ContributionCalendar contributionCalendar) {
	}

	record ContributionCalendar(int totalContributions, List<ContributionWeek> weeks) {
	}

	record ContributionWeek(List<ContributionDay> contributionDays) {
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	record ContributionDay(String date, int contributionCount, String contributionLevel, String color, int weekday) {
	}
}
