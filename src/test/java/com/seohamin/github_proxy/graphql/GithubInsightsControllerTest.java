package com.seohamin.github_proxy.graphql;

import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import com.seohamin.github_proxy.github.GithubApiException;
import com.seohamin.github_proxy.github.ProxyResult.CacheStatus;
import com.seohamin.github_proxy.graphql.GithubInsights.LanguageStat;
import com.seohamin.github_proxy.graphql.GithubInsights.Languages;

@SpringBootTest(properties = {"proxy.github.token=", "proxy.cors.allowed-origins=http://localhost:5173"})
class GithubInsightsControllerTest {

	@Autowired
	private WebApplicationContext context;

	@MockitoBean
	private GithubInsightsService service;

	private MockMvc mockMvc;

	@BeforeEach
	void setUp() {
		mockMvc = MockMvcBuilders.webAppContextSetup(context).build();
	}

	@Test
	void languagesEndpointReturnsJsonWithCacheHeaderAndCors() throws Exception {
		given(service.getLanguages("octocat", true)).willReturn(new GithubInsightsService.Result<>(
				new Languages("octocat", true, 3, false, 1000,
						List.of(new LanguageStat("Java", "#b07219", 900, 90.0, 2))),
				CacheStatus.HIT));

		mockMvc.perform(get("/api/github/graphql/users/octocat/languages").param("include_forks", "true")
						.header(HttpHeaders.ORIGIN, "http://localhost:5173"))
				.andExpect(status().isOk())
				.andExpect(header().string("X-Proxy-Cache", "HIT"))
				.andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, "http://localhost:5173"))
				.andExpect(jsonPath("$.languages[0].name").value("Java"))
				.andExpect(jsonPath("$.languages[0].percentage").value(90.0))
				.andExpect(jsonPath("$.totalBytes").value(1000));
	}

	@Test
	void languagesMapFormatReturnsNameToBytes() throws Exception {
		given(service.getLanguages("octocat", false)).willReturn(new GithubInsightsService.Result<>(
				new Languages("octocat", false, 3, true, 1000, List.of(
						new LanguageStat("JavaScript", "#f1e05a", 12345, 94.8, 2),
						new LanguageStat("CSS", "#663399", 678, 5.2, 1))),
				CacheStatus.MISS));

		mockMvc.perform(get("/api/github/graphql/users/octocat/languages").param("format", "map"))
				.andExpect(status().isOk())
				.andExpect(content().json("{\"JavaScript\":12345,\"CSS\":678}", JsonCompareMode.STRICT))
				.andExpect(content().string(org.hamcrest.Matchers.startsWith("{\"JavaScript\"")))
				.andExpect(header().string("X-Repositories-Truncated", "true"));

		mockMvc.perform(get("/api/github/graphql/users/octocat/languages").param("format", "xml"))
				.andExpect(status().isBadRequest());
	}

	@Test
	void contributionsPassesYear() throws Exception {
		given(service.getContributions("octocat", 2025)).willThrow(new GithubApiException(404, "not found", false));

		mockMvc.perform(get("/api/github/graphql/users/octocat/contributions").param("year", "2025"))
				.andExpect(status().isNotFound())
				.andExpect(jsonPath("$.message").value("not found"));
		verify(service).getContributions("octocat", 2025);
	}

	@Test
	void malformedParametersAreBadRequest() throws Exception {
		mockMvc.perform(get("/api/github/graphql/users/octocat/contributions").param("year", "abc"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.message").value("Invalid value for parameter 'year': abc"));
		mockMvc.perform(get("/api/github/graphql/users/octocat/profile").param("include_forks", "maybe"))
				.andExpect(status().isBadRequest());
	}

	@Test
	void graphqlRateLimitIsReturnedAsIs() throws Exception {
		given(service.getPinnedRepositories("octocat"))
				.willThrow(new GithubApiException(429, "GitHub API rate limit exceeded. Please try again later.", true));

		mockMvc.perform(get("/api/github/graphql/users/octocat/pinned"))
				.andExpect(status().isTooManyRequests());
	}
}
