package org.smalltech.hashtaglocal_backend.model;

/** Which phones see a banner. */
public enum BannerPlatform {
  ALL,
  ANDROID,
  IOS;

  /** True when a phone on {@code platform} (android / ios, any case; null = unknown) sees it. */
  public boolean includes(String platform) {
    if (this == ALL) {
      return true;
    }
    return platform != null && name().equalsIgnoreCase(platform.trim());
  }
}
