// Ported from Headroom 0.46.0: crates/headroom-core/src/transforms/smart_crusher/compaction/ir.rs
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
package io.github.ghiloufibg.svigrum.compressors;

import io.github.ghiloufibg.svigrum.core.json.Json;
import java.util.List;

/** An array of objects, written as rows under a header. */
sealed interface Table {

  record Rows(List<Column> columns, List<List<Cell>> rows) implements Table {}

  /**
   * Objects of different kinds, one table per kind.
   *
   * @param order for each object of the array, the index of its table
   */
  record Buckets(String discriminator, List<Bucket> buckets, List<Integer> order)
      implements Table {}

  record Bucket(String key, Rows table) {}

  record Column(String name, String type, boolean nullable) {}

  sealed interface Cell {}

  record Missing() implements Cell {}

  record Scalar(Json value) implements Cell {}

  record Nested(Table table) implements Cell {}

  record LeftOut(String marker) implements Cell {}

  Missing MISSING = new Missing();

  String JSON = "json";
  String TABLE = "table";
}
