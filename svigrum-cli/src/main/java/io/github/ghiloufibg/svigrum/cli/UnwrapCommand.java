package io.github.ghiloufibg.svigrum.cli;

import io.github.ghiloufibg.svigrum.copilot.ShellProfile;
import io.github.ghiloufibg.svigrum.core.SvigrumConfigException;
import io.github.ghiloufibg.svigrum.core.SvigrumException;
import io.github.ghiloufibg.svigrum.core.json.Json;
import io.github.ghiloufibg.svigrum.core.json.JsonReader;
import io.github.ghiloufibg.svigrum.proxy.ProxyConfig;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.ParentCommand;

@Command(
    name = "unwrap",
    description = "Undoes what wrap left behind.",
    mixinStandardHelpOptions = true)
final class UnwrapCommand implements Callable<Integer> {
  private static final Duration TIMEOUT = Duration.ofSeconds(2);
  private static final int STOP_SECONDS = 10;

  @ParentCommand private Main parent;

  @Override
  public Integer call() {
    throw new SvigrumConfigException("Name the agent: svigrum unwrap copilot");
  }

  @Command(
      description =
          "Undoes 'svigrum init copilot', and stops a proxy started with 'svigrum proxy'.")
  int copilot(
      @Option(
              names = {"-p", "--port"},
              description = "Port of the proxy (default: 8787).")
          final Integer port) {
    for (final ShellProfile profile : ShellProfile.all(parent.settings())) {
      if (profile.uninstall()) {
        System.out.println("Removed the setup from " + profile.path());
      }
    }
    final int target = port == null ? ProxyConfig.from(parent.settings()).port() : port;
    final Optional<Json.Obj> health = health(target);
    if (health.isEmpty()) {
      System.out.println("No Svigrum proxy is running on port " + target);
      return 0;
    }
    if (!health.get().isTrue("standalone")) {
      System.out.println("The proxy on port " + target + " ends with the agent that uses it");
      return 0;
    }
    return stop(health.get(), target);
  }

  private static Optional<Json.Obj> health(final int port) {
    final HttpRequest request =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/health"))
            .timeout(TIMEOUT)
            .build();
    try (HttpClient client =
        HttpClient.newBuilder()
            .connectTimeout(TIMEOUT)
            .proxy(HttpClient.Builder.NO_PROXY)
            .build()) {
      final byte[] body = client.send(request, HttpResponse.BodyHandlers.ofByteArray()).body();
      return Optional.of(JsonReader.readObject(body))
          .filter(health -> "svigrum-proxy".equals(health.text("service")));
    } catch (final IOException | SvigrumException e) {
      return Optional.empty();
    } catch (final InterruptedException e) {
      Thread.currentThread().interrupt();
      return Optional.empty();
    }
  }

  private static int stop(final Json.Obj health, final int port) {
    // Whatever answered chose this number, so only a process running our own program is stopped.
    final Optional<String> ourProgram = ProcessHandle.current().info().command();
    final Optional<ProcessHandle> process =
        health.get("pid") instanceof final Json.Num pid
            ? ProcessHandle.of((long) pid.asDouble())
                .filter(
                    handle -> ourProgram.isPresent() && handle.info().command().equals(ourProgram))
            : Optional.empty();
    if (process.isEmpty()) {
      throw new SvigrumConfigException(
          "Cannot identify the process of the proxy on port " + port + "; stop it yourself");
    }
    process.get().destroy();
    try {
      process.get().onExit().get(STOP_SECONDS, TimeUnit.SECONDS);
    } catch (final InterruptedException e) {
      Thread.currentThread().interrupt();
      return 1;
    } catch (final java.util.concurrent.ExecutionException
        | java.util.concurrent.TimeoutException e) {
      throw new SvigrumConfigException("The proxy on port " + port + " did not stop", e);
    }
    System.out.println("Stopped the proxy on port " + port);
    return 0;
  }
}
