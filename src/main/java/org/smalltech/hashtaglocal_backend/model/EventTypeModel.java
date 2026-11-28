package org.smalltech.hashtaglocal_backend.model;

/**
 * Enum representing the category/activity type of a civic or community event.
 *
 * <p>Stored as a VARCHAR string in the {@code events.type} column (via {@code EnumType.STRING}).
 * Hibernate created a CHECK constraint ({@code events_type_check}) from the values that existed
 * then, so a new value needs a Flyway migration that rebuilds it (see
 * V5__event_types_community.sql).
 *
 * <p>Every value is also sent to scraper0 as the {@code categories} it classifies events into.
 *
 * <p>During CSV import, raw strings from the spreadsheet (e.g., "Cleanliness drive", "Trek and
 * plog") are normalised and matched to these values. Unrecognised types fall back to {@link
 * #OTHER}.
 */
public enum EventTypeModel {
  CLEANLINESS_DRIVE,
  BEACH_CLEANUP,
  ROAD_CLEANUP,
  FOREST_CLEANUP,
  TREEPLANTATION,
  TREKANDPLOG,
  VOLUNTEERING,
  WORKSHOP,
  OTHER,
  /** Open mic nights: poetry, comedy, music, storytelling. */
  OPEN_MIC,
  /** Open meetups and community meets, hobby and interest groups, book clubs. */
  MEETUP,
  /** Music, theatre, dance, film screenings, exhibitions. */
  CULTURAL,
  /** Talks, panels, book discussions, lectures. */
  TALK,
  /** Heritage, nature and photo walks. */
  HERITAGE_WALK,
  /** Community runs, cycling and fitness meetups. */
  RUN_CLUB
}
