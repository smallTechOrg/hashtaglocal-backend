package org.smalltech.hashtaglocal_backend.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.smalltech.hashtaglocal_backend.entity.ComplaintChannelEntity;
import org.smalltech.hashtaglocal_backend.entity.Locality;
import org.smalltech.hashtaglocal_backend.model.EscalationChannel;
import org.smalltech.hashtaglocal_backend.model.IssueTypeModel;
import org.smalltech.hashtaglocal_backend.model.enums.ComplaintPlatform;
import org.smalltech.hashtaglocal_backend.model.request.ComplaintChannelInput;
import org.smalltech.hashtaglocal_backend.repository.ComplaintChannelRepository;
import org.smalltech.hashtaglocal_backend.repository.LocalityRepository;
import org.smalltech.hashtaglocal_backend.service.ComplaintChannelService.InvalidChannelException;

class ComplaintChannelServiceTest {

  private static final Locality PUNE = locality(496L, "#pune", "Pune");
  private static final Locality PIMPRI = locality(500L, "#pimpri-chinchwad", "Pimpri-Chinchwad");
  private static final Locality MUMBAI = locality(34L, "#mumbai", "Mumbai");
  private static final Locality BENGALURU = locality(20L, "#bengaluru", "Bengaluru");
  private static final Locality GREATER_NOIDA = locality(363L, "#greaternoida", "Greater Noida");

  private ComplaintChannelRepository repository;
  private LocalityRepository localities;
  private ComplaintChannelService service;

  @BeforeEach
  void setUp() {
    repository = mock(ComplaintChannelRepository.class);
    localities = mock(LocalityRepository.class);
    service = new ComplaintChannelService(repository, localities);
    when(repository.findAllActiveWithLocality())
        .thenReturn(
            List.of(
                channel(1L, PUNE, "PMC", "919689900002", null),
                channel(2L, MUMBAI, "BMC", "918999228999", null),
                channel(3L, MUMBAI, "BMC", "918169681697", List.of("WASTE")),
                channel(4L, BENGALURU, "BBMP", "919448197197", List.of("WASTE", "HYGIENE")),
                channel(5L, GREATER_NOIDA, "GNIDA", "918800203912", null)));
  }

  // ---------------------------------------------------------------- matching

  @Test
  void usesTheGeocodedCityOverARoughLocalityPolygon() {
    // Kothrud is in Pune, but its locality polygon resolves to #pimpri-chinchwad.
    List<EscalationChannel> channels = service.channelsFor(PIMPRI, "Pune", IssueTypeModel.POTHOLE);
    assertEquals(1, channels.size());
    assertEquals("919689900002", channels.get(0).address());
    assertEquals("PMC", channels.get(0).authority());
  }

  @Test
  void fallsBackToTheIssueLocalityWithoutAGeocodedCity() {
    assertEquals("919689900002", only(service.channelsFor(PUNE, null, IssueTypeModel.OTHER)));
  }

  @Test
  void offersNothingWhenTheGeocodedCityHasNoChannel() {
    // A Pimpri-Chinchwad issue must not get Pune's number through anything.
    assertTrue(service.channelsFor(PIMPRI, "Pimpri-Chinchwad", IssueTypeModel.OTHER).isEmpty());
  }

  @Test
  void prefersTheLineForTheIssueTypeOverTheGeneralOne() {
    assertEquals("918169681697", only(service.channelsFor(MUMBAI, "Mumbai", IssueTypeModel.WASTE)));
    assertEquals(
        "918999228999", only(service.channelsFor(MUMBAI, "Mumbai", IssueTypeModel.POTHOLE)));
  }

  @Test
  void offersNothingWhenTheCityOnlyTakesOtherTypes() {
    assertTrue(service.channelsFor(BENGALURU, "Bengaluru", IssueTypeModel.POTHOLE).isEmpty());
    assertEquals(
        "919448197197", only(service.channelsFor(BENGALURU, "Bengaluru", IssueTypeModel.HYGIENE)));
  }

