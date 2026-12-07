ALTER TABLE series_revision
    ADD COLUMN revision_number bigint NOT NULL DEFAULT 0;

CREATE INDEX series_revision_version_idx
    ON series_revision (wallet_id, series_id, start_index, revision_number);
