package org.smalltech.hashtaglocal_backend.service.news;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.smalltech.hashtaglocal_backend.entity.Locality;
import org.smalltech.hashtaglocal_backend.entity.NewsLocalityEntity;
import org.smalltech.hashtaglocal_backend.repository.NewsLocalityRepository.Node;

class NewsCoverageTest {

  static final Node INDIA = new Node(1L, "#india", "India", null, true);
  static final Node BENGALURU = new Node(2L, "#bengaluru", "Bengaluru", 1L, true);
  static final Node KORAMANGALA = new Node(3L, "#koramangala", "Koramangala", 2L, false);
  static final Node INDIRANAGAR = new Node(4L, "#indiranagar", "Indiranagar", 2L, true);
  static final Node GANDHINAGAR = new Node(5L, "#gandhinagar", "Gandhinagar", 1L, false);
  private static final Node PIMPRI = new Node(6L, "#pimpri-chinchwad", "Pimpri", 1L, false);
  private static final Node AMARAVATI =
      new Node(7L, "#amar\u0101vati", "Amar\u0101vati", 1L, false);
  private static final Node BILASPUR = new Node(8L, "#bilaspurhp", "Bilaspur", 1L, false);
  private static final Node OTHER_BILASPUR = new Node(9L, "#bilaspurcg", "Bilaspur", 1L, false);
  private static final Node NOWHERE = new Node(10L, "#imported", "Imported", null, false);

  /** The run for this locality, in an app with these. */
  static NewsCoverage of(Node read, Node... more) {
    List<Node> all =
        new java.util.ArrayList<>(List.of(INDIA, BENGALURU, KORAMANGALA, INDIRANAGAR, GANDHINAGAR));
    all.addAll(List.of(more));
    return new NewsCoverage(
        NewsLocalityEntity.builder().id(read.id()).locality(locality(read, all)).build(), all);
  }

  private static Locality locality(Node node, List<Node> all) {
    return Locality.builder()
        .id(node.id())
        .hashtag(node.hashtag())
        .name(node.name())
        .parent(
            all.stream()
                .filter(n -> n.id().equals(node.parentId()))
                .findFirst()
                .map(n -> locality(n, all))
                .orElse(null))
        .build();
  }

  @Test
  void everyLocalityBelongsToTheNearestOneWithNews() {
    assertThat(of(INDIA).hashtags()).containsExactlyInAnyOrder("#india", "#gandhinagar");
    assertThat(of(BENGALURU).hashtags()).containsExactlyInAnyOrder("#bengaluru", "#koramangala");
    assertThat(of(INDIRANAGAR).hashtags()).containsExactly("#indiranagar");
    // One that is off, or not set up yet, can still be run by hand.
    assertThat(of(KORAMANGALA).hashtags()).containsExactly("#koramangala");
  }

  @Test
  void findsTheSmallerLocalityAndWhoCoversIt() {
    assertThat(of(BENGALURU).find("Koramangala"))
        .contains(new NewsCoverage.Place("#koramangala", "#bengaluru"));
    assertThat(of(INDIA).find("Koramangala"))
        .contains(new NewsCoverage.Place("#koramangala", "#bengaluru"));
    assertThat(of(BENGALURU).find("Indiranagar"))
        .contains(new NewsCoverage.Place("#indiranagar", "#indiranagar"));
  }

  @Test
  void aNamesakeSomewhereElseIsNotIt() {
    assertThat(of(BENGALURU).find("Gandhinagar")).isEmpty();
    assertThat(of(INDIA).find("Gandhinagar")).isPresent();
    assertThat(of(INDIA, BILASPUR, OTHER_BILASPUR).find("Bilaspur")).isEmpty();
    assertThat(of(INDIA, BILASPUR).find("Bilaspur")).isPresent();
    assertThat(of(INDIA).find(" - ")).isEmpty();
    assertThat(of(INDIA).find(null)).isEmpty();
  }

  @Test
  void hyphensAccentsAndSpacesDoNotMatter() {
    NewsCoverage india = of(INDIA, PIMPRI, AMARAVATI);
    for (String name : List.of("Pimpri-Chinchwad", "Pimpri Chinchwad", "pimprichinchwad")) {
      assertThat(india.find(name).orElseThrow().hashtag()).isEqualTo("#pimpri-chinchwad");
    }
    assertThat(india.find("Amaravati")).isEqualTo(india.find("Amar\u0101vati")).isPresent();

    // With both spellings in the app, each finds its own.
    NewsCoverage both = of(INDIA, AMARAVATI, new Node(11L, "#amaravati", "Amaravati", 1L, false));
    assertThat(both.find("Amaravati").orElseThrow().hashtag()).isEqualTo("#amaravati");
    assertThat(both.find("Amar\u0101vati").orElseThrow().hashtag()).isEqualTo("#amar\u0101vati");
  }

  @Test
  void aWrongParentDoesNotHangTheRun() {
    Node one = new Node(12L, "#one", "One", 13L, false);
    Node two = new Node(13L, "#two", "Two", 12L, false);
    assertThat(of(INDIA, one, two).hashtags()).doesNotContain("#one", "#two");
  }

  @Test
  void aCountryHasLocalitiesInsideIt() {
    assertThat(of(INDIA).isCountry()).isTrue();
    assertThat(of(BENGALURU).isCountry()).isFalse();
    assertThat(of(NOWHERE, NOWHERE).isCountry()).isFalse();
  }
}
