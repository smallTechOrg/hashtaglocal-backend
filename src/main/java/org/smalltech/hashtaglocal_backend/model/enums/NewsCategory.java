package org.smalltech.hashtaglocal_backend.model.enums;

/** What a news story is about. Clients show a value they do not know as "Other". */
public enum NewsCategory {
  /** Road closures, diversions, restrictions. */
  TRAFFIC,
  /** Metro, buses, trains, airport. */
  TRANSPORT,
  POWER,
  WATER,
  /** Big public works: flyovers, metro lines, road upgrades. */
  WORKS,
  /** Government services, rules, fees and deadlines. */
  SERVICE,
  /** Festivals, processions and large events. */
  FESTIVAL,
  WEATHER,
  /** Health and safety warnings. */
  SAFETY,
  OTHER
}
