package org.smalltech.hashtaglocal_backend.service.weather;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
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

  // AQI is optional, so it gets one try and a shorter read timeout: if the air-quality API hangs,
  // each locality loses at most this long before going ahead without AQI.
  private static final Duration AQI_READ_TIMEOUT = Duration.ofSeconds(4);

  private final RestClient forecastClient;
  private final RestClient airQualityClient;
  private final ObjectMapper objectMapper;
  private final String baseUrl;
  private final String airQualityUrl;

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
        restClientBuilder.clone().requestFactory(timeoutRequestFactory(READ_TIMEOUT)).build(),
        restClientBuilder.clone().requestFactory(timeoutRequestFactory(AQI_READ_TIMEOUT)).build(),
        objectMapper,
        baseUrl,
        airQualityUrl);
  }

  /** For tests: ready-made clients, e.g. bound to a mock server. */
  OpenMeteoWeatherProvider(
      RestClient forecastClient,
      RestClient airQualityClient,
      ObjectMapper objectMapper,
      String baseUrl,
      String airQualityUrl) {
    this.forecastClient = forecastClient;
    this.airQualityClient = airQualityClient;
    this.objectMapper = objectMapper;
    this.baseUrl = baseUrl;
    this.airQualityUrl = airQualityUrl;
  }

  private static SimpleClientHttpRequestFactory timeoutRequestFactory(Duration readTimeout) {
    SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
    requestFactory.setConnectTimeout(CONNECT_TIMEOUT);
    requestFactory.setReadTimeout(readTimeout);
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

    JsonNode daily =
        getJsonWithRetry(forecastClient, url, "forecast", lat, lng, MAX_ATTEMPTS).path("daily");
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
   * app shows "—") rather than losing the whole day's weather. One try only, with {@link
   * #AQI_READ_TIMEOUT}; every locality makes its own attempt.
   */
  private Double fetchAvgAqi(double lat, double lng) {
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
      JsonNode hourly =
          getJsonWithRetry(airQualityClient, url, "air-quality", lat, lng, 1).path("hourly");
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
      RestClient client, String url, String what, double lat, double lng, int maxAttempts) {
    Exception lastFailure = null;
    for (int attempt = 1; attempt <= maxAttempts; attempt++) {
      try {
        String raw = client.get().uri(url).retrieve().body(String.class);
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
