package fr.tropicube.core.util;

import org.bukkit.plugin.Plugin;

import java.time.Duration;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.logging.Level;

/** Bounded, ordered lane for an individual Paper plugin's blocking I/O operations. */
public final class BackendIo implements AutoCloseable {
    private final Plugin plugin;
    private final ThreadPoolExecutor executor;

    public BackendIo(Plugin plugin) {
        this.plugin = plugin;
        this.executor = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new ArrayBlockingQueue<>(256),
                Thread.ofPlatform().daemon(true).name(plugin.getName() + "-io").factory());
    }

    /** Submits work on the plugin's I/O lane and reports rejection as a failed future. */
    public CompletableFuture<Void> submit(Runnable operation) {
        return supply(() -> {
            operation.run();
            return null;
        });
    }

    /** Submits work that returns a value on the ordered I/O lane. */
    public <T> CompletableFuture<T> supply(Supplier<T> operation) {
        var task = new IoTask<>(operation, new CompletableFuture<>());
        try {
            executor.execute(task);
        } catch (RejectedExecutionException failure) {
            task.result().completeExceptionally(failure);
        }
        return task.result();
    }

    /** Stops admission and gives already accepted writes a bounded time to finish. */
    public boolean drain(Duration timeout) {
        executor.shutdown();
        try {
            if (executor.awaitTermination(timeout.toMillis(), TimeUnit.MILLISECONDS)) return true;
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
        }
        close();
        return false;
    }

    /** Runs a noncritical operation, logging its failure while the plugin is active. */
    public void run(Runnable operation) {
        submit(operation).exceptionally(failure -> {
            if (plugin.isEnabled()) plugin.getLogger().log(Level.WARNING, "Backend I/O failed", failure);
            return null;
        });
    }

    @Override
    public void close() {
        for (Runnable pending : executor.shutdownNow()) {
            ((IoTask<?>) pending).result().cancel(false);
        }
    }

    private record IoTask<T>(Supplier<T> operation, CompletableFuture<T> result) implements Runnable {
        @Override
        public void run() {
            if (result.isCancelled()) return;
            try {
                result.complete(operation.get());
            } catch (Throwable failure) {
                result.completeExceptionally(failure);
            }
        }
    }
}
