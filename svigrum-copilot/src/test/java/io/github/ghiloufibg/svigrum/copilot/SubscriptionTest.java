package io.github.ghiloufibg.svigrum.copilot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.ghiloufibg.svigrum.core.Settings;
import io.github.ghiloufibg.svigrum.core.SvigrumAuthException;
import io.github.ghiloufibg.svigrum.core.json.Json;
import io.github.ghiloufibg.svigrum.testkit.FakeGitHub;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class SubscriptionTest {
  private static final String EXCHANGE = "/copilot_internal/v2/token";

  @TempDir private Path folder;
  private FakeGitHub gitHub;

  @BeforeEach
  void startGitHub() {
    gitHub = FakeGitHub.start();
  }

  @AfterEach
  void stopGitHub() {
    gitHub.close();
  }

  private Settings settings(final String... namesAndValues) {
    final Map<String, String> environment = new HashMap<>(gitHub.environment());
    environment.put("SVIGRUM_HOME", folder.toString());
    environment.put("HOME", folder.toString());
    environment.put("GH_PATH", folder.resolve("no-gh").toString());
    for (int i = 0; i < namesAndValues.length; i += 2) {
      environment.put(namesAndValues[i], namesAndValues[i + 1]);
    }
    environment.values().removeIf(String::isEmpty);
    return Settings.of(environment);
  }

  @Test
  void login_waits_for_approval_and_saves_a_private_file() throws IOException {
    gitHub.loginErrors("authorization_pending");
    final List<String> shown = new ArrayList<>();
    final Settings settings = settings();
    new Subscription(settings).login("github.com", shown::add);
    final LoginFile file = new LoginFile(settings);
    assertThat(shown).anyMatch(line -> line.contains("ABCD-1234"));
    assertThat(shown).noneMatch(line -> line.contains(FakeGitHub.GITHUB_TOKEN));
    assertThat(file.read()).contains(FakeGitHub.GITHUB_TOKEN);
    assertPrivate(file.path());
    assertThat(file.delete()).isTrue();
    assertThat(file.read()).isEmpty();
  }

  private static void assertPrivate(final Path path) throws IOException {
    if (Files.getFileAttributeView(path, PosixFileAttributeView.class) != null) {
      assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(path)))
          .isEqualTo("rw-------");
    } else {
      final var view = Files.getFileAttributeView(path, AclFileAttributeView.class);
      assertThat(view.getAcl())
          .allSatisfy(entry -> assertThat(entry.principal()).isEqualTo(view.getOwner()));
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"expired_token", "access_denied"})
  void a_refused_login_saves_nothing(final String error) {
    gitHub.loginErrors(error);
    final Settings settings = settings();
    assertThatThrownBy(() -> new Subscription(settings).login("github.com", line -> {}))
        .isInstanceOf(SvigrumAuthException.class);
    assertThat(new LoginFile(settings).read()).isEmpty();
  }

  @Test
  void tokens_are_tried_in_order_of_trust() throws IOException {
    final Path config = Files.createDirectories(folder.resolve(".config/github-copilot"));
    Files.writeString(
        config.resolve("hosts.json"),
        """
        {"github.com": {"oauth_token": "gho_file"},
         "github.com:old": {"oauth_token": "gho_old", "expires_at": 1000},
         "other.example": {"oauth_token": "gho_other"}}
        """);
    final Settings settings =
        settings(
            "GITHUB_COPILOT_TOKEN",
            "gho_dedicated",
            "GH_TOKEN",
            "gho_generic",
            "GITHUB_COPILOT_API_URL",
            "");
    new LoginFile(settings).save("gho_saved", "github.com");
    assertThat(new TokenSources(settings, new GitHubEndpoints(settings)).all())
        .extracting(TokenSources.Found::token)
        .containsExactly("gho_saved", "gho_dedicated", "gho_file", "gho_generic");
  }

  @Test
  void the_first_token_that_works_is_used() {
    final Settings settings =
        settings("GITHUB_COPILOT_TOKEN", "gho_revoked", "GH_TOKEN", FakeGitHub.GITHUB_TOKEN);
    final Subscription.Access access = new Subscription(settings).resolve();
    assertThat(access.source()).isEqualTo("GH_TOKEN");
    assertThat(access.toString()).doesNotContain(access.token().token(), "gho_");
  }

  @Test
  void having_no_usable_login_is_explained() {
    gitHub.exchangeStatus(500);
    final Settings settings = settings("GH_TOKEN", FakeGitHub.GITHUB_TOKEN);
    assertThatThrownBy(() -> new Subscription(settings).resolve())
        .isInstanceOf(SvigrumAuthException.class)
        .hasMessageContaining("copilot-auth login")
        .hasMessageNotContaining("gho_");
  }

  @ParameterizedTest
  @CsvSource({
    "https://api.business.githubcopilot.com, '', '', https://api.business.githubcopilot.com",
    "https://api.business.githubcopilot.com, '', 0, https://api.githubcopilot.com",
    "https://api.individual.githubcopilot.com, '', '', https://api.githubcopilot.com",
    "https://api.new.githubcopilot.com/, '', '', https://api.new.githubcopilot.com",
    "https://evil.example, '', '', https://api.githubcopilot.com",
    "https://api.business.githubcopilot.com, acme.ghe.com, '', https://copilot-api.acme.ghe.com",
    "'', https://github.com/enterprises/acme, '', https://api.githubcopilot.com"
  })
  void the_model_host_follows_the_account(
      final String advertised,
      final String enterprise,
      final String useAdvertised,
      final String expected) {
    gitHub.advertise(advertised);
    final Settings settings =
        settings(
            "GH_TOKEN",
            FakeGitHub.GITHUB_TOKEN,
            "GITHUB_COPILOT_API_URL",
            "",
            "GITHUB_COPILOT_ENTERPRISE_URL",
            enterprise,
            "GITHUB_COPILOT_USE_ADVERTISED_HOST",
            useAdvertised);
    assertThat(new Subscription(settings).resolve().apiUrl()).isEqualTo(expected);
  }

  private static Map<String, List<String>> headers(final String... namesAndValues) {
    final Map<String, List<String>> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    for (int i = 0; i < namesAndValues.length; i += 2) {
      headers.put(namesAndValues[i], List.of(namesAndValues[i + 1]));
    }
    return headers;
  }

  @Test
  void tokens_are_cached_per_integration_and_renewed_when_they_expire() {
    final Settings settings = settings("GH_TOKEN", FakeGitHub.GITHUB_TOKEN);
    final URI target = URI.create(gitHub.server().url() + "/responses");
    gitHub.tokenLifetime(Duration.ofSeconds(30));
    final Subscription.Access access = new Subscription(settings).resolve();
    gitHub.tokenLifetime(Duration.ofHours(1));
    try (SubscriptionAuth auth = SubscriptionAuth.forAccess(settings, access)) {
      final Map<String, List<String>> first = headers("Authorization", "Bearer svigrum-managed");
      auth.apply(target, first);
      auth.apply(target, headers());
      assertThat(first.get("Authorization")).containsExactly("Bearer tid=fake-api-token-2");
      assertThat(gitHub.requests(EXCHANGE)).hasSize(2);
      auth.apply(target, headers("Copilot-Integration-Id", "cli"));
      assertThat(gitHub.requests(EXCHANGE)).hasSize(3);
      assertThat(gitHub.requests(EXCHANGE).getLast().headers().getFirst("Copilot-Integration-Id"))
          .isEqualTo("cli");
    }
  }

  @Test
  void the_agents_own_token_is_kept_and_ours_never_goes_to_an_unencrypted_host() {
    final Settings settings =
        settings("GH_TOKEN", FakeGitHub.GITHUB_TOKEN, "GITHUB_COPILOT_API_URL", "");
    try (SubscriptionAuth auth = SubscriptionAuth.fromSettings(settings)) {
      final Map<String, List<String>> own = headers("Authorization", "Bearer gho_agent");
      auth.apply(URI.create("https://api.githubcopilot.com/responses"), own);
      assertThat(own.get("Authorization")).containsExactly("Bearer gho_agent");
      final Map<String, List<String>> unencrypted = headers("Authorization", "Bearer x");
      auth.apply(URI.create("http://api.githubcopilot.com/responses"), unencrypted);
      assertThat(unencrypted).doesNotContainKey("Authorization");
      assertThat(auth.covers(URI.create("https://api.openai.com"))).isFalse();
    }
  }

  @ParameterizedTest
  @CsvSource({
    "gpt-4.1, completions",
    "gpt-5.4, responses",
    "openai/gpt-6-luna, responses",
    "o3-mini, responses",
    "claude-sonnet-4-5, completions",
    "grok-code, responses",
    "gpt-5-chat, completions"
  })
  void the_wire_api_follows_the_model(final String model, final String expected) {
    gitHub.models(
        Json.array(
            Json.object(
                "id", Json.of("grok-code"),
                "supported_endpoints", Json.array(Json.of("/responses"))),
            Json.object(
                "id", Json.of("gpt-5-chat"),
                "supported_endpoints", Json.array(Json.of("/chat/completions")))));
    final Subscription subscription =
        new Subscription(settings("GH_TOKEN", "gho_fake-login-token"));
    assertThat(subscription.wireApi(subscription.resolve(), Optional.of(model)))
        .isEqualTo(expected);
  }

  @Test
  void launch_environments_never_contain_a_token() {
    final Map<String, String> inherited =
        Map.of("COPILOT_PROVIDER_API_KEY", "k", "GITHUB_COPILOT_API_TOKEN", "t", "A", "b");
    assertThat(GitHubLaunch.subscription(inherited, "responses", 1, "app"))
        .containsEntry("COPILOT_PROVIDER_BEARER_TOKEN", "svigrum-managed")
        .containsEntry("COPILOT_PROVIDER_BASE_URL", "http://127.0.0.1:1/p/app/v1")
        .containsEntry("COPILOT_PROVIDER_WIRE_API", "responses")
        .doesNotContainKeys("COPILOT_PROVIDER_API_KEY", "GITHUB_COPILOT_API_TOKEN");
    assertThat(GitHubLaunch.nativeMode(inherited, 1, "app"))
        .containsExactlyInAnyOrderEntriesOf(
            Map.of("A", "b", "COPILOT_API_URL", "http://127.0.0.1:1/p/app"));
    assertThat(GitHubLaunch.withoutAutoModel(List.of("-p", "x", "--model", "auto", "--model=AUTO")))
        .containsExactly("-p", "x");
  }
}
