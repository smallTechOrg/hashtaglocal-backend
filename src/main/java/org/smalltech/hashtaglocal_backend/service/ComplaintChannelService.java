package org.smalltech.hashtaglocal_backend.service;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.smalltech.hashtaglocal_backend.entity.ComplaintChannelEntity;
import org.smalltech.hashtaglocal_backend.entity.Locality;
import org.smalltech.hashtaglocal_backend.model.EscalationChannel;
import org.smalltech.hashtaglocal_backend.model.IssueTypeModel;
import org.smalltech.hashtaglocal_backend.model.enums.ComplaintPlatform;
import org.smalltech.hashtaglocal_backend.model.request.ComplaintChannelInput;
import org.smalltech.hashtaglocal_backend.model.response.ComplaintChannelData;
import org.smalltech.hashtaglocal_backend.repository.ComplaintChannelRepository;
import org.smalltech.hashtaglocal_backend.repository.LocalityRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Complaint channels: where a city's civic body takes complaints. Ops edits them; the issue page
 * offers the ones for the issue's city ({@link #channelsFor}).
 */
@Service
@RequiredArgsConstructor
public class ComplaintChannelService {

  private static final Pattern TWITTER_HANDLE = Pattern.compile("^[A-Za-z0-9_]{1,15}$");
  private static final Pattern EMAIL = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");

  /** Old or other names the geocoder may return for a city, mapped to the locality's name. */
  private static final Map<String, String> CITY_ALIASES =
      Map.of(
          "bangalore", "bengaluru",
          "bombay", "mumbai",
          "calcutta", "kolkata",
          "madras", "chennai",
          "gurgaon", "gurugram");

  private final ComplaintChannelRepository repository;
  private final LocalityRepository localityRepository;

  public static class ChannelNotFoundException extends RuntimeException {
    public ChannelNotFoundException(Long id) {
      super("No complaint channel with id " + id);
    }
  }

  public static class InvalidChannelException extends RuntimeException {
    public InvalidChannelException(String message) {
      super(message);
    }
  }

  // ------------------------------------------------------------------ Ops

  @Transactional(readOnly = true)
  public List<ComplaintChannelData> list() {
    return repository.findAllWithLocality().stream().map(ComplaintChannelData::from).toList();
  }

  @Transactional
  public ComplaintChannelData create(ComplaintChannelInput input) {
    ComplaintChannelEntity channel = new ComplaintChannelEntity();
    apply(channel, input);
    return save(channel);
  }

  @Transactional
  public ComplaintChannelData update(Long id, ComplaintChannelInput input) {
    ComplaintChannelEntity channel =
        repository.findById(id).orElseThrow(() -> new ChannelNotFoundException(id));
    apply(channel, input);
    return save(channel);
  }

  @Transactional
  public void delete(Long id) {
    if (!repository.existsById(id)) {
      throw new ChannelNotFoundException(id);
    }
    repository.deleteById(id);
  }

  private ComplaintChannelData save(ComplaintChannelEntity channel) {
    try {
      return ComplaintChannelData.from(repository.saveAndFlush(channel));
    } catch (DataIntegrityViolationException e) {
      throw new InvalidChannelException(
          "This city already has that " + channel.getPlatform().name().toLowerCase(Locale.ROOT));
    }
  }

  private void apply(ComplaintChannelEntity channel, ComplaintChannelInput input) {
    String hashtag = input.localityHashtag().trim();
    Locality locality =
        localityRepository
            .findByHashtagFlexible(hashtag)
            .orElseThrow(() -> new InvalidChannelException("No locality " + hashtag));
    channel.setLocality(locality);
    channel.setAuthority(input.authority().trim());
    channel.setPlatform(input.platform());
    channel.setAddress(normaliseAddress(input.platform(), input.address()));
    channel.setIssueTypes(normaliseIssueTypes(input.issueTypes()));
    channel.setActive(input.active() == null || input.active());
  }

