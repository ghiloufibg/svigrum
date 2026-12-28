package io.github.ghiloufibg.svigrum.cli;

import io.github.ghiloufibg.svigrum.core.Settings;
import io.github.ghiloufibg.svigrum.core.SvigrumConfigException;
import io.github.ghiloufibg.svigrum.mcp.McpConfig;
import io.github.ghiloufibg.svigrum.mcp.McpServer;
import io.github.ghiloufibg.svigrum.mcp.ProxyLink;
import io.github.ghiloufibg.svigrum.mcp.Tools;
import io.github.ghiloufibg.svigrum.metrics.RequestLog;
import io.github.ghiloufibg.svigrum.proxy.ProxyConfig;
import io.github.ghiloufibg.svigrum.proxy.ProxyServer;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import picocli.CommandLine.Command;
import picocli.CommandLine.ParentCommand;

@Command(
    name = "mcp",
    description = "Offers compression as tools that the agent can call itself.",
    mixinStandardHelpOptions = true)
final class McpCommand implements Callable<Integer> {
  @ParentCommand private Main parent;

  @Override
  public Integer call() {
    throw new SvigrumConfigException("Name an action: serve, install or uninstall");
  }

  @Command(description = "Runs the MCP server on standard input and output.")
  int serve() throws IOException {
    final Settings settings = parent.settings();
    try (ProxyLink proxy = new ProxyLink(ProxyConfig.from(settings).port());
        Tools tools = new Tools(proxy, log(settings), ProxyServer.models(settings))) {
      new McpServer(tools).serve(System.in, System.out);
    }
    return 0;
  }

  static Optional<RequestLog> log(final Settings settings) {
    return settings.isOn("STATELESS")
        ? Optional.empty()
        : Optional.of(new RequestLog(settings.home()));
  }

  @Command(description = "Adds the MCP server to Copilot CLI's configuration.")
  int install() {
    final McpConfig config = config();
    final List<String> command = new ArrayList<>(self());
    command.addAll(List.of("mcp", "serve"));
    System.out.println(
        config.install(command)
            ? "Added svigrum to " + config.path()
            : "Already installed in " + config.path());
    return 0;
  }

  @Command(description = "Removes the MCP server from Copilot CLI's configuration.")
  int uninstall() {
    final McpConfig config = config();
    System.out.println(
        config.uninstall()
            ? "Removed svigrum from " + config.path()
            : "Not installed in " + config.path());
    return 0;
  }

  private McpConfig config() {
    return new McpConfig(
        parent
            .settings()
            .environment("COPILOT_HOME")
            .map(Path::of)
            .orElseGet(() -> Path.of(System.getProperty("user.home"), ".copilot")));
  }

  /** How to start this program again. */
  private static List<String> self() {
    final String executable =
        ProcessHandle.current()
            .info()
            .command()
            .orElseThrow(() -> new SvigrumConfigException("Cannot find Svigrum's own path"));
    return System.getProperty("org.graalvm.nativeimage.imagecode") != null
        ? List.of(executable)
        : List.of(executable, "-cp", System.getProperty("java.class.path"), Main.class.getName());
  }
}
