package org.smalltech.hashtaglocal_backend.util;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import org.springframework.stereotype.Component;

// generates unique file names for uploaded media: UTC timestamp plus a random suffix, e.g.
// "2024-06-01-12-30-45-123-9f3a1c2b.jpg". The suffix matters: two uploads in the same millisecond
// (an event import storing images back to back, or concurrent user uploads) would otherwise get the
// same object name, and the second upload would overwrite the first object.
@Component
public class FileNamingPolicy {

  public String generate(String extension) {
    String timestamp =
        LocalDateTime.now(ZoneOffset.UTC)
            .format(DateTimeFormatter.ofPattern("yyyy-MM-dd-HH-mm-ss-SSS"));
    String suffix = java.util.UUID.randomUUID().toString().replace("-", "").substring(0, 8);
    return timestamp + "-" + suffix + "." + extension;
  }
}
