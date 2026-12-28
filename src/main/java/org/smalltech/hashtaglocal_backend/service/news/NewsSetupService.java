package org.smalltech.hashtaglocal_backend.service.news;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.smalltech.hashtaglocal_backend.entity.NewsChannelEntity;
import org.smalltech.hashtaglocal_backend.entity.NewsSearchEntity;
import org.smalltech.hashtaglocal_backend.entity.NewsSourceEntity;
import org.smalltech.hashtaglocal_backend.model.request.NewsAdminInput;
import org.smalltech.hashtaglocal_backend.model.response.NewsAdminData;
import org.smalltech.hashtaglocal_backend.repository.NewsChannelRepository;
import org.smalltech.hashtaglocal_backend.repository.NewsSearchRepository;
import org.smalltech.hashtaglocal_backend.repository.NewsSourceRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** What Ops can change about news: a channel's brief and searches, and the sources. */
@Service
@RequiredArgsConstructor
public class NewsSetupService {

  private final NewsChannelRepository channels;
  private final NewsSearchRepository searches;
  private final NewsSourceRepository sources;

  @Transactional(readOnly = true)
  public List<NewsAdminData.Channel> channels() {
    Map<Long, List<NewsSearchEntity>> byChannel =
        searches.findAllByOrderByIdAsc().stream()
            .collect(Collectors.groupingBy(NewsSearchEntity::getChannelId));
    return channels.findAllByOrderByIdAsc().stream()
        .map(c -> NewsAdminData.Channel.from(c, byChannel.getOrDefault(c.getId(), List.of())))
        .toList();
  }

  @Transactional
  public NewsAdminData.Channel updateChannel(Long id, NewsAdminInput.Channel input) {
    NewsChannelEntity channel = channels.findById(id).orElseThrow(() -> notFound("Channel", id));
    channel.setBrief(input.brief().trim());
    channel.setEnabled(input.enabled());
    List<NewsSearchEntity> own =
        searches.findAllByOrderByIdAsc().stream().filter(s -> s.getChannelId().equals(id)).toList();
    return NewsAdminData.Channel.from(channels.save(channel), own);
  }

  public NewsAdminData.Search addSearch(Long channelId, NewsAdminInput.Search input) {
    if (!channels.existsById(channelId)) {
      throw notFound("Channel", channelId);
    }
    return save(NewsSearchEntity.builder().channelId(channelId).build(), input);
  }

  public NewsAdminData.Search updateSearch(Long id, NewsAdminInput.Search input) {
    return save(searches.findById(id).orElseThrow(() -> notFound("Search", id)), input);
  }

  private NewsAdminData.Search save(NewsSearchEntity search, NewsAdminInput.Search input) {
    search.setQuery(input.query().trim());
    search.setSites(
        input.sites() == null || input.sites().isEmpty()
            ? null
            : input.sites().stream().map(String::trim).collect(Collectors.joining(",")));
    search.setPeriod(input.period());
    search.setEnabled(input.enabled());
    try {
      return NewsAdminData.Search.from(searches.saveAndFlush(search));
    } catch (DataIntegrityViolationException e) {
      throw new NewsException(HttpStatus.CONFLICT, "This channel already has that search");
    }
  }

  @Transactional
  public void deleteSearch(Long id) {
    searches.delete(searches.findById(id).orElseThrow(() -> notFound("Search", id)));
  }

  @Transactional(readOnly = true)
  public List<NewsAdminData.Source> sources() {
    return sources.findAllWithUse().stream()
        .map(use -> NewsAdminData.Source.from(use.source(), use.storyCount()))
        .toList();
  }

  @Transactional
  public void updateSource(Long id, NewsAdminInput.Source input) {
    NewsSourceEntity source = sources.findById(id).orElseThrow(() -> notFound("Source", id));
    source.setName(input.name().trim());
    source.setOfficial(input.official());
    source.setShowInApp(input.showInApp());
    sources.save(source);
  }

  private static NewsException notFound(String what, Long id) {
    return new NewsException(HttpStatus.NOT_FOUND, what + " not found: " + id);
  }
}
