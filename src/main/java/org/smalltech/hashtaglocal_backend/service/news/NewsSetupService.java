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
  public NewsAdminData.Channel updateChannel(Long id, NewsAdminInput.ChannelChange input) {
    NewsChannelEntity channel = channels.findById(id).orElseThrow(() -> notFound("Channel", id));
    if (input.brief() != null) {
      channel.setBrief(input.brief().trim());
    }
    if (input.enabled() != null) {
      channel.setEnabled(input.enabled());
    }
    List<NewsSearchEntity> own =
        searches.findAllByOrderByIdAsc().stream().filter(s -> s.getChannelId().equals(id)).toList();
    return NewsAdminData.Channel.from(channels.save(channel), own);
  }

  public NewsAdminData.Search addSearch(Long channelId, NewsAdminInput.Search input) {
    if (!channels.existsById(channelId)) {
      throw notFound("Channel", channelId);
    }
    return save(
        NewsSearchEntity.builder()
            .channelId(channelId)
            .query(input.query().trim())
            .sites(joined(input.sites()))
            .period(input.period())
            .enabled(input.enabled())
            .build());
  }

  public NewsAdminData.Search updateSearch(Long id, NewsAdminInput.SearchChange input) {
    NewsSearchEntity search = searches.findById(id).orElseThrow(() -> notFound("Search", id));
    if (input.query() != null) {
      search.setQuery(input.query().trim());
    }
    if (input.sites() != null) {
      search.setSites(joined(input.sites()));
    }
    if (input.period() != null) {
      search.setPeriod(input.period());
    }
    if (input.enabled() != null) {
      search.setEnabled(input.enabled());
    }
    return save(search);
  }

  private static String joined(List<String> sites) {
    return sites == null || sites.isEmpty()
        ? null
        : sites.stream().map(String::trim).collect(Collectors.joining(","));
  }

  private NewsAdminData.Search save(NewsSearchEntity search) {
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
  public void updateSource(Long id, NewsAdminInput.SourceChange input) {
    NewsSourceEntity source = sources.findById(id).orElseThrow(() -> notFound("Source", id));
    if (input.name() != null) {
      source.setName(input.name().trim());
    }
    if (input.official() != null) {
      source.setOfficial(input.official());
    }
    if (input.showInApp() != null) {
      source.setShowInApp(input.showInApp());
    }
    sources.save(source);
  }

  private static NewsException notFound(String what, Long id) {
    return new NewsException(HttpStatus.NOT_FOUND, what + " not found: " + id);
  }
}
