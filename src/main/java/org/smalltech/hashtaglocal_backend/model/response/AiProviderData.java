package org.smalltech.hashtaglocal_backend.model.response;

import lombok.Builder;
import lombok.Value;

/**
 * The AI connection as the Ops Dashboard sees it: always router0. Never carries the key, only
 * whether one is configured.
 */
@Value
@Builder
public class AiProviderData {

  /** Always "router0". */
  String provider;

  /** router0's OpenAI-compatible base URL. */
  String endpoint;

  String model;

  /** False when no router0 API key is configured, so every AI feature is off. */
  boolean configured;
}
