package io.github.ghiloufibg.svigrum.copilot;

import io.github.ghiloufibg.svigrum.core.Settings;
import io.github.ghiloufibg.svigrum.core.SvigrumConfigException;
import io.github.ghiloufibg.svigrum.core.UserFiles;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * A file that a shell reads when it starts. A marked block in it makes the plain {@code copilot}
 * command go through the proxy; everything else in the file stays as it is.
 */
public record ShellProfile(Path path, Shell shell) {
  private static final String START = "# >>> svigrum >>>";
  private static final String END = "# <<< svigrum <<<";
  private static final Pattern BLOCK =
      Pattern.compile(
          "\n?" + Pattern.quote(START) + ".*?" + Pattern.quote(END) + "\r?\n?", Pattern.DOTALL);
  private static final Pattern SAFE_OPTION = Pattern.compile("[A-Za-z0-9_./:=-]+");
  private static final int POWERSHELL_SECONDS = 30;

  /** What does not talk to a model works without a provider key, and so without the proxy. */
  private static final List<String> UNPROXIED =
      List.of(
          "app",
          "login",
          "help",
          "config",
          "update",
          "version",
          "sessions",
          "memories",
          "plugin",
          "mcp",
          "skill",
          "instruction",
          "lsp",
          "sandbox",
          "completion",
          "-h",
          "--help",
          "-v",
          "--version");

  /** The languages in which the block can be written. */
  public enum Shell {
    /** Bash and Zsh. */
    POSIX {
      @Override
      String function(final String options) {
        return """
        function copilot {
          case "${1-}" in
            %s) command copilot "$@" ;;
            *)
              if command -v svigrum >/dev/null 2>&1; then
                svigrum wrap copilot %s-- "$@"
              else
                command copilot "$@"
              fi
              ;;
          esac
        }
        """
            .formatted(String.join("|", UNPROXIED), options);
      }
    },
    FISH {
      @Override
      String function(final String options) {
        return """
        function copilot
          if contains -- "$argv[1]" %s; or not command -q svigrum
            command copilot $argv
          else
            svigrum wrap copilot %s-- $argv
          end
        end
        """
            .formatted(String.join(" ", UNPROXIED), options);
      }
    },
    POWERSHELL {
      @Override
      String function(final String options) {
        final String names =
            UNPROXIED.stream().map(name -> "'" + name + "'").collect(Collectors.joining(", "));
        final String quoted =
            Stream.concat(
                    Arrays.stream(options.split(" ")).filter(option -> !option.isEmpty()),
                    Stream.of("--"))
                .map(option -> "'" + option + "'")
                .collect(Collectors.joining(" "));
        return """
        function copilot {
          $plain = @(%s)
          $svigrum = Get-Command svigrum -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
          if (-not $svigrum -or ($args.Count -gt 0 -and $plain -ccontains $args[0])) {
            & (Get-Command copilot -CommandType Application -ErrorAction Stop | Select-Object -First 1) @args
          } else {
            & $svigrum wrap copilot %s @args
          }
        }
        """
            .formatted(names, quoted);
      }
    };

    abstract String function(String options);
  }

  /** The profiles of the shells that this user has. */
  public static List<ShellProfile> all(final Settings settings) {
    if (System.getProperty("os.name", "").startsWith("Windows")) {
      return Stream.of("pwsh", "powershell").flatMap(ShellProfile::ofPowerShell).toList();
    }
    final Path home =
        Path.of(settings.environment("HOME").orElseGet(() -> System.getProperty("user.home")));
    final boolean mac = System.getProperty("os.name", "").startsWith("Mac");
    final String login = settings.environment("SHELL").orElse("");
    final Path bash = home.resolve(".bashrc");
    // Terminals on macOS start Bash as a login shell, which does not read .bashrc.
    final Path bashLogin = home.resolve(".bash_profile");
    final Path zsh = settings.environment("ZDOTDIR").map(Path::of).orElse(home).resolve(".zshrc");
    final Path fish =
        settings
            .environment("XDG_CONFIG_HOME")
            .map(Path::of)
            .orElse(home.resolve(".config"))
            .resolve("fish");
    final List<ShellProfile> found = new ArrayList<>();
    if (login.endsWith("/bash") || Files.exists(bash)) {
      found.add(new ShellProfile(bash, Shell.POSIX));
    }
    if (mac && (login.endsWith("/bash") || Files.exists(bashLogin))) {
      found.add(new ShellProfile(bashLogin, Shell.POSIX));
    }
    if (login.endsWith("/zsh") || Files.exists(zsh)) {
      found.add(new ShellProfile(zsh, Shell.POSIX));
    }
    if (login.endsWith("/fish") || Files.isDirectory(fish)) {
      found.add(new ShellProfile(fish.resolve("conf.d").resolve("svigrum.fish"), Shell.FISH));
    }
    return List.copyOf(found);
  }

