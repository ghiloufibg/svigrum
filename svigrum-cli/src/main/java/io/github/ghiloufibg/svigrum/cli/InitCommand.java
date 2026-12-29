package io.github.ghiloufibg.svigrum.cli;

import io.github.ghiloufibg.svigrum.copilot.ShellProfile;
import io.github.ghiloufibg.svigrum.core.SvigrumConfigException;
import java.util.List;
import java.util.concurrent.Callable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.ParentCommand;

@Command(
    name = "init",
    description = "Makes the plain command of an agent go through the proxy.",
    mixinStandardHelpOptions = true)
final class InitCommand implements Callable<Integer> {
  @ParentCommand private Main parent;

  @Override
  public Integer call() {
    throw new SvigrumConfigException("Name the agent: svigrum init copilot");
  }

  @Command(
      description =
          "Adds a function to your shell profile, so that 'copilot' runs 'svigrum wrap copilot'."
              + " Undo it with 'svigrum unwrap copilot'.")
  int copilot(
      @Parameters(
              arity = "0..*",
              paramLabel = "options",
              description = "Options for 'svigrum wrap copilot', after --.")
          final List<String> options) {
    final List<ShellProfile> profiles = ShellProfile.all(parent.settings());
    if (profiles.isEmpty()) {
      throw new SvigrumConfigException("Found no profile of Bash, Zsh, Fish or PowerShell");
    }
    for (final ShellProfile profile : profiles) {
      final boolean changed = profile.install(options == null ? List.of() : options);
      System.out.println((changed ? "Changed " : "Already set up in ") + profile.path());
    }
    System.out.println("Open a new terminal, and 'copilot' goes through Svigrum.");
    if (profiles.stream().anyMatch(file -> file.shell() == ShellProfile.Shell.POWERSHELL)) {
      System.out.println(
          "If PowerShell then says that running scripts is disabled, allow your own ones with:"
              + " Set-ExecutionPolicy -Scope CurrentUser RemoteSigned");
    }
    return 0;
  }
}
