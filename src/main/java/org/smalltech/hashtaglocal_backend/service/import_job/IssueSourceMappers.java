package org.smalltech.hashtaglocal_backend.service.import_job;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import org.smalltech.hashtaglocal_backend.model.IssueImportSource;
import org.springframework.stereotype.Component;

/** The mapper for each platform the importer supports (TYG, BBMP). */
@Component
public class IssueSourceMappers {

  private final Map<IssueImportSource, IssueSourceMapper> bySource =
      new EnumMap<>(IssueImportSource.class);

  public IssueSourceMappers(List<IssueSourceMapper> mappers) {
    mappers.forEach(m -> bySource.put(m.source(), m));
  }

  /**
   * @throws IllegalArgumentException for a platform the importer does not support (BLR_PAGES)
   */
  public IssueSourceMapper forSource(IssueImportSource source) {
    IssueSourceMapper mapper = source == null ? null : bySource.get(source);
    if (mapper == null) {
      throw new IllegalArgumentException("issues cannot be imported from " + source);
    }
    return mapper;
  }
}
