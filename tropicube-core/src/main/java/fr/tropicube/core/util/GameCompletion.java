package fr.tropicube.core.util;

import org.bukkit.plugin.Plugin;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.logging.Level;

/** Delivers a frozen match result and reconciles the Redis handoff independently of player return. */
public final class GameCompletion {
    private final Plugin plugin;
    private final BackendIo io;
    private final UUID matchId;
    private final Supplier<? extends CompletableFuture<?>> persist;
    private final Runnable requestReturn;
    private final Runnable allowRemoval;
    private final CompletableFuture<Void> presentation = new CompletableFuture<>();
    private boolean returned;
    private boolean persisted;

    public GameCompletion(Plugin plugin, BackendIo io, UUID matchId, Supplier<? extends CompletableFuture<?>> persist,
                          Runnable requestReturn, Runnable allowRemoval) {
        this.plugin = plugin;
        this.io = io;
        this.matchId = matchId;
        this.persist = persist;
        this.requestReturn = requestReturn;
        this.allowRemoval = allowRemoval;
    }

    /** Starts persistence now, allowing player return only after the presentation has ended. */
    public void start(long presentationTicks) {
        if (presentationTicks == 0) presentation.complete(null);
        else plugin.getServer().getScheduler().runTaskLater(plugin, () -> presentation.complete(null), presentationTicks);
        attempt(1);
    }

    private void attempt(int delay) {
        if (!plugin.isEnabled()) return;
        CompletableFuture<Void> returning = returned ? CompletableFuture.completedFuture(null)
                : presentation.thenCompose(ignored -> io.submit(() -> {
                    requestReturn.run();
                    returned = true;
                }));
        CompletableFuture<?> persistence;
        try {
            persistence = persisted ? CompletableFuture.completedFuture(null)
                    : persist.get().thenRun(() -> persisted = true);
        } catch (RuntimeException failure) {
            persistence = CompletableFuture.failedFuture(failure);
        }
        CompletableFuture.allOf(returning, persistence).thenCompose(ignored -> io.submit(allowRemoval))
                .whenComplete((ignored, failure) -> {
                    if (failure == null || !plugin.isEnabled()) return;
                    plugin.getLogger().log(Level.WARNING, "Résultat ou transfert en attente pour la partie " + matchId, failure);
                    plugin.getServer().getAsyncScheduler().runDelayed(plugin,
                            task -> attempt(Math.min(30, delay * 2)), delay, TimeUnit.SECONDS);
                });
    }
}
