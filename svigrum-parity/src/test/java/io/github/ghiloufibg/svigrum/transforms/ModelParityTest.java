package io.github.ghiloufibg.svigrum.transforms;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.ghiloufibg.svigrum.core.Settings;
import io.github.ghiloufibg.svigrum.core.json.Json;
import io.github.ghiloufibg.svigrum.kompress.LocalModels;
import io.github.ghiloufibg.svigrum.parity.Corpus;
import java.io.IOException;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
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
              "SVIGRUM_ALLOW_PUBLIC_DOWNLOADS",
              "1",
              "SVIGRUM_KOMPRESS",
              "1",
              "SVIGRUM_DETECT_BACKEND",
              "magika"));

  private static Models models;

  @BeforeAll
  static void loadModels() throws InterruptedException {
    models =
        LocalModels.open(
            SETTINGS,
            () -> HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build());
    final String prose =
        "The committee which had been appointed in the spring was of the opinion that the matter in"
            .concat(" question would have to be looked at again at some point in the future. ")
            .repeat(8);
    final Instant end = Instant.now().plus(LOADING_TIME);
    while (models.kinds().kind("text").isEmpty()
        || models.prose().compress(prose, "", prose).isEmpty()) {
      assertThat(Instant.now()).isBefore(end);
      Thread.sleep(50);
    }
  }

  @AfterAll
  static void closeModels() {
    models.close();
  }

  @Test
  void magika_leads_to_the_same_result_as_in_the_reference() throws IOException {
    assertThat(Corpus.differences("magika", ModelParityTest::routed)).isEmpty();
  }

  @Test
  void kompress_leads_to_the_same_result_as_in_the_reference() throws IOException {
    final Models onlyProse = new Models(models.prose(), Models.NONE.kinds());
    assertThat(
            Corpus.differences(
                "kompress", in -> TransformParityTest.routed(in, onlyProse).without("lost")))
        .isEmpty();
  }

  private static Json.Obj routed(final Json.Obj in) {
    final Map<String, Json> members = new LinkedHashMap<>();
    members.put(
        "kind",
        TransformParityTest.described(
            ContentDetector.detectUnwrapped(in.text("input"), models.kinds())));
    members.putAll(TransformParityTest.routed(in, models.withoutProse()).members());
    return new Json.Obj(members);
  }
}