  /**
   * WhatsApp: digits only, 91 in front of a 10-digit number. X: no '@'. Email: trimmed, lower case.
   */
  static String normaliseAddress(ComplaintPlatform platform, String raw) {
    String value = raw.trim();
    switch (platform) {
      case WHATSAPP -> {
        String digits = value.replaceAll("\\D", "");
        if (digits.length() == 10) {
          digits = "91" + digits;
        }
        if (digits.length() < 11 || digits.length() > 15) {
          throw new InvalidChannelException(
              "A WhatsApp number needs 10 digits, or the country code and the number");
        }
        return digits;
      }
      case TWITTER -> {
        String handle = value.startsWith("@") ? value.substring(1) : value;
        if (!TWITTER_HANDLE.matcher(handle).matches()) {
          throw new InvalidChannelException(
              "An X handle is up to 15 letters, digits or underscores");
        }
        return handle;
      }
      case EMAIL -> {
        if (!EMAIL.matcher(value).matches()) {
          throw new InvalidChannelException("That is not an email address");
        }
        return value.toLowerCase(Locale.ROOT);
      }
      default -> throw new InvalidChannelException("Unknown platform " + platform);
    }
  }

  /** Upper-cased, known types only, no repeats; empty = null (every type). */
  static List<String> normaliseIssueTypes(List<String> raw) {
    if (raw == null) {
      return null;
    }
    Set<String> types = new LinkedHashSet<>();
    for (String type : raw) {
      if (type == null || type.isBlank()) {
        continue;
      }
      String upper = type.trim().toUpperCase(Locale.ROOT);
      try {
        IssueTypeModel.valueOf(upper);
      } catch (IllegalArgumentException e) {
        throw new InvalidChannelException(
            "Unknown issue type "
                + type
                + "; use one of "
                + Arrays.toString(IssueTypeModel.values()));
      }
      types.add(upper);
    }
    return types.isEmpty() ? null : new ArrayList<>(types);
  }

  // ------------------------------------------------------------------ app

  /**
   * The channels the issue page offers, at most one per platform.
   *
   * <p>Which city: the issue's geocoded city when a channel's locality has that name, otherwise the
   * issue's locality. The geocoded city comes first because some locality polygons are rough:
   * Kothrud (Pune) resolves to #pimpri-chinchwad and Hyderabad to #secunderabad, while the geocoder
   * says "Pune" and "Hyderabad".
   *
   * <p>Which channel: one that lists the issue type beats one that takes every type (Mumbai's
   * garbage line beats its general chatbot for a WASTE issue). Ties go to the oldest.
   */
  @Transactional(readOnly = true)
  public List<EscalationChannel> channelsFor(
      Locality issueLocality, String geocodedCity, IssueTypeModel type) {
    List<ComplaintChannelEntity> active = repository.findAllActiveWithLocality();

    String city = cityKey(geocodedCity);
    List<ComplaintChannelEntity> forCity =
        city == null
            ? List.of()
            : active.stream().filter(c -> city.equals(localityKey(c.getLocality()))).toList();
    if (forCity.isEmpty() && city != null) {
      forCity = active.stream().filter(c -> city.equals(hashtagKey(c.getLocality()))).toList();
    }
    List<ComplaintChannelEntity> candidates =
        !forCity.isEmpty()
            ? forCity
            : issueLocality == null
                ? List.of()
                : active.stream()
                    .filter(c -> c.getLocality().getId().equals(issueLocality.getId()))
                    .toList();

    String typeName = type == null ? null : type.name();
    Map<ComplaintPlatform, ComplaintChannelEntity> best = new EnumMap<>(ComplaintPlatform.class);
    candidates.stream()
        .filter(c -> c.takesEveryType() || c.listsType(typeName))
        .sorted(
            Comparator.comparing((ComplaintChannelEntity c) -> c.listsType(typeName) ? 0 : 1)
                .thenComparing(ComplaintChannelEntity::getId))
        .forEach(c -> best.putIfAbsent(c.getPlatform(), c));

    List<EscalationChannel> result = new ArrayList<>();
    best.values()
        .forEach(
            c ->
                result.add(
                    new EscalationChannel(
                        c.getId(), c.getPlatform(), c.getAuthority(), c.getAddress())));
    return result;
  }

  /**
   * Lower case, letters and digits only, aliases resolved: "Pimpri-Chinchwad" → "pimprichinchwad".
   */
  static String cityKey(String name) {
    if (name == null) {
      return null;
    }
    String key = name.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]", "");
    if (key.endsWith("city") && key.length() > 4) {
      key = key.substring(0, key.length() - 4);
    }
    key = CITY_ALIASES.getOrDefault(key, key);
    return key.isEmpty() ? null : key;
  }

  private static String localityKey(Locality locality) {
    return cityKey(locality.getName());
  }

  private static String hashtagKey(Locality locality) {
    return cityKey(locality.getHashtag());
  }
}
