package org.smalltech.hashtaglocal_backend.service;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Addresses that name no place: blanks, "Online", and the placeholders sites print until a venue is
 * known ("To be conveyed", "TBA", a bare "address" label). Such an address is never sent to the
 * geocoder, and the ops portal shows "no address" for it rather than "geocoding pending".
 */
public final class EventAddresses {

  /** Stored for online events. */
  public static final String ONLINE = "Online";

  /** Stored for in-person events whose only location is the coordinates the site published. */
  public static final String NOT_GIVEN = "Address not given";

  private static final Pattern PLACEHOLDER =
      Pattern.compile(
          "^(address|venue|location|online|virtual|tbd|tba|tbc|n/?a|none|nil|null|[-–—.?]+"
              + "|address not given"
              + "|(to be|will be|would be) (conveyed|shared|announced|confirmed|decided|updated"
              + "|informed|notified|sent|provided)\\b.*"
              + "|(venue|location|address) (tbd|tba|tbc|to be\\b.*|will be\\b.*)"
              + "|details? (to follow|tba|tbd).*)$");

  private EventAddresses() {}

  /** True when the address names no place that a geocoder could find. */
  public static boolean isMissing(String address) {
    if (address == null) {
      return true;
    }
    String a = address.strip().toLowerCase(Locale.ROOT);
    return a.isEmpty() || PLACEHOLDER.matcher(a).matches();
  }

  /** True when the address says the event is online. */
  public static boolean saysOnline(String address) {
    if (address == null) {
      return false;
    }
    String a = address.strip().toLowerCase(Locale.ROOT);
    return a.equals("online") || a.equals("virtual");
  }
}
