package org.smalltech.hashtaglocal_backend.util;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.springframework.web.client.ResourceAccessException;

class LogRedactionTest {

  @Test
  void removesCredentialQueryParametersAndBearerTokens() {
    String text =
        "I/O error on GET request for \"https://maps.googleapis.com/maps/api/geocode/json"
            + "?address=Pune&key=AIzaSECRET\": timeout; /auth/google/callback?code=4/0SECRET&x=1;"
            + " Authorization: Bearer abc.def-SECRET";

    String out = LogRedaction.redact(text);

    assertFalse(out.contains("SECRET"), out);
    assertTrue(out.contains("address=Pune"));
    assertTrue(out.contains("key=REDACTED"));
    assertTrue(out.contains("code=REDACTED&x=1"));
    assertTrue(out.contains("Bearer REDACTED"));
  }

  @Test
  void describeKeepsTheExceptionTypeAndRedactsTheMessage() {
    String out =
        LogRedaction.describe(new ResourceAccessException("GET https://h/x?key=AIzaSECRET failed"));

    assertEquals("ResourceAccessException: GET https://h/x?key=REDACTED failed", out);
    assertNull(LogRedaction.redact(null));
  }
}
