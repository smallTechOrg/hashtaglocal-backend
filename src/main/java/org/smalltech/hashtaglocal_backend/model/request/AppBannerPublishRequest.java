package org.smalltech.hashtaglocal_backend.model.request;

/**
 * Body of {@code POST /admin/banners/{id}/publish}. When other banners are live or scheduled, Ops
 * asks the admin which goes first: {@code show_first} true puts this one ahead of them, false or
 * empty puts it after them.
 */
public record AppBannerPublishRequest(Boolean showFirst) {}
