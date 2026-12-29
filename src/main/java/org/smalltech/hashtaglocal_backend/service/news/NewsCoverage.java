package org.smalltech.hashtaglocal_backend.service.news;

import java.text.Normalizer;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.smalltech.hashtaglocal_backend.entity.NewsLocalityEntity;
import org.smalltech.hashtaglocal_backend.repository.NewsLocalityRepository.Node;

/**
 * Which localities one run covers: its own, and every smaller one inside it that has no news of its
 * own and no nearer locality that has. So each story has exactly one run that finds it, compares it
 * with what we have and looks for changes.
 */
final class NewsCoverage {

  /** A locality inside the one that is read, and the hashtag of the run that covers it. */
  record Place(String hashtag, String coveredBy) {}

  private final NewsLocalityEntity locality;
  private final Map<Long, Node> all;
  private final Map<Node, Node> inside = new HashMap<>();

  /**
   * @param locality the one that is read; it counts as one with news even when it is turned off
   * @param all every locality of the app
   */
  NewsCoverage(NewsLocalityEntity locality, List<Node> all) {
    this.locality = locality;
    this.all = all.stream().collect(Collectors.toMap(Node::id, node -> node));
    for (Node node : all) {
      Node coveredBy = null;
      for (Node at = node; at != null; at = this.all.get(at.parentId())) {
        boolean isRead = at.id().equals(locality.getId());
        if (coveredBy == null && (at.hasNews() || isRead)) {
          coveredBy = at;
        }
        if (isRead) {
          inside.put(node, coveredBy);
          break;
        }
      }
    }
  }

  NewsLocalityEntity locality() {
    return locality;
  }

  /** The hashtags whose stories belong to this run. */
  Set<String> hashtags() {
    return inside.entrySet().stream()
        .filter(e -> e.getValue().id().equals(locality.getId()))
        .map(e -> e.getKey().hashtag())
        .collect(Collectors.toSet());
  }

  /**
   * The locality with this name inside the one that is read. The same name somewhere else does not
   * count: Gandhinagar in Bengaluru is not the city of Gandhinagar.
   */
  Optional<Place> find(String name) {
    String key = key(name);
    List<Node> byHashtag =
        inside.keySet().stream().filter(n -> key(n.hashtag()).equals(key)).toList();
    List<Node> byName = inside.keySet().stream().filter(n -> key(n.name()).equals(key)).toList();
    List<Node> found = byHashtag.isEmpty() ? byName : byHashtag;
    return !key.isEmpty() && found.size() == 1
        ? Optional.of(new Place(found.getFirst().hashtag(), inside.get(found.getFirst()).hashtag()))
        : Optional.empty();
  }

  /** A locality with others inside it and none around it. */
  boolean isCountry() {
    return locality.getLocality().getParent() == null && inside.size() > 1;
  }

  /** The name of any locality of the app. */
  String nameOf(Long localityId) {
    Node node = all.get(localityId);
    return node == null ? "another locality" : node.name();
  }

  /**
   * "Pimpri-Chinchwad" and "#pimprichinchwad" are the same, and so are "Amarāvati" and "Amaravati".
   */
  private static String key(String name) {
    return Normalizer.normalize(name == null ? "" : name, Normalizer.Form.NFD)
        .replaceAll("[^\\p{L}\\p{N}]", "")
        .toLowerCase(Locale.ROOT);
  }
}
