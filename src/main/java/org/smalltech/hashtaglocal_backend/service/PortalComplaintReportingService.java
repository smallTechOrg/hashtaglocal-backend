package org.smalltech.hashtaglocal_backend.service;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.LinkedHashMap;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.locationtech.jts.geom.Point;
import org.smalltech.hashtaglocal_backend.dto.LinkComplaintRequestDTO;
import org.smalltech.hashtaglocal_backend.dto.ReportComplaintRequestDTO;
import org.smalltech.hashtaglocal_backend.dto.ReportComplaintResponseDTO;
import org.smalltech.hashtaglocal_backend.entity.GovPortalEntity;
import org.smalltech.hashtaglocal_backend.entity.IssueEntity;
import org.smalltech.hashtaglocal_backend.entity.Locality;
import org.smalltech.hashtaglocal_backend.exception.DownstreamServiceException;
import org.smalltech.hashtaglocal_backend.model.IssueStatusModel;
import org.smalltech.hashtaglocal_backend.model.PortalEnum;
import org.smalltech.hashtaglocal_backend.repository.GovPortalRepository;
import org.smalltech.hashtaglocal_backend.repository.IssueRepository;
import org.smalltech.hashtaglocal_backend.repository.LocalityRepository;
import org.smalltech.hashtaglocal_backend.repository.UserRepository;
import org.smalltech.hashtaglocal_backend.service.bbmp.BbmpCategories;
import org.smalltech.hashtaglocal_backend.service.bbmp.BbmpLoginProperties;
import org.smalltech.hashtaglocal_backend.service.scraper0.Scraper0Client;
import org.smalltech.hashtaglocal_backend.service.scraper0.Scraper0Exception;
import org.smalltech.hashtaglocal_backend.service.scraper0.Scraper0Models.WriteResult;
import org.smalltech.hashtaglocal_backend.util.LocationUtil;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Slf4j
public class PortalComplaintReportingService {

  private static final String SUPPORTED_TYPE = "report_issue";
  private static final String BENGALURU_HASHTAG = "#bengaluru";
  private static final String INITIAL_PORTAL_STATUS = IssueStatusModel.OPEN.name();
  private static final String PORTAL_URL =
      "https://www.smartoneblr.com/WssBBMPComplaintRequestDetails.htm";

  /** scraper0 v2 site and action that files a BBMP complaint. */
  static final String SITE_ID = "smartoneblr-com";

  static final String REPORT_ACTION = "report_issue";

  /**
   * {@code timeout_s} of the write; the HTTP read timeout is this plus 30 s, which keeps the answer
   * inside the Ops page's 300 s wait. Filing a complaint takes about a minute.
   */
  static final int REPORT_TIMEOUT_S = 240;

  static final String MSG_RUNNING =
      "The complaint is still being filed on the portal; try again shortly (retrying this issue"
          + " returns the same job)";
  static final String MSG_OUTCOME_UNKNOWN =
      "The complaint may have been filed; check the portal before retrying. If it filed nothing,"
          + " retry with force";
  static final String MSG_NO_LOGIN =
      "No BBMP login is stored on the server: set BBMP_USERNAME and BBMP_PASSWORD";
  static final String MSG_HALF_LOGIN =
      "Enter both the BBMP username and password, or neither to use the stored login";

  private final Scraper0Client scraper0Client;
  private final UserRepository userRepository;
  private final IssueRepository issueRepository;
  private final LocalityRepository localityRepository;
  private final GovPortalRepository govPortalRepository;
  private final BbmpLoginProperties storedLogin;

  public PortalComplaintReportingService(
      Scraper0Client scraper0Client,
      UserRepository userRepository,
      IssueRepository issueRepository,
      LocalityRepository localityRepository,
      GovPortalRepository govPortalRepository,
      BbmpLoginProperties storedLogin) {
    this.scraper0Client = scraper0Client;
    this.userRepository = userRepository;
    this.issueRepository = issueRepository;
    this.localityRepository = localityRepository;
    this.govPortalRepository = govPortalRepository;
    this.storedLogin = storedLogin;
  }

  /** The scraper0 {@code Idempotency-Key} of an issue's first complaint. */
  static String idempotencyKey(Long issueId) {
    return "hashtaglocal-issue-" + issueId;
  }

