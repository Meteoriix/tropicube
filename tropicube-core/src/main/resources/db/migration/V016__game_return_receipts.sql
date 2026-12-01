CREATE TABLE IF NOT EXISTS tropicube_game_return_receipts (
    match_id CHAR(36) NOT NULL PRIMARY KEY,
    instance_id CHAR(36) NOT NULL,
    ready_after BIGINT NOT NULL,
    INDEX idx_game_return_ready (ready_after)
) ENGINE=InnoDB;
