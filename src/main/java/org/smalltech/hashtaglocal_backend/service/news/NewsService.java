package org.smalltech.hashtaglocal_backend.service.news;

import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.smalltech.hashtaglocal_backend.config.TimeConstants;
import org.smalltech.hashtaglocal_backend.entity.NewsChannelEntity;
import org.smalltech.hashtaglocal_backend.entity.NewsSourceEntity;
import org.smalltech.hashtaglocal_backend.entity.NewsStoryEntity;
import org.smalltech.hashtaglocal_backend.model.enums.NewsStatus;
import org.smalltech.hashtaglocal_backend.model.enums.NewsVerdict;
import org.smalltech.hashtaglocal_backend.model.request.NewsAdminInput;
import org.smalltech.hashtaglocal_backend.model.response.NewsAdminData;
import org.smalltech.hashtaglocal_backend.model.response.NewsListResponseData;
import org.smalltech.hashtaglocal_backend.repository.LocalityRepository;
import org.smalltech.hashtaglocal_backend.repository.NewsChannelRepository;
import org.smalltech.hashtaglocal_backend.repository.NewsSourceRepository;
import org.smalltech.hashtaglocal_backend.repository.NewsStoryRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The public news list, and Ops' review of the stories. See NEWS_DESIGN.md. */
@Service
public class NewsService {

  private static final String INDIA = "#india";
  private static final int MAX_PAGE_SIZE = 100;

  /** Starts the note of a story that was public: it may have been right and just ended early. */
  static final String TAKEN_DOWN = "Taken down";

  private static final int MAX_NOTE = 500;

  private final NewsStoryRepository stories;
  private final NewsSourceRepository sources;
  private final NewsChannelRepository channels;
  private final LocalityRepository localities;
  private final Clock clock;

  @Autowired
  public NewsService(
      NewsStoryRepository stories,
      NewsSourceRepository sources,
      NewsChannelRepository channels,
      LocalityRepository localities) {
    this(stories, sources, channels, localities, Clock.system(TimeConstants.APP_ZONE));
  }

  NewsService(
      NewsStoryRepository stories,
      NewsSourceRepository sources,
      NewsChannelRepository channels,
      LocalityRepository localities,
      Clock clock) {
    this.stories = stories;
    this.sources = sources;
    this.channels = channels;
    this.localities = localities;
    this.clock = clock;
  }

  // ---------------------------------------------------------------------------
  // The app
  // ---------------------------------------------------------------------------

  /**
   * The approved stories that have not expired, newest first.
   *
   * @param hashtag only stories filed under exactly this hashtag (with or without '#', any case);
   *     blank or {@code india} for every place
   */
  @Transactional(readOnly = true)
  public List<NewsListResponseData.Story> publicStories(String hashtag) {
    String wanted = normaliseHashtag(hashtag);
    boolean everywhere = wanted == null || wanted.equals(INDIA);
    List<NewsStoryEntity> approved =
        stories.findPublic(everywhere ? null : wanted, LocalDate.now(clock));
    Map<Long, List<NewsStoryEntity>> others = otherPages(approved);
    return approved.stream()
        .map(s -> publicStory(s, others.getOrDefault(s.getId(), List.of())))
        .filter(s -> !s.sources().isEmpty())
        .toList();
  }

  private static NewsListResponseData.Story publicStory(
      NewsStoryEntity s, List<NewsStoryEntity> others) {
    // Only pages that passed every check, and that Ops saw next to the story when approving it.
    Stream<NewsStoryEntity> sure =
        others.stream()
            .filter(other -> other.getVerdict() == NewsVerdict.KEEP)
            .filter(other -> other.getCreatedAt().isBefore(s.getReviewedAt()));
    return new NewsListResponseData.Story(
        s.getId(),
        s.getHeadline(),
        s.getSummary(),
        s.getCategory(),
        s.getPlace(),
        s.getStartsOn(),
        s.getEndsOn(),
        s.getPublishedOn(),
        Stream.of(s.getHashtag(), INDIA).distinct().toList(),
        toSources(
            Stream.concat(Stream.of(s), sure).filter(page -> page.getSource().isShowInApp())));
  }

