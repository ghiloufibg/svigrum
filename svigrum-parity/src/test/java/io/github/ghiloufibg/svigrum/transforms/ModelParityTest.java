package io.github.ghiloufibg.svigrum.transforms;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.ghiloufibg.svigrum.core.Settings;
import io.github.ghiloufibg.svigrum.core.json.Json;
import io.github.ghiloufibg.svigrum.kompress.LocalModels;
import io.github.ghiloufibg.svigrum.parity.Corpus;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/** Needs the real models, which are downloaded into the given folder if they are missing. */
@EnabledIfSystemProperty(named = "svigrum.models", matches = ".+")
class ModelParityTest {
  private static final Duration LOADING_TIME = Duration.ofMinutes(5);
  private static final Settings SETTINGS =
      Settings.of(
          Map.of(
              "SVIGRUM_HOME",
              System.getProperty("svigrum.models", ""),
              "SVIGRUM_DETECT_BACKEND",
              "magika"));

  @Test
  void magika_leads_to_the_same_result_as_in_the_reference() throws Exception {
    try (Models models =
        LocalModels.open(
            SETTINGS,
            () -> HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build())) {
      final Instant end = Instant.now().plus(LOADING_TIME);
      while (models.kinds().kind("text").isEmpty()) {
        assertThat(Instant.now()).isBefore(end);
        Thread.sleep(50);
      }
      assertThat(Corpus.differences("magika", in -> routed(in, models))).isEmpty();
    }
  }

  private static Json.Obj routed(final Json.Obj in, final Models models) {
    final Map<String, Json> members = new LinkedHashMap<>();
    members.put(
        "kind",
        TransformParityTest.described(
            ContentDetector.detectUnwrapped(in.text("input"), models.kinds())));
    members.putAll(TransformParityTest.routed(in, models).members());
    return new Json.Obj(members);
  }
}