  /**
   * The key of an issue's {@code n}-th complaint ({@code n} > 1: it was reported before): retrying
   * it returns the same complaint, and reporting it once more gets the next key.
   */
  static String idempotencyKey(Long issueId, int n) {
    return n <= 1 ? idempotencyKey(issueId) : idempotencyKey(issueId) + "-r" + n;
  }

  /**
   * Files the complaint through scraper0 ({@code POST /v2/sites/smartoneblr-com/actions/
   * report_issue/write}, {@code Idempotency-Key: hashtaglocal-issue-{issueId}}) and stores the
   * tracking id.
   *
   * <p>The portal login is the request's, else the one stored on the server ({@link
   * BbmpLoginProperties}).
   *
   * <p>An issue that already has complaints is reported again: the request files its next
   * complaint, under that complaint's own key ({@link #idempotencyKey(Long, int)}).
   *
   * <p>200 returns the tracking id. 202 (still running) is a 503 and 409 {@code outcome_unknown} a
   * 409, each with a message for the operator; 422 {@code action_failed} is a 422 with the portal's
   * message; any other scraper0 error is a 502. After a 409 {@code outcome_unknown}, {@code force}
   * files it again (the operator checked that nothing was filed).
   */
  public ReportComplaintResponseDTO reportComplaint(
      String type, Long issueId, Long adminUserId, ReportComplaintRequestDTO request) {
    validateType(type);

    if (issueId == null) {
      throw new IllegalArgumentException("Query parameter issue_id is required");
    }

    if (adminUserId == null) {
      throw new IllegalArgumentException("Authenticated admin user is required");
    }

    if (!scraper0Client.isConfigured()) {
      throw new DownstreamServiceException(
          HttpStatus.INTERNAL_SERVER_ERROR,
          "CONFIGURATION",
          "scraper0.base-url (SCRAPER0_BASE_URL) is not configured");
    }

    validateBengaluruCoordinates(request);
    Map<String, Object> auth = auth(request.getContext().getAuth());
    ReportComplaintRequestDTO.Action action = request.getContext().getAction();
    // The complaint after the ones stored: an issue reported before gets a new key
    String key =
        idempotencyKey(issueId, govPortalRepository.findByIssueEntityId(issueId).size() + 1);
    Map<String, Object> input = reportInput(action.getData());

    WriteResult result;
    try {
      result = write(input, auth, key, false);
    } catch (Scraper0Exception e) {
      if (!Boolean.TRUE.equals(action.getForce()) || !isOutcomeUnknown(e)) {
        throw toDownstream(e);
      }
      // Only now: scraper0 still says "outcome unknown" for this key, so a complaint that went
      // through is never filed twice.
      log.warn(
          "Filing the complaint for issue {} again (key {}): the operator found nothing filed",
          issueId,
          key);
      try {
        result = write(input, auth, key, true);
      } catch (Scraper0Exception retried) {
        throw toDownstream(retried);
      }
    }

    if (!result.succeeded()) {
      log.info("Complaint for issue {} still running (job {})", issueId, result.jobId());
      throw new DownstreamServiceException(
          HttpStatus.SERVICE_UNAVAILABLE, "PORTAL_PENDING", MSG_RUNNING);
    }

    Long trackingId = trackingId(result.output());
    if (trackingId == null) {
      throw new DownstreamServiceException(
          HttpStatus.BAD_GATEWAY,
          "DOWNSTREAM_ERROR",
          "Portal complaint API returned invalid response: missing tracking_id");
    }
    if (result.replayed()) {
      log.info("Complaint for issue {} was already filed: tracking id {}", issueId, trackingId);
    }

    persistPortalIssue(
        issueId, adminUserId, resolvePortal(request.getContext().getPortal()), trackingId);

    return ReportComplaintResponseDTO.builder().trackingId(trackingId).build();
  }

  /**
   * Stores a complaint that was filed by hand on the portal (not through this API) against an
   * issue. Nothing is sent to the portal: the tracking job reads its status like any other. Linking
   * a complaint the issue already has changes nothing.
   */
  public ReportComplaintResponseDTO linkComplaint(
      Long issueId, Long adminUserId, LinkComplaintRequestDTO request) {
    if (issueId == null) {
      throw new IllegalArgumentException("Query parameter issue_id is required");
    }
    if (adminUserId == null) {
      throw new IllegalArgumentException("Authenticated admin user is required");
    }
    Long trackingId = Long.parseLong(request.getTrackingId().trim());
    persistPortalIssue(issueId, adminUserId, resolvePortal(request.getPortal()), trackingId);
    log.info("Admin {} linked complaint {} to issue {}", adminUserId, trackingId, issueId);
    return ReportComplaintResponseDTO.builder().trackingId(trackingId).build();
  }

