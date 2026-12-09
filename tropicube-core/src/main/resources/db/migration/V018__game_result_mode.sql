SET @tc_result_mode = (
    SELECT COUNT(*) FROM information_schema.columns
    WHERE table_schema = DATABASE() AND table_name = 'tropicube_game_results' AND column_name = 'mode'
);
SET @tc_ddl = IF(@tc_result_mode = 0,
    'ALTER TABLE tropicube_game_results ADD COLUMN mode VARCHAR(32) NULL',
    'SELECT 1');
PREPARE tropicube_migration_statement FROM @tc_ddl;
EXECUTE tropicube_migration_statement;
DEALLOCATE PREPARE tropicube_migration_statement;
