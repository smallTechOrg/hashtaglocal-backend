package org.smalltech.hashtaglocal_backend.model;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.LocalDateTime;
import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Issue {
  private Long id;
  private User user;
  private Location location;
  private String type;
  private String description;
  private LocalDateTime createdAt;
  private List<Media> mediaUrls;
  private List<GovPortalData> govPortalData;
  private int voteCount;
  private int verifyCount;
  private String status;
  private int rank;
  private ViewerContext viewerContext;

  /**
   * Where the app can send this issue: the city's WhatsApp number (later X handle or email), at
   * most one per platform. Only on the issue detail endpoint; null in lists.
   */
  @JsonInclude(JsonInclude.Include.NON_NULL)
  private List<EscalationChannel> escalationChannels;
}
