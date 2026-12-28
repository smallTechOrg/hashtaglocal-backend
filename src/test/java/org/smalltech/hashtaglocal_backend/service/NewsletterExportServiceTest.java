package org.smalltech.hashtaglocal_backend.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.smalltech.hashtaglocal_backend.repository.UserAuthProviderRepository;

class NewsletterExportServiceTest {

  private final UserAuthProviderRepository providers = mock(UserAuthProviderRepository.class);
  private final NewsletterExportService service = new NewsletterExportService(providers);

  @Test
  void eachPersonIsInTheFileOnce() {
    when(providers.findEmailsOfUsersWhoStay())
        .thenReturn(List.of("Asha@Example.com", "ravi+local@example.co.in", " asha@example.com"));

    assertEquals(List.of("asha@example.com", "ravi+local@example.co.in"), service.emails());
  }

  @Test
  void addressesThatCannotGetMailOrWouldBreakTheFileAreLeftOut() {
    when(providers.findEmailsOfUsersWhoStay())
        .thenReturn(
            List.of(
                "abc123@privaterelay.appleid.com",
                "",
                "no-at-sign",
                "a,b@example.com",
                "\"a\"@example.com",
                "=1+1@example.com",
                "two@example.com\nthree@example.com",
                "asha@example.com"));

    assertEquals(List.of("asha@example.com"), service.emails());
  }
}
