package fr.tropicube.core.statistics;

import fr.tropicube.core.managers.DatabaseManager;
import fr.tropicube.docker.client.RedisManager;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;

/** Reconciles committed game results if the originating Paper plugin stops before publishing READY. */
public final class GameReturnReceipts {
    private final DatabaseManager database;
    private final RedisManager redis;
    private final AtomicBoolean running = new AtomicBoolean();

    public GameReturnReceipts(DatabaseManager database, RedisManager redis) {
        this.database = database;
        this.redis = redis;
    }

    /** Inserts the receipt on the same connection and transaction as the result. */
    public static void enqueue(Connection connection, UUID matchId, String instanceId, long readyAfter) throws SQLException {
        if (instanceId == null || instanceId.isBlank()) return;
        try (var insert = connection.prepareStatement("""
                INSERT INTO tropicube_game_return_receipts(match_id, instance_id, ready_after)
                VALUES (?, ?, ?)
                """)) {
            insert.setString(1, matchId.toString());
            insert.setString(2, instanceId);
            insert.setLong(3, readyAfter);
            insert.executeUpdate();
        }
    }

    /** Processes a bounded batch off Paper. Redis publication is idempotent across Core instances. */
    public CompletableFuture<Void> drain() {
        if (!running.compareAndSet(false, true)) return CompletableFuture.completedFuture(null);
        return database.<Void>supplyAsync(() -> {
            var receipts = new ArrayList<Receipt>();
            try (var connection = database.getConnection(); var select = connection.prepareStatement("""
                    SELECT match_id, instance_id FROM tropicube_game_return_receipts
                    WHERE ready_after <= ? ORDER BY ready_after, match_id LIMIT 32
                    """)) {
                select.setLong(1, System.currentTimeMillis());
                try (var rows = select.executeQuery()) {
                    while (rows.next()) receipts.add(new Receipt(rows.getString(1), rows.getString(2)));
                }
            }
            for (Receipt receipt : receipts) {
                reconcile(receipt);
            }
            return null;
        }).whenComplete((ignored, failure) -> running.set(false));
    }

    private void reconcile(Receipt receipt) throws SQLException {
        String id = receipt.instanceId();
        if (redis.getInstance(id) != null) {
            String state = redis.getGameReturn(id);
            if (!"READY".equals(state)) {
                // A live Paper instance owns the tick-based presentation. PENDING means it finished.
                if (!"PENDING".equals(state) && redis.exists("health:backend:" + id)) {
                    database.executeUpdate("""
                            UPDATE tropicube_game_return_receipts SET ready_after = ?
                            WHERE match_id = ? AND ready_after < ?
                            """, System.currentTimeMillis() + 15_000, receipt.matchId(), System.currentTimeMillis());
                    return;
                }
                redis.requestGameReturn(id, true);
            }
        }
        database.executeUpdate("DELETE FROM tropicube_game_return_receipts WHERE match_id = ?", receipt.matchId());
    }

    private record Receipt(String matchId, String instanceId) {}
}
