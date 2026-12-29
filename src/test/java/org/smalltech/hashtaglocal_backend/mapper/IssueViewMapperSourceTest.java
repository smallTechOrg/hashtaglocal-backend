package org.smalltech.hashtaglocal_backend.mapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.smalltech.hashtaglocal_backend.entity.IssueActionEntity;
import org.smalltech.hashtaglocal_backend.entity.IssueEntity;
import org.smalltech.hashtaglocal_backend.entity.MediaEntity;
import org.smalltech.hashtaglocal_backend.entity.UserEntity;
import org.smalltech.hashtaglocal_backend.model.Issue;
import org.smalltech.hashtaglocal_backend.model.IssueActionModel;
import org.smalltech.hashtaglocal_backend.model.IssueImportSource;
import org.smalltech.hashtaglocal_backend.model.IssueStatusModel;
import org.smalltech.hashtaglocal_backend.model.IssueTypeModel;
import org.smalltech.hashtaglocal_backend.model.MediaTypeModel;
import org.smalltech.hashtaglocal_backend.repository.GovPortalRepository;
import org.smalltech.hashtaglocal_backend.repository.IssueActionRepository;
import org.smalltech.hashtaglocal_backend.service.GCSService;

/** Imported issues credit their platform, not a made-up "admin" reporter. */
class IssueViewMapperSourceTest {

  private final GovPortalRepository govPortals = mock(GovPortalRepository.class);
  private final IssueActionRepository actions = mock(IssueActionRepository.class);
  private final GCSService gcs = mock(GCSService.class);
  private final IssueViewMapper mapper = new IssueViewMapper(govPortals, actions, gcs);

  @BeforeEach
  void setUp() {
    when(govPortals.findByIssueEntityId(any())).thenReturn(List.of());
    when(gcs.generateOptimisedUrl(any())).thenReturn("https://photo");
    when(gcs.generateThumbnailUrl(any())).thenReturn("https://thumb");
  }

  @Test
  void anImportedIssueCreditsItsPlatformWithItsLinkAndLicence() {
    IssueEntity entity = issue(IssueImportSource.TYG, null);
    withPhotoBy(entity, null);

    Issue issue = mapper.map(entity).getIssue();

    assertEquals("TYG", issue.getSource());
    assertNotNull(issue.getSourceAttribution());
    assertEquals("Track Your Garbage", issue.getSourceAttribution().getName());
    assertEquals("https://trackyourgarbage.com/open-data/", issue.getSourceAttribution().getUrl());
    assertEquals("CC BY 4.0", issue.getSourceAttribution().getLicence());
    assertEquals(
        "https://creativecommons.org/licenses/by/4.0/",
        issue.getSourceAttribution().getLicenceUrl());

    assertNotNull(issue.getUser(), "the user object stays for released app versions");
    assertNull(issue.getUser().getUsername(), "no made-up admin reporter");
    assertNull(issue.getUser().getProfilePhoto());
    assertNull(issue.getMediaUrls().get(0).getUsername(), "the photo isn't credited to admin");
  }

  @Test
  void aBbmpIssueHasNoLicence() {
    Issue issue = mapper.map(issue(IssueImportSource.BBMP, null)).getIssue();

    assertEquals("BBMP Sahaaya", issue.getSourceAttribution().getName());
    assertNull(issue.getSourceAttribution().getLicence());
    assertNull(issue.getSourceAttribution().getLicenceUrl());
  }

  @Test
  void ourOwnIssuesHaveNoCreditAndKeepTheirReporter() {
    UserEntity reporter = new UserEntity();
    reporter.setId(7L);
    reporter.setUsername("asha");
    IssueEntity entity = issue(null, reporter);
    withPhotoBy(entity, reporter);

    Issue issue = mapper.map(entity).getIssue();

    assertNull(issue.getSource());
    assertNull(issue.getSourceAttribution());
    assertEquals("asha", issue.getUser().getUsername());
    assertEquals("asha", issue.getMediaUrls().get(0).getUsername());
  }

  @Test
  void anOldIssueWithNoUserStillShowsAdmin() {
    Issue issue = mapper.map(issue(null, null)).getIssue();

    assertEquals("admin", issue.getUser().getUsername());
    assertNull(issue.getSourceAttribution());
  }

  private IssueEntity issue(IssueImportSource source, UserEntity user) {
    IssueEntity entity = new IssueEntity();
    entity.setId(1L);
    entity.setType(IssueTypeModel.WASTE);
    entity.setStatus(IssueStatusModel.OPEN);
    entity.setCreatedAt(LocalDateTime.now());
    entity.setSource(source);
    entity.setUserEntity(user);
    when(actions.findByIssueWithMediaAndApprovalStatusIn(any(), anyList())).thenReturn(List.of());
    return entity;
  }

  private void withPhotoBy(IssueEntity entity, UserEntity user) {
    MediaEntity media =
        MediaEntity.builder()
            .type(MediaTypeModel.PHOTO)
            .url("issues/TYG/1")
            .createdAt(LocalDateTime.now())
            .build();
    IssueActionEntity report =
        IssueActionEntity.builder()
            .issueEntity(entity)
            .userEntity(user)
            .action(IssueActionModel.REPORT)
            .media(media)
            .build();
    when(actions.findByIssueWithMediaAndApprovalStatusIn(any(), anyList()))
        .thenReturn(List.of(report));
  }
}
