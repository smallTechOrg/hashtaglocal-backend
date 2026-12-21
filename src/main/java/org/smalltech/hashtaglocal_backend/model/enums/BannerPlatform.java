package org.smalltech.hashtaglocal_backend.model.enums;

/** Which phones see a banner. */
public enum BannerPlatform {
  ALL,
  ANDROID,
  IOS;

  /**
   * Reads a platform given as text, in any case ("android", "IOS", " All "); null or blank gives
   * null.
   *
   * @throws IllegalArgumentException when the text is not ALL, ANDROID or IOS
   */
  public static BannerPlatform parse(String platform) {
    if (platform == null || platform.isBlank()) {
      return null;
    }
    for (BannerPlatform p : values()) {
      if (p.name().equalsIgnoreCase(platform.trim())) {
        return p;
      }
    }
    throw new IllegalArgumentException("platform must be ALL, ANDROID or IOS");
  }

  /** True when a phone on {@code platform} (android / ios, any case; null = unknown) sees it. */
  public boolean includes(String platform) {
    if (this == ALL) {
      return true;
    }
    return platform != null && name().equalsIgnoreCase(platform.trim());
  }
}
