package io.github.ghiloufibg.svigrum.proxy;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.http.HttpTimeoutException;
import java.time.Duration;

/**
 * Gives up on an answer when nothing arrives for too long. The HTTP client only limits the time
 * until an answer begins, so a connection that silently died would otherwise block forever.
 */
final class StallGuard extends FilterInputStream {
  private static final long NOT_READING = 0;

  private final Duration limit;
  private final Thread watcher;
  private volatile long readingSince = NOT_READING;
  private volatile boolean hasStalled;

  StallGuard(final InputStream source, final Duration limit) {
    super(source);
    this.limit = limit;
    watcher = Thread.ofVirtual().start(this::watch);
  }

  private void watch() {
    try {
      Duration left = limit;
      while (left.isPositive()) {
        Thread.sleep(left);
        final long since = readingSince;
        left =
            since == NOT_READING ? limit : limit.minus(Duration.ofNanos(System.nanoTime() - since));
      }
      hasStalled = true;
      in.close();
    } catch (final InterruptedException | IOException e) {
      // The answer has ended.
    }
  }

  @Override
  public int read() throws IOException {
    final byte[] single = new byte[1];
    return read(single, 0, 1) < 0 ? -1 : single[0] & 0xFF;
  }

  @Override
  public int read(final byte[] target, final int offset, final int length) throws IOException {
    readingSince = Math.max(1, System.nanoTime());
    try {
      final int count = in.read(target, offset, length);
      if (count < 0 && hasStalled) {
        throw new IOException("closed");
      }
      return count;
    } catch (final IOException e) {
      if (hasStalled) {
        throw new HttpTimeoutException("nothing arrived for " + limit.toSeconds() + " s");
      }
      throw e;
    } finally {
      readingSince = NOT_READING;
    }
  }

  @Override
  public void close() throws IOException {
    watcher.interrupt();
    super.close();
  }
}
