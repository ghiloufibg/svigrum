package io.github.ghiloufibg.svigrum.policy;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class AuthClassifierTest {
  @ParameterizedTest
  @CsvSource({
    "github-copilot/1.0, Bearer sk-x, SUBSCRIPTION",
    "corp-wrapper GitHub-Copilot/2, , SUBSCRIPTION",
    "node, Bearer sk-ant-oat01-x, OAUTH",
    "node, Bearer sk-ant-api03-x, PAYG",
    "node, bearer sk-x, PAYG",
    "node, Bearer   sk-ant-oat01-x, OAUTH",
    "node, Bearer a.b.c, OAUTH",
    "node, Bearer gho_x, PAYG",
    "node, AWS4-HMAC-SHA256 x, OAUTH",
    "node, bare, OAUTH",
    "node, , PAYG",
    ", , PAYG"
  })
  void requests_are_classified_like_the_reference(
      final String agent, final String authorization, final AuthMode expected) {
    final Map<String, String> headers = new HashMap<>();
    headers.put("user-agent", agent);
    headers.put("authorization", authorization);
    assertThat(AuthClassifier.classify(headers::get)).isEqualTo(expected);
  }

  @Test
  void policies_match_the_reference_table() {
    assertThat(CompressionPolicy.forMode(AuthMode.PAYG))
        .isEqualTo(CompressionPolicy.forMode(AuthMode.OAUTH))
        .isEqualTo(new CompressionPolicy(false, true, 128, 0.45));
    assertThat(CompressionPolicy.forMode(AuthMode.SUBSCRIPTION))
        .isEqualTo(new CompressionPolicy(true, false, 32, 0.25));
  }
}
