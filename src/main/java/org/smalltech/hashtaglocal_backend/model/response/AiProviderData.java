package org.smalltech.hashtaglocal_backend.model.response;

import java.util.List;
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

  /** The model every AI feature uses now. */
  String model;

  /** Where {@link #model} comes from: "database" (set here) or "env" ({@code ROUTER0_MODEL}). */
  String modelSource;

  /** The server default, {@code ROUTER0_MODEL}, used when nothing is set here. */
  String envModel;

  /** False when no router0 API key is configured, so every AI feature is off. */
  boolean configured;

  /** The latest model changes, newest first. */
  List<AiModelChangeData> history;
}
