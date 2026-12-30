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
import org.smalltech.hashtaglocal_backend.service.ComplaintChannelService.DuplicateChannelException;
import org.smalltech.hashtaglocal_backend.service.ComplaintChannelService.InvalidChannelException;
import org.springframework.dao.DataIntegrityViolationException;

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
    List<ComplaintChannelEntity> active =
        List.of(
            channel(1L, PUNE, "PMC", "919689900002", null),
            channel(2L, MUMBAI, "BMC", "918999228999", null),
            channel(3L, MUMBAI, "BMC", "918169681697", List.of("WASTE")),
            channel(4L, BENGALURU, "BBMP", "919448197197", List.of("WASTE", "HYGIENE")),
            channel(5L, GREATER_NOIDA, "GNIDA", "918800203912", null));
    when(repository.findActiveByLocalityId(any()))
        .thenAnswer(
            inv ->
                active.stream()
                    .filter(c -> c.getLocality().getId().equals(inv.getArgument(0)))
                    .toList());
  }

  // ---------------------------------------------------------------- matching

  @Test
  void offersTheChannelOfTheIssueLocality() {
    List<EscalationChannel> channels = service.channelsFor(PUNE, IssueTypeModel.POTHOLE);
    assertEquals(1, channels.size());
    assertEquals("919689900002", channels.get(0).address());
    assertEquals("PMC", channels.get(0).authority());
  }

  @Test
  void offersNothingForALocalityWithoutChannels() {
    // A #pimpri-chinchwad issue never gets #pune's number, whatever its geocoded city says.
    assertTrue(service.channelsFor(PIMPRI, IssueTypeModel.OTHER).isEmpty());
  }

  @Test
  void offersNothingWithoutALocality() {
    assertTrue(service.channelsFor(null, IssueTypeModel.OTHER).isEmpty());
  }

  @Test
  void prefersTheLineForTheIssueTypeOverTheGeneralOne() {
    assertEquals("918169681697", only(service.channelsFor(MUMBAI, IssueTypeModel.WASTE)));
    assertEquals("918999228999", only(service.channelsFor(MUMBAI, IssueTypeModel.POTHOLE)));
  }

  @Test
  void offersNothingWhenTheLocalityOnlyTakesOtherTypes() {
    assertTrue(service.channelsFor(BENGALURU, IssueTypeModel.POTHOLE).isEmpty());
    assertEquals("919448197197", only(service.channelsFor(BENGALURU, IssueTypeModel.HYGIENE)));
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
  void dropsALeadingZeroThatWaMeCannotOpen() {
    for (String typed :
        List.of("09689900002", "0091 96899 00002", "+91 0 96899 00002", "0 96899 00002")) {
      assertEquals(
          "919689900002",
          ComplaintChannelService.normaliseAddress(ComplaintPlatform.WHATSAPP, typed),
          typed);
    }
  }

  @Test
  void acceptsOnlyIndianMobileNumbers() {
    for (String typed :
        List.of(
            "000096899000", // still starts with 0: wa.me can't open it
            "91968990000", // too short after 91
            "9196899000021", // too long after 91
            "1234567",
            "1800 123 4567", // toll-free: wa.me would open +1 800 123 4567 in the US
            "+91 1800 123 4567",
            "+44 7911 123456", // another country
            "022 2266 0000", // Mumbai landline
            "5689900002")) { // 10 digits, but no mobile number starts with 5
      assertThrows(
          InvalidChannelException.class,
          () -> ComplaintChannelService.normaliseAddress(ComplaintPlatform.WHATSAPP, typed),
          typed);
    }
    for (String typed : List.of("6000000000", "7440311311", "8125966586", "919689900002")) {
      assertTrue(
          ComplaintChannelService.normaliseAddress(ComplaintPlatform.WHATSAPP, typed)
              .matches("91[6-9][0-9]{9}"),
          typed);
    }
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
  void findsTheCityWhateverTheCaseOfItsHashtag() {
    when(localities.findByHashtagFlexible("#pune")).thenReturn(Optional.of(PUNE));
    when(repository.saveAndFlush(any())).thenAnswer(inv -> inv.getArgument(0));
    var saved =
        service.create(
            new ComplaintChannelInput(
                "#Pune", "PMC", ComplaintPlatform.WHATSAPP, "9689900002", null, null));
    assertEquals("#pune", saved.localityHashtag());
  }

  @Test
  void aDuplicateNamesTheCityAndTheNumber() {
    when(localities.findByHashtagFlexible("#pune")).thenReturn(Optional.of(PUNE));
    when(repository.saveAndFlush(any()))
        .thenThrow(new DataIntegrityViolationException("uq_complaint_channels_locality_platform"));
    DuplicateChannelException e =
        assertThrows(
            DuplicateChannelException.class,
            () ->
                service.create(
                    new ComplaintChannelInput(
                        "#pune", "PMC", ComplaintPlatform.WHATSAPP, "9689900002", null, null)));
    assertEquals("Pune already has the WhatsApp number 919689900002", e.getMessage());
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
