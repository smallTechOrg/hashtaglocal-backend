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
 * offers the ones for the issue's #locality ({@link #channelsFor}).
 */
@Service
@RequiredArgsConstructor
public class ComplaintChannelService {

  /** 91, then a 10-digit mobile number (Indian mobile numbers start with 6, 7, 8 or 9). */
  private static final Pattern INDIAN_MOBILE = Pattern.compile("^91[6-9][0-9]{9}$");

  private static final Pattern TWITTER_HANDLE = Pattern.compile("^[A-Za-z0-9_]{1,15}$");
  private static final Pattern EMAIL = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");

  private static final Map<ComplaintPlatform, String> PLATFORM_NAMES =
      Map.of(
          ComplaintPlatform.WHATSAPP, "the WhatsApp number",
          ComplaintPlatform.TWITTER, "the X handle",
          ComplaintPlatform.EMAIL, "the email");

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

  /** The city already has this number, handle or email (unique per city and platform). */
  public static class DuplicateChannelException extends RuntimeException {
    public DuplicateChannelException(String message) {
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
      throw new DuplicateChannelException(
          channel.getLocality().getName()
              + " already has "
              + PLATFORM_NAMES.get(channel.getPlatform())
              + " "
              + channel.getAddress());
    }
  }

  private void apply(ComplaintChannelEntity channel, ComplaintChannelInput input) {
    // Hashtags are stored in lower case (#pune), so "#Pune" finds it too.
    String hashtag = input.localityHashtag().trim().toLowerCase(Locale.ROOT);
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
   * WhatsApp: an Indian mobile number, stored as wa.me wants it (919689900002). Spaces, dashes and
   * '+' are dropped, an international 00 or a domestic 0 in front is dropped, a 10-digit number
   * gets 91, and "+91 0 96899 00002" loses the 0. The result must be 91 and 10 digits starting with
   * 6 to 9: that refuses toll-free numbers (1800 123 4567 would open as a US number), other
   * countries and landlines. X: no '@'. Email: trimmed, lower case.
   */
  static String normaliseAddress(ComplaintPlatform platform, String raw) {
    String value = raw.trim();
    switch (platform) {
      case WHATSAPP -> {
        String digits = value.replaceAll("\\D", "");
        if (digits.startsWith("00")) {
          digits = digits.substring(2); // 0091 96899 00002: international prefix
        } else if (digits.length() == 11 && digits.startsWith("0")) {
          digits = digits.substring(1); // 096899 00002: domestic trunk prefix
        }
        if (digits.length() == 13 && digits.startsWith("910")) {
          digits = "91" + digits.substring(3); // +91 0 96899 00002
        }
        if (digits.length() == 10) {
          digits = "91" + digits;
        }
        if (!INDIAN_MOBILE.matcher(digits).matches()) {
          throw new InvalidChannelException(
              "A WhatsApp number must be an Indian mobile number: 10 digits starting with 6, 7, 8"
                  + " or 9, with or without +91");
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
   * The channels the issue page offers, at most one per platform: the active channels of the
   * issue's #locality. Only the locality counts, not the geocoded city.
   *
   * <p>Which channel: one that lists the issue type beats one that takes every type (Mumbai's
   * garbage line beats its general chatbot for a WASTE issue). Ties go to the oldest.
   */
  @Transactional(readOnly = true)
  public List<EscalationChannel> channelsFor(Locality issueLocality, IssueTypeModel type) {
    if (issueLocality == null || issueLocality.getId() == null) {
      return List.of();
    }
    String typeName = type == null ? null : type.name();
    Map<ComplaintPlatform, ComplaintChannelEntity> best = new EnumMap<>(ComplaintPlatform.class);
    repository.findActiveByLocalityId(issueLocality.getId()).stream()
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
}
