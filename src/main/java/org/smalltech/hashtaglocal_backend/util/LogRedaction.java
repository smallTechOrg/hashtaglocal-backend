package org.smalltech.hashtaglocal_backend.util;

import java.util.regex.Pattern;

/** Removes credentials from text before it is logged or stored, e.g. exception messages. */
public final class LogRedaction {

  // Query parameters that carry credentials, e.g. the Google Maps "key" in a URL that a
  // RestTemplate I/O error message repeats in full.
  private static final Pattern SECRET_PARAM =
      Pattern.compile(
          "(?i)([?&](?:key|api_key|apikey|access_token|id_token|refresh_token|code|client_secret|password|token)=)[^&\\s\"']+");
  private static final Pattern BEARER = Pattern.compile("(?i)(bearer\\s+)[A-Za-z0-9._~+/=-]+");

  private LogRedaction() {}

  public static String redact(String text) {
    if (text == null) {
      return null;
    }
    String out = SECRET_PARAM.matcher(text).replaceAll("$1REDACTED");
    return BEARER.matcher(out).replaceAll("$1REDACTED");
  }

  /** Exception class and redacted message, for logs that must not include the raw message. */
  public static String describe(Throwable e) {
    return e.getClass().getSimpleName() + ": " + redact(e.getMessage());
  }
}
