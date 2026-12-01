CREATE TABLE IF NOT EXISTS tropicube_match_reward_outbox (
    match_id CHAR(36) NOT NULL,
    player_uuid VARCHAR(36) NOT NULL,
    ended_at BIGINT NOT NULL,
    experience BIGINT NOT NULL,
    won BOOLEAN NOT NULL,
    survived BOOLEAN NOT NULL,
    kills INT NOT NULL,
    sheep_launched INT NOT NULL,
    ranked_season BIGINT,
    rating_delta DOUBLE NOT NULL,
    retry_at BIGINT NOT NULL DEFAULT 0,
    PRIMARY KEY (match_id, player_uuid),
    INDEX idx_match_reward_retry (retry_at, ended_at),
    FOREIGN KEY (player_uuid) REFERENCES tropicube_players(uuid) ON DELETE CASCADE
) ENGINE=InnoDB;
