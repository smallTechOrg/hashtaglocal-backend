package org.smalltech.hashtaglocal_backend.service;

import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.smalltech.hashtaglocal_backend.entity.IssueActionEntity;
import org.smalltech.hashtaglocal_backend.entity.IssueEntity;
import org.smalltech.hashtaglocal_backend.entity.Location;
import org.smalltech.hashtaglocal_backend.entity.MediaEntity;
import org.smalltech.hashtaglocal_backend.model.IssueActionApprovalStatus;
import org.smalltech.hashtaglocal_backend.model.IssueStatusModel;
import org.smalltech.hashtaglocal_backend.model.IssueTypeModel;
import org.smalltech.hashtaglocal_backend.model.MediaTypeModel;
import org.smalltech.hashtaglocal_backend.repository.IssueActionRepository;
import org.smalltech.hashtaglocal_backend.repository.IssueRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * What a shared issue link shows in a link preview (WhatsApp, Telegram, X, ...): title, short
 * description and photo. Worked out when the link is fetched, so it is right for every issue,
 * including ones reported a minute ago.
 *
 * <p>Only what anyone may see: issues that are {@code ONHOLD} or {@code REJECTED} give no preview,
 * and only photos with approved (or no-approval-needed) actions are used. The wording matches the
 * website's own issue pages (hashtaglocal-frontend-web, src/app/issue/issueSeo.ts).
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class IssueSharePreviewService {

  private static final List<IssueActionApprovalStatus> PUBLIC_MEDIA =
      List.of(IssueActionApprovalStatus.APPROVED, IssueActionApprovalStatus.NOT_REQUIRED);
  private static final int DESCRIPTION_MAX_LENGTH = 160;

  private final IssueRepository issueRepository;
  private final IssueActionRepository issueActionRepository;
  private final GCSService gcsService;

  /** The preview of one issue. {@code hasPhoto} false means the site logo stands in. */
  public record Preview(long issueId, String title, String description, boolean hasPhoto) {}

  /** The issue's preview, or empty if it doesn't exist or isn't public. */
  public Optional<Preview> preview(long issueId) {
    return findPublicIssue(issueId)
        .map(
            issue ->
                new Preview(
                    issue.getId(),
                    title(issue),
                    description(issue),
                    firstPhotoPath(issue).isPresent()));
  }

  /**
   * A freshly signed link to the issue's first public photo (the optimised 800px copy), or empty if
   * the issue isn't public or has no photo. Signed links expire after an hour, so this is asked for
   * on every fetch rather than stored in the page.
   */
  public Optional<String> photoUrl(long issueId) {
    return findPublicIssue(issueId)
        .flatMap(this::firstPhotoPath)
        .map(gcsService::generateOptimisedUrl);
  }

  private Optional<IssueEntity> findPublicIssue(long issueId) {
    return issueRepository
        .findById(issueId)
        .filter(
            issue ->
                issue.getStatus() != IssueStatusModel.ONHOLD
                    && issue.getStatus() != IssueStatusModel.REJECTED);
  }

  /** The earliest public photo (normally the one taken when the issue was reported). */
  private Optional<String> firstPhotoPath(IssueEntity issue) {
    return issueActionRepository
        .findByIssueWithMediaAndApprovalStatusIn(issue, PUBLIC_MEDIA)
        .stream()
        .map(IssueActionEntity::getMedia)
        .filter(Objects::nonNull)
        .filter(media -> media.getType() == MediaTypeModel.PHOTO)
        .filter(media -> media.getUrl() != null && !media.getUrl().isBlank())
        .min(
            Comparator.comparing(
                MediaEntity::getCreatedAt, Comparator.nullsLast(Comparator.naturalOrder())))
        .map(MediaEntity::getUrl);
  }

  /** "Pothole in Koramangala"; "Civic issue in Bengaluru" for OTHER; "Waste #123" with no place. */
  static String title(IssueEntity issue) {
    IssueTypeModel type = issue.getType();
    String kind =
        type == null || type == IssueTypeModel.OTHER ? "Civic issue" : titleCase(type.name());
    String place = place(issue);
    return place != null ? kind + " in " + place : kind + " #" + issue.getId();
  }

  /** The issue's description (or a stand-in) plus its status, at most 160 characters. */
  static String description(IssueEntity issue) {
    String status =
        issue.getStatus() != null ? " Status: " + titleCase(issue.getStatus().name()) + "." : "";
    String suffix = status + " Photos, updates and community votes on #local.";
    String text = issue.getDescription();
    String base =
        text != null && !text.isBlank() ? text : title(issue) + " reported by the community.";
    return truncate(base, DESCRIPTION_MAX_LENGTH - suffix.length()) + suffix;
  }

  /** The place name, else the locality hashtag without its '#', else null. */
  private static String place(IssueEntity issue) {
    Location location = issue.getLocation();
    if (location == null) {
      return null;
    }
    String name = location.getName();
    if (name != null && !name.isBlank()) {
      return name.trim();
    }
    if (location.getLocality() != null && location.getLocality().getHashtag() != null) {
      String hashtag = location.getLocality().getHashtag().replaceFirst("^#", "").trim();
      return hashtag.isEmpty() ? null : hashtag;
    }
    return null;
  }

  private static String titleCase(String text) {
    return text.isEmpty()
        ? text
        : text.substring(0, 1).toUpperCase(Locale.ROOT)
            + text.substring(1).toLowerCase(Locale.ROOT);
  }

  /** Collapses whitespace and cuts at a word boundary (when one is near) with an ellipsis. */
  private static String truncate(String text, int max) {
    String clean = text.replaceAll("\\s+", " ").trim();
    if (clean.length() <= max) {
      return clean;
    }
    String cut = clean.substring(0, max - 1);
    int lastSpace = cut.lastIndexOf(' ');
    return (lastSpace > max * 0.6 ? cut.substring(0, lastSpace) : cut) + "…";
  }
}
