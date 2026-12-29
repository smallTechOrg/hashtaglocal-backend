package org.smalltech.hashtaglocal_backend.model.response;

import java.util.List;
import lombok.Builder;
import lombok.Data;

/** A page of the ops karma log, newest first. */
@Data
@Builder
public class AdminKarmaTransactionPage {

  private List<AdminKarmaTransactionData> items;
  private int page;
  private int size;
  private long total;
}
