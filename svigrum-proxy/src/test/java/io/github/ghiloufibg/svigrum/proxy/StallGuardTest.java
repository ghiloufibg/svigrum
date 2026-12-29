package io.github.ghiloufibg.svigrum.proxy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.Test;

class StallGuardTest {
  @Test
  void a_silent_connection_is_given_up() throws Exception {
    final CountDownLatch closed = new CountDownLatch(1);
    final InputStream silent =
        new InputStream() {
          @Override
          public int read() throws IOException {
            try {
              closed.await();
            } catch (final InterruptedException e) {
              Thread.currentThread().interrupt();
            }
            throw new IOException("closed");
          }

          @Override
          public void close() {
            closed.countDown();
          }
        };
    try (InputStream guarded = new StallGuard(silent, Duration.ofMillis(50))) {
      assertThatThrownBy(guarded::read).isInstanceOf(HttpTimeoutException.class);
    }
  }

  @Test
  void a_slow_reader_is_no_silent_connection() throws Exception {
    try (InputStream guarded =
        new StallGuard(new ByteArrayInputStream(new byte[] {-1, 2}), Duration.ofMillis(20))) {
      assertThat(guarded.read()).isEqualTo(255);
      Thread.sleep(80);
      assertThat(guarded.read()).isEqualTo(2);
      assertThat(guarded.read()).isEqualTo(-1);
    }
  }
}
