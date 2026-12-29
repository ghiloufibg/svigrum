// Ported from Headroom 0.46.0: headroom/transforms/read_lifecycle.py,
// headroom/transforms/read_maturation.py
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.transforms;

import io.github.ghiloufibg.svigrum.core.json.Json;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;

/** Replaces what a tool read from a file that was changed later, or that is no longer in use. */
final class StaleReads {
  private static final int MIN_BYTES = 512;
  private static final int MIN_UNUSED_BYTES = 2048;
  private static final int QUIET_TURNS = 5;
  private static final int MAX_TURNS = 25;
  private static final Set<String> READS = Set.of("read", "read_file", "view");
  private static final Set<String> CHANGES = Set.of("edit", "write", "create", "apply_patch");
  private static final Pattern PATCHED_FILE =
      Pattern.compile("^\\*\\*\\* (?:Update|Add|Delete) File: (.+?)\\s*$", Pattern.MULTILINE);

  private record Read(int message, String path) {}

  private record Change(int message, String path) {
    boolean isLaterChangeOf(final Read read) {
      // Patches name files relative to the working directory.
      return message > read.message()
          && (path.equals(read.path()) || read.path().replace('\\', '/').endsWith("/" + path));
    }
  }

  private final Map<String, Read> reads = new HashMap<>();
  private final List<Change> changes = new ArrayList<>();
  private final Map<String, String> originals = new HashMap<>();
  private final Map<String, Integer> lastUse = new HashMap<>();
  private final List<Integer> turns = new ArrayList<>();
  private final boolean withMarkers;
  private final boolean withUnused;
  private int stale;
  private int unused;

  private StaleReads(final boolean withMarkers, final boolean withUnused) {
    this.withMarkers = withMarkers;
    this.withUnused = withMarkers && withUnused;
  }

  /**
   * Replaces the reads from {@code start} on. Those before it were already sent.
   *
   * @param withUnused whether to replace reads of files that the model has not used for a while
   */
  static Rewritten replace(
      final List<Json> messages,
      final int start,
      final boolean withMarkers,
      final boolean withUnused) {
    final StaleReads run = new StaleReads(withMarkers, withUnused);
    int turn = 0;
    for (int i = 0; i < messages.size(); i++) {
      if (Conversation.isFromModel(messages.get(i))
          && (i == 0 || !Conversation.isFromModel(messages.get(i - 1)))) {
        turn++;
      }
      run.turns.add(turn);
      run.collect(messages.get(i), i);
    }
    final List<Json> rewritten = new ArrayList<>(messages);
    for (int i = start; i < messages.size() && run.mayReplace(); i++) {
      rewritten.set(i, run.replaceIn(messages.get(i)));
    }
    final Map<String, Integer> steps = new HashMap<>();
    if (run.stale > 0) {
      steps.put("stale_read", run.stale);
    }
    if (run.unused > 0) {
      steps.put("unused_read", run.unused);
    }
    return new Rewritten(List.copyOf(rewritten), Map.copyOf(run.originals), Map.copyOf(steps));
  }

  private boolean mayReplace() {
    return !changes.isEmpty() || withUnused;
  }

  private void collect(final Json entry, final int index) {
    if (!(entry instanceof final Json.Obj message)) {
      return;
    }
    final String type = message.text("type");
    if ("function_call".equals(type)) {
      call(message.text("call_id"), message.text("name"), message.get("arguments"), index);
    } else if ("custom_tool_call".equals(type)) {
      call(message.text("call_id"), message.text("name"), message.get("input"), index);
    }
    for (final Json item : message.list("tool_calls")) {
      if (item instanceof final Json.Obj call
          && call.get("function") instanceof final Json.Obj function) {
        call(call.text("id"), function.text("name"), function.get("arguments"), index);
      }
    }
    for (final Json item : message.list("content")) {
      if (item instanceof final Json.Obj block && "tool_use".equals(block.text("type"))) {
        call(block.text("id"), block.text("name"), block.get("input"), index);
      }
    }
  }

  private void call(final String id, final String name, final Json arguments, final int index) {
    if (id == null || name == null) {
      return;
    }
    final String tool = name.toLowerCase(Locale.ROOT);
    if (arguments instanceof Json.Str(final String text) && text.contains("*** Begin Patch")) {
      // In JSON arguments, the line ends of the patch are escaped.
      final String patch =
          PythonJson.parse(text).orElse(Json.NULL) instanceof final Json.Obj named
                  && named.text("input") != null
              ? named.text("input")
              : text;
      PATCHED_FILE
          .matcher(patch)
          .results()
          .map((final MatchResult match) -> new Change(index, match.group(1)))
          .forEach(changes::add);
      return;
    }
    final Json parsed =
        arguments instanceof Json.Str(final String text)
            ? PythonJson.parse(text).orElse(Json.NULL)
            : arguments;
    if (!(parsed instanceof final Json.Obj named)) {
      return;
    }
    final String path =
        named.text("file_path") == null ? named.text("path") : named.text("file_path");
    if (path == null || path.isEmpty()) {
      return;
    }
    if (READS.contains(tool) || CHANGES.contains(tool)) {
      lastUse.put(path, turns.get(index));
    }
    if (READS.contains(tool)) {
      reads.put(id, new Read(index, path));
    } else if (CHANGES.contains(tool)) {
      changes.add(new Change(index, path));
    }
  }

  private Json replaceIn(final Json entry) {
    if (!(entry instanceof final Json.Obj message)) {
      return entry;
    }
    if (ItemRouter.isOutput(message)) {
      return replaceIn(message, message.text("call_id"), "output");
    }
    if ("tool".equals(message.text("role"))) {
      return replaceIn(message, message.text("tool_call_id"), "content");
    }
    final List<Json> blocks = message.list("content");
    final List<Json> rewritten =
        blocks.stream()
            .map(
                item ->
                    item instanceof final Json.Obj block && "tool_result".equals(block.text("type"))
                        ? replaceIn(block, block.text("tool_use_id"), "content")
                        : item)
            .toList();
    return rewritten.equals(blocks) ? message : message.with("content", new Json.Arr(rewritten));
  }

  private Json replaceIn(final Json.Obj holder, final String id, final String name) {
    final Read read = id == null ? null : reads.get(id);
    final String text = holder.text(name);
    if (read == null || text == null) {
      return holder;
    }
    final int size = text.getBytes(StandardCharsets.UTF_8).length;
    if (size >= MIN_BYTES && changes.stream().anyMatch(change -> change.isLaterChangeOf(read))) {
      stale++;
      return holder.with(
          name,
          marker(
              text,
              "Read content stale: "
                  + read.path()
                  + " was modified after this read — re-read the file for current content."));
    }
    if (withUnused && size >= MIN_UNUSED_BYTES && !Markers.maybePresent(text) && isUnused(read)) {
      unused++;
      return holder.with(
          name,
          marker(
              text,
              "Read of " + read.path() + " compressed after use — re-read the file if needed."));
    }
    return holder;
  }

  private boolean isUnused(final Read read) {
    final int now = turns.getLast();
    return now - lastUse.get(read.path()) >= QUIET_TURNS
        || now - turns.get(read.message()) >= MAX_TURNS;
  }

  private Json marker(final String text, final String note) {
    String retrieve = "";
    if (withMarkers) {
      final String key = OriginalKey.of(text);
      originals.put(key, text);
      retrieve = " Retrieve original: hash=" + key;
    }
    return Json.of("[" + note + retrieve + "]");
  }
}
