package org.smalltech.hashtaglocal_backend.service.news;

import java.util.List;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.smalltech.hashtaglocal_backend.entity.Locality;
import org.smalltech.hashtaglocal_backend.entity.NewsLocalityEntity;
import org.smalltech.hashtaglocal_backend.entity.NewsSearchEntity;
import org.smalltech.hashtaglocal_backend.entity.NewsSettingsEntity;
import org.smalltech.hashtaglocal_backend.entity.NewsSourceEntity;
import org.smalltech.hashtaglocal_backend.model.request.NewsAdminInput;
import org.smalltech.hashtaglocal_backend.model.response.NewsAdminData;
import org.smalltech.hashtaglocal_backend.repository.LocalityRepository;
import org.smalltech.hashtaglocal_backend.repository.NewsLocalityRepository;
import org.smalltech.hashtaglocal_backend.repository.NewsSearchRepository;
import org.smalltech.hashtaglocal_backend.repository.NewsSettingsRepository;
import org.smalltech.hashtaglocal_backend.repository.NewsSourceRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * What Ops can change: the brief and searches that all localities share, which localities have
 * news, and the sources.
 */
@Service
@RequiredArgsConstructor
public class NewsSetupService {

  private final NewsSettingsRepository settings;
  private final NewsLocalityRepository newsLocalities;
  private final LocalityRepository localities;
  private final NewsSearchRepository searches;
  private final NewsSourceRepository sources;

  @Transactional(readOnly = true)
  public NewsAdminData.Setup setup() {
    return new NewsAdminData.Setup(
        settings().getBrief(),
        searches.findAllByOrderByIdAsc().stream().map(NewsAdminData.Search::from).toList(),
        newsLocalities.findAllByName().stream().map(NewsAdminData.Locality::from).toList());
  }

  @Transactional
  public void updateBrief(NewsAdminInput.Brief input) {
    settings().setBrief(input.brief().trim());
  }

  private NewsSettingsEntity settings() {
    return settings.findById(NewsSettingsEntity.ONLY_ROW).orElseThrow();
  }

  /** The localities Ops can still add. */
  @Transactional(readOnly = true)
  public List<NewsAdminData.LocalityOption> availableLocalities() {
    return newsLocalities.findAvailable();
  }

  @Transactional
  public NewsAdminData.Locality addLocality(NewsAdminInput.NewLocality input) {
    Long id = input.localityId();
    Locality locality = localities.findById(id).orElseThrow(() -> notFound("Locality", id));
    if (newsLocalities.existsById(id)) {
      throw new NewsException(HttpStatus.CONFLICT, locality.getHashtag() + " has news already");
    }
    return NewsAdminData.Locality.from(
        newsLocalities.save(NewsLocalityEntity.builder().locality(locality).build()));
  }

  @Transactional(readOnly = true)
  public NewsAdminData.Locality locality(Long id) {
    return newsLocalities
        .findWithLocality(id)
        .map(NewsAdminData.Locality::from)
        .orElseThrow(() -> notFound("Locality", id));
  }

  @Transactional
  public void updateLocality(Long id, NewsAdminInput.LocalityChange input) {
    newsLocalities
        .findById(id)
        .orElseThrow(() -> notFound("Locality", id))
        .setEnabled(input.enabled());
  }

  public NewsAdminData.Search addSearch(NewsAdminInput.Search input) {
    return save(
        NewsSearchEntity.builder()
            .category(input.category())
            .query(input.query().trim())
            .sites(joined(input.sites()))
            .period(input.period())
            .enabled(input.enabled())
            .build());
  }

  public NewsAdminData.Search updateSearch(Long id, NewsAdminInput.SearchChange input) {
    NewsSearchEntity search = searches.findById(id).orElseThrow(() -> notFound("Search", id));
    if (input.category() != null) {
      search.setCategory(input.category());
    }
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
      throw new NewsException(HttpStatus.CONFLICT, "This search is in the list already");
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
