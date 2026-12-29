package io.github.ghiloufibg.svigrum.cli;

import io.github.ghiloufibg.svigrum.proxy.ProxyConfig;
import io.github.ghiloufibg.svigrum.proxy.ProxyServer;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.ParentCommand;

@Command(
    name = "dashboard",
    description = "Shows the savings on a page that only this machine can open.",
    mixinStandardHelpOptions = true)
final class DashboardCommand implements Callable<Integer> {
  @ParentCommand private Main parent;

  @Option(names = "--port", description = "Port of the page (default: a free one).")
  private int port;

  @Override
  public Integer call() throws InterruptedException {
    final ProxyConfig config =
        ProxyConfig.from(parent.settings()).withHost(ProxyConfig.DEFAULT_HOST).withPort(port);
    try (ProxyServer proxy = ProxyServer.start(config, parent.settings())) {
      System.out.println("Open http://127.0.0.1:" + proxy.port() + "/dashboard");
      System.out.println("Press Ctrl+C to stop");
      new CountDownLatch(1).await();
    }
    return 0;
  }
}
