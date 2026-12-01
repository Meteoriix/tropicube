package fr.tropicube.lobby.commands;

import fr.tropicube.lobby.TropicubeLobby;
import fr.tropicube.lobby.utils.LangHelper;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/** Reconnects a player to the SheepWars instance they just left voluntarily. */
public class SheepwarsRejoinCommand implements CommandExecutor {

    private final TropicubeLobby plugin;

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
        String instanceId = plugin.getPlayerLobbyListener().removeRejoinTarget(playerId);
        if (instanceId == null) {
            player.sendMessage(LangHelper.component(player, "lobby.sw-rejoin-unavailable"));
            return true;
        }

        plugin.getLobbyServerManager().submitIo(() -> {
            var redis = plugin.getRedisManager();
            var instance = redis.exists("sw:game-started:" + instanceId) ? redis.getInstance(instanceId) : null;
            if (instance == null || instance.getServerName() == null) {
                notifyUnavailable(playerId);
                return;
            }
            Bukkit.getScheduler().runTask(plugin, () -> {
                Player active = Bukkit.getPlayer(playerId);
                if (active == null) return;
                active.sendMessage(LangHelper.component(active, "lobby.game-connecting",
                        LangHelper.get(active, "lobby.game-type-sheepwars")));
                plugin.getLobbyServerManager().connectToServer(active, instance.getServerName());
            });
        }).exceptionally(failure -> {
            notifyUnavailable(playerId);
            return null;
        });
        return true;
    }

    private void notifyUnavailable(java.util.UUID playerId) {
        if (!plugin.isEnabled()) return;
        Bukkit.getScheduler().runTask(plugin, () -> {
            Player player = Bukkit.getPlayer(playerId);
            if (player != null) player.sendMessage(LangHelper.component(player, "lobby.sw-rejoin-unavailable"));
        });
    }

    static boolean acceptsArguments(String[] args) {
        return args.length == 0;
    }
}
