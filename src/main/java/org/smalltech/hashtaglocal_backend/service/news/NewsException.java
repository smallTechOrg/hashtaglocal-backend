package org.smalltech.hashtaglocal_backend.service.news;

import org.springframework.http.HttpStatus;

/** A news request that cannot be done; the message is shown to the admin. */
public class NewsException extends RuntimeException {

  private final HttpStatus status;

  NewsException(HttpStatus status, String message) {
    super(message);
    this.status = status;
  }

  public HttpStatus getStatus() {
    return status;
  }
}