  /** Only PowerShell knows where its profile is, as the documents folder can be anywhere. */
  private static Stream<ShellProfile> ofPowerShell(final String program) {
    final ProcessBuilder builder =
        new ProcessBuilder(
                program,
                "-NoProfile",
                "-NonInteractive",
                "-Command",
                "[Console]::OutputEncoding = [Text.Encoding]::UTF8; $PROFILE.CurrentUserAllHosts")
            .redirectError(ProcessBuilder.Redirect.DISCARD);
    try {
      final Process process = builder.start();
      process.getOutputStream().close();
      final String path =
          new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8)
              .replace("\uFEFF", "")
              .strip();
      return process.waitFor(POWERSHELL_SECONDS, TimeUnit.SECONDS)
              && process.exitValue() == 0
              && !path.isEmpty()
          ? Stream.of(new ShellProfile(Path.of(path), Shell.POWERSHELL))
          : Stream.empty();
    } catch (final IOException e) {
      return Stream.empty();
    } catch (final InterruptedException e) {
      Thread.currentThread().interrupt();
      return Stream.empty();
    }
  }

  /**
   * Adds the block, or updates it.
   *
   * @param options options of {@code svigrum wrap copilot}
   * @return whether the file changed
   */
  public boolean install(final List<String> options) {
    for (final String option : options) {
      if (!SAFE_OPTION.matcher(option).matches()) {
        throw new SvigrumConfigException("Not an option that can be put in a profile: " + option);
      }
    }
    final String given = options.stream().map(option -> option + " ").collect(Collectors.joining());
    final byte[] before = read();
    final Charset charset = charset(before);
    final String after =
        without(new String(before, charset))
            + "\n"
            + START
            + "\n# Added by 'svigrum init copilot', removed by 'svigrum unwrap copilot'.\n"
            + shell.function(given)
            + END
            + "\n";
    return write(before, after.getBytes(charset));
  }

  /**
   * Removes the block.
   *
   * @return whether the file changed
   */
  public boolean uninstall() {
    final byte[] before = read();
    final Charset charset = charset(before);
    final String after = without(new String(before, charset));
    if (after.isEmpty() && before.length > 0) {
      try {
        Files.delete(path);
        return true;
      } catch (final IOException e) {
        throw new SvigrumConfigException("Cannot delete " + path + ": " + e, e);
      }
    }
    return write(before, after.getBytes(charset));
  }

  private static String without(final String content) {
    final var block = BLOCK.matcher(content);
    if (!block.find()) {
      return content;
    }
    final String before = content.substring(0, block.start());
    final String after = content.substring(block.end());
    final boolean joined = !before.isEmpty() && !before.endsWith("\n") && !after.isEmpty();
    return before + (joined ? "\n" : "") + after;
  }

  /** Windows PowerShell writes UTF-16. Otherwise bytes only have to stay as they are. */
  private static Charset charset(final byte[] content) {
    return content.length >= 2 && content[0] == (byte) 0xFF && content[1] == (byte) 0xFE
        ? StandardCharsets.UTF_16LE
        : StandardCharsets.ISO_8859_1;
  }

  private byte[] read() {
    try {
      return Files.exists(path) ? Files.readAllBytes(path) : new byte[0];
    } catch (final IOException e) {
      throw new SvigrumConfigException("Cannot read " + path + ": " + e, e);
    }
  }

  private boolean write(final byte[] before, final byte[] after) {
    if (Arrays.equals(before, after)) {
      return false;
    }
    UserFiles.replace(path, after);
    return true;
  }
}