  private WriteResult write(
      Map<String, Object> input, Map<String, Object> auth, String key, boolean force) {
    return scraper0Client.write(SITE_ID, REPORT_ACTION, input, auth, key, force, REPORT_TIMEOUT_S);
  }

  private static boolean isOutcomeUnknown(Scraper0Exception e) {
    return Scraper0Exception.OUTCOME_UNKNOWN.equals(e.getCode()) || e.getHttpStatus() == 409;
  }

  private static Map<String, Object> reportInput(ReportComplaintRequestDTO.Data data) {
    Map<String, Object> input = new LinkedHashMap<>();
    input.put("category", BbmpCategories.portalLabel(data.getCategory()));
    input.put("sub_category", BbmpCategories.portalLabel(data.getSubCategory()));
    putIfPresent(input, "description", portalDescription(data.getDescription()));
    putIfPresent(input, "media_url", data.getMediaUrl());
    putIfPresent(input, "latitude", data.getLatitude());
    putIfPresent(input, "longitude", data.getLongitude());
    return input;
  }

  /**
   * The description as the portal accepts it: letters and spaces only. Anything else (digits,
   * punctuation, line breaks) makes it show "Special Characters/Numbers Are Not Allowed", whose
   * alert then blocks the rest of the form. Null when nothing is left.
   */
  public static String portalDescription(String description) {
    if (description == null) {
      return null;
    }
    String cleaned = description.replaceAll("[^A-Za-z ]+", " ").replaceAll(" {2,}", " ").trim();
    return cleaned.isEmpty() ? null : cleaned;
  }

  /**
   * The login sent to the portal: the request's when it has one, else the stored one. Half a login
   * (only a username or only a password) is refused rather than mixed with the stored one.
   */
  private Map<String, Object> auth(ReportComplaintRequestDTO.Auth requested) {
    boolean hasUsername = requested != null && isNotBlank(requested.getUsername());
    boolean hasPassword = requested != null && isNotBlank(requested.getPassword());
    if (hasUsername != hasPassword) {
      throw new IllegalArgumentException(MSG_HALF_LOGIN);
    }
    String username;
    String password;
    if (hasUsername) {
      username = requested.getUsername().trim();
      password = requested.getPassword();
    } else if (storedLogin.isConfigured()) {
      username = storedLogin.getUsername().trim();
      password = storedLogin.getPassword();
    } else {
      throw new DownstreamServiceException(
          HttpStatus.INTERNAL_SERVER_ERROR, "CONFIGURATION", MSG_NO_LOGIN);
    }
    Map<String, Object> map = new LinkedHashMap<>();
    map.put("username", username);
    map.put("password", password);
    return map;
  }

  private static boolean isNotBlank(String value) {
    return value != null && !value.isBlank();
  }

  private static void putIfPresent(Map<String, Object> map, String key, String value) {
    if (value != null) {
      map.put(key, value);
    }
  }

  private static Long trackingId(JsonNode output) {
    JsonNode id = output == null ? null : output.get("tracking_id");
    if (id == null || id.isNull()) {
      return null;
    }
    if (id.canConvertToLong()) {
      return id.asLong();
    }
    try {
      return Long.parseLong(id.asText().trim());
    } catch (NumberFormatException e) {
      return null;
    }
  }

  private static DownstreamServiceException toDownstream(Scraper0Exception e) {
    if (isOutcomeUnknown(e)) {
      return new DownstreamServiceException(
          HttpStatus.CONFLICT, "OUTCOME_UNKNOWN", MSG_OUTCOME_UNKNOWN + scraper0Detail(e));
    }
    if (e.getHttpStatus() == 422) {
      return new DownstreamServiceException(
          HttpStatus.UNPROCESSABLE_ENTITY, "PORTAL_ERROR", e.getMessage());
    }
    if (Scraper0Exception.TIMEOUT.equals(e.getCode())) {
      // The write may have reached the portal; retrying returns the stored outcome.
      return new DownstreamServiceException(
          HttpStatus.GATEWAY_TIMEOUT, "PORTAL_TIMEOUT", MSG_RUNNING);
    }
    return new DownstreamServiceException(HttpStatus.BAD_GATEWAY, "DOWNSTREAM_ERROR", e.describe());
  }

