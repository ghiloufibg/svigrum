package io.github.ghiloufibg.svigrum.kompress;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/** Loads something in the background when it is first asked for. Nobody waits for it. */
final class Lazy<T extends AutoCloseable> implements AutoCloseable {
  private static final System.Logger LOG = System.getLogger(Lazy.class.getName());

  private final String name;
  private final Supplier<T> loader;
  private final AtomicBoolean isStarted = new AtomicBoolean();
  private T value;
  private boolean isClosed;
  private Thread thread;

  Lazy(final String name, final Supplier<T> loader) {
    this.name = name;
    this.loader = loader;
  }

  /** Returns nothing until loading has succeeded. A failure is logged once and is final. */
  Optional<T> get() {
    if (!isStarted.getAndSet(true)) {
      start();
    }
    synchronized (this) {
      return isClosed ? Optional.empty() : Optional.ofNullable(value);
    }
  }

  private synchronized void start() {
    if (!isClosed) {
      thread = Thread.ofPlatform().daemon().name("load-" + name).start(this::load);
    }
  }

  private void load() {
    try {
      final T loaded = loader.get();
      synchronized (this) {
        value = loaded;
      }
      LOG.log(System.Logger.Level.DEBUG, "{0} is ready", name);
    } catch (final RuntimeException e) {
      synchronized (this) {
        if (isClosed) {
          return;
        }
      }
      if (e instanceof DownloadNotAllowed) {
        // A closed network is a choice, not a fault: the rules recognize and shorten content.
        LOG.log(
            System.Logger.Level.INFO,
            "{0} is not used, rules are used instead. {1}",
            name,
            e.getMessage());
      } else {
        LOG.log(
            System.Logger.Level.WARNING,
            "{0} is not used, rules are used instead. {1}",
            name,
            e.getMessage());
      }
    }
  }

  /** A model may still be in use, so its memory is left to the end of the process. */
  @Override
  public synchronized void close() {
    isClosed = true;
    if (thread != null) {
      thread.interrupt();
    }
  }
}
