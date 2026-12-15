package org.smalltech.hashtaglocal_backend.exception;

/**
 * The refresh token can't be used: it doesn't exist, its session was deactivated (account deleted,
 * or evicted by the session cap), or it has expired. The session is over and the client must sign
 * in again, so this is answered with 401.
 *
 * <p>Any other failure on /auth/refresh (a 5xx) means "try again later": the app keeps the user
 * signed in for those.
 */
public class InvalidRefreshTokenException extends RuntimeException {

  /** What the client is told, whatever the reason; the message names the reason, for logs. */
  public static final String CLIENT_MESSAGE = "Refresh token is invalid or expired";

  public InvalidRefreshTokenException(String message) {
    super(message);
  }
}
