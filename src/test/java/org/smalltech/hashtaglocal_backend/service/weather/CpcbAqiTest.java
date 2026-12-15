package org.smalltech.hashtaglocal_backend.service.weather;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.smalltech.hashtaglocal_backend.service.weather.CpcbAqi.Pollutant;

/** Expected values are worked out by hand from CPCB's breakpoint table. */
class CpcbAqiTest {

  private static List<Double> allDay(double level) {
    return new ArrayList<>(Collections.nCopies(24, level));
  }

  @Test
  void subIndexInterpolatesInsideTheBand() {
    assertEquals(0, CpcbAqi.subIndex(Pollutant.PM2_5, 0), 0.001);
    assertEquals(50, CpcbAqi.subIndex(Pollutant.PM2_5, 30), 0.001);
    assertEquals(75, CpcbAqi.subIndex(Pollutant.PM2_5, 45), 0.001); // halfway through 30-60
    assertEquals(150, CpcbAqi.subIndex(Pollutant.PM2_5, 75), 0.001); // halfway through 60-90
    assertEquals(400, CpcbAqi.subIndex(Pollutant.PM2_5, 250), 0.001);
    assertEquals(150, CpcbAqi.subIndex(Pollutant.PM10, 175), 0.001); // halfway through 100-250
  }

  @Test
  void subIndexCapsAt500() {
    assertEquals(500, CpcbAqi.subIndex(Pollutant.PM2_5, 1000), 0.001);
  }

  @Test
  void theAqiIsTheHighestSubIndex() {
    Map<Pollutant, List<Double>> hourly = new EnumMap<>(Pollutant.class);
    hourly.put(Pollutant.PM2_5, allDay(75)); // 150
    hourly.put(Pollutant.PM10, allDay(80)); // 80
    hourly.put(Pollutant.NO2, allDay(20)); // 25

    assertEquals(150, CpcbAqi.dailyAqi(hourly));
  }

  @Test
  void pmUsesTheDailyMean() {
    List<Double> pm25 = allDay(30);
    for (int hour = 0; hour < 12; hour++) {
      pm25.set(hour, 60.0); // half the day at 60, half at 30 → mean 45 → 75
    }
    Map<Pollutant, List<Double>> hourly = new EnumMap<>(Pollutant.class);
    hourly.put(Pollutant.PM2_5, pm25);
    hourly.put(Pollutant.PM10, allDay(10));
    hourly.put(Pollutant.NO2, allDay(10));

    assertEquals(75, CpcbAqi.dailyAqi(hourly));
  }

  @Test
  void ozoneUsesTheWorst8HourMeanSoTheAfternoonPeakCounts() {
    List<Double> ozone = allDay(20);
    for (int hour = 10; hour < 18; hour++) {
      ozone.set(hour, 134.0); // 8 hours at 134 → 100 + 34 × 100/68 = 150
    }
    Map<Pollutant, List<Double>> hourly = new EnumMap<>(Pollutant.class);
    hourly.put(Pollutant.O3, ozone);
    hourly.put(Pollutant.PM2_5, allDay(15)); // 25
    hourly.put(Pollutant.NO2, allDay(10));

    assertEquals(150, CpcbAqi.dailyAqi(hourly));
  }

  @Test
  void carbonMonoxideIsConvertedFromMicrogramsToMilligrams() {
    Map<Pollutant, List<Double>> hourly = new EnumMap<>(Pollutant.class);
    hourly.put(Pollutant.CO, allDay(6000)); // 6 mg/m³ → 100 + 4 × 100/8 = 150
    hourly.put(Pollutant.PM2_5, allDay(15));
    hourly.put(Pollutant.NO2, allDay(10));

    assertEquals(150, CpcbAqi.dailyAqi(hourly));
  }

  @Test
  void needsAtLeastThreePollutants() {
    Map<Pollutant, List<Double>> hourly = new EnumMap<>(Pollutant.class);
    hourly.put(Pollutant.PM2_5, allDay(45));
    hourly.put(Pollutant.PM10, allDay(80));

    assertNull(CpcbAqi.dailyAqi(hourly));
  }

  @Test
  void needsPm25OrPm10() {
    Map<Pollutant, List<Double>> hourly = new EnumMap<>(Pollutant.class);
    hourly.put(Pollutant.NO2, allDay(20));
    hourly.put(Pollutant.SO2, allDay(20));
    hourly.put(Pollutant.O3, allDay(20));

    assertNull(CpcbAqi.dailyAqi(hourly));
  }

  @Test
  void aPollutantWithFewerThan16HoursIsLeftOut() {
    List<Double> pm25 = allDay(200); // would score high, but only 15 hours have a value
    for (int hour = 0; hour < 9; hour++) {
      pm25.set(hour, null);
    }
    Map<Pollutant, List<Double>> hourly = new EnumMap<>(Pollutant.class);
    hourly.put(Pollutant.PM2_5, pm25);
    hourly.put(Pollutant.PM10, allDay(80)); // 80
    hourly.put(Pollutant.NO2, allDay(20));
    hourly.put(Pollutant.SO2, allDay(20));

    assertEquals(80, CpcbAqi.dailyAqi(hourly));
  }

  @Test
  void noDataGivesNoAqi() {
    Map<Pollutant, List<Double>> hourly = new EnumMap<>(Pollutant.class);
    for (Pollutant pollutant : Pollutant.values()) {
      hourly.put(pollutant, List.of());
    }

    assertNull(CpcbAqi.dailyAqi(hourly));
  }
}
