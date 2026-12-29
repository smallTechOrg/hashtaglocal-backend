-- Issue importer (tech design "Issue Data Importer - Tech Design v1", DB Changes).
-- Imports issues from outside platforms (TYG, BBMP) through files kept in GCS (data_dumps).
-- Safe to re-run. Flyway runs before Hibernate (ddl-auto: update), so new tables and columns
-- are made here too, with their check constraints. Statements on the existing import tables use
-- IF EXISTS, because a fresh database gets those tables from Hibernate after this runs.

-- issues: the platform an imported issue came from; null for issues reported in our app.
ALTER TABLE issues ADD COLUMN IF NOT EXISTS source VARCHAR(50);
ALTER TABLE issues DROP CONSTRAINT IF EXISTS issues_source_check;
ALTER TABLE issues ADD CONSTRAINT issues_source_check
    CHECK (source IS NULL OR source IN ('BLR_PAGES', 'TYG', 'BBMP'));

-- imported_issues: each platform record and the issue it became.
CREATE TABLE IF NOT EXISTS imported_issues (
    id               BIGSERIAL    PRIMARY KEY,
    source           VARCHAR(50)  NOT NULL,
    source_issue_id  VARCHAR(200) NOT NULL,
    data             JSONB,
    issue_id         BIGINT,
    created_at       TIMESTAMP    NOT NULL DEFAULT now(),
    updated_at       TIMESTAMP    NOT NULL DEFAULT now(),
    CONSTRAINT uq_imported_issues_source_issue UNIQUE (source, source_issue_id),
    CONSTRAINT fk_imported_issues_issue FOREIGN KEY (issue_id) REFERENCES issues (id)
);
ALTER TABLE imported_issues DROP CONSTRAINT IF EXISTS imported_issues_source_check;
ALTER TABLE imported_issues ADD CONSTRAINT imported_issues_source_check
    CHECK (source IN ('BLR_PAGES', 'TYG', 'BBMP'));

-- data_dumps: one file of platform data in GCS (a TYG upload or a daily BBMP scrape).
CREATE TABLE IF NOT EXISTS data_dumps (
    id            BIGSERIAL    PRIMARY KEY,
    type          VARCHAR(20),
    object_type   VARCHAR(20)  NOT NULL,
    gcs_url       VARCHAR(500) NOT NULL,
    status        VARCHAR(20)  NOT NULL,
    object_count  INTEGER,
    source        VARCHAR(50)  NOT NULL,
    is_active     BOOLEAN      NOT NULL DEFAULT true,
    created_at    TIMESTAMP    NOT NULL DEFAULT now(),
    updated_at    TIMESTAMP    NOT NULL DEFAULT now()
);
ALTER TABLE data_dumps DROP CONSTRAINT IF EXISTS data_dumps_type_check;
ALTER TABLE data_dumps ADD CONSTRAINT data_dumps_type_check
    CHECK (type IS NULL OR type IN ('DELTA', 'FULL'));
ALTER TABLE data_dumps DROP CONSTRAINT IF EXISTS data_dumps_object_type_check;
ALTER TABLE data_dumps ADD CONSTRAINT data_dumps_object_type_check
    CHECK (object_type IN ('ISSUE'));
ALTER TABLE data_dumps DROP CONSTRAINT IF EXISTS data_dumps_status_check;
ALTER TABLE data_dumps ADD CONSTRAINT data_dumps_status_check
    CHECK (status IN ('UPLOADING', 'UPLOADED', 'IMPORT_FAILED', 'IMPORTED'));
ALTER TABLE data_dumps DROP CONSTRAINT IF EXISTS data_dumps_source_check;
ALTER TABLE data_dumps ADD CONSTRAINT data_dumps_source_check
    CHECK (source IN ('BLR_PAGES', 'TYG', 'BBMP'));

-- issue_import_jobs: total_issues -> total_count, drop error_message, add updated_count,
-- data_dump_ids, created_at and updated_at, and the new source values.
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM information_schema.columns
               WHERE table_name = 'issue_import_jobs' AND column_name = 'total_issues')
       AND NOT EXISTS (SELECT 1 FROM information_schema.columns
                       WHERE table_name = 'issue_import_jobs' AND column_name = 'total_count') THEN
        ALTER TABLE issue_import_jobs RENAME COLUMN total_issues TO total_count;
    END IF;
END $$;
ALTER TABLE IF EXISTS issue_import_jobs DROP COLUMN IF EXISTS error_message;
ALTER TABLE IF EXISTS issue_import_jobs ADD COLUMN IF NOT EXISTS updated_count INTEGER NOT NULL DEFAULT 0;
ALTER TABLE IF EXISTS issue_import_jobs ADD COLUMN IF NOT EXISTS data_dump_ids BIGINT[];
ALTER TABLE IF EXISTS issue_import_jobs ADD COLUMN IF NOT EXISTS created_at TIMESTAMP NOT NULL DEFAULT now();
ALTER TABLE IF EXISTS issue_import_jobs ADD COLUMN IF NOT EXISTS updated_at TIMESTAMP NOT NULL DEFAULT now();
ALTER TABLE IF EXISTS issue_import_jobs DROP CONSTRAINT IF EXISTS issue_import_jobs_source_check;
ALTER TABLE IF EXISTS issue_import_jobs ADD CONSTRAINT issue_import_jobs_source_check
    CHECK (source IN ('BLR_PAGES', 'TYG', 'BBMP'));

-- issue_import_status: new import_status value UPDATED, the new source values, and drop the
-- unique (source, source_issue_id): a record now gets a row in every job that imports it, and
-- imported_issues holds the one-row-per-record rule. Hibernate named that constraint itself,
-- so it is found by its columns.
ALTER TABLE IF EXISTS issue_import_status DROP CONSTRAINT IF EXISTS issue_import_status_import_status_check;
ALTER TABLE IF EXISTS issue_import_status ADD CONSTRAINT issue_import_status_import_status_check
    CHECK (import_status IN ('SUCCESS', 'UPDATED', 'FAILED', 'SKIPPED'));
ALTER TABLE IF EXISTS issue_import_status DROP CONSTRAINT IF EXISTS issue_import_status_source_check;
ALTER TABLE IF EXISTS issue_import_status ADD CONSTRAINT issue_import_status_source_check
    CHECK (source IN ('BLR_PAGES', 'TYG', 'BBMP'));
DO $$
DECLARE
    con TEXT;
BEGIN
    FOR con IN
        SELECT c.conname
        FROM pg_constraint c
        JOIN pg_class t ON t.oid = c.conrelid
        WHERE t.relname = 'issue_import_status'
          AND c.contype = 'u'
          AND (SELECT array_agg(a.attname::text ORDER BY a.attname)
               FROM pg_attribute a
               WHERE a.attrelid = t.oid AND a.attnum = ANY (c.conkey))
              = ARRAY['source', 'source_issue_id']
    LOOP
        EXECUTE format('ALTER TABLE issue_import_status DROP CONSTRAINT %I', con);
    END LOOP;
END $$;
