package io.github.ghiloufibg.svigrum.cli;

import io.github.ghiloufibg.svigrum.copilot.CliProcess;
import io.github.ghiloufibg.svigrum.copilot.LoginSources;
import io.github.ghiloufibg.svigrum.core.Settings;
import io.github.ghiloufibg.svigrum.core.SvigrumException;
import io.github.ghiloufibg.svigrum.kompress.LocalModels;
import io.github.ghiloufibg.svigrum.proxy.ProxyConfig;
import io.github.ghiloufibg.svigrum.proxy.TlsTrust;
import io.github.ghiloufibg.svigrum.proxy.UpstreamClient;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.List;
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
          return "built-in"
              + (TlsTrust.hasSystemCertificates()
                  ? ", system"
                  : " (system certificates unavailable; use SVIGRUM_CA_BUNDLE)")
              + settings.get("CA_BUNDLE").map(path -> " and " + path).orElse("");
        });
    check("Configuration", () -> "port " + ProxyConfig.from(settings).port());
    models(settings);
    if (network) {
      final ProxyConfig config = ProxyConfig.from(settings);
      try (UpstreamClient client = new UpstreamClient(settings, config.connectTimeout())) {
        check("OpenAI upstream", () -> connect(client, config.openAiUrl()));
        check("Anthropic upstream", () -> connect(client, config.anthropicUrl()));
      }
    }
    return failed ? 1 : 0;
  }

  /** Missing models are no fault: rules recognize and shorten content until they are there. */
  private static void models(final Settings settings) {
    final List<LocalModels.Need> missing =
        LocalModels.needs(settings).stream().filter(need -> !need.isInstalled()).toList();
    if (missing.isEmpty()) {
      System.out.println("[ok]   Models: every file that the settings need is installed");
      return;
    }
    System.out.println(
        "[ok]   Models: "
            + missing.size()
            + " not installed, so rules recognize and shorten content. To install them without"
            + " this program downloading, put each file at its path; it must match its checksum:");
    for (final LocalModels.Need need : missing) {
      System.out.println("         " + need.purpose());
      System.out.println("           from " + need.source());
      need.entry()
          .ifPresent(
              entry -> System.out.println("                (a zip archive: take " + entry + ")"));
      System.out.println("           to   " + need.path());
      System.out.println(
          "           "
              + Math.ceilDiv(need.size(), 1_000_000)
              + " MB"
              + (need.entry().isPresent() ? " once taken out" : "")
              + ", sha256 "
              + need.sha256());
    }
  }

  private static String providerKeys(final Settings settings) {
    for (final String name :
        new String[] {"COPILOT_PROVIDER_API_KEY", "ANTHROPIC_API_KEY", "OPENAI_API_KEY"}) {
      if (settings.environment(name).isPresent()) {
        return name + " is set";
      }
    }
    final List<String> logins = LoginSources.names(settings);
    if (!logins.isEmpty()) {
      return "no key is set, and the GitHub login from " + String.join(", ", logins) + " is used";
    }
    throw new SvigrumException(
        "none of COPILOT_PROVIDER_API_KEY, ANTHROPIC_API_KEY, OPENAI_API_KEY is set, and no GitHub"
            + " login was found: set a key, or sign in with `svigrum copilot-auth`");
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
