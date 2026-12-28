// Ported from Headroom 0.46.0: headroom/copilot_auth.py
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.copilot;

import io.github.ghiloufibg.svigrum.core.Settings;
import java.util.LinkedHashMap;
import java.util.Map;

/** The headers GitHub expects from a client, for requests whose agent did not send its own. */
final class ClientIdentity {
  static final String INTEGRATION_HEADER = "Copilot-Integration-Id";
  static final String DEFAULT_USER_AGENT = "GitHubCopilotChat/0.35.0";

  private final Settings settings;

  ClientIdentity(final Settings settings) {
    this.settings = settings;
  }

  /** GitHub ties each token to the integration it was issued for, so both must match. */
  String integration(final String sentByAgent) {
    return sentByAgent != null && !sentByAgent.isBlank()
        ? sentByAgent.strip()
        : value("GITHUB_COPILOT_INTEGRATION_ID", "vscode-chat");
  }

  Map<String, String> headers(final String integration) {
    final Map<String, String> headers = new LinkedHashMap<>();
    headers.put("User-Agent", value("GITHUB_COPILOT_USER_AGENT", DEFAULT_USER_AGENT));
    headers.put("Editor-Version", value("GITHUB_COPILOT_EDITOR_VERSION", "vscode/1.107.0"));
    headers.put(
        "Editor-Plugin-Version",
        value("GITHUB_COPILOT_EDITOR_PLUGIN_VERSION", "copilot-chat/0.35.0"));
    headers.put(INTEGRATION_HEADER, integration);
    return headers;
  }

  private String value(final String variable, final String defaultValue) {
    return settings.environment(variable).map(String::strip).orElse(defaultValue);
  }
}
