package io.github.ghiloufibg.svigrum.cli;

import io.github.ghiloufibg.svigrum.copilot.ByokLaunch;
import io.github.ghiloufibg.svigrum.copilot.CliProcess;
import io.github.ghiloufibg.svigrum.copilot.GitHubLaunch;
import io.github.ghiloufibg.svigrum.copilot.ProviderType;
import io.github.ghiloufibg.svigrum.copilot.Subscription;
import io.github.ghiloufibg.svigrum.copilot.SubscriptionAuth;
import io.github.ghiloufibg.svigrum.core.Settings;
import io.github.ghiloufibg.svigrum.core.SvigrumConfigException;
import io.github.ghiloufibg.svigrum.proxy.ProxyConfig;
import io.github.ghiloufibg.svigrum.proxy.ProxyServer;
import io.github.ghiloufibg.svigrum.proxy.UpstreamAuth;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.function.IntFunction;
import picocli.CommandLine.ArgGroup;
import picocli.CommandLine.Command;
import picocli.CommandLine.Mixin;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.ParentCommand;

@Command(
    name = "wrap",
    description = "Runs an agent through a proxy that lasts as long as the agent.",
    mixinStandardHelpOptions = true,
    subcommands = WrapCommand.Copilot.class)
final class WrapCommand implements Callable<Integer> {
  @ParentCommand private Main parent;

  @Override
  public Integer call() {
    throw new SvigrumConfigException("Name the agent to run: svigrum wrap copilot");
  }

  @Command(
      name = "copilot",
      description = "Runs Copilot CLI with your own provider key, or with a GitHub subscription.",
      mixinStandardHelpOptions = true)
  static final class Copilot implements Callable<Integer> {
    private static final List<String> WIRE_APIS = List.of("completions", "responses");

    static final class Access {
      @Option(names = "--subscription", description = "Use the models of your GitHub subscription.")
      private boolean subscription;

      @Option(
          names = "--native",
          description = "Like --subscription, keeping the agent's own login and /model switching.")
      private boolean nativeMode;
    }

    @ParentCommand private WrapCommand parent;
    @Mixin private UpstreamOptions options;
    @ArgGroup private Access access = new Access();

    @Option(
        names = "--provider-type",
        description = "anthropic or openai (default: anthropic).",
        defaultValue = "auto")
    private String providerType;

    @Option(names = "--wire-api", description = "completions or responses, for openai only.")
    private String wireApi;

    @Parameters(description = "Arguments for Copilot CLI, after --.")
    private List<String> arguments = List.of();

    @Override
    public Integer call() {
      final Settings settings = parent.parent.settings();
      if (wireApi != null && !WIRE_APIS.contains(wireApi)) {
        throw new SvigrumConfigException("--wire-api must be completions or responses");
      }
      final Path executable =
          CliProcess.find(settings.environment())
              .orElseThrow(
                  () ->
                      new SvigrumConfigException(
                          "Copilot CLI is not installed, or not on the PATH. Install it with: npm"
                              + " install -g @github/copilot"));
      if (access.subscription || access.nativeMode) {
        return runWithGitHub(settings, executable, access.nativeMode);
      }
      if (usesGitHubLogin(settings)) {
        System.err.println(
            "svigrum: using your GitHub login; set COPILOT_PROVIDER_API_KEY to use a provider key");
        return runWithGitHub(settings, executable, true);
      }
      return runWithOwnKey(settings, executable);
    }

    private int runWithOwnKey(final Settings settings, final Path executable) {
      final ProviderType provider = provider();
      final Optional<String> model = ByokLaunch.model(arguments, settings.environment());
      ByokLaunch.requireConcreteModel(model);
      if (model.isEmpty()) {
        System.err.println("svigrum: no model chosen; add --model <name> or set COPILOT_MODEL");
      }
      return run(
          settings,
          options.apply(settings),
          Optional.empty(),
          executable,
          arguments,
          port ->
              ByokLaunch.environment(
                  settings.environment(),
                  provider,
                  Optional.ofNullable(wireApi),
                  port,
                  workingDirectoryName()));
    }

