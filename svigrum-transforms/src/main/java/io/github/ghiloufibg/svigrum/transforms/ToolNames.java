// Ported from Headroom 0.46.0: headroom/config.py, headroom/transforms/content_router.py
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.transforms;

import java.util.List;
import java.util.Locale;
import java.util.Set;

/** What the name of a tool says about its output. */
final class ToolNames {
  static final String RETRIEVE = "headroom_retrieve";

  private static final int MIN_MCP_LENGTH = 4000;
  private static final int MIN_SHELL_LENGTH = 2000;

  /** Outputs that must stay as they are, except for folds that leave nothing out. */
  private static final Set<String> KEPT =
      Set.of(
          "read",
          "glob",
          "grep",
          "write",
          "edit",
          "websearch",
          "webfetch",
          RETRIEVE,
          "caveman_retrieve",
          "view",
          "read_file",
          "skill",
          "web_search",
          "web_fetch");

  private static final Set<String> VERBATIM =
      Set.of(
          "websearch",
          "webfetch",
          "web_search",
          "web_fetch",
          RETRIEVE,
          "caveman_retrieve",
          "view",
          "read",
          "read_file",
          "skill");

  private static final Set<String> SHELLS =
      Set.of(
          "bash",
          "shell",
          "local_shell",
          "run_shell_command",
          "execute_command",
          "exec_command",
          "terminal",
          "run_command",
          "run_terminal_command",
          "powershell");

  private ToolNames() {}

  static boolean isKept(final String name) {
    return isIn(KEPT, name);
  }

  static boolean isVerbatim(final String name) {
    return isIn(VERBATIM, name);
  }

  static boolean isRetrieval(final String name) {
    return isIn(Set.of(RETRIEVE), name);
  }

  static boolean isShell(final String name) {
    return SHELLS.contains(name.toLowerCase(Locale.ROOT));
  }

  /** Whether an output is too short to be worth a summary, for a tool that has such a limit. */
  static boolean isSmallMcpResult(final String name, final String output) {
    final String lower = name.toLowerCase(Locale.ROOT);
    return (lower.startsWith("mcp_") || lower.startsWith("mcp--"))
        && PythonText.length(output) < MIN_MCP_LENGTH;
  }

  static boolean isSmallShellResult(final String name, final String output) {
    return !output.isEmpty() && isShell(name) && PythonText.length(output) < MIN_SHELL_LENGTH;
  }

  /** How much of an output to keep, compared to the usual amount. */
  static double bias(final String name) {
    return switch (name) {
      case "Grep", "grep" -> 1.5;
      case "WebFetch", "webfetch" -> 0.7;
      default -> 1;
    };
  }

  private static boolean isIn(final Set<String> names, final String name) {
    return aliases(name.toLowerCase(Locale.ROOT)).stream().anyMatch(names::contains);
  }

  /** MCP tools carry the name of their server, which each client writes in its own way. */
  private static List<String> aliases(final String name) {
    if (name.equals("headroom_headroom_retrieve") || name.equals("headroom__headroom_retrieve")) {
      return List.of(name, RETRIEVE);
    }
    final String separator = name.startsWith("mcp__") ? "__" : name.startsWith("mcp_") ? "_" : null;
    if (separator == null) {
      return List.of(name);
    }
    final String[] parts = name.split(separator, 3);
    return parts.length == 3 && !parts[1].isEmpty() && !parts[2].isEmpty()
        ? List.of(name, parts[2])
        : List.of(name);
  }
}
