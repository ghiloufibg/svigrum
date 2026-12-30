package io.github.ghiloufibg.svigrum.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.NoSuchFileException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class UserFilesRetryTest {
  private final AtomicInteger attempts = new AtomicInteger();

  @Test
  void a_file_that_is_in_use_for_a_moment_is_replaced_after_it() throws IOException {
    UserFiles.patiently(() -> failUntil(4));
    assertThat(attempts).hasValue(4);
  }

  @Test
  void a_file_that_stays_in_use_is_an_error() {
    assertThatThrownBy(() -> UserFiles.patiently(() -> failUntil(Integer.MAX_VALUE)))
        .isInstanceOf(AccessDeniedException.class);
    assertThat(attempts).hasValue(10);
  }

  @Test
  void an_error_that_waiting_cannot_cure_fails_at_once() {
    assertThatThrownBy(
            () ->
                UserFiles.patiently(
                    () -> {
                      attempts.incrementAndGet();
                      throw new NoSuchFileException("gone");
                    }))
        .isInstanceOf(NoSuchFileException.class);
    assertThat(attempts).hasValue(1);
  }

  private void failUntil(final int success) throws IOException {
    if (attempts.incrementAndGet() < success) {
      throw new AccessDeniedException("in use");
    }
  }
}
