package org.smalltech.hashtaglocal_backend.service.bbmp;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** The BBMP category list (bbmp/categories.json) and how labels are matched. */
class BbmpCategoriesTest {

  private final BbmpCategories categories = new BbmpCategories();

  @Test
  void loadsTheListFromTheClasspath() {
    assertThat(categories.all()).hasSize(32);
    assertThat(categories.find("Road Maintenance(Engg)", "Potholes"))
        .contains(new BbmpCategories.Pick("Road Maintenance(Engg)", "Potholes"));
  }

  @Test
  void everyLabelIsAlreadyAsThePortalShowsIt() {
    for (BbmpCategories.Category c : categories.all()) {
      assertThat(BbmpCategories.portalLabel(c.name())).isEqualTo(c.name());
      for (String sub : c.subCategories()) {
        assertThat(BbmpCategories.portalLabel(sub)).isEqualTo(sub);
      }
    }
  }

  @Test
  void findIgnoresCaseAndSpacingAndReturnsTheListsSpelling() {
    assertThat(categories.find(" road maintenance(engg) ", "POTHOLES"))
        .contains(new BbmpCategories.Pick("Road Maintenance(Engg)", "Potholes"));
    assertThat(categories.find("Storm  Water Drain(SWD)", "Garbage thrown in storm water drain  "))
        .contains(
            new BbmpCategories.Pick(
                "Storm Water Drain(SWD)", "Garbage thrown in storm water drain"));
  }

  @Test
  void anUnknownSubCategoryKeepsTheCategory() {
    assertThat(categories.find("Electrical", "Broken bench"))
        .contains(new BbmpCategories.Pick("Electrical", null));
  }

  @Test
  void anUnknownCategoryIsNotFound() {
    assertThat(categories.find("Potholes", "Potholes")).isEmpty();
    assertThat(categories.find(null, "Potholes")).isEmpty();
  }

  @Test
  void thePromptListLeavesOutCategoriesWithoutSubCategories() {
    String text = categories.promptText();

    assertThat(text).contains("Road Maintenance(Engg): Potholes | Footpath |");
    assertThat(text).doesNotContain("Major Roads");
  }

  @Test
  void portalLabelUndoesTheScrapingLeftovers() {
    assertThat(BbmpCategories.portalLabel("Air\\/Noise pollution "))
        .isEqualTo("Air/Noise pollution");
    assertThat(BbmpCategories.portalLabel("\\tPark Lights Not Working"))
        .isEqualTo("Park Lights Not Working");
    assertThat(BbmpCategories.portalLabel(" Senior  Citizen")).isEqualTo("Senior Citizen");
    assertThat(BbmpCategories.portalLabel(null)).isNull();
  }
}
