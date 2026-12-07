package org.smalltech.hashtaglocal_backend.service.bbmp;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

/**
 * The complaint categories and sub-categories of the BBMP portal (SmartOne), from {@code
 * bbmp/categories.json}. The Ops page has the same list ({@code ops/lib/govPortalMetadata.json} in
 * hashtaglocal-frontend-web); keep the two in step.
 */
@Component
public class BbmpCategories {

  static final String RESOURCE = "bbmp/categories.json";

  public record Category(String name, @JsonProperty("sub_categories") List<String> subCategories) {}

  /** A category and one of its sub-categories, spelled as in the list. */
  public record Pick(String category, String subCategory) {}

  private record CategoryFile(List<Category> categories) {}

  private final List<Category> categories;

  public BbmpCategories() {
    this(load());
  }

  BbmpCategories(List<Category> categories) {
    this.categories = List.copyOf(categories);
  }

  private static List<Category> load() {
    try (InputStream in = new ClassPathResource(RESOURCE).getInputStream()) {
      return new ObjectMapper().readValue(in, CategoryFile.class).categories();
    } catch (IOException e) {
      throw new UncheckedIOException("Cannot read " + RESOURCE, e);
    }
  }

  public List<Category> all() {
    return categories;
  }

  /**
   * {@code category} and {@code subCategory} as the list spells them, matched ignoring case and
   * spacing. The sub-category is null when it is not one of the category's. Empty when the category
   * is not in the list.
   */
  public Optional<Pick> find(String category, String subCategory) {
    return categories.stream()
        .filter(c -> sameLabel(c.name(), category))
        .findFirst()
        .map(
            c ->
                new Pick(
                    c.name(),
                    c.subCategories().stream()
                        .filter(s -> sameLabel(s, subCategory))
                        .findFirst()
                        .orElse(null)));
  }

  /**
   * The list for an AI prompt, one category per line: {@code Category: sub-category | ...}.
   * Categories with no sub-categories are left out, since a complaint needs one.
   */
  public String promptText() {
    StringBuilder text = new StringBuilder();
    for (Category c : categories) {
      if (!c.subCategories().isEmpty()) {
        text.append(c.name()).append(": ").append(String.join(" | ", c.subCategories()));
        text.append('\n');
      }
    }
    return text.toString();
  }

  /**
   * A label as the portal's dropdown shows it: {@code \/} as {@code /}, a literal {@code \t} as a
   * space, runs of spaces as one, trimmed. The portal matches the category by its option label,
   * which the browser trims and collapses the same way. Null stays null.
   */
  public static String portalLabel(String label) {
    if (label == null) {
      return null;
    }
    return label.replace("\\/", "/").replace("\\t", " ").replaceAll("\\s+", " ").trim();
  }

  private static boolean sameLabel(String a, String b) {
    return a != null
        && b != null
        && portalLabel(a).toLowerCase(Locale.ROOT).equals(portalLabel(b).toLowerCase(Locale.ROOT));
  }
}
