package fr.tropicube.lobby.commands;

import fr.tropicube.lobby.TropicubeLobby;
import fr.tropicube.lobby.utils.LangHelper;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.IllegalPluginAccessException;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Requests a return to the last SheepWars instance while the player remains in the lobby. */
public class SheepwarsRejoinCommand implements CommandExecutor {

    private final TropicubeLobby plugin;
    private final Map<UUID, Player> attempts = new HashMap<>();

    public SheepwarsRejoinCommand(TropicubeLobby plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) return true;
        if (!acceptsArguments(args)) {
            return false;
        }

        var playerId = player.getUniqueId();
        String instanceId = plugin.getPlayerLobbyListener().getRejoinTarget(playerId);
        if (instanceId == null) {
            player.sendMessage(LangHelper.component(player, "lobby.sw-rejoin-unavailable"));
            return true;
        }

        if (attempts.get(playerId) == player) {
            player.sendMessage(LangHelper.component(player, "lobby.sw-rejoin-pending"));
            return true;
        }
        attempts.put(playerId, player);
        var target = new java.util.concurrent.atomic.AtomicReference<fr.tropicube.docker.model.ServerInstance>();
        plugin.getLobbyServerManager().submitIo(() -> {
            var redis = plugin.getRedisManager();
            if (instanceId.equals(redis.get("sw:left-game:" + playerId))
                    && redis.exists("sw:game-started:" + instanceId)) target.set(redis.getInstance(instanceId));
        }).orTimeout(5, java.util.concurrent.TimeUnit.SECONDS).whenComplete((ignored, failure) -> {
            try {
                Bukkit.getScheduler().runTask(plugin, () -> finish(player, instanceId, target.get(), failure));
            } catch (IllegalPluginAccessException stopped) {
                // Paper disabled the lobby while the request was in flight.
            }
        });
        return true;
    }

    private void finish(Player player, String instanceId, fr.tropicube.docker.model.ServerInstance instance, Throwable failure) {
        UUID playerId = player.getUniqueId();
        if (attempts.get(playerId) != player) return;
        if (Bukkit.getPlayer(playerId) != player) {
            attempts.remove(playerId, player);
            return;
        }
        if (failure != null || instance == null || instance.getServerName() == null) {
            attempts.remove(playerId, player);
            if (failure == null && instance == null) {
                plugin.getPlayerLobbyListener().clearRejoinTarget(playerId, instanceId);
            }
            player.sendMessage(LangHelper.component(player, failure == null
                    ? "lobby.sw-rejoin-unavailable" : "lobby.sw-rejoin-retry"));
            return;
        }
        player.sendMessage(LangHelper.component(player, "lobby.game-connecting",
                LangHelper.get(player, "lobby.game-type-sheepwars")));
        plugin.getLobbyServerManager().publishProxyCommand(playerId,
                "REJOIN_SHEEPWARS:" + playerId + ":" + instanceId, "lobby.sw-rejoin-retry");
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (attempts.remove(playerId, player) && Bukkit.getPlayer(playerId) == player) {
                player.sendMessage(LangHelper.component(player, "lobby.sw-rejoin-retry"));
            }
        }, 100L);
    }

    static boolean acceptsArguments(String[] args) {
        return args.length == 0;
    }
}
