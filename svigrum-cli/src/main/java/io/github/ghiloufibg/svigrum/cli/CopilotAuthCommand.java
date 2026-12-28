package io.github.ghiloufibg.svigrum.cli;

import io.github.ghiloufibg.svigrum.copilot.LoginFile;
import io.github.ghiloufibg.svigrum.copilot.Subscription;
import io.github.ghiloufibg.svigrum.core.SvigrumConfigException;
import java.util.Optional;
import java.util.concurrent.Callable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.ParentCommand;

@Command(
    name = "copilot-auth",
    description = "Manages the GitHub login used by wrap copilot --subscription.",
    mixinStandardHelpOptions = true)
final class CopilotAuthCommand implements Callable<Integer> {
  @ParentCommand private Main parent;

  @Override
  public Integer call() {
    throw new SvigrumConfigException("Name an action: login, status or logout");
  }

  @Command(description = "Logs in with a code that you type in a browser.")
  int login(
      @Option(
              names = "--domain",
              description = "GitHub domain (default: your enterprise domain, or github.com).")
          final String domain) {
    final Subscription subscription = new Subscription(parent.settings());
    subscription.login(domain == null ? subscription.defaultDomain() : domain, System.out::println);
    System.out.println("Logged in; saved to " + new LoginFile(parent.settings()).path());
    return status();
  }

  @Command(description = "Shows whether there is a saved login.")
  int status() {
    final Optional<String> login = new Subscription(parent.settings()).savedLoginFingerprint();
    System.out.println(login.map(id -> "Logged in, token " + id).orElse("Not logged in"));
    return login.isPresent() ? 0 : 1;
  }

  @Command(description = "Deletes the saved login. Revoke it on GitHub to end it everywhere.")
  int logout() {
    final boolean deleted = new LoginFile(parent.settings()).delete();
    System.out.println(deleted ? "Logged out" : "There was no saved login");
    return 0;
  }
}
