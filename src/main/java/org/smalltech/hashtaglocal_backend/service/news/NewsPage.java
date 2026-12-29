package org.smalltech.hashtaglocal_backend.service.news;

import java.time.LocalDate;

/**
 * A page that a news search found.
 *
 * @param url as {@link NewsLinks#clean} gives it
 * @param text the page's text, or only a short extract when {@code fullText} is false
 * @param publishedOn null when the search does not know it
 */
record NewsPage(String url, String title, String text, boolean fullText, LocalDate publishedOn) {}
