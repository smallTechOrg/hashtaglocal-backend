package org.smalltech.hashtaglocal_backend.service.weather;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * Weather via the free Open-Meteo forecast API (no key required). Active when {@code
 * bulletin.weather.provider=open-meteo} (the default).
 */
@Component
@Slf4j
@ConditionalOnProperty(
    name = "bulletin.weather.provider",
    havingValue = "open-meteo",
    matchIfMissing = true)
public class OpenMeteoWeatherProvider implements WeatherProvider {

  public static final String SOURCE = "OPEN_METEO";

  // Open-Meteo's free tier occasionally answers "the service is overloaded" (503), especially
  // around the top of the hour when the daily bulletin cron fires — retry a couple of times
  // with a short backoff before giving up on the locality for the day.
  private static final int MAX_ATTEMPTS = 3;
  private static final long RETRY_BACKOFF_MILLIS = 1000;

  private final RestClient restClient;
  private final ObjectMapper objectMapper;
  private final String baseUrl;
  private final String airQualityUrl;

  public OpenMeteoWeatherProvider(
      RestClient.Builder restClientBuilder,
      ObjectMapper objectMapper,
      @Value("${bulletin.weather.open-meteo.url:https://api.open-meteo.com/v1/forecast}")
          String baseUrl,
      @Value(
              "${bulletin.weather.open-meteo.air-quality-url:"
                  + "https://air-quality-api.open-meteo.com/v1/air-quality}")
          String airQualityUrl) {
    this.restClient = restClientBuilder.build();
    this.objectMapper = objectMapper;
    this.baseUrl = baseUrl;
    this.airQualityUrl = airQualityUrl;
  }

  @Override
  public WeatherSnapshot fetchDaily(double lat, double lng) {
    String url =
        UriComponentsBuilder.fromUriString(baseUrl)
            .queryParam("latitude", lat)
            .queryParam("longitude", lng)
            .queryParam(
                "daily",
                "temperature_2m_max,temperature_2m_min,precipitation_probability_max,"
                    + "relative_humidity_2m_mean")
            .queryParam("forecast_days", 1)
            .queryParam("timezone", "auto")
            .build()
            .toUriString();

    JsonNode daily = getJsonWithRetry(url, "forecast", lat, lng).path("daily");
    return WeatherSnapshot.builder()
        .minTemp(firstValue(daily, "temperature_2m_min"))
        .maxTemp(firstValue(daily, "temperature_2m_max"))
        .humidity(firstValue(daily, "relative_humidity_2m_mean"))
        .rainProbability(firstValue(daily, "precipitation_probability_max"))
        .avgAqi(fetchAvgAqi(lat, lng))
        .source(SOURCE)
        .build();
  }

  /**
   * Today's average US AQI from Open-Meteo's separate air-quality API (the forecast API has no air
   * quality). Open-Meteo only offers hourly values, so we average the day's hours. Best-effort: a
   * failure here returns null (the app shows "—") rather than losing the whole day's weather.
   */
  private Double fetchAvgAqi(double lat, double lng) {
    String url =
        UriComponentsBuilder.fromUriString(airQualityUrl)
            .queryParam("latitude", lat)
            .queryParam("longitude", lng)
            .queryParam("hourly", "us_aqi")
            .queryParam("forecast_days", 1)
            .queryParam("timezone", "auto")
            .build()
            .toUriString();
    try {
      JsonNode hourly =
          getJsonWithRetry(url, "air-quality", lat, lng).path("hourly").path("us_aqi");
      double sum = 0;
      int count = 0;
      for (JsonNode value : hourly) {
        if (value.isNumber()) {
          sum += value.asDouble();
          count++;
        }
      }
      return count == 0 ? null : (double) Math.round(sum / count);
    } catch (Exception e) {
      log.warn("Open-Meteo AQI unavailable for ({},{}): {}", lat, lng, e.getMessage());
      return null;
    }
  }

  /** GETs {@code url} and parses it, retrying transient failures (503, 429, I/O). */
  private JsonNode getJsonWithRetry(String url, String what, double lat, double lng) {
    Exception lastFailure = null;
    for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
      try {
        String raw = restClient.get().uri(url).retrieve().body(String.class);
        return objectMapper.readTree(raw);
      } catch (HttpServerErrorException
          | HttpClientErrorException.TooManyRequests
          | ResourceAccessException e) {
        lastFailure = e;
        log.warn(
            "Open-Meteo {} fetch attempt {}/{} failed for ({},{}): {}",
            what,
            attempt,
            MAX_ATTEMPTS,
            lat,
            lng,
            e.getMessage());
        if (attempt < MAX_ATTEMPTS && !sleep(RETRY_BACKOFF_MILLIS * attempt)) {
          break; // interrupted (shutdown) — stop retrying
        }
      } catch (Exception e) {
        throw new IllegalStateException(
            "Open-Meteo " + what + " fetch failed for (" + lat + "," + lng + "): " + e.getMessage(),
            e);
      }
    }
    throw new IllegalStateException(
        "Open-Meteo "
            + what
            + " fetch failed for ("
            + lat
            + ","
            + lng
            + ") after retries: "
            + lastFailure.getMessage(),
        lastFailure);
  }

  /** Returns false if interrupted, with the interrupt flag restored. */
  private boolean sleep(long millis) {
    try {
      Thread.sleep(millis);
      return true;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return false;
    }
  }

  private Double firstValue(JsonNode daily, String field) {
    JsonNode value = daily.path(field).path(0);
    return value.isNumber() ? value.asDouble() : null;
  }
}
