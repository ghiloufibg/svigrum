package io.github.ghiloufibg.svigrum.proxy;

import java.net.URI;
import java.util.List;
import java.util.Map;

/** Adds credentials that the agent does not hold itself. */
public interface UpstreamAuth {
  /** Whether requests to this address go to GitHub's hosted models. */
  boolean covers(URI upstream);

  /** Completes the headers, whose names ignore case, of a request to a covered address. */
  void apply(URI target, Map<String, List<String>> headers);
}
