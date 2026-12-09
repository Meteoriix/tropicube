package fr.tropicube.velocity.managers;

import com.velocitypowered.api.proxy.ConnectionRequestBuilder;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.RegisteredServer;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/** Transfers players waiting for an existing instance, with priority for eligible VIP players. */
public class QueueManager {
    private final ProxyServer proxy;
    private final TropiServerManager serverManager;
    private final VelocityLanguageManager language;
    private final Map<String, InstanceQueue> queues = new HashMap<>();
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
    private long sequence;
    private boolean stopped;

    public QueueManager(ProxyServer proxy, TropiServerManager serverManager, VelocityLanguageManager language) {
        this.proxy = proxy;
        this.serverManager = serverManager;
        this.language = language;
        scheduler.scheduleWithFixedDelay(this::processQueues, 5, 5, TimeUnit.SECONDS);
    }

    public void addToQueue(Player player, String instanceId, boolean vip) {
        UUID playerId = player.getUniqueId();
        int position;
        synchronized (queues) {
            if (stopped) return;
            position = queues.computeIfAbsent(instanceId, ignored -> new InstanceQueue()).add(playerId, vip, sequence++);
        }
        if (position == 0) {
            player.sendMessage(language.getComponent(playerId, "proxy.queue-already"));
        } else {
            String key = vip ? "proxy.queue-added-vip" : "proxy.queue-added";
            player.sendMessage(language.getComponent(playerId, key, position));
        }
    }

    public void removeFromQueue(UUID playerId) {
        synchronized (queues) {
            queues.values().removeIf(queue -> {
                queue.remove(playerId);
                return queue.isEmpty();
            });
        }
    }

    private void processQueues() {
        List<String> instanceIds;
        synchronized (queues) {
            instanceIds = List.copyOf(queues.keySet());
        }
        instanceIds.forEach(this::process);
    }

    private void process(String instanceId) {
        var instance = serverManager.getInstanceById(instanceId).orElse(null);
        if (instance == null) {
            InstanceQueue removed;
            synchronized (queues) {
                removed = queues.remove(instanceId);
            }
            if (removed != null) {
                removed.waitingInOrder().forEach(entry -> proxy.getPlayer(entry.playerId()).ifPresent(player ->
                        player.sendMessage(language.getComponent(entry.playerId(), "proxy.queue-server-unavailable"))));
            }
            return;
        }
        if (!instance.isJoinable()) return;
        proxy.getServer(instance.getServerName()).ifPresent(server -> transferNext(instanceId, server));
    }

    private void transferNext(String instanceId, RegisteredServer server) {
        InstanceQueue.Entry entry;
        List<InstanceQueue.Entry> waiting;
        synchronized (queues) {
            InstanceQueue queue = queues.get(instanceId);
            if (queue == null) return;
            entry = queue.beginTransfer();
            if (entry == null) return;
            waiting = queue.waitingInOrder();
        }

        UUID playerId = entry.playerId();
        var player = proxy.getPlayer(playerId).orElse(null);
        if (player == null) {
            complete(instanceId, entry, false);
        } else {
            connect(player, server).whenComplete((result, failure) -> {
                if (failure == null && result != null && result.isSuccessful()) {
                    if (complete(instanceId, entry, false) != InstanceQueue.Completion.IGNORED
                            && proxy.getPlayer(playerId).orElse(null) == player) {
                        player.sendMessage(language.getComponent(playerId, "proxy.queue-turn", server.getServerInfo().getName()));
                    }
                } else if (complete(instanceId, entry, proxy.getPlayer(playerId).orElse(null) == player)
                        == InstanceQueue.Completion.REQUEUED) {
                    player.sendMessage(language.getComponent(playerId, "proxy.queue-transfer-failed"));
                }
            });
        }
        for (int i = 0; i < waiting.size(); i++) {
            UUID queuedId = waiting.get(i).playerId();
            int position = i + 1;
            proxy.getPlayer(queuedId).ifPresent(queued ->
                    queued.sendMessage(language.getComponent(queuedId, "proxy.queue-position", position)));
        }
    }

    private static CompletableFuture<ConnectionRequestBuilder.Result> connect(Player player, RegisteredServer server) {
        try {
            return player.createConnectionRequest(server).connect();
        } catch (RuntimeException failure) {
            return CompletableFuture.failedFuture(failure);
        }
    }

    private InstanceQueue.Completion complete(String instanceId, InstanceQueue.Entry entry, boolean retry) {
        synchronized (queues) {
            InstanceQueue queue = queues.get(instanceId);
            if (queue == null) return InstanceQueue.Completion.IGNORED;
            InstanceQueue.Completion result = queue.completeTransfer(entry, retry);
            if (queue.isEmpty()) queues.remove(instanceId);
            return result;
        }
    }

    public void shutdown() {
        synchronized (queues) {
            stopped = true;
            queues.clear();
        }
        scheduler.shutdownNow();
    }
}
