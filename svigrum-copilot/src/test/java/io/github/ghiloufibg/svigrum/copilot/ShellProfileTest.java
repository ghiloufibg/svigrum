package io.github.ghiloufibg.svigrum.copilot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import io.github.ghiloufibg.svigrum.copilot.ShellProfile.Shell;
import io.github.ghiloufibg.svigrum.core.Settings;
import io.github.ghiloufibg.svigrum.core.SvigrumConfigException;
import java.io.File;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ShellProfileTest {
  @TempDir private Path folder;

  @ParameterizedTest
  @ValueSource(strings = {"alias ll='ls -l'\n", "no line end", "é\r\n\r\n", "\n\n"})
  void removing_the_setup_restores_the_file(final String content) throws IOException {
    for (final Charset charset : List.of(StandardCharsets.UTF_8, StandardCharsets.UTF_16LE)) {
      final byte[] before =
          (charset == StandardCharsets.UTF_8 ? content : "\uFEFF" + content).getBytes(charset);
      final Path file = Files.write(folder.resolve("profile"), before);
      final ShellProfile profile = new ShellProfile(file, Shell.POSIX);
      assertThat(profile.uninstall()).isFalse();
      assertThat(profile.install(List.of())).isTrue();
      assertThat(profile.install(List.of())).isFalse();
      assertThat(profile.install(List.of("--subscription"))).isTrue();
      assertThat(Files.readString(file, charset)).containsOnlyOnce(">>> svigrum").contains(content);
      assertThat(profile.uninstall()).isTrue();
      assertThat(file).hasBinaryContent(before);
    }
  }

  @Test
  void what_was_added_later_stays() throws IOException {
    final Path file = Files.writeString(folder.resolve("profile"), "first");
    final ShellProfile profile = new ShellProfile(file, Shell.POSIX);
    profile.install(List.of());
    Files.writeString(file, Files.readString(file) + "second\n");
    profile.uninstall();
    assertThat(file).hasContent("first\nsecond\n");
  }

  @Test
  void a_file_of_our_own_disappears() {
    final Path file = folder.resolve("conf.d").resolve("svigrum.fish");
    final ShellProfile profile = new ShellProfile(file, Shell.FISH);
    profile.install(List.of());
    assertThat(file).exists();
    profile.uninstall();
    assertThat(file).doesNotExist();
  }

  @ParameterizedTest
  @ValueSource(strings = {"a b", "$(id)", "x;y", "'", "", "`id`"})
  void options_cannot_smuggle_commands_into_the_profile(final String option) {
    final Path file = folder.resolve("profile");
    assertThatThrownBy(() -> new ShellProfile(file, Shell.POSIX).install(List.of(option)))
        .isInstanceOf(SvigrumConfigException.class);
    assertThat(file).doesNotExist();
  }

  @Test
  @DisabledOnOs(OS.WINDOWS)
  void links_and_permissions_stay() throws IOException {
    final Path file = Files.writeString(folder.resolve("real"), "secret=1\n");
    Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
    final Path link = Files.createSymbolicLink(folder.resolve(".bashrc"), file);
    new ShellProfile(link, Shell.POSIX).install(List.of());
    assertThat(link).isSymbolicLink();
    assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(file)))
        .isEqualTo("rw-------");
  }

  @Test
  @DisabledOnOs(OS.WINDOWS)
  void the_shells_of_the_user_are_found() throws IOException {
    Files.createFile(folder.resolve(".zshrc"));
    final Settings settings = Settings.of(Map.of("HOME", folder.toString(), "SHELL", "/bin/bash"));
    assertThat(ShellProfile.all(settings))
        .extracting(ShellProfile::path)
        .contains(folder.resolve(".bashrc"), folder.resolve(".zshrc"))
        .doesNotContain(folder.resolve(".config/fish/conf.d/svigrum.fish"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"bash", "zsh", "fish"})
  @DisabledOnOs(OS.WINDOWS)
  void the_plain_command_goes_through_the_proxy(final String name) throws Exception {
    assumeTrue(isInstalled(name));
    program("copilot", "#!/bin/sh\necho \"plain $# $*\"\n");
    final Path svigrum = program("svigrum", "#!/bin/sh\necho \"svigrum $# $*\"\n");
    final Path file = folder.resolve("profile");
    new ShellProfile(file, name.equals("fish") ? Shell.FISH : Shell.POSIX)
        .install(List.of("--provider-type", "openai"));
    final String start = name.equals("fish") ? "source " : ". ";
    assertThat(run(name, start + file + "; copilot -p 'do it'; copilot; copilot login"))
        .containsExactly(
            "svigrum 7 wrap copilot --provider-type openai -- -p do it",
            "svigrum 5 wrap copilot --provider-type openai --",
            "plain 1 login");
    Files.delete(svigrum);
    assertThat(run(name, start + file + "; copilot -p 'do it'"))
        .containsExactly("plain 2 -p do it");
  }

  @Test
  @EnabledOnOs(OS.WINDOWS)
  void the_plain_command_goes_through_the_proxy_in_powershell() throws Exception {
    Files.writeString(folder.resolve("copilot.cmd"), "@echo plain %*\r\n");
    final Path svigrum = Files.writeString(folder.resolve("svigrum.cmd"), "@echo svigrum %*\r\n");
    final Path file = folder.resolve("profile.ps1");
    new ShellProfile(file, Shell.POWERSHELL).install(List.of("--provider-type", "openai"));
    final String load = ". '" + file + "'; ";
    assertThat(run("powershell", load + "copilot -p 'do it'; copilot; copilot login"))
        .containsExactly(
            "svigrum wrap copilot --provider-type openai -- -p \"do it\"",
            "svigrum wrap copilot --provider-type openai --",
            "plain login");
    Files.delete(svigrum);
    assertThat(run("powershell", load + "copilot -p 'do it'"))
        .containsExactly("plain -p \"do it\"");
    assertThat(ShellProfile.all(Settings.of(Map.of())))
        .isNotEmpty()
        .allSatisfy(profile -> assertThat(profile.path().toString()).endsWith("profile.ps1"));
  }

  private static boolean isInstalled(final String program) {
    return Arrays.stream(System.getenv("PATH").split(File.pathSeparator))
        .anyMatch(directory -> Files.isExecutable(Path.of(directory, program)));
  }

  private Path program(final String name, final String script) throws IOException {
    final Path file = Files.writeString(folder.resolve(name), script);
    assertThat(file.toFile().setExecutable(true)).isTrue();
    return file;
  }

  private List<String> run(final String shell, final String script) throws IOException {
    final List<String> command =
        shell.equals("powershell")
            ? List.of(shell, "-NoProfile", "-ExecutionPolicy", "Bypass", "-Command", script)
            : List.of(shell, "-c", script);
    final ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true);
    builder
        .environment()
        .merge("PATH", folder.toString(), (path, own) -> own + File.pathSeparator + path);
    final Process process = builder.start();
    process.getOutputStream().close();
    return process.inputReader().lines().map(String::stripTrailing).toList();
  }
}
