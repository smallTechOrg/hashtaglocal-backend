package org.smalltech.hashtaglocal_backend.service.weather;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withTooManyRequests;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.ResponseCreator;
import org.springframework.web.client.RestClient;

/**
 * Covers the retry-with-backoff added to {@link OpenMeteoWeatherProvider} after the 8 AM cron
 * repeatedly lost an entire run to Open-Meteo's transient "service is overloaded" 503 with no retry
 * in place, and the best-effort AQI fetch from the separate air-quality API.
 */
class OpenMeteoWeatherProviderTest {

  private static final String FORECAST_URL = "https://api.open-meteo.com/v1/forecast";
  private static final String AIR_QUALITY_URL =
      "https://air-quality-api.open-meteo.com/v1/air-quality";

  private static final String DAILY_JSON =
      "{\"daily\":{\"temperature_2m_max\":[30.0],\"temperature_2m_min\":[20.0],"
          + "\"precipitation_probability_max\":[10.0],\"relative_humidity_2m_mean\":[60.0]}}";

  // Average of the numeric hours is (80 + 90 + 101) / 3 = 90.33, rounded to 90; nulls are skipped.
  private static final String AQI_JSON =
      "{\"hourly\":{\"time\":[\"t0\",\"t1\",\"t2\",\"t3\"],\"us_aqi\":[80,null,90,101]}}";

  private static final String OVERLOADED = "{\"error\":true,\"reason\":\"overloaded\"}";

  private static OpenMeteoWeatherProvider provider(RestClient.Builder builder) {
    return new OpenMeteoWeatherProvider(builder, new ObjectMapper(), FORECAST_URL, AIR_QUALITY_URL);
  }

  private static void expectForecast(MockRestServiceServer server, ResponseCreator response) {
    server
        .expect(requestTo(Matchers.startsWith(FORECAST_URL)))
        .andExpect(method(HttpMethod.GET))
        .andRespond(response);
  }

  private static void expectAirQuality(MockRestServiceServer server, ResponseCreator response) {
    server
        .expect(requestTo(Matchers.startsWith(AIR_QUALITY_URL)))
        .andExpect(method(HttpMethod.GET))
        .andRespond(response);
  }

  @Test
  void succeedsAfterTransient503sWithinMaxAttempts() {
    RestClient.Builder builder = RestClient.builder();
    MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

    expectForecast(server, withServerError().body(OVERLOADED));
    expectForecast(server, withServerError().body(OVERLOADED));
    expectForecast(server, withSuccess(DAILY_JSON, MediaType.APPLICATION_JSON));
    expectAirQuality(server, withSuccess(AQI_JSON, MediaType.APPLICATION_JSON));

    WeatherSnapshot snapshot = provider(builder).fetchDaily(12.9, 77.6);

    assertEquals(30.0, snapshot.getMaxTemp());
    assertEquals(20.0, snapshot.getMinTemp());
    server.verify();
  }

  @Test
  void retriesOn429RateLimit() {
    RestClient.Builder builder = RestClient.builder();
    MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

    expectForecast(server, withTooManyRequests());
    expectForecast(server, withSuccess(DAILY_JSON, MediaType.APPLICATION_JSON));
    expectAirQuality(server, withSuccess(AQI_JSON, MediaType.APPLICATION_JSON));

    assertEquals(30.0, provider(builder).fetchDaily(12.9, 77.6).getMaxTemp());
    server.verify();
  }

  @Test
  void throwsAfterExhaustingRetriesOnPersistent503() {
    RestClient.Builder builder = RestClient.builder();
    MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

    expectForecast(server, withServerError().body(OVERLOADED));
    expectForecast(server, withServerError().body(OVERLOADED));
    expectForecast(server, withServerError().body(OVERLOADED));

    assertThrows(IllegalStateException.class, () -> provider(builder).fetchDaily(12.9, 77.6));
    server.verify();
  }

  @Test
  void fillsAvgAqiFromHourlyUsAqi() {
    RestClient.Builder builder = RestClient.builder();
    MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

    expectForecast(server, withSuccess(DAILY_JSON, MediaType.APPLICATION_JSON));
    expectAirQuality(server, withSuccess(AQI_JSON, MediaType.APPLICATION_JSON));

    WeatherSnapshot snapshot = provider(builder).fetchDaily(12.9, 77.6);

    assertEquals(90.0, snapshot.getAvgAqi());
    assertEquals(90.0, snapshot.toDataMap().get("avg_aqi"));
    server.verify();
  }

  @Test
  void keepsWeatherWhenAirQualityApiFails() {
    RestClient.Builder builder = RestClient.builder();
    MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

    expectForecast(server, withSuccess(DAILY_JSON, MediaType.APPLICATION_JSON));
    expectAirQuality(server, withServerError().body(OVERLOADED));
    expectAirQuality(server, withServerError().body(OVERLOADED));
    expectAirQuality(server, withServerError().body(OVERLOADED));

    WeatherSnapshot snapshot = provider(builder).fetchDaily(12.9, 77.6);

    assertEquals(30.0, snapshot.getMaxTemp());
    assertNull(snapshot.getAvgAqi());
    server.verify();
  }
}
