package org.smalltech.hashtaglocal_backend.model.enums;

/**
 * Where a locality takes complaints. Hibernate builds the platform check from these values when it
 * creates the table; adding one later needs a migration that rebuilds
 * complaint_channels_platform_check.
 */
public enum ComplaintPlatform {
  WHATSAPP,
  TWITTER,
  EMAIL
}
