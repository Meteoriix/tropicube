package fr.tropicube.core.progression;

import fr.tropicube.core.clan.ClanService;
import fr.tropicube.core.managers.DatabaseManager;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;

/** Stores match rewards with the result and replays each player's effects in a single transaction. */
public final class MatchRewardOutbox {
    private static final System.Logger LOGGER = System.getLogger(MatchRewardOutbox.class.getName());
    private final DatabaseManager database;
    private final NetworkProgressionService progression;
    private final MissionService missions;
    private final ClanService clans;
    private final java.util.function.Consumer<UUID> refreshDisplay;
    private final AtomicBoolean draining = new AtomicBoolean();

    public MatchRewardOutbox(DatabaseManager database, NetworkProgressionService progression,
                             MissionService missions, ClanService clans,
                             java.util.function.Consumer<UUID> refreshDisplay) {
        this.database = database;
        this.progression = progression;
        this.missions = missions;
        this.clans = clans;
        this.refreshDisplay = refreshDisplay;
    }

    /** Immutable effects for one player, committed with the original match. */
    public record Reward(UUID matchId, UUID playerId, Instant endedAt, long experience, boolean won,
                         boolean survived, int kills, int sheepLaunched, Long rankedSeason, double ratingDelta) {}

    /** Stages the reward without committing the caller's match transaction. */
    public static void enqueue(Connection connection, Reward reward) throws SQLException {
        try (var insert = connection.prepareStatement("""
                INSERT INTO tropicube_match_reward_outbox
                    (match_id, player_uuid, ended_at, experience, won, survived, kills, sheep_launched,
                     ranked_season, rating_delta)
                SELECT ?, uuid, ?, ?, ?, ?, ?, ?, ?, ? FROM tropicube_players WHERE uuid = ?
                """)) {
            insert.setString(1, reward.matchId().toString());
            insert.setLong(2, reward.endedAt().toEpochMilli());
            insert.setLong(3, reward.experience());
            insert.setBoolean(4, reward.won());
            insert.setBoolean(5, reward.survived());
            insert.setInt(6, reward.kills());
            insert.setInt(7, reward.sheepLaunched());
            insert.setObject(8, reward.rankedSeason(), java.sql.Types.BIGINT);
            insert.setDouble(9, reward.ratingDelta());
            insert.setString(10, reward.playerId().toString());
            insert.executeUpdate();
        }
    }

    /** Processes a bounded batch on the database executor. Other Core instances can also drain it. */
    public CompletableFuture<Void> drain() {
        if (!draining.compareAndSet(false, true)) return CompletableFuture.completedFuture(null);
        return database.<Void>supplyAsync(() -> {
            var ready = new ArrayList<Reward>();
            try (var connection = database.getConnection(); var select = connection.prepareStatement("""
                    SELECT * FROM tropicube_match_reward_outbox WHERE retry_at <= ? ORDER BY retry_at, ended_at LIMIT 32
                    """)) {
                select.setLong(1, System.currentTimeMillis());
                try (var rows = select.executeQuery()) {
                    while (rows.next()) ready.add(read(rows));
                }
            }
            for (Reward reward : ready) {
                try {
                    if (apply(reward)) refreshDisplay.accept(reward.playerId());
                } catch (SQLException | RuntimeException failure) {
                    LOGGER.log(System.Logger.Level.WARNING, "Récompense de partie en attente : " + reward.matchId(), failure);
                    database.executeUpdate("""
                            UPDATE tropicube_match_reward_outbox SET retry_at = ? WHERE match_id = ? AND player_uuid = ?
                            """, System.currentTimeMillis() + 30_000, reward.matchId().toString(), reward.playerId().toString());
                }
            }
            return null;
        }).whenComplete((ignored, failure) -> draining.set(false));
    }

    private boolean apply(Reward reward) throws SQLException {
        try (var connection = database.getConnection()) {
            connection.setAutoCommit(false);
            try (var claim = connection.prepareStatement("""
                    DELETE FROM tropicube_match_reward_outbox WHERE match_id = ? AND player_uuid = ?
                    """)) {
                claim.setString(1, reward.matchId().toString());
                claim.setString(2, reward.playerId().toString());
                if (claim.executeUpdate() == 0) {
                    connection.rollback();
                    return false;
                }
                UUID player = reward.playerId();
                progression.addInTransaction(connection, player, reward.experience());
                missions.progressMatchInTransaction(connection, player, reward.endedAt(), Map.of(
                        "MATCH_PLAYED", 1L, "MATCH_WON", reward.won() ? 1L : 0L,
                        "MATCH_SURVIVED", reward.survived() ? 1L : 0L,
                        "PLAYER_KILL", (long) reward.kills(), "SHEEP_LAUNCHED", (long) reward.sheepLaunched()));
                clans.contributeInTransaction(connection, player, reward.experience());
                if (reward.rankedSeason() != null) {
                    clans.recordRankedResultInTransaction(connection, player, reward.rankedSeason(), reward.ratingDelta());
                }
                connection.commit();
                return true;
            } catch (SQLException | RuntimeException failure) {
                connection.rollback();
                throw failure;
            }
        }
    }

    private static Reward read(ResultSet row) throws SQLException {
        return new Reward(UUID.fromString(row.getString("match_id")), UUID.fromString(row.getString("player_uuid")),
                Instant.ofEpochMilli(row.getLong("ended_at")), row.getLong("experience"), row.getBoolean("won"),
                row.getBoolean("survived"), row.getInt("kills"), row.getInt("sheep_launched"),
                row.getObject("ranked_season", Long.class), row.getDouble("rating_delta"));
    }
}
