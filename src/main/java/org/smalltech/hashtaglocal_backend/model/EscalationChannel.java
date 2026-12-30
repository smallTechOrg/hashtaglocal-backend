package org.smalltech.hashtaglocal_backend.model;

import org.smalltech.hashtaglocal_backend.model.enums.ComplaintPlatform;

/**
 * A place the app can send an issue to: the issue's city's WhatsApp number, X handle or email, at
 * most one per platform. Part of the issue detail response ({@code escalation_channels}).
 *
 * @param address WhatsApp: digits with the country code. X: the handle without '@'. Email: the
 *     address.
 */
public record EscalationChannel(
    Long id, ComplaintPlatform platform, String authority, String address) {}
