package io.github.ghiloufibg.svigrum.metrics;

import io.github.ghiloufibg.svigrum.core.json.Json;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/** The savings of many requests, in groups. */
public final class Report {
  private Report() {}

  /** Groups requests, in the order in which the groups first appear. */
  public static Map<String, List<RequestRecord>> groups(
      final List<RequestRecord> entries, final Function<RequestRecord, String> name) {
    return entries.stream()
        .collect(Collectors.groupingBy(name, LinkedHashMap::new, Collectors.toList()));
  }

  public static String project(final RequestRecord entry) {
    return entry.project().isEmpty() ? "(unknown)" : entry.project();
  }

  public static Json.Obj of(final List<RequestRecord> entries, final ZoneId zone) {
    return Json.object(
        "total", Totals.of(entries).toJson(),
        "by_day", toJson(entries, entry -> entry.time().atZone(zone).toLocalDate().toString()),
        "by_model", toJson(entries, RequestRecord::model),
        "by_project", toJson(entries, Report::project),
        "by_conversation", toJson(entries, RequestRecord::conversation));
  }

  private static Json.Obj toJson(
      final List<RequestRecord> entries, final Function<RequestRecord, String> name) {
    final Map<String, Json> members = new LinkedHashMap<>();
    groups(entries, name)
        .forEach((group, grouped) -> members.put(group, Totals.of(grouped).toJson()));
    return new Json.Obj(members);
  }
}
