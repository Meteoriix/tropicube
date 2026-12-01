package fr.tropicube.lobby.commands;

import com.google.gson.Gson;
import fr.tropicube.docker.model.MatchmakingRequest;
import fr.tropicube.lobby.TropicubeLobby;
import fr.tropicube.lobby.utils.LangHelper;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** Routes a party leader to Quick Play or either shared-rating ranked queue. */
public final class SheepWarsQueueCommand implements CommandExecutor {
    private final TropicubeLobby plugin;
    private final Gson gson = new Gson();
    private final java.util.Map<UUID, UUID> pending = new java.util.HashMap<>();

    public SheepWarsQueueCommand(TropicubeLobby plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) return true;
        Queue queue = resolve(command.getName(), args);
        if (queue == null) {
            player.sendMessage(LangHelper.component(player, "lobby.sheepwars-queue-usage"));
            return true;
        }
        UUID playerId = player.getUniqueId();
        if (pending.containsKey(playerId)) return true;
        UUID requestId = UUID.randomUUID();
        pending.put(playerId, requestId);
        player.sendMessage(LangHelper.component(player, "lobby.game-queue-searching", queueLabel(player, queue)));
        Bukkit.getAsyncScheduler().runNow(plugin, task -> inspect(playerId, requestId, queue));
        return true;
    }

    private void inspect(UUID playerId, UUID requestId, Queue queue) {
        try {
            var party = plugin.getRedisManager().getParty(playerId);
            if (party != null && !party.isLeader(playerId)) {
                respond(playerId, requestId, queue, "lobby.sheepwars-queue-leader-only");
                return;
            }
            int size = party == null ? 1 : party.members().size();
            if (size > queue.maximumPartySize()) {
                respond(playerId, requestId, queue, "lobby.sheepwars-queue-party-too-large", size);
                return;
            }
            List<UUID> members = MatchmakingRequest.followingMembers(party, playerId);
            if (!queue.ranked()) {
                publish(playerId, requestId, queue, 1500, members);
                return;
            }
            for (UUID member : members) {
                String penalty = plugin.getRedisManager().get("sw:ranked-penalty:" + member);
                if (penalty == null) continue;
                long seconds = (Long.parseLong(penalty) - System.currentTimeMillis() + 999) / 1000;
                if (seconds > 0) {
                    respond(playerId, requestId, queue, "lobby.sheepwars-queue-penalty", seconds);
                    return;
                }
            }
            plugin.getCore().getProfileService().view(playerId, playerId)
                    .orTimeout(5, TimeUnit.SECONDS).whenComplete((profile, failure) -> {
                        if (failure != null || profile == null) {
                            respond(playerId, requestId, queue, "lobby.game-start-failed");
                        } else if (plugin.isEnabled()) {
                            Bukkit.getAsyncScheduler().runNow(plugin, task ->
                                    publish(playerId, requestId, queue, profile.rating(), members));
                        }
                    });
        } catch (RuntimeException failure) {
            respond(playerId, requestId, queue, "lobby.game-start-failed");
        }
    }

    private void publish(UUID playerId, UUID requestId, Queue queue, double rating, List<UUID> members) {
        try {
            var request = new MatchmakingRequest(playerId, queue.templateId(), rating,
                    System.currentTimeMillis(), members);
            var redis = plugin.getRedisManager();
            redis.set(MatchmakingRequest.REQUEST_PREFIX + requestId, gson.toJson(request),
                    MatchmakingRequest.REQUEST_TTL_SECONDS);
            redis.publishCommand("PROXY", "REQUEST_MATCHMAKING:" + requestId);
            awaitReply(playerId, requestId, queue, System.nanoTime() + TimeUnit.SECONDS.toNanos(10));
        } catch (RuntimeException failure) {
            respond(playerId, requestId, queue, "lobby.game-start-failed");
        }
    }

    private void awaitReply(UUID playerId, UUID requestId, Queue queue, long deadline) {
        Bukkit.getAsyncScheduler().runDelayed(plugin, task -> {
            try {
                String reply = plugin.getRedisManager().get(MatchmakingRequest.REPLY_PREFIX + requestId);
                if ("true".equals(reply)) {
                    respond(playerId, requestId, queue, null);
                } else if (reply != null || System.nanoTime() >= deadline) {
                    respond(playerId, requestId, queue, "lobby.game-start-failed");
                } else {
                    awaitReply(playerId, requestId, queue, deadline);
                }
            } catch (RuntimeException failure) {
                respond(playerId, requestId, queue, "lobby.game-start-failed");
            }
        }, 250, TimeUnit.MILLISECONDS);
    }

    private void respond(UUID playerId, UUID requestId, Queue queue, String errorKey, Object... args) {
        if (!plugin.isEnabled()) return;
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (!pending.remove(playerId, requestId)) return;
            Player player = Bukkit.getPlayer(playerId);
            if (player == null) return;
            if (errorKey != null) {
                player.sendMessage(LangHelper.component(player, errorKey, args));
                return;
            }
            player.sendMessage(LangHelper.component(player, "lobby.sheepwars-queue-joined", queueLabel(player, queue)));
            plugin.getGuiManager().showHint(player, queue.ranked() ? "COMPETITIVE_QUEUE" : "QUICK_PLAY",
                    queue.ranked() ? "lobby.hint-competitive" : "lobby.hint-quick-play");
        });
    }

    private String queueLabel(Player player, Queue queue) {
        if (!queue.ranked()) return LangHelper.get(player, "sw.summary-mode-quick-play");
        return "4v4".equals(queue.label()) ? LangHelper.get(player, "sw.summary-mode-ranked-4v4")
                : LangHelper.get(player, "sw.summary-mode-ranked-8v8");
    }

    private Queue resolve(String command, String[] args) {
        if (command.equalsIgnoreCase("quickplay")) return new Queue("sheepwars", "", 4, false);
        if (args.length != 1) return null;
        return switch (args[0].toLowerCase(Locale.ROOT)) {
            case "4v4" -> new Queue("sheepwars-ranked-4v4", "4v4", 2, true);
            case "8v8" -> new Queue("sheepwars-ranked-8v8", "8v8", 4, true);
            default -> null;
        };
    }

    private record Queue(String templateId, String label, int maximumPartySize, boolean ranked) {}
}
