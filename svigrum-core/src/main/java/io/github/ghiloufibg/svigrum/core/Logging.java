package io.github.ghiloufibg.svigrum.core;

import java.time.LocalTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.logging.ConsoleHandler;
import java.util.logging.Formatter;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

/** Configures the JDK logger once, writing single lines to standard error. */
public final class Logging {
  private static final Logger ROOT = Logger.getLogger("");
  private static final Logger SVIGRUM = Logger.getLogger("io.github.ghiloufibg.svigrum");

  private Logging() {}

  public static void configure(final Settings settings) {
    final boolean debug = settings.get("DEBUG").filter(value -> !value.equals("0")).isPresent();
    final Level level = debug ? Level.FINE : Level.INFO;
    for (final var handler : ROOT.getHandlers()) {
      ROOT.removeHandler(handler);
    }
    final ConsoleHandler handler = new ConsoleHandler();
    handler.setLevel(level);
    handler.setFormatter(new LineFormatter());
    ROOT.addHandler(handler);
    SVIGRUM.setLevel(level);
  }

  private static final class LineFormatter extends Formatter {
    @Override
    public String format(final LogRecord entry) {
      final LocalTime time =
          LocalTime.ofInstant(entry.getInstant(), ZoneId.systemDefault())
              .truncatedTo(ChronoUnit.MILLIS);
      final String cause = entry.getThrown() == null ? "" : " (" + entry.getThrown() + ")";
      return "svigrum "
          + time
          + " "
          + entry.getLevel().getName()
          + " "
          + formatMessage(entry)
          + cause
          + System.lineSeparator();
    }
  }
}
