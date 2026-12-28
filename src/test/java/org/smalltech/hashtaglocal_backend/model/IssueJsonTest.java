package org.smalltech.hashtaglocal_backend.model;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.smalltech.hashtaglocal_backend.model.enums.ComplaintPlatform;

/** escalation_channels is on the issue detail only; lists and feeds don't carry a null for it. */
class IssueJsonTest {

  private final ObjectMapper json =
      new ObjectMapper()
          .findAndRegisterModules()
          .setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE);

  @Test
  void leavesEscalationChannelsOutWhenNotSet() throws Exception {
    assertThat(json.writeValueAsString(Issue.builder().id(1L).build()))
        .doesNotContain("escalation_channels");
  }

  @Test
  void sendsEscalationChannelsWhenSetEvenIfEmpty() throws Exception {
    assertThat(
            json.writeValueAsString(Issue.builder().id(1L).escalationChannels(List.of()).build()))
        .contains("\"escalation_channels\":[]");
    assertThat(
            json.writeValueAsString(
                Issue.builder()
                    .id(1L)
                    .escalationChannels(
                        List.of(
                            new EscalationChannel(
                                7L, ComplaintPlatform.WHATSAPP, "PMC", "919689900002")))
                    .build()))
        .contains("\"platform\":\"WHATSAPP\"", "\"address\":\"919689900002\"");
  }
}
