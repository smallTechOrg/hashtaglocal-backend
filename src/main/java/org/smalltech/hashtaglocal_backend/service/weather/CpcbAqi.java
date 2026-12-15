package org.smalltech.hashtaglocal_backend.service.weather;

import java.util.List;
import java.util.Map;

/**
 * India's National Air Quality Index (CPCB) for one day, worked out from hourly pollutant levels.
 *
 * <p>CPCB's method: take each pollutant's daily figure (24-hour mean for PM10, PM2.5, NO2 and SO2;
 * highest 8-hour mean for O3 and CO), turn it into a 0–500 sub-index with CPCB's breakpoint table,
 * and report the highest sub-index. The AQI is only valid with at least three pollutants, one of
 * them PM2.5 or PM10. Ammonia and lead are part of CPCB's list but Open-Meteo has no data for
 * India, so they're left out.
 */
final class CpcbAqi {

  /** CPCB needs 16 of the 24 hours for a 24-hour mean. */
  static final int MIN_HOURS_DAILY_MEAN = 16;

  /** An 8-hour window counts when at least 6 of its hours have a value. */
  static final int MIN_HOURS_8H_WINDOW = 6;

  /** Sub-index at each breakpoint: Good, Satisfactory, Moderate, Poor, Very Poor, Severe. */
  private static final double[] INDEX = {0, 50, 100, 200, 300, 400, 500};

  enum Averaging {
    DAILY_MEAN,
    MAX_8H_MEAN
  }

  /**
   * CPCB breakpoints, in the units CPCB uses. CPCB leaves "Severe" open-ended; the last value is
   * the commonly used upper end of that band, and anything above it scores 500.
   */
  enum Pollutant {
    PM10("pm10", Averaging.DAILY_MEAN, 1, new double[] {0, 50, 100, 250, 350, 430, 510}),
    PM2_5("pm2_5", Averaging.DAILY_MEAN, 1, new double[] {0, 30, 60, 90, 120, 250, 380}),
    NO2("nitrogen_dioxide", Averaging.DAILY_MEAN, 1, new double[] {0, 40, 80, 180, 280, 400, 520}),
    SO2("sulphur_dioxide", Averaging.DAILY_MEAN, 1, new double[] {0, 40, 80, 380, 800, 1600, 2400}),
    O3("ozone", Averaging.MAX_8H_MEAN, 1, new double[] {0, 50, 100, 168, 208, 748, 1028}),
    // Open-Meteo gives CO in µg/m³; CPCB's CO breakpoints are in mg/m³.
    CO("carbon_monoxide", Averaging.MAX_8H_MEAN, 0.001, new double[] {0, 1, 2, 10, 17, 34, 51});

    /** Open-Meteo's hourly variable name. */
    final String openMeteoName;

    final Averaging averaging;
    final double unitFactor;
    final double[] breakpoints;

    Pollutant(String openMeteoName, Averaging averaging, double unitFactor, double[] breakpoints) {
      this.openMeteoName = openMeteoName;
      this.averaging = averaging;
      this.unitFactor = unitFactor;
      this.breakpoints = breakpoints;
    }

    boolean isParticulate() {
      return this == PM10 || this == PM2_5;
    }
  }

  private CpcbAqi() {}

  /**
   * The day's AQI from each pollutant's 24 hourly values (nulls allowed for missing hours), or null
   * when there's too little data for a valid CPCB AQI.
   */
  static Integer dailyAqi(Map<Pollutant, List<Double>> hourly) {
    double highest = -1;
    int pollutants = 0;
    boolean hasParticulate = false;
    for (Map.Entry<Pollutant, List<Double>> entry : hourly.entrySet()) {
      Pollutant pollutant = entry.getKey();
      Double level =
          pollutant.averaging == Averaging.DAILY_MEAN
              ? dailyMean(entry.getValue())
              : highest8HourMean(entry.getValue());
      if (level == null) {
        continue;
      }
      highest = Math.max(highest, subIndex(pollutant, level * pollutant.unitFactor));
      pollutants++;
      hasParticulate |= pollutant.isParticulate();
    }
    if (pollutants < 3 || !hasParticulate) {
      return null;
    }
    return (int) Math.round(highest);
  }

  /** Straight-line interpolation inside the breakpoint band the level falls in. */
  static double subIndex(Pollutant pollutant, double level) {
    double[] bp = pollutant.breakpoints;
    if (level <= 0) {
      return 0;
    }
    for (int i = 0; i < bp.length - 1; i++) {
      if (level <= bp[i + 1]) {
        return INDEX[i] + (level - bp[i]) * (INDEX[i + 1] - INDEX[i]) / (bp[i + 1] - bp[i]);
      }
    }
    return INDEX[INDEX.length - 1];
  }

  static Double dailyMean(List<Double> values) {
    double sum = 0;
    int count = 0;
    for (Double value : values) {
      if (value != null) {
        sum += value;
        count++;
      }
    }
    return count < MIN_HOURS_DAILY_MEAN ? null : sum / count;
  }

  static Double highest8HourMean(List<Double> values) {
    Double highest = null;
    for (int start = 0; start + 8 <= values.size(); start++) {
      double sum = 0;
      int count = 0;
      for (Double value : values.subList(start, start + 8)) {
        if (value != null) {
          sum += value;
          count++;
        }
      }
      if (count >= MIN_HOURS_8H_WINDOW) {
        double mean = sum / count;
        highest = highest == null ? mean : Math.max(highest, mean);
      }
    }
    return highest;
  }
}