  /** One entry per source, in order. */
  private static List<NewsListResponseData.Source> toSources(Stream<NewsStoryEntity> pages) {
    Map<Long, NewsListResponseData.Source> bySource = new LinkedHashMap<>();
    pages.forEach(
        page ->
            bySource.putIfAbsent(
                page.getSource().getId(),
                new NewsListResponseData.Source(page.getSource().getName(), page.getUrl())));
    return List.copyOf(bySource.values());
  }

  /** The duplicates of each story, by story id. */
  private Map<Long, List<NewsStoryEntity>> otherPages(Collection<NewsStoryEntity> of) {
    return of.isEmpty()
        ? Map.of()
        : stories
            .findAllByDuplicateOfIdInOrderByIdAsc(of.stream().map(NewsStoryEntity::getId).toList())
            .stream()
            .collect(Collectors.groupingBy(NewsStoryEntity::getDuplicateOfId));
  }

  // ---------------------------------------------------------------------------
  // Ops
  // ---------------------------------------------------------------------------

  /** Stories with this status, newest first; for {@code PENDING}, those Ops should look at. */
  @Transactional(readOnly = true)
  public NewsAdminData.StoryPage list(NewsStatus status, int page, int size) {
    PageRequest request =
        PageRequest.of(
            Math.max(page, 0),
            Math.clamp(size, 1, MAX_PAGE_SIZE),
            Sort.by(Sort.Direction.DESC, "createdAt", "id"));
    Page<NewsStoryEntity> found =
        status == NewsStatus.PENDING
            ? stories.findWaiting(LocalDate.now(clock), request)
            : stories.findAllByStatus(status, request);
    return new NewsAdminData.StoryPage(toAdmin(found.getContent()), found.getTotalElements());
  }

  /** Adds a story the search missed. Ops wrote it, so it is public at once. */
  @Transactional
  public NewsAdminData.Story add(NewsAdminInput.Story input, Long adminId) {
    String url =
        NewsLinks.clean(input.url())
            .orElseThrow(() -> new NewsException(HttpStatus.BAD_REQUEST, "The link is not valid"));
    NewsStoryEntity story = new NewsStoryEntity();
    apply(story, input);
    requireComplete(story);
    NewsChannelEntity channel =
        channels
            .findByHashtag(story.getHashtag())
            .orElseThrow(
                () ->
                    new NewsException(
                        HttpStatus.BAD_REQUEST, "There is no news for " + story.getHashtag()));
    if (stories.existsByChannelIdAndUrl(channel.getId(), url)) {
      throw new NewsException(
          HttpStatus.CONFLICT, "This page was read before; look for it in the other lists");
    }
    String key = NewsLinks.sourceKey(url);
    story.setChannelId(channel.getId());
    story.setUrl(url);
    story.setCreatedAt(clock.instant());
    story.setSource(
        sources
            .findByKey(key)
            .orElseGet(
                () ->
                    sources.save(
                        NewsSourceEntity.builder()
                            .key(key)
                            .name(NewsLinks.sourceName(key))
                            .build())));
    return review(story, NewsStatus.APPROVED, null, adminId);
  }

  @Transactional
  public NewsAdminData.Story edit(Long id, NewsAdminInput.Story input) {
    NewsStoryEntity story = find(id);
    String hashtag = normaliseHashtag(input.hashtag());
    if (hashtag != null && !hashtag.equals(story.getHashtag()) && !isPlace(hashtag)) {
      throw new NewsException(
          HttpStatus.BAD_REQUEST, "No place in the app has the hashtag " + hashtag);
    }
    apply(story, input);
    if (story.getStatus() == NewsStatus.DROPPED) {
      story.setChecks(null); // or the next run may read the page again and undo the edit
    }
    return toAdmin(stories.save(story));
  }

  /** Makes a story public, from any status. Every other version of it leaves the app. */
  @Transactional
  public NewsAdminData.Story approve(Long id, Long adminId) {
    NewsStoryEntity story = find(id);
    requireComplete(story);
    leaveWhenApproved(story).forEach(version -> version.setStatus(NewsStatus.REPLACED));
    story.setDuplicateOfId(null);
    return review(story, NewsStatus.APPROVED, null, adminId);
  }

