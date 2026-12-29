package io.github.ghiloufibg.svigrum.copilot;

import io.github.ghiloufibg.svigrum.core.Settings;
import java.util.List;

/** Tells where a GitHub login can be found, for a report. The tokens themselves stay inside. */
public final class LoginSources {
  private LoginSources() {}

  /** The places that hold a login, such as "saved login" or "gh auth token". Never a token. */
  public static List<String> names(final Settings settings) {
    return new TokenSources(settings, new GitHubEndpoints(settings))
        .all().stream().map(TokenSources.Found::source).distinct().toList();
  }
}
