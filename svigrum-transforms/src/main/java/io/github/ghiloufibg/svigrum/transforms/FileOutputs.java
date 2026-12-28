// Ported from Headroom 0.46.0: headroom/transforms/content_router.py
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.transforms;

import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Tells source files that a shell command printed from data that may be summarized. */
final class FileOutputs {
  private static final Set<ContentType> DATA =
      Set.of(
          ContentType.JSON_ARRAY,
          ContentType.SEARCH_RESULTS,
          ContentType.BUILD_OUTPUT,
          ContentType.GIT_DIFF,
          ContentType.HTML,
          ContentType.TABULAR);
  private static final Pattern GIT_TREE =
      Pattern.compile("tree ([^\\r\\n]*:[^\\r\\n]*)\\r?\\n\\r?\\n");

  private FileOutputs() {}

  /** Whether the agent will probably edit what it just read, so that it needs every line. */
  static boolean mustStay(final String output, final String command, final ContentRouter router) {
    if (output.isEmpty()) {
      return false;
    }
    final Matcher tree = GIT_TREE.matcher(output);
    if (tree.lookingAt() && ShellCommands.readsFile(command, tree.group(1))) {
      return false;
    }
    final Detection detection = router.detect(output);
    return detection.format() == Detection.Format.FIXED_WIDTH || !DATA.contains(detection.type());
  }
}
