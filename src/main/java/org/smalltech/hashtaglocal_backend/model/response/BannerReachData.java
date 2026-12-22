package org.smalltech.hashtaglocal_backend.model.response;

/**
 * How many users a banner would reach, from the app version and platform each user's phone last
 * reported (as on Ops Metrics). Users whose app never reported a version are counted only when the
 * banner has no version range. {@code latest_version} is the newest version any user is on.
 */
public record BannerReachData(long users, long totalUsers, String latestVersion) {}