  /**
   * What scraper0 said about an unknown outcome (the step that failed, and what the page showed),
   * without its advice to API callers.
   */
  private static String scraper0Detail(Scraper0Exception e) {
    String message = e.getMessage();
    if (message == null || message.isBlank()) {
      return "";
    }
    String detail =
        message.replaceFirst("\\s*\u2014\\s*check the site; retry only with.*$", "").trim();
    return detail.isEmpty() ? "" : ". scraper0: " + detail;
  }

  private void validateType(String type) {
    if (type == null || !SUPPORTED_TYPE.equalsIgnoreCase(type)) {
      throw new IllegalArgumentException(
          "Unsupported portal type '" + type + "'. Supported value: " + SUPPORTED_TYPE);
    }
  }

  @Transactional
  private void persistPortalIssue(
      Long issueId, Long adminUserId, PortalEnum portal, Long trackingId) {
    userRepository
        .findById(adminUserId)
        .orElseThrow(() -> new IllegalArgumentException("Admin user not found: " + adminUserId));

    IssueEntity issue =
        issueRepository
            .findById(issueId)
            .orElseThrow(() -> new IllegalArgumentException("Issue not found: " + issueId));

    // A replayed write (same idempotency key) returns the tracking id stored the first time.
    String tracking = String.valueOf(trackingId);
    boolean alreadyStored =
        govPortalRepository.findByIssueEntityId(issueId).stream()
            .anyMatch(existing -> tracking.equals(existing.getTrackingId()));
    if (alreadyStored) {
      return;
    }

    GovPortalEntity portalIssue =
        GovPortalEntity.builder()
            .issueEntity(issue)
            .trackingId(tracking)
            .portal(portal)
            .url(resolvePortalUrl())
            .status(INITIAL_PORTAL_STATUS)
            .build();

    govPortalRepository.save(portalIssue);
  }

  private PortalEnum resolvePortal(String portal) {
    if (portal == null || portal.isBlank()) {
      throw new IllegalArgumentException("Unsupported portal: " + portal);
    }

    for (PortalEnum portalEnum : PortalEnum.values()) {
      if (portalEnum.name().equalsIgnoreCase(portal)) {
        return portalEnum;
      }
    }

    throw new IllegalArgumentException("Unsupported portal: " + portal);
  }

  private String resolvePortalUrl() {
    return PORTAL_URL;
  }

  private void validateBengaluruCoordinates(ReportComplaintRequestDTO request) {
    if (request == null
        || request.getContext() == null
        || request.getContext().getAction() == null
        || request.getContext().getAction().getData() == null) {
      throw new IllegalArgumentException(
          "Missing latitude or longitude in request context action data");
    }

    String latitudeRaw = request.getContext().getAction().getData().getLatitude();
    String longitudeRaw = request.getContext().getAction().getData().getLongitude();

    if (latitudeRaw == null || longitudeRaw == null) {
      throw new IllegalArgumentException(
          "Missing latitude or longitude in request context action data");
    }

    final double latitude;
    final double longitude;
    try {
      latitude = Double.parseDouble(latitudeRaw.trim());
      longitude = Double.parseDouble(longitudeRaw.trim());
    } catch (NumberFormatException ex) {
      throw new IllegalArgumentException(
          "Invalid latitude or longitude format in request context action data");
    }

    Point point = LocationUtil.createPoint(latitude, longitude);
    Locality bengaluruLocality = localityRepository.findByHashtag(BENGALURU_HASHTAG).orElse(null);
    if (bengaluruLocality != null
        && bengaluruLocality.getGeoBoundary() != null
        && bengaluruLocality.getGeoBoundary().covers(point)) {
      return;
    }

    Locality locality =
        localityRepository
            .findContainingLocality(latitude, longitude)
            .or(() -> localityRepository.findNearestLocality(latitude, longitude))
            .orElse(null);

    if (locality == null || locality.getName() == null) {
      throw new IllegalArgumentException(
          "Locality is not Bengaluru and given locality is not added to report_issue scraper");
    }

    String normalized = locality.getName().trim().toLowerCase();
    if (!normalized.contains("bengaluru")) {
      throw new IllegalArgumentException(
          "Locality is not Bengaluru and given locality is not added to report_issue scraper");
    }
  }
}
