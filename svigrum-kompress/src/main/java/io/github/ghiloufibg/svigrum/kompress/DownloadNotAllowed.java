package io.github.ghiloufibg.svigrum.kompress;

import io.github.ghiloufibg.svigrum.core.SvigrumCompressionException;

/**
 * A file is missing and the settings do not allow fetching it. That is how a network that is closed
 * on purpose is meant to run, so it is not a failure, and the rules do the work instead.
 */
final class DownloadNotAllowed extends SvigrumCompressionException {
  DownloadNotAllowed(final String message) {
    super(message);
  }
}
