package com.seohamin.github_proxy.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.io.IOException;
import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.util.unit.DataSize;
import org.springframework.web.client.RestClient;

import com.seohamin.github_proxy.config.GithubTokenSafetyCheck.Status;

class GithubTokenSafetyCheckTest {

	private static final String CHECK_URL = "https://api.github.com/user/repos?visibility=private&per_page=1";

	private MockRestServiceServer server;

	private GithubTokenSafetyCheck check(String token, boolean required) {
		ProxyProperties properties = new ProxyProperties(
				new ProxyProperties.Github("https://api.github.com", token, Duration.ofSeconds(5), Duration.ofSeconds(15), required),
				new ProxyProperties.Cache(Duration.ofSeconds(60), Duration.ofHours(1), 100, DataSize.ofMegabytes(64), Duration.ofMinutes(10)),
				new ProxyProperties.Cors(List.of()));
		RestClient.Builder builder = RestClient.builder();
		server = MockRestServiceServer.bindTo(builder).build();
		GithubClientConfig.applyGithubDefaults(builder, properties.github());
		return new GithubTokenSafetyCheck(builder.build(), properties);
	}

	@Test
	void publicOnlyTokenPasses() {
		GithubTokenSafetyCheck check = check("token", true);
		server.expect(requestTo(CHECK_URL)).andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

		check.verify();

		assertThat(check.status()).isEqualTo(Status.PUBLIC_ONLY);
	}

	@Test
	void tokenThatSeesPrivateRepositoriesStopsStartup() {
		GithubTokenSafetyCheck check = check("token", true);
		server.expect(requestTo(CHECK_URL))
				.andRespond(withSuccess("[{\"private\":true}]", MediaType.APPLICATION_JSON));

		assertThatThrownBy(() -> check.verify())
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("private repositories");
		assertThat(check.status()).isEqualTo(Status.PRIVATE_ACCESS);
	}

	@Test
	void classicTokenWithRepoScopeStopsStartupEvenWithoutPrivateRepositories() {
		GithubTokenSafetyCheck check = check("token", true);
		server.expect(requestTo(CHECK_URL))
				.andRespond(withSuccess("[]", MediaType.APPLICATION_JSON).header("X-OAuth-Scopes", "gist, repo, read:org"));

		assertThatThrownBy(() -> check.verify())
				.isInstanceOf(IllegalStateException.class);
	}

	@Test
	void classicTokenWithPublicRepoScopeIsFine() {
		GithubTokenSafetyCheck check = check("token", true);
		server.expect(requestTo(CHECK_URL))
				.andRespond(withSuccess("[]", MediaType.APPLICATION_JSON).header("X-OAuth-Scopes", "public_repo, repo:status"));

		check.verify();

		assertThat(check.status()).isEqualTo(Status.PUBLIC_ONLY);
	}

	@Test
	void invalidTokenOrGithubOutageDoesNotStopStartup() {
		GithubTokenSafetyCheck invalid = check("token", true);
		server.expect(requestTo(CHECK_URL)).andRespond(withStatus(HttpStatus.UNAUTHORIZED));
		invalid.verify();
		assertThat(invalid.status()).isEqualTo(Status.INVALID);

		GithubTokenSafetyCheck outage = check("token", true);
		server.expect(requestTo(CHECK_URL)).andRespond(request -> { throw new IOException("down"); });
		outage.verify();
		assertThat(outage.status()).isEqualTo(Status.UNKNOWN);
	}

	@Test
	void skippedWithoutTokenOrWhenDisabled() {
		GithubTokenSafetyCheck noToken = check("", true);
		noToken.verify();
		assertThat(noToken.status()).isEqualTo(Status.NO_TOKEN);

		GithubTokenSafetyCheck disabled = check("token", false);
		disabled.verify();
		assertThat(disabled.status()).isEqualTo(Status.SKIPPED);
		server.verify();
	}
}
