package org.smalltech.hashtaglocal_backend.service;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.smalltech.hashtaglocal_backend.repository.UserAuthProviderRepository;
import org.springframework.stereotype.Service;

/** Who can get the #local newsletter, as the file that mail0's list import reads. */
@Service
@RequiredArgsConstructor
public class NewsletterExportService {

  /** Plain ASCII addresses only: none can break the file, or be a formula in a spreadsheet. */
  private static final Pattern ADDRESS =
      Pattern.compile("[a-z0-9_][a-z0-9._%+'-]*@[a-z0-9.-]+\\.[a-z]{2,}");

  /** Apple forwards mail to these only from senders registered with it; the rest bounces. */
  private static final String APPLE_RELAY = "@privaterelay.appleid.com";

  private final UserAuthProviderRepository providers;

  /** Each address once, in lower case, oldest account first. */
  public List<String> emails() {
    return providers.findEmailsOfUsersWhoStay().stream()
        .map(email -> email.strip().toLowerCase(Locale.ROOT))
        .filter(email -> ADDRESS.matcher(email).matches() && !email.endsWith(APPLE_RELAY))
        .distinct()
        .toList();
  }
}