  /**
   * Keeps a story out of the app, or takes it out. When that leaves no version of it public or
   * waiting, the one that was public last (else the newest) waits for Ops again. Versions whose
   * last day has passed do not count: nobody sees them.
   */
  @Transactional
  public NewsAdminData.Story reject(Long id, String note, Long adminId) {
    NewsStoryEntity story = find(id);
    String why = blankToNull(note);
    if (wasPublic(story)) {
      why = why == null ? TAKEN_DOWN : TAKEN_DOWN + ": " + why;
      why = why.substring(0, Math.min(why.length(), MAX_NOTE));
    }
    story.setStatus(NewsStatus.REJECTED);
    LocalDate today = LocalDate.now(clock);
    List<NewsStoryEntity> versions =
        allVersions(story).stream()
            .filter(
                version ->
                    version.getStatus() == NewsStatus.APPROVED
                        || !version.getShowUntil().isBefore(today))
            .toList();
    if (versions.stream().noneMatch(NewsService::isPublicOrWaiting)) {
      versions.stream()
          .filter(version -> version.getStatus() == NewsStatus.REPLACED)
          .max(
              Comparator.comparing(
                      NewsStoryEntity::getReviewedAt,
                      Comparator.nullsFirst(Comparator.naturalOrder()))
                  .thenComparing(NewsStoryEntity::getId))
          .ifPresent(version -> version.setStatus(NewsStatus.PENDING));
    }
    return review(story, NewsStatus.REJECTED, why, adminId);
  }

  /** A waiting story was reviewed before only if it was public and an update replaced it. */
  private static boolean wasPublic(NewsStoryEntity story) {
    return story.getStatus() == NewsStatus.APPROVED
        || (story.getStatus() == NewsStatus.PENDING && story.getReviewedAt() != null)
        || isTakenDown(story);
  }

  /** True for a rejected story that was public before. */
  static boolean isTakenDown(NewsStoryEntity story) {
    String note = story.getReviewNote();
    return story.getStatus() == NewsStatus.REJECTED
        && note != null
        && (note.equals(TAKEN_DOWN) || note.startsWith(TAKEN_DOWN + ": "));
  }

  private static boolean isPublicOrWaiting(NewsStoryEntity story) {
    return story.getStatus() == NewsStatus.APPROVED || story.getStatus() == NewsStatus.PENDING;
  }

  /** What a story updates, and what that one updated, latest first. */
  private List<NewsStoryEntity> earlierVersions(NewsStoryEntity story) {
    List<NewsStoryEntity> earlier = new ArrayList<>();
    Long id = story.getReplacesId();
    while (id != null) {
      NewsStoryEntity version = stories.findById(id).orElseThrow();
      earlier.add(version);
      id = version.getReplacesId();
    }
    return earlier;
  }

  /** The first version of a story and everything that updated it, this one included. */
  private List<NewsStoryEntity> allVersions(NewsStoryEntity story) {
    List<NewsStoryEntity> earlier = earlierVersions(story);
    List<NewsStoryEntity> all = new ArrayList<>();
    List<NewsStoryEntity> next = List.of(earlier.isEmpty() ? story : earlier.getLast());
    while (!next.isEmpty()) {
      all.addAll(next);
      next = stories.findAllByReplacesIdIn(next.stream().map(NewsStoryEntity::getId).toList());
    }
    return all;
  }

  /**
   * What leaves when {@code story} is approved: the public version and the waiting ones before it.
   */
  private Stream<NewsStoryEntity> leaveWhenApproved(NewsStoryEntity story) {
    List<NewsStoryEntity> earlier = earlierVersions(story);
    return allVersions(story).stream()
        .filter(version -> version != story)
        .filter(
            version ->
                version.getStatus() == NewsStatus.APPROVED
                    || (version.getStatus() == NewsStatus.PENDING && earlier.contains(version)));
  }

