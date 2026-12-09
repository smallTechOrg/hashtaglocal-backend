package org.smalltech.hashtaglocal_backend.model.response;

import lombok.Builder;
import lombok.Data;

/** A locality ops can generate a quiz for; {@code active} when at least one user saved it. */
@Data
@Builder
public class QuizLocalityData {

  private Long id;
  private String name;
  private String hashtag;
  private boolean active;
}
