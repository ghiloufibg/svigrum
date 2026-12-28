package io.github.ghiloufibg.svigrum.cli;

import io.github.ghiloufibg.svigrum.copilot.ByokLaunch;
import io.github.ghiloufibg.svigrum.copilot.CliProcess;
import io.github.ghiloufibg.svigrum.copilot.ProviderType;
import io.github.ghiloufibg.svigrum.core.Settings;
import io.github.ghiloufibg.svigrum.core.SvigrumConfigException;
import io.github.ghiloufibg.svigrum.proxy.ProxyConfig;
import io.github.ghiloufibg.svigrum.proxy.ProxyServer;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Callable;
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
      description = "Runs Copilot CLI with your own provider key.",
      mixinStandardHelpOptions = true)
  static final class Copilot implements Callable<Integer> {
    @ParentCommand private WrapCommand parent;
    @Mixin private UpstreamOptions options;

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
      final ProviderType provider = provider();
      final Path executable =
          CliProcess.find(settings.environment())
              .orElseThrow(
                  () ->
                      new SvigrumConfigException(
                          "Copilot CLI is not installed, or not on the PATH. Install it with: npm"
                              + " install -g @github/copilot"));
      final Optional<String> model = ByokLaunch.model(arguments, settings.environment());
      ByokLaunch.requireConcreteModel(model);
      if (model.isEmpty()) {
        System.err.println("svigrum: no model chosen; add --model <name> or set COPILOT_MODEL");
      }
      try (ProxyServer proxy = startOnFreePort(options.apply(settings), settings)) {
        final Map<String, String> environment =
            ByokLaunch.environment(
                settings.environment(),
                provider,
                Optional.ofNullable(wireApi),
                proxy.port(),
                workingDirectoryName());
        System.err.println(
            "svigrum: COPILOT_PROVIDER_BASE_URL=" + environment.get("COPILOT_PROVIDER_BASE_URL"));
        return CliProcess.run(executable, arguments, environment);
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
      if (wireApi != null && !List.of("completions", "responses").contains(wireApi)) {
        throw new SvigrumConfigException("--wire-api must be completions or responses");
      }
      if (wireApi != null && type == ProviderType.ANTHROPIC) {
        throw new SvigrumConfigException("--wire-api needs --provider-type openai");
      }
      return type;
    }

    /** Sessions may overlap, so a busy port is not an error: the system then picks another one. */
    private static ProxyServer startOnFreePort(final ProxyConfig config, final Settings settings) {
      final ProxyConfig local = config.withHost(ProxyConfig.DEFAULT_HOST);
      try {
        return ProxyServer.start(local, settings);
      } catch (final SvigrumConfigException e) {
        System.err.println("svigrum: port " + config.port() + " is busy, using another one");
        return ProxyServer.start(local.withPort(0), settings);
      }
    }

    private static String workingDirectoryName() {
      final Path name = Path.of("").toAbsolutePath().getFileName();
      return name == null ? "" : name.toString();
    }
  }
}
