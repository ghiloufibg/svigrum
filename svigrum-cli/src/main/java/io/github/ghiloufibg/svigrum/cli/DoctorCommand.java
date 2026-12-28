package io.github.ghiloufibg.svigrum.cli;

import io.github.ghiloufibg.svigrum.copilot.CliProcess;
import io.github.ghiloufibg.svigrum.core.Settings;
import io.github.ghiloufibg.svigrum.core.SvigrumException;
import io.github.ghiloufibg.svigrum.proxy.ProxyConfig;
import io.github.ghiloufibg.svigrum.proxy.TlsTrust;
import io.github.ghiloufibg.svigrum.proxy.UpstreamClient;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.concurrent.Callable;
import java.util.function.Supplier;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.ParentCommand;

@Command(
    name = "doctor",
    description = "Checks the configuration and reports what is wrong.",
    mixinStandardHelpOptions = true)
final class DoctorCommand implements Callable<Integer> {
  @ParentCommand private Main parent;

  @Option(names = "--network", description = "Also connect to the upstreams.")
  private boolean network;

  private boolean failed;

  @Override
  public Integer call() {
    final Settings settings = parent.settings();
    check(
        "Copilot CLI",
        () ->
            CliProcess.find(settings.environment())
                .map(Path::toString)
                .orElseThrow(() -> new SvigrumException("not found on the PATH")));
    check("Provider key", () -> providerKeys(settings));
    check(
        "Certificates",
        () -> {
          TlsTrust.context(settings);
          return TlsTrust.isStrict(settings)
              ? "built-in"
                  + (TlsTrust.hasSystemCertificates()
                      ? ", system"
                      : " (system certificates unavailable; use SVIGRUM_CA_BUNDLE)")
                  + settings.get("CA_BUNDLE").map(path -> " and " + path).orElse("")
              : "VERIFICATION DISABLED";
        });
    check("Configuration", () -> "port " + ProxyConfig.from(settings).port());
    if (network) {
      final ProxyConfig config = ProxyConfig.from(settings);
      try (UpstreamClient client = new UpstreamClient(settings, config.connectTimeout())) {
        check("OpenAI upstream", () -> connect(client, config.openAiUrl()));
        check("Anthropic upstream", () -> connect(client, config.anthropicUrl()));
      }
    }
    return failed ? 1 : 0;
  }

  private static String providerKeys(final Settings settings) {
    for (final String name :
        new String[] {"COPILOT_PROVIDER_API_KEY", "ANTHROPIC_API_KEY", "OPENAI_API_KEY"}) {
      if (settings.environment(name).isPresent()) {
        return name + " is set";
      }
    }
    throw new SvigrumException(
        "none of COPILOT_PROVIDER_API_KEY, ANTHROPIC_API_KEY, OPENAI_API_KEY is set");
  }

  private static String connect(final UpstreamClient client, final URI upstream) {
    final HttpResponse<InputStream> response =
        client.send(HttpRequest.newBuilder(upstream).build());
    try {
      response.body().close();
      return upstream + " answers (HTTP " + response.statusCode() + ")";
    } catch (final IOException e) {
      throw new SvigrumException("the answer broke off", e);
    }
  }

  private void check(final String name, final Supplier<String> check) {
    try {
      System.out.println("[ok]   " + name + ": " + check.get());
    } catch (final SvigrumException e) {
      failed = true;
      System.out.println("[FAIL] " + name + ": " + e.getMessage());
    }
  }
}
