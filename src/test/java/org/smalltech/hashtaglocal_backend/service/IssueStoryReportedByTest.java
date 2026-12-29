package org.smalltech.hashtaglocal_backend.service;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.smalltech.hashtaglocal_backend.model.Issue;
import org.smalltech.hashtaglocal_backend.model.IssueImportSource;
import org.smalltech.hashtaglocal_backend.model.SourceAttribution;
import org.smalltech.hashtaglocal_backend.model.User;

/** A story's REPORTED step names the platform for an imported issue, not "admin". */
class IssueStoryReportedByTest {

  @Test
  void anImportedIssueWasReportedOnItsPlatform() {
    Issue issue =
        Issue.builder()
            .user(User.builder().build())
            .source("TYG")
            .sourceAttribution(SourceAttribution.of(IssueImportSource.TYG))
            .build();

    assertEquals("Issue reported on Track Your Garbage", IssueStoryService.reportedBy(issue));
  }

  @Test
  void ourOwnIssueWasReportedByItsUser() {
    Issue issue = Issue.builder().user(User.builder().username("asha").build()).build();

    assertEquals("Issue reported by asha", IssueStoryService.reportedBy(issue));
  }
}
