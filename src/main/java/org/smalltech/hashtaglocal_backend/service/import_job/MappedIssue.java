package org.smalltech.hashtaglocal_backend.service.import_job;

import java.time.LocalDateTime;
import org.smalltech.hashtaglocal_backend.model.IssueStatusModel;
import org.smalltech.hashtaglocal_backend.model.IssueTypeModel;

/**
 * One platform record in our issue format (tech design, Data Mapping). Fields the platform does not
 * give are null: lat/lng when it has no location, photoUrl when it has no photo.
 */
public record MappedIssue(
    String sourceIssueId,
    Double lat,
    Double lng,
    IssueTypeModel type,
    String description,
    IssueStatusModel status,
    LocalDateTime createdAt,
    String photoUrl) {}
