package org.smalltech.hashtaglocal_backend.event;

/**
 * Fired when somebody signs up with an address that Google or Apple has verified, so they get a
 * welcome email.
 */
public record UserSignedUpEvent(Long userId, String email) {}
