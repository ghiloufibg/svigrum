package io.github.ghiloufibg.svigrum.transforms;

import java.math.BigDecimal;

/** Writes floating-point numbers the way Python does. */
final class PythonNumber {
  private static final int MAX_PLAIN_EXPONENT = 16;
  private static final int MIN_PLAIN_EXPONENT = -4;

  private PythonNumber() {}

  static String repr(final double value) {
    if (Double.isNaN(value)) {
      return "NaN";
    }
    if (Double.isInfinite(value)) {
      return value > 0 ? "Infinity" : "-Infinity";
    }
    if (value == 0) {
      return 1 / value < 0 ? "-0.0" : "0.0";
    }
    final BigDecimal decimal = new BigDecimal(Double.toString(value)).stripTrailingZeros();
    final String digits = decimal.unscaledValue().abs().toString();
    final int exponent = digits.length() - decimal.scale() - 1;
    final String sign = value < 0 ? "-" : "";
    if (exponent >= MIN_PLAIN_EXPONENT && exponent < MAX_PLAIN_EXPONENT) {
      final String plain = decimal.abs().toPlainString();
      return sign + (plain.indexOf('.') < 0 ? plain + ".0" : plain);
    }
    final String fraction = digits.length() > 1 ? "." + digits.substring(1) : "";
    return sign
        + digits.charAt(0)
        + fraction
        + (exponent < 0 ? "e-" : "e+")
        + (Math.abs(exponent) < 10 ? "0" : "")
        + Math.abs(exponent);
  }
}