  private void requireComplete(NewsStoryEntity story) {
    if (story.getHeadline().isBlank() || story.getSummary().isBlank()) {
      throw new NewsException(HttpStatus.CONFLICT, "Edit it first: write a headline and summary");
    }
    if (story.getHashtag().isBlank()) {
      throw new NewsException(HttpStatus.CONFLICT, "Edit it first: say which hashtag it is about");
    }
    if (story.getShowUntil().isBefore(LocalDate.now(clock))) {
      throw new NewsException(
          HttpStatus.CONFLICT, "Its last day has passed; change the dates before approving it");
    }
  }

  private NewsAdminData.Story review(
      NewsStoryEntity story, NewsStatus status, String note, Long adminId) {
    story.setStatus(status);
    story.setReviewNote(note);
    story.setReviewedAt(clock.instant());
    story.setReviewedBy(adminId);
    return toAdmin(stories.save(story));
  }

  private NewsStoryEntity find(Long id) {
    NewsStoryEntity story =
        stories
            .findById(id)
            .orElseThrow(() -> new NewsException(HttpStatus.NOT_FOUND, "Story not found: " + id));
    if (story.getStatus() == NewsStatus.REPLACED) {
      throw new NewsException(HttpStatus.CONFLICT, "A newer version replaced this story");
    }
    return story;
  }

  private boolean isPlace(String hashtag) {
    return channels.findByHashtag(hashtag).isPresent()
        || localities.findByHashtagFlexible(hashtag).isPresent();
  }

  private void apply(NewsStoryEntity story, NewsAdminInput.Story input) {
    if (input.startsOn() != null
        && input.endsOn() != null
        && input.endsOn().isBefore(input.startsOn())) {
      throw new NewsException(HttpStatus.BAD_REQUEST, "It ends before it starts");
    }
    if (input.startsOn() != null
        && input.showUntil() != null
        && input.showUntil().isBefore(input.startsOn())) {
      throw new NewsException(HttpStatus.BAD_REQUEST, "It would leave the app before it starts");
    }
    String hashtag = normaliseHashtag(input.hashtag());
    if (hashtag == null) {
      throw new NewsException(HttpStatus.BAD_REQUEST, "The hashtag is empty");
    }
    story.setHeadline(input.headline().trim());
    story.setSummary(input.summary().trim());
    story.setCategory(input.category());
    story.setHashtag(hashtag);
    story.setPlace(blankToNull(input.place()));
    story.setStartsOn(input.startsOn());
    story.setEndsOn(input.endsOn());
    story.setShowUntil(
        input.showUntil() != null
            ? input.showUntil()
            : NewsImportService.showUntil(input.startsOn(), input.endsOn(), LocalDate.now(clock)));
  }

  private NewsAdminData.Story toAdmin(NewsStoryEntity story) {
    return toAdmin(List.of(story)).getFirst();
  }

  private List<NewsAdminData.Story> toAdmin(List<NewsStoryEntity> list) {
    Map<Long, List<NewsStoryEntity>> others = otherPages(list);
    return list.stream()
        .map(
            s ->
                NewsAdminData.Story.from(
                    s,
                    toSources(others.getOrDefault(s.getId(), List.of()).stream()),
                    oldVersion(s)))
        .toList();
  }

  /** The version Ops sees next to this one: the public one, else the latest that waits; or null. */
  private NewsStoryEntity oldVersion(NewsStoryEntity story) {
    return leaveWhenApproved(story)
        .max(
            Comparator.comparing(
                    (NewsStoryEntity version) -> version.getStatus() == NewsStatus.APPROVED)
                .thenComparing(NewsStoryEntity::getId))
        .orElse(null);
  }

  /** "Bengaluru", "#bengaluru " and "#BENGALURU" all become {@code #bengaluru}; blank is null. */
  static String normaliseHashtag(String hashtag) {
    String word =
        hashtag == null ? "" : hashtag.trim().replaceFirst("^#+", "").toLowerCase(Locale.ROOT);
    return word.isEmpty() ? null : "#" + word;
  }

  private static String blankToNull(String text) {
    return text == null || text.isBlank() ? null : text.trim();
  }
}
