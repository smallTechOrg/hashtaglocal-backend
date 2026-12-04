package org.smalltech.hashtaglocal_backend.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import lombok.Builder;
import lombok.Value;
import lombok.extern.jackson.Jacksonized;

@Value
@Builder
@Jacksonized
public class ReportComplaintRequestDTO {

  @NotBlank(message = "source is required")
  String source;

  @Valid
  @NotNull(message = "context is required")
  Context context;

  @AssertTrue(message = "source must be GOV_PORTAL_ISSUE or GOV_ISSUE_PORTAL")
  private boolean isSourceValid() {
    if (source == null) {
      return false;
    }
    return "GOV_PORTAL_ISSUE".equals(source) || "GOV_ISSUE_PORTAL".equals(source);
  }

  @Value
  @Builder
  @Jacksonized
  public static class Context {
    @NotBlank(message = "context.portal is required")
    String portal;

    @Valid
    @NotNull(message = "context.action is required")
    Action action;

    /** The portal login; null (or both fields blank) to use the one stored on the server. */
    Auth auth;
  }

  @Value
  @Builder
  @Jacksonized
  public static class Action {
    @NotBlank(message = "context.action.type is required")
    String type;

    @Valid
    @NotNull(message = "context.action.data is required")
    Data data;

    /**
     * File another complaint for an issue that already has one (for example, the portal has left it
     * open for months). Without it, an issue that already has a complaint is refused.
     */
    Boolean rereport;

    /**
     * With {@code rereport}: how many complaints the operator saw on the issue. When more are
     * stored by now (someone, or a lost response, already filed one), the request is refused
     * instead of filing yet another. Null uses the stored count.
     */
    @PositiveOrZero(message = "context.action.existing_complaints must be 0 or more")
    Integer existingComplaints;

    /**
     * The operator checked the portal after an "outcome unknown" answer and nothing was filed: file
     * it again. Used only while scraper0 still reports that outcome as unknown, so it never files a
     * complaint that went through a second time.
     */
    Boolean force;

    @AssertTrue(message = "context.action.type must be REPORT_ISSUE")
    private boolean isActionTypeValid() {
      return "REPORT_ISSUE".equals(type);
    }
  }

  @Value
  @Builder
  @Jacksonized
  public static class Data {
    @NotBlank(message = "context.action.data.category is required")
    String category;

    @NotBlank(message = "context.action.data.sub_category is required")
    String subCategory;

    String description;
    String mediaUrl;
    String latitude;
    String longitude;
  }

  @Value
  @Builder
  @Jacksonized
  public static class Auth {
    String username;

    String password;
  }
}
