package org.smalltech.hashtaglocal_backend.model.enums;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class BannerPlatformTest {

  @Test
  void parseIgnoresCaseAndSpaces() {
    assertEquals(BannerPlatform.ANDROID, BannerPlatform.parse("android"));
    assertEquals(BannerPlatform.IOS, BannerPlatform.parse("iOS"));
    assertEquals(BannerPlatform.ALL, BannerPlatform.parse(" All "));
  }

  @Test
  void parseGivesNullForMissingOrBlank() {
    assertNull(BannerPlatform.parse(null));
    assertNull(BannerPlatform.parse("  "));
  }

  @Test
  void parseRejectsAnUnknownPlatform() {
    assertThrows(IllegalArgumentException.class, () -> BannerPlatform.parse("web"));
  }
}
