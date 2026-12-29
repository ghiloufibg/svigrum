package io.github.ghiloufibg.svigrum.cli;

import io.github.ghiloufibg.svigrum.copilot.SubscriptionAuth;
import io.github.ghiloufibg.svigrum.proxy.ProxyConfig;
import io.github.ghiloufibg.svigrum.proxy.ProxyServer;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import picocli.CommandLine.Command;
import picocli.CommandLine.Mixin;
import picocli.CommandLine.Option;
import picocli.CommandLine.ParentCommand;

@Command(
    name = "proxy",
    description = "Runs the proxy until it is stopped.",
    mixinStandardHelpOptions = true)
final class ProxyCommand implements Callable<Integer> {
  @ParentCommand private Main parent;
  @Mixin private UpstreamOptions options;

  @Option(
      names = "--host",
      description = "Address to listen on (default: 127.0.0.1). Any other exposes the proxy.")
  private String host;

  /** Less than the 10 seconds that Docker waits before it kills the process. */
  private static final int GRACE_SECONDS = 8;

  @Override
  public Integer call() throws InterruptedException {
    final ProxyConfig configured = options.apply(parent.settings());
    final ProxyConfig config = host == null ? configured : configured.withHost(host);
    final SubscriptionAuth auth = SubscriptionAuth.fromSettings(parent.settings());
    final ProxyServer proxy = ProxyServer.start(config, parent.settings(), Optional.of(auth));
    try {
      Runtime.getRuntime()
          .addShutdownHook(new Thread(() -> proxy.shutDown(GRACE_SECONDS), "shutdown"));
    } catch (final IllegalStateException e) {
      // It was stopped while it started.
      proxy.close();
      return 0;
    }
    System.out.println("Svigrum is listening on http://" + config.host() + ":" + proxy.port());
    System.out.println("  OpenAI requests go to    " + config.openAiUrl());
    System.out.println("  Anthropic requests go to " + config.anthropicUrl());
    new CountDownLatch(1).await();
    return 0;
  }
}
