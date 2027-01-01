ALTER TABLE digest_deliveries
    ADD COLUMN period_type VARCHAR(16),
    ADD COLUMN attempts SMALLINT NOT NULL DEFAULT 1;
