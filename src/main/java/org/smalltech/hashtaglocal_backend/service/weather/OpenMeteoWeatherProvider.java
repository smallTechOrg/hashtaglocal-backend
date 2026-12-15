package org.smalltech.hashtaglocal_backend.service.weather;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongSupplier;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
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

  // Without timeouts a connection that never answers blocks the whole daily run until Cloud Run
  // kills the request. Open-Meteo normally answers in about a second.
  private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);
  private static final Duration READ_TIMEOUT = Duration.ofSeconds(10);

  // AQI is optional, so it gets one try, and after this many localities in a row without it we stop
  // asking for a while: an air-quality outage must not slow the run down locality by locality.
  static final int AQI_FAILURES_BEFORE_PAUSE = 3;
  static final long AQI_PAUSE_MILLIS = Duration.ofMinutes(10).toMillis();

  private final RestClient restClient;
  private final ObjectMapper objectMapper;
  private final String baseUrl;
  private final String airQualityUrl;
  private final LongSupplier clockMillis;

  private final AtomicInteger aqiFailuresInARow = new AtomicInteger();
  private volatile long aqiPausedUntilMillis;

  @Autowired
  public OpenMeteoWeatherProvider(
      RestClient.Builder restClientBuilder,
      ObjectMapper objectMapper,
      @Value("${bulletin.weather.open-meteo.url:https://api.open-meteo.com/v1/forecast}")
          String baseUrl,
      @Value(
              "${bulletin.weather.open-meteo.air-quality-url:"
                  + "https://air-quality-api.open-meteo.com/v1/air-quality}")
          String airQualityUrl) {
    this(
        restClientBuilder.clone().requestFactory(timeoutRequestFactory()).build(),
        objectMapper,
        baseUrl,
        airQualityUrl,
        System::currentTimeMillis);
  }

  /** For tests: a ready-made client (e.g. bound to a mock server) and a controllable clock. */
  OpenMeteoWeatherProvider(
      RestClient restClient,
      ObjectMapper objectMapper,
      String baseUrl,
      String airQualityUrl,
      LongSupplier clockMillis) {
    this.restClient = restClient;
    this.objectMapper = objectMapper;
    this.baseUrl = baseUrl;
    this.airQualityUrl = airQualityUrl;
    this.clockMillis = clockMillis;
  }

  private static SimpleClientHttpRequestFactory timeoutRequestFactory() {
    SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
    requestFactory.setConnectTimeout(CONNECT_TIMEOUT);
    requestFactory.setReadTimeout(READ_TIMEOUT);
    return requestFactory;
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

    JsonNode daily = getJsonWithRetry(url, "forecast", lat, lng, MAX_ATTEMPTS).path("daily");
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
   * Today's Indian (CPCB) AQI, worked out by {@link CpcbAqi} from the hourly pollutant levels of
   * Open-Meteo's separate air-quality API (the forecast API has no air quality, and the air-quality
   * API has neither daily values nor an Indian AQI). Best-effort: a failure here returns null (the
   * app shows "—") rather than losing the whole day's weather. One try only, and paused for {@link
   * #AQI_PAUSE_MILLIS} after {@link #AQI_FAILURES_BEFORE_PAUSE} failures in a row.
   */
  private Double fetchAvgAqi(double lat, double lng) {
    if (clockMillis.getAsLong() < aqiPausedUntilMillis) {
      return null;
    }
    Double avgAqi = requestAvgAqi(lat, lng);
    if (avgAqi != null) {
      aqiFailuresInARow.set(0);
    } else if (aqiFailuresInARow.incrementAndGet() >= AQI_FAILURES_BEFORE_PAUSE) {
      aqiFailuresInARow.set(0);
      aqiPausedUntilMillis = clockMillis.getAsLong() + AQI_PAUSE_MILLIS;
      log.warn(
          "Open-Meteo AQI failed {} times in a row; skipping AQI for {} minutes",
          AQI_FAILURES_BEFORE_PAUSE,
          Duration.ofMillis(AQI_PAUSE_MILLIS).toMinutes());
    }
    return avgAqi;
  }

  private Double requestAvgAqi(double lat, double lng) {
    String url =
        UriComponentsBuilder.fromUriString(airQualityUrl)
            .queryParam("latitude", lat)
            .queryParam("longitude", lng)
            .queryParam(
                "hourly",
                Arrays.stream(CpcbAqi.Pollutant.values())
                    .map(p -> p.openMeteoName)
                    .collect(Collectors.joining(",")))
            .queryParam("forecast_days", 1)
            .queryParam("timezone", "auto")
            .build()
            .toUriString();
    try {
      JsonNode hourly = getJsonWithRetry(url, "air-quality", lat, lng, 1).path("hourly");
      Map<CpcbAqi.Pollutant, List<Double>> levels = new EnumMap<>(CpcbAqi.Pollutant.class);
      for (CpcbAqi.Pollutant pollutant : CpcbAqi.Pollutant.values()) {
        List<Double> values = new ArrayList<>();
        for (JsonNode value : hourly.path(pollutant.openMeteoName)) {
          values.add(value.isNumber() ? value.asDouble() : null);
        }
        levels.put(pollutant, values);
      }
      Integer aqi = CpcbAqi.dailyAqi(levels);
      if (aqi == null) {
        log.warn("Open-Meteo pollutant data too sparse for a CPCB AQI at ({},{})", lat, lng);
        return null;
      }
      return aqi.doubleValue();
    } catch (Exception e) {
      log.warn("Open-Meteo AQI unavailable for ({},{}): {}", lat, lng, e.getMessage());
      return null;
    }
  }

  /**
   * GETs {@code url} and parses it, retrying transient failures (503, 429, I/O and timeouts) up to
   * {@code maxAttempts} tries in all.
   */
  private JsonNode getJsonWithRetry(
      String url, String what, double lat, double lng, int maxAttempts) {
    Exception lastFailure = null;
    for (int attempt = 1; attempt <= maxAttempts; attempt++) {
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
            maxAttempts,
            lat,
            lng,
            e.getMessage());
        if (attempt < maxAttempts && !sleep(RETRY_BACKOFF_MILLIS * attempt)) {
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
