package org.smalltech.hashtaglocal_backend.service.weather;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withTooManyRequests;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.SocketTimeoutException;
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

  // 24 hourly levels per pollutant. CPCB sub-indices: PM10 90 µg/m³ → 90, PM2.5 45 → 75, NO2 20 →
  // 25, SO2 10 → 12.5, O3 40 → 40, CO 500 µg/m³ (0.5 mg/m³) → 25. The AQI is the highest: 90.
  private static final String AQI_JSON =
      "{\"hourly\":{"
          + hours("pm10", 90)
          + ","
          + hours("pm2_5", 45)
          + ","
          + hours("nitrogen_dioxide", 20)
          + ","
          + hours("sulphur_dioxide", 10)
          + ","
          + hours("ozone", 40)
          + ","
          + hours("carbon_monoxide", 500)
          + "}}";

  private static String hours(String pollutant, double level) {
    return "\"" + pollutant + "\":" + java.util.Collections.nCopies(24, level);
  }

  private static final String OVERLOADED = "{\"error\":true,\"reason\":\"overloaded\"}";

  // The provider's clock, moved forward by tests about the AQI pause.
  private long nowMillis = 1_000_000L;

  private OpenMeteoWeatherProvider provider(RestClient.Builder builder) {
    return new OpenMeteoWeatherProvider(
        builder.build(), new ObjectMapper(), FORECAST_URL, AIR_QUALITY_URL, () -> nowMillis);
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
  void fillsAvgAqiWithTheIndianAqiFromHourlyPollutants() {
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
  void asksTheAirQualityApiForEveryCpcbPollutant() {
    RestClient.Builder builder = RestClient.builder();
    MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

    expectForecast(server, withSuccess(DAILY_JSON, MediaType.APPLICATION_JSON));
    server
        .expect(
            requestTo(
                Matchers.containsString(
                    "hourly=pm10,pm2_5,nitrogen_dioxide,sulphur_dioxide,ozone,carbon_monoxide")))
        .andRespond(withSuccess(AQI_JSON, MediaType.APPLICATION_JSON));

    provider(builder).fetchDaily(12.9, 77.6);
    server.verify();
  }

  @Test
  void keepsWeatherWhenAirQualityApiFailsWithOneTryOnly() {
    RestClient.Builder builder = RestClient.builder();
    MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

    expectForecast(server, withSuccess(DAILY_JSON, MediaType.APPLICATION_JSON));
    expectAirQuality(server, withServerError().body(OVERLOADED));

    WeatherSnapshot snapshot = provider(builder).fetchDaily(12.9, 77.6);

    assertEquals(30.0, snapshot.getMaxTemp());
    assertNull(snapshot.getAvgAqi());
    server.verify(); // exactly one air-quality request: AQI is not retried
  }

  @Test
  void retriesTheForecastAfterATimeout() {
    RestClient.Builder builder = RestClient.builder();
    MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

    expectForecast(server, withException(new SocketTimeoutException("Read timed out")));
    expectForecast(server, withSuccess(DAILY_JSON, MediaType.APPLICATION_JSON));
    expectAirQuality(server, withSuccess(AQI_JSON, MediaType.APPLICATION_JSON));

    assertEquals(30.0, provider(builder).fetchDaily(12.9, 77.6).getMaxTemp());
    server.verify();
  }

  @Test
  void pausesAqiAfterRepeatedFailuresAndResumesAfterThePause() {
    RestClient.Builder builder = RestClient.builder();
    MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    OpenMeteoWeatherProvider provider = provider(builder);

    // Three localities in a row without AQI...
    for (int i = 0; i < OpenMeteoWeatherProvider.AQI_FAILURES_BEFORE_PAUSE; i++) {
      expectForecast(server, withSuccess(DAILY_JSON, MediaType.APPLICATION_JSON));
      expectAirQuality(server, withServerError().body(OVERLOADED));
    }
    // ...then the next locality only asks for the forecast.
    expectForecast(server, withSuccess(DAILY_JSON, MediaType.APPLICATION_JSON));
    // Once the pause is over, AQI is asked for again.
    expectForecast(server, withSuccess(DAILY_JSON, MediaType.APPLICATION_JSON));
    expectAirQuality(server, withSuccess(AQI_JSON, MediaType.APPLICATION_JSON));

    for (int i = 0; i < OpenMeteoWeatherProvider.AQI_FAILURES_BEFORE_PAUSE; i++) {
      assertNull(provider.fetchDaily(12.9, 77.6).getAvgAqi());
    }
    WeatherSnapshot paused = provider.fetchDaily(12.9, 77.6);
    assertEquals(30.0, paused.getMaxTemp());
    assertNull(paused.getAvgAqi());

    nowMillis += OpenMeteoWeatherProvider.AQI_PAUSE_MILLIS;
    assertEquals(90.0, provider.fetchDaily(12.9, 77.6).getAvgAqi());
    server.verify();
  }

  @Test
  void aSuccessfulAqiResetsTheFailuresInARow() {
    RestClient.Builder builder = RestClient.builder();
    MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    OpenMeteoWeatherProvider provider = provider(builder);

    // fail, fail, succeed, fail, fail: never three in a row, so every locality asks for AQI.
    boolean[] aqiSucceeds = {false, false, true, false, false};
    for (boolean succeeds : aqiSucceeds) {
      expectForecast(server, withSuccess(DAILY_JSON, MediaType.APPLICATION_JSON));
      expectAirQuality(
          server,
          succeeds
              ? withSuccess(AQI_JSON, MediaType.APPLICATION_JSON)
              : withServerError().body(OVERLOADED));
    }

    for (int i = 0; i < aqiSucceeds.length; i++) {
      provider.fetchDaily(12.9, 77.6);
    }
    server.verify();
  }
}
