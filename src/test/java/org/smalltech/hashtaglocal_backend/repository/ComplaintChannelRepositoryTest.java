package org.smalltech.hashtaglocal_backend.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.smalltech.hashtaglocal_backend.entity.ComplaintChannelEntity;
import org.smalltech.hashtaglocal_backend.entity.Locality;
import org.smalltech.hashtaglocal_backend.model.enums.ComplaintPlatform;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.autoconfigure.orm.jpa.TestEntityManager;
import org.springframework.test.context.ActiveProfiles;

/** The issue_types text[] column round-trips, and only active channels reach the app. */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
class ComplaintChannelRepositoryTest {

  @Autowired private ComplaintChannelRepository repository;
  @Autowired private TestEntityManager em;

  @Test
  void storesIssueTypesAndListsOnlyActiveChannelsForTheApp() {
    Locality mumbai =
        em.persist(
            Locality.builder().hashtag("#channeltestcity").name("Channel Test City").build());
    repository.save(
        ComplaintChannelEntity.builder()
            .locality(mumbai)
            .authority("BMC")
            .platform(ComplaintPlatform.WHATSAPP)
            .address("918999228999")
            .build());
    repository.save(
        ComplaintChannelEntity.builder()
            .locality(mumbai)
            .authority("BMC")
            .platform(ComplaintPlatform.WHATSAPP)
            .address("918169681697")
            .issueTypes(List.of("WASTE", "HYGIENE"))
            .active(false)
            .build());
    em.flush();
    em.clear();

    List<ComplaintChannelEntity> all =
        repository.findAllWithLocality().stream()
            .filter(c -> c.getLocality().getHashtag().equals("#channeltestcity"))
            .toList();
    assertThat(all).hasSize(2);
    ComplaintChannelEntity garbage =
        all.stream().filter(c -> c.getAddress().equals("918169681697")).findFirst().orElseThrow();
    assertThat(garbage.getIssueTypes()).containsExactly("WASTE", "HYGIENE");
    assertThat(garbage.isActive()).isFalse();

    List<ComplaintChannelEntity> active =
        repository.findAllActiveWithLocality().stream()
            .filter(c -> c.getLocality().getHashtag().equals("#channeltestcity"))
            .toList();
    assertThat(active)
        .extracting(ComplaintChannelEntity::getAddress)
        .containsExactly("918999228999");
    assertThat(active.get(0).takesEveryType()).isTrue();
  }
}
