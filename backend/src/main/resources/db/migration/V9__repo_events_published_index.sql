CREATE INDEX idx_repo_events_repository_published
    ON repo_events (repository_id, published_at DESC);
