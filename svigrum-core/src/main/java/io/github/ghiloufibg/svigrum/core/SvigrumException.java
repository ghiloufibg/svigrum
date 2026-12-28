package io.github.ghiloufibg.svigrum.core;

/** Base of every failure raised by Svigrúm itself. */
public class SvigrumException extends RuntimeException {
  public SvigrumException(final String message) {
    super(message);
  }

  public SvigrumException(final String message, final Throwable cause) {
    super(message, cause);
  }
}
