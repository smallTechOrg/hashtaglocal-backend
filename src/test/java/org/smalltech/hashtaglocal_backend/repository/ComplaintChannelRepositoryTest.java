package org.smalltech.hashtaglocal_backend.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.smalltech.hashtaglocal_backend.entity.ComplaintChannelEntity;
import org.smalltech.hashtaglocal_backend.entity.Locality;
import org.smalltech.hashtaglocal_backend.model.enums.ComplaintPlatform;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.autoconfigure.orm.jpa.TestEntityManager;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.context.ActiveProfiles;

/**
 * The issue_types jsonb list round-trips, only active channels reach the app, and a city has each
 * address once.
 */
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

    List<ComplaintChannelEntity> active = repository.findActiveByLocalityId(mumbai.getId());
    assertThat(active)
        .extracting(ComplaintChannelEntity::getAddress)
        .containsExactly("918999228999");
    assertThat(active.get(0).takesEveryType()).isTrue();
  }

  @Test
  void refusesTheSameAddressTwiceForACityEvenWithoutFlyway() {
    Locality city =
        em.persist(Locality.builder().hashtag("#channeldupcity").name("Channel Dup City").build());
    repository.saveAndFlush(
        ComplaintChannelEntity.builder()
            .locality(city)
            .authority("PMC")
            .platform(ComplaintPlatform.WHATSAPP)
            .address("919689900002")
            .build());
    assertThatThrownBy(
            () ->
                repository.saveAndFlush(
                    ComplaintChannelEntity.builder()
                        .locality(city)
                        .authority("PMC again")
                        .platform(ComplaintPlatform.WHATSAPP)
                        .address("919689900002")
                        .build()))
        .isInstanceOf(DataIntegrityViolationException.class);
  }
}