  @Test
  void matchesOldCityNamesAndSpacing() {
    assertEquals(
        "919448197197", only(service.channelsFor(null, "Bangalore", IssueTypeModel.WASTE)));
    assertEquals(
        "918800203912", only(service.channelsFor(null, "Greater Noida", IssueTypeModel.OTHER)));
    assertEquals(
        "919689900002", only(service.channelsFor(null, "Pune City", IssueTypeModel.OTHER)));
  }

  // ---------------------------------------------------------------- saving

  @Test
  void normalisesWhatsAppNumbers() {
    assertEquals(
        "919689900002",
        ComplaintChannelService.normaliseAddress(ComplaintPlatform.WHATSAPP, "+91 96899-00002"));
    assertEquals(
        "919689900002",
        ComplaintChannelService.normaliseAddress(ComplaintPlatform.WHATSAPP, "96899 00002"));
    assertThrows(
        InvalidChannelException.class,
        () -> ComplaintChannelService.normaliseAddress(ComplaintPlatform.WHATSAPP, "12345"));
  }

  @Test
  void normalisesXHandlesAndEmails() {
    assertEquals(
        "PMCPune",
        ComplaintChannelService.normaliseAddress(ComplaintPlatform.TWITTER, " @PMCPune"));
    assertThrows(
        InvalidChannelException.class,
        () -> ComplaintChannelService.normaliseAddress(ComplaintPlatform.TWITTER, "not a handle"));
    assertEquals(
        "help@pmc.gov.in",
        ComplaintChannelService.normaliseAddress(ComplaintPlatform.EMAIL, "Help@PMC.gov.in"));
  }

  @Test
  void normalisesIssueTypes() {
    assertEquals(
        List.of("WASTE", "HYGIENE"),
        ComplaintChannelService.normaliseIssueTypes(List.of("waste", " HYGIENE", "WASTE", "")));
    assertNull(ComplaintChannelService.normaliseIssueTypes(List.of()));
    assertNull(ComplaintChannelService.normaliseIssueTypes(null));
    assertThrows(
        InvalidChannelException.class,
        () -> ComplaintChannelService.normaliseIssueTypes(List.of("PARKING")));
  }

  @Test
  void createRejectsAnUnknownCity() {
    when(localities.findByHashtagFlexible("#nowhere")).thenReturn(Optional.empty());
    InvalidChannelException e =
        assertThrows(
            InvalidChannelException.class,
            () ->
                service.create(
                    new ComplaintChannelInput(
                        "#nowhere", "X", ComplaintPlatform.WHATSAPP, "9689900002", null, null)));
    assertEquals("No locality #nowhere", e.getMessage());
  }

  @Test
  void createSavesTheNormalisedChannel() {
    when(localities.findByHashtagFlexible("pune")).thenReturn(Optional.of(PUNE));
    when(repository.saveAndFlush(any()))
        .thenAnswer(
            inv -> {
              ComplaintChannelEntity c = inv.getArgument(0);
              c.setId(9L);
              return c;
            });
    var saved =
        service.create(
            new ComplaintChannelInput(
                " pune ", " PMC ", ComplaintPlatform.WHATSAPP, "+91 96899 00002", List.of(), null));
    assertEquals("#pune", saved.localityHashtag());
    assertEquals("PMC", saved.authority());
    assertEquals("919689900002", saved.address());
    assertTrue(saved.issueTypes().isEmpty());
    assertTrue(saved.active());
  }

  // ----------------------------------------------------------------

  private static String only(List<EscalationChannel> channels) {
    assertEquals(1, channels.size(), "channels: " + channels);
    return channels.get(0).address();
  }

  private static Locality locality(Long id, String hashtag, String name) {
    Locality l = new Locality();
    l.setId(id);
    l.setHashtag(hashtag);
    l.setName(name);
    return l;
  }

  private static ComplaintChannelEntity channel(
      Long id, Locality locality, String authority, String address, List<String> types) {
    return ComplaintChannelEntity.builder()
        .id(id)
        .locality(locality)
        .authority(authority)
        .platform(ComplaintPlatform.WHATSAPP)
        .address(address)
        .issueTypes(types)
        .active(true)
        .build();
  }
}
