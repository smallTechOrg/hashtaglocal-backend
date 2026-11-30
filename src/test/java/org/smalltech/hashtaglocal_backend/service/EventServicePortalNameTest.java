package org.smalltech.hashtaglocal_backend.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.smalltech.hashtaglocal_backend.entity.EventEntity;
import org.smalltech.hashtaglocal_backend.model.EventPortalModel;

class EventServicePortalNameTest {

  @Test
  void webEventsShowTheirSite() {
    EventEntity e =
        EventEntity.builder().portal(EventPortalModel.WEB).sourceSiteId("karmana-in").build();
    assertThat(EventService.portalName(e)).isEqualTo("karmana-in");
  }

  @Test
  void namedPortalsAndWebWithoutASiteAreUnchanged() {
    assertThat(
            EventService.portalName(
                EventEntity.builder()
                    .portal(EventPortalModel.MYBHARATGOVIN)
                    .sourceSiteId("mybharat-gov-in")
                    .build()))
        .isEqualTo("MYBHARATGOVIN");
    assertThat(EventService.portalName(EventEntity.builder().portal(EventPortalModel.WEB).build()))
        .isEqualTo("WEB");
    assertThat(EventService.portalName(EventEntity.builder().build())).isNull();
  }
}
