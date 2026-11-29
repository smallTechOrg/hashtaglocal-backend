package org.smalltech.hashtaglocal_backend.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class EventAddressesTest {

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "  ",
        "address",
        "Online",
        "TBA",
        "tbd",
        "N/A",
        "-",
        "To be conveyed",
        "To be shared with participants",
        "Venue to be announced",
        "Will be shared on registration",
        "Address not given",
        "Details to follow"
      })
  void placeholdersAreMissing(String address) {
    assertThat(EventAddresses.isMissing(address)).isTrue();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "Koramangala 5th Block Park, Bengaluru South",
        "Bangalore International Centre",
        "thurahalli lake",
        "Online Academy, Pune",
        "Address: 12 MG Road"
      })
  void placesAreNotMissing(String address) {
    assertThat(EventAddresses.isMissing(address)).isFalse();
  }
}