    /** Like Headroom: without a provider key of its own, the agent keeps its GitHub login. */
    private boolean usesGitHubLogin(final Settings settings) {
      return !providerType.equals("anthropic")
          && settings.environment("COPILOT_PROVIDER_API_KEY").isEmpty()
          && settings.environment("COPILOT_PROVIDER_BEARER_TOKEN").isEmpty()
          && new Subscription(settings).hasLogin();
    }

    private int runWithGitHub(
        final Settings settings, final Path executable, final boolean nativeMode) {
      if (providerType.equals("anthropic")) {
        throw new SvigrumConfigException(
            "--provider-type anthropic does not work with a GitHub subscription");
      }
      if (access.nativeMode && wireApi != null) {
        throw new SvigrumConfigException("--native chooses the wire API itself; drop --wire-api");
      }
      final Subscription subscription = new Subscription(settings);
      final Subscription.Access granted = subscription.resolve();
      final ProxyConfig config =
          options
              .apply(settings)
              .withOpenAiUrl(granted.apiUrl())
              .withAnthropicUrl(granted.apiUrl());
      try (SubscriptionAuth auth = SubscriptionAuth.forAccess(settings, granted)) {
        if (nativeMode) {
          return run(
              settings,
              config,
              Optional.of(auth),
              executable,
              arguments,
              port ->
                  GitHubLaunch.nativeMode(settings.environment(), port, workingDirectoryName()));
        }
        final List<String> kept = GitHubLaunch.withoutAutoModel(arguments);
        final String wire =
            wireApi != null
                ? wireApi
                : settings
                    .environment("COPILOT_PROVIDER_WIRE_API")
                    .filter(WIRE_APIS::contains)
                    .orElseGet(
                        () ->
                            subscription.wireApi(
                                granted, ByokLaunch.model(kept, settings.environment())));
        return run(
            settings,
            config,
            Optional.of(auth),
            executable,
            kept,
            port ->
                GitHubLaunch.subscription(
                    settings.environment(), wire, port, workingDirectoryName()));
      }
    }

    private static int run(
        final Settings settings,
        final ProxyConfig config,
        final Optional<UpstreamAuth> auth,
        final Path executable,
        final List<String> arguments,
        final IntFunction<Map<String, String>> environment) {
      try (ProxyServer proxy = startOnFreePort(config, settings, auth)) {
        System.err.println("svigrum: proxying Copilot CLI on port " + proxy.port());
        final int exitCode = CliProcess.run(executable, arguments, environment.apply(proxy.port()));
        if (proxy.requests() == 0) {
          System.err.println("svigrum: warning: the agent sent nothing through the proxy");
        }
        return exitCode;
      }
    }

    private ProviderType provider() {
      final ProviderType type =
          switch (providerType) {
            case "auto", "anthropic" -> ProviderType.ANTHROPIC;
            case "openai" -> ProviderType.OPENAI;
            default ->
                throw new SvigrumConfigException(
                    "--provider-type must be auto, anthropic or openai, not " + providerType);
          };
      if (wireApi != null && type == ProviderType.ANTHROPIC) {
        throw new SvigrumConfigException("--wire-api needs --provider-type openai");
      }
      return type;
    }

    /** Sessions may overlap, so a busy port is not an error: the system then picks another one. */
    private static ProxyServer startOnFreePort(
        final ProxyConfig config, final Settings settings, final Optional<UpstreamAuth> auth) {
      final ProxyConfig local = config.withHost(ProxyConfig.DEFAULT_HOST).ownedByAgent();
      try {
        return ProxyServer.start(local, settings, auth);
      } catch (final SvigrumConfigException e) {
        System.err.println("svigrum: port " + config.port() + " is busy, using another one");
        return ProxyServer.start(local.withPort(0), settings, auth);
      }
    }

    private static String workingDirectoryName() {
      final Path name = Path.of("").toAbsolutePath().getFileName();
      return name == null ? "" : name.toString();
    }
  }
}
