CREATE TABLE IF NOT EXISTS tropicube_game_favorites (
    player_uuid VARCHAR(36) NOT NULL,
    game_type VARCHAR(64) NOT NULL,
    game_mode VARCHAR(24) NOT NULL,
    PRIMARY KEY (player_uuid, game_type, game_mode),
    FOREIGN KEY (player_uuid) REFERENCES tropicube_players(uuid) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
