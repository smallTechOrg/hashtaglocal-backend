package org.smalltech.hashtaglocal_backend.exception;

import java.util.List;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class ValidationExceptionHandler {

  @ExceptionHandler(MethodArgumentNotValidException.class)
  public ResponseEntity<ApiErrorResponse> handleValidation(MethodArgumentNotValidException ex) {

    List<ApiErrorResponse.ApiError> fieldErrors =
        ex.getBindingResult().getFieldErrors().stream()
            .map(
                err ->
                    ApiErrorResponse.ApiError.builder()
                        .type("VALIDATION")
                        .message(err.getField() + ": " + err.getDefaultMessage())
                        .build())
            .collect(Collectors.toList());

    List<ApiErrorResponse.ApiError> globalErrors =
        ex.getBindingResult().getGlobalErrors().stream()
            .map(
                err ->
                    ApiErrorResponse.ApiError.builder()
                        .type("VALIDATION")
                        .message(err.getDefaultMessage())
                        .build())
            .collect(Collectors.toList());

    fieldErrors.addAll(globalErrors);

    ApiErrorResponse response =
        ApiErrorResponse.builder()
            .error(
                ApiErrorResponse.ErrorEnvelope.builder()
                    .message("Validation failed")
                    .errors(fieldErrors)
                    .build())
            .build();

    return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(response);
  }

  @ExceptionHandler(IllegalArgumentException.class)
  public ResponseEntity<ApiErrorResponse> handleIllegalArgument(IllegalArgumentException ex) {
    ApiErrorResponse response =
        ApiErrorResponse.builder()
            .error(
                ApiErrorResponse.ErrorEnvelope.builder()
                    .message(ex.getMessage())
                    .errors(
                        List.of(
                            ApiErrorResponse.ApiError.builder()
                                .type("VALIDATION")
                                .message(ex.getMessage())
                                .build()))
                    .build())
            .build();

    return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(response);
  }

  // A refresh token that can't be used (unknown, session deactivated, expired): the session is
  // over, so 401. It used to fall through to a 500, which the app can't tell from a server hiccup.
  // The client gets one message for every reason: a specific one would tell whoever holds a leaked
  // token that it once belonged to a real session. The reason is logged by AuthRefreshService.
  @ExceptionHandler(InvalidRefreshTokenException.class)
  public ResponseEntity<ApiErrorResponse> handleInvalidRefreshToken(
      InvalidRefreshTokenException ex) {
    ApiErrorResponse response =
        ApiErrorResponse.builder()
            .error(
                ApiErrorResponse.ErrorEnvelope.builder()
                    .message(InvalidRefreshTokenException.CLIENT_MESSAGE)
                    .errors(
                        List.of(
                            ApiErrorResponse.ApiError.builder()
                                .type("AUTH")
                                .message(InvalidRefreshTokenException.CLIENT_MESSAGE)
                                .build()))
                    .build())
            .build();

    return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(response);
  }

  // Added to map IllegalStateException (e.g., duplicate pending deletion request) to HTTP 409
  // Conflict
  @ExceptionHandler(IllegalStateException.class)
  public ResponseEntity<ApiErrorResponse> handleIllegalState(IllegalStateException ex) {
    ApiErrorResponse response =
        ApiErrorResponse.builder()
            .error(
                ApiErrorResponse.ErrorEnvelope.builder()
                    .message(ex.getMessage())
                    .errors(
                        List.of(
                            ApiErrorResponse.ApiError.builder()
                                .type("CONFLICT")
                                .message(ex.getMessage())
                                .build()))
                    .build())
            .build();

    return ResponseEntity.status(HttpStatus.CONFLICT).body(response);
  }

  @ExceptionHandler(DownstreamServiceException.class)
  public ResponseEntity<ApiErrorResponse> handleDownstreamFailure(DownstreamServiceException ex) {
    ApiErrorResponse response =
        ApiErrorResponse.builder()
            .error(
                ApiErrorResponse.ErrorEnvelope.builder()
                    .message(ex.getMessage())
                    .errors(
                        List.of(
                            ApiErrorResponse.ApiError.builder()
                                .type(ex.getType())
                                .message(ex.getMessage())
                                .build()))
                    .build())
            .build();

    return ResponseEntity.status(ex.getStatus()).body(response);
  }
}
