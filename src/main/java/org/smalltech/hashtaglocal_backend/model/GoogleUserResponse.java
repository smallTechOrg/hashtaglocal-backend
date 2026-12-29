package org.smalltech.hashtaglocal_backend.model;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.*;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class GoogleUserResponse {
  private String id;
  private String email;

  @JsonProperty("verified_email")
  private Boolean verifiedEmail;

  private String name;
  private String picture;
}
