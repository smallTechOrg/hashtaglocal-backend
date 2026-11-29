package org.smalltech.hashtaglocal_backend.util;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

class FileNamingPolicyTest {

  private final FileNamingPolicy policy = new FileNamingPolicy();

  @Test
  void namesAreTimestampPlusSuffixAndExtension() {
    assertThat(policy.generate("jpg"))
        .matches("\\d{4}-\\d{2}-\\d{2}-\\d{2}-\\d{2}-\\d{2}-\\d{3}-[0-9a-f]{8}\\.jpg");
  }

  @Test
  void namesGeneratedBackToBackNeverCollide() {
    Set<String> names = new HashSet<>();
    for (int i = 0; i < 5000; i++) {
      names.add(policy.generate("png"));
    }
    assertThat(names).hasSize(5000);
  }
}
