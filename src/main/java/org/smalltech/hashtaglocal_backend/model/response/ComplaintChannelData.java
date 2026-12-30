package org.smalltech.hashtaglocal_backend.model.response;

import java.time.LocalDateTime;
import java.util.List;
import org.smalltech.hashtaglocal_backend.entity.ComplaintChannelEntity;
import org.smalltech.hashtaglocal_backend.model.enums.ComplaintPlatform;

/** A complaint channel as the admin API returns it (snake_case on the wire). */
public record ComplaintChannelData(
    Long id,
    Long localityId,
    String localityHashtag,
    String localityName,
    String authority,
    ComplaintPlatform platform,
    String address,
    /** Empty = every issue type. */
    List<String> issueTypes,
    boolean active,
    LocalDateTime createdAt,
    LocalDateTime updatedAt) {

  public static ComplaintChannelData from(ComplaintChannelEntity c) {
    return new ComplaintChannelData(
        c.getId(),
        c.getLocality().getId(),
        c.getLocality().getHashtag(),
        c.getLocality().getName(),
        c.getAuthority(),
        c.getPlatform(),
        c.getAddress(),
        c.getIssueTypes() == null ? List.of() : List.copyOf(c.getIssueTypes()),
        c.isActive(),
        c.getCreatedAt(),
        c.getUpdatedAt());
  }
}
