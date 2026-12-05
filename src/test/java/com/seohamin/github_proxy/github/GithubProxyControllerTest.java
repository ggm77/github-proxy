package com.seohamin.github_proxy.github;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import com.seohamin.github_proxy.github.ProxyResult.CacheStatus;

@SpringBootTest(properties = {"proxy.github.token=", "proxy.cors.allowed-origins=http://localhost:5173,https://*.vercel.app,https://trailing-slash.example.com/"})
class GithubProxyControllerTest {

	@Autowired
	private WebApplicationContext context;

	@MockitoBean
	private GithubProxyService service;

	private MockMvc mockMvc;

	@BeforeEach
	void setUp() {
		mockMvc = MockMvcBuilders.webAppContextSetup(context).build();
	}

	@Test
	void returnsGithubResponseWithHeaders() throws Exception {
		given(service.getUserRepos(eq("octocat"), any())).willReturn(new ProxyResult(
				new CachedResponse(200, "[]".getBytes(StandardCharsets.UTF_8), MediaType.APPLICATION_JSON,
						"\"etag\"", Map.of("X-RateLimit-Remaining", "4999"), Instant.now()),
				CacheStatus.MISS));

		mockMvc.perform(get("/api/github/users/octocat/repos").param("per_page", "100"))
				.andExpect(status().isOk())
				.andExpect(content().contentType(MediaType.APPLICATION_JSON))
				.andExpect(content().string("[]"))
				.andExpect(header().string("X-Proxy-Cache", "MISS"))
				.andExpect(header().string("X-RateLimit-Remaining", "4999"));
	}

	@Test
	void routesUserAndReadme() throws Exception {
		CachedResponse ok = new CachedResponse(200, "{}".getBytes(StandardCharsets.UTF_8), MediaType.APPLICATION_JSON,
				null, Map.of(), Instant.now());
		given(service.getUser("octocat")).willReturn(new ProxyResult(ok, CacheStatus.MISS));
		given(service.getRepoReadme(eq("octocat"), eq("octocat"), any())).willReturn(new ProxyResult(ok, CacheStatus.HIT));

		mockMvc.perform(get("/api/github/users/octocat")).andExpect(status().isOk());
		mockMvc.perform(get("/api/github/repos/octocat/octocat/readme"))
				.andExpect(status().isOk())
				.andExpect(header().string("X-Proxy-Cache", "HIT"));
	}

	@Test
	void passesThroughGithubErrorStatus() throws Exception {
		given(service.getRepo("octocat", "missing")).willReturn(new ProxyResult(
				new CachedResponse(404, "{\"message\":\"Not Found\"}".getBytes(StandardCharsets.UTF_8),
						MediaType.APPLICATION_JSON, null, Map.of(), Instant.now()),
				CacheStatus.MISS));

		mockMvc.perform(get("/api/github/repos/octocat/missing"))
				.andExpect(status().isNotFound())
				.andExpect(jsonPath("$.message").value("Not Found"));
	}

	@Test
	void mapsExceptionsToGithubStyleErrors() throws Exception {
		given(service.getUserEvents(eq("bad"), any())).willThrow(new InvalidRequestException("Invalid GitHub username: bad"));
		given(service.getRepoLanguages("a", "b")).willThrow(new UpstreamUnavailableException("down", null));

		mockMvc.perform(get("/api/github/users/bad/events"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.message").value("Invalid GitHub username: bad"));
		mockMvc.perform(get("/api/github/repos/a/b/languages"))
				.andExpect(status().isBadGateway())
				.andExpect(jsonPath("$.message").value("down"));
	}

	@Test
	void doesNotExposeOtherGithubEndpoints() throws Exception {
		mockMvc.perform(get("/api/github/user"))
				.andExpect(status().isNotFound());
		mockMvc.perform(get("/api/github/repos/a/b/issues"))
				.andExpect(status().isNotFound());
	}

	@Test
	void allowsCorsFromConfiguredOrigins() throws Exception {
		mockMvc.perform(options("/api/github/users/octocat/repos")
						.header(HttpHeaders.ORIGIN, "https://my-app.vercel.app")
						.header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "GET"))
				.andExpect(status().isOk())
				.andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, "https://my-app.vercel.app"));

		mockMvc.perform(options("/api/github/users/octocat/repos")
						.header(HttpHeaders.ORIGIN, "https://trailing-slash.example.com")
						.header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "GET"))
				.andExpect(status().isOk())
				.andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, "https://trailing-slash.example.com"));

		mockMvc.perform(options("/api/github/users/octocat/repos")
						.header(HttpHeaders.ORIGIN, "https://evil.example.com")
						.header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "GET"))
				.andExpect(status().isForbidden());
	}

	@Test
	void healthEndpoint() throws Exception {
		mockMvc.perform(get("/health"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("UP"));
	}
}
