CREATE TABLE IF NOT EXISTS tropicube_sheepwars_hotbar_preferences (
    player_uuid VARCHAR(36) PRIMARY KEY,
    sword_slot TINYINT NOT NULL DEFAULT 0,
    bow_slot TINYINT NOT NULL DEFAULT 2,
    arrow_slot TINYINT NOT NULL DEFAULT 1,
    sheep_slot TINYINT NOT NULL DEFAULT 3,
    FOREIGN KEY (player_uuid) REFERENCES tropicube_players(uuid) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
