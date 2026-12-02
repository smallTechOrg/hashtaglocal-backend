package org.smalltech.hashtaglocal_backend.model.response;

import lombok.Builder;
import lombok.Value;

/** Result of "Test". {@code message} and {@code sample} are sanitized and never hold a key. */
@Value
@Builder
public class AiConnectionTestData {
  boolean success;
  String name;
  String endpoint;

  /** The model that was tested. */
  String model;

  long latencyMs;

  /** "Connected ..." on success; otherwise what went wrong, with router0's own error. */
  String message;

  /** The start of the model's reply, on success. */
  String sample;

  /** Why it failed (e.g. MODEL_UNAVAILABLE); null on success. */
  String failure;
}
