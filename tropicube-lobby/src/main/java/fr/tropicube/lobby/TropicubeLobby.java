package fr.tropicube.lobby;

import fr.tropicube.core.util.MessageStyle;
import fr.tropicube.core.util.ConfigUpdater;
import fr.tropicube.docker.client.RedisManager;
import fr.tropicube.lobby.commands.FlyModeCommand;
import fr.tropicube.lobby.commands.HubCommand;
import fr.tropicube.lobby.commands.LangCommand;
import fr.tropicube.lobby.commands.PlayNextCommand;
import fr.tropicube.lobby.commands.ReplayConfirmCommand;
import fr.tropicube.lobby.commands.ServersCommand;
import fr.tropicube.lobby.commands.SheepwarsRejoinCommand;
import fr.tropicube.lobby.commands.SheepWarsQueueCommand;
import fr.tropicube.lobby.commands.VipCommand;
import fr.tropicube.lobby.gui.GuiManager;
import fr.tropicube.lobby.listeners.GuiClickListener;
import fr.tropicube.lobby.listeners.LobbyProtectionListener;
import fr.tropicube.lobby.listeners.PlayerLobbyListener;
import fr.tropicube.lobby.managers.LobbyScoreboardManager;
import fr.tropicube.lobby.managers.LobbyServerManager;
import fr.tropicube.lobby.managers.LobbyVisibilityManager;
import fr.tropicube.core.TropicubeCore;
import fr.tropicube.core.ui.MenuTemplateRegistry;
import fr.tropicube.core.ui.UiReloadParticipant;
import org.bukkit.Bukkit;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.util.Objects;
import java.util.logging.Level;

/**
 * Lobby Paper entry point. It configures the welcome experience,
 * selection menus and communication with dynamic instances.
 */
public class TropicubeLobby extends JavaPlugin {

    private fr.tropicube.lobby.managers.PartyBeaconHunt beaconHunt;

    private static TropicubeLobby instance;

    private RedisManager redisManager;
    private LobbyServerManager lobbyServerManager;
    private GuiManager guiManager;
    private fr.tropicube.lobby.gui.GameDiscoveryMenus discoveryMenus;
    private fr.tropicube.lobby.gui.CosmeticMenus cosmeticMenus;
    private fr.tropicube.lobby.cosmetic.CosmeticEffects cosmeticEffects;
    private fr.tropicube.lobby.gui.ClanMenuController clanMenus;
    public fr.tropicube.lobby.gui.ClanMenuController getClanMenus() { return clanMenus; }
    private PlayerLobbyListener playerLobbyListener;
    private LobbyScoreboardManager scoreboardManager;
    private LobbyVisibilityManager visibilityManager;
    private TropicubeCore core;
    private MenuTemplateRegistry menuTemplates;

    @Override
    public void onEnable() {
        TropicubeCore corePlugin = (TropicubeCore) getServer().getPluginManager().getPlugin("TropicubeCore");
        if (corePlugin == null) { getServer().getPluginManager().disablePlugin(this); return; }
        saveDefaultConfig();
        String host = getConfig().getString("redis.host", "localhost");
        int port = getConfig().getInt("redis.port", 6379);
        String password = System.getenv("TROPICUBE_REDIS_PASSWORD");
        if (password == null || password.isBlank()) password = getConfig().getString("redis.password", "");
        redisManager = new RedisManager(host, port, password);
        corePlugin.initializeBackend(this, redisManager::initialize, this::finishStartup);
    }

    private void finishStartup() {
        instance = this;
        saveDefaultConfig();
        try {
            File lobbyConfig = new File(getDataFolder(), "config.yml");
            ConfigUpdater.migrateRootSection(lobbyConfig, "guilds", "clans");
            ConfigUpdater.update(this, "config.yml", lobbyConfig);
            reloadConfig();
        } catch (Exception e) {
            getLogger().warning(MessageStyle.log("tc", "CONFIG", "<yellow>config.yml: " + e.getMessage()));
        }

        // Init Redis
        // Managers
        lobbyServerManager = new LobbyServerManager(this, redisManager);
        guiManager = new GuiManager(this);
        menuTemplates = new MenuTemplateRegistry(this);
        getServer().getServicesManager().register(UiReloadParticipant.class, menuTemplates, this,
                org.bukkit.plugin.ServicePriority.Normal);
        scoreboardManager = new LobbyScoreboardManager(this);
        if (!(Bukkit.getPluginManager().getPlugin("TropicubeCore") instanceof TropicubeCore loadedCore)) {
            getLogger().severe("TropicubeCore est requis pour les préférences du lobby.");
            Bukkit.getPluginManager().disablePlugin(this);
            return;
        }
        core = loadedCore;
        try {
            fr.tropicube.lobby.gui.VipShopGUI.validateConfiguration(this);
            clanMenus = new fr.tropicube.lobby.gui.ClanMenuController(this);
            Bukkit.getPluginManager().registerEvents(clanMenus, this);
            beaconHunt = new fr.tropicube.lobby.managers.PartyBeaconHunt(this);
            Bukkit.getPluginManager().registerEvents(beaconHunt, this);
        } catch (IllegalArgumentException exception) {
            getLogger().severe("Configuration Lobby invalide : " + exception.getMessage());
            Bukkit.getPluginManager().disablePlugin(this);
            return;
        }
        core.getPlayerCenterMenu().setSettingsOpener(guiManager::openSettings);
        discoveryMenus = new fr.tropicube.lobby.gui.GameDiscoveryMenus(this);
        Bukkit.getPluginManager().registerEvents(discoveryMenus, this);
        cosmeticEffects = new fr.tropicube.lobby.cosmetic.CosmeticEffects(this);
        cosmeticMenus = new fr.tropicube.lobby.gui.CosmeticMenus(this);
        Bukkit.getPluginManager().registerEvents(cosmeticEffects, this);
        Bukkit.getPluginManager().registerEvents(cosmeticMenus, this);
        core.getPlayerCenterMenu().setLobbyOpeners(cosmeticMenus::openWardrobe, discoveryMenus::openProgression, discoveryMenus::openGuide);
        visibilityManager = new LobbyVisibilityManager(this, core);

        // Listeners
        playerLobbyListener = new PlayerLobbyListener(this);
        Bukkit.getPluginManager().registerEvents(playerLobbyListener, this);
        Bukkit.getPluginManager().registerEvents(new LobbyProtectionListener(this), this);
        Bukkit.getPluginManager().registerEvents(new GuiClickListener(this), this);

        // Commandes
        registerCommands();

        // Refreshing server data every 5 s + updating open GUIs.
        Bukkit.getScheduler().runTaskTimerAsynchronously(this, () -> {
            lobbyServerManager.refreshServerList();
            Bukkit.getScheduler().runTask(this, () -> {
                guiManager.refreshOpenServerGuis();
                scoreboardManager.refreshAll();
            });
        }, 0L, 100L);

        // Listening to proxy responses (failed to create/stop custom game).
        redisManager.subscribeToCommands(message -> {
            // Format: "LOBBY:CREATE_HOST_FAILED:<uuid>"
            if (message.startsWith("LOBBY:CREATE_HOST_FAILED:")) {
                String uuidStr = message.substring("LOBBY:CREATE_HOST_FAILED:".length());
                notifyPlayer(uuidStr, "lobby.custom-game-failed");
                return;
            }
            // Format: "LOBBY:STOP_HOST_FAILED:<uuid>"
            if (message.startsWith("LOBBY:STOP_HOST_FAILED:")) {
                String uuidStr = message.substring("LOBBY:STOP_HOST_FAILED:".length());
                notifyPlayer(uuidStr, "lobby.host-stop-failed");
                return;
            }
            // Format: "LOBBY:CREATE_HOST_EXISTS:<uuid>"
            if (message.startsWith("LOBBY:CREATE_HOST_EXISTS:")) {
                String uuidStr = message.substring("LOBBY:CREATE_HOST_EXISTS:".length());
                notifyPlayer(uuidStr, "lobby.host-already-exists");
                return;
            }
            if (message.startsWith("LOBBY:MATCHMAKING_CHANGED:")) {
                String rawId = message.substring("LOBBY:MATCHMAKING_CHANGED:".length());
                try {
                    var playerId = java.util.UUID.fromString(rawId);
                    Bukkit.getScheduler().runTask(this, () -> {
                        if (Bukkit.getPlayer(playerId) != null) scoreboardManager.refreshQueue(playerId);
                    });
                } catch (IllegalArgumentException ignored) {
                    // Ignore older or malformed notifications. The normal refresh will read current state.
                }
                return;
            }
            // Format: "LOBBY:GAME_START_FAILED:<uuid>"
            if (message.startsWith("LOBBY:GAME_START_FAILED:")) {
                String uuidStr = message.substring("LOBBY:GAME_START_FAILED:".length());
                notifyPlayer(uuidStr, "lobby.game-start-failed");
            }
        });

        // Synchronizes localized elements when a language changes from the
        // lobby menu, /lang or another network instance.
        redisManager.subscribeToPlayerEvents(message -> {
            if (message.startsWith("NICK_APPLY:") || message.startsWith("NICK_RESET:")
                    || message.startsWith("NICK_CLEAR:") || message.startsWith("GRADE_LOADED:")
                    || message.startsWith("GRADE_CHANGED:")) {
                String payload = message.substring(message.indexOf(':') + 1);
                try {
                    java.util.UUID playerId = java.util.UUID.fromString(payload);
                    Bukkit.getScheduler().runTaskLater(this, () -> {
                        org.bukkit.entity.Player player = Bukkit.getPlayer(playerId);
                        if (player != null) {
                            scoreboardManager.updateTablist(player);
                            playerLobbyListener.setupHotbar(player);
                        }
                    }, 2L);
                } catch (IllegalArgumentException e) {
                    getLogger().warning(MessageStyle.log("tc", "LOBBY", "<yellow>Événement d'identité avec UUID invalide : " + payload));
                }
                return;
            }
            if (!message.startsWith("LANG_CHANGED:")) return;
            String payload = message.substring("LANG_CHANGED:".length());
            int separator = payload.indexOf(':');
            if (separator < 0) return;
            try {
                java.util.UUID playerId = java.util.UUID.fromString(payload.substring(0, separator));
                Bukkit.getScheduler().runTask(this, () -> {
                    org.bukkit.entity.Player player = Bukkit.getPlayer(playerId);
                    if (player == null) return;
                    playerLobbyListener.setupHotbar(player);
                    scoreboardManager.setup(player);
                    clanMenus.refreshLanguage(player);
                    discoveryMenus.refreshLanguage(player);
                    cosmeticMenus.refreshLanguage(player);
                    guiManager.refreshLanguage(player);
                    if (player.getOpenInventory().getTopInventory().getHolder() instanceof fr.tropicube.lobby.gui.SocialGUI.Holder holder)
                        guiManager.openSocial(player, holder.view());
                });
            } catch (IllegalArgumentException e) {
                getLogger().warning(MessageStyle.log("tc", "LOBBY", "<yellow>Événement LANG_CHANGED avec UUID invalide : " + payload));
            }
        });

        redisManager.subscribeToPlayerEvents(message -> {
            if (!message.startsWith("PREFERENCES_CHANGED:")) return;
            try {
                java.util.UUID playerId = java.util.UUID.fromString(message.substring("PREFERENCES_CHANGED:".length()));
                Bukkit.getScheduler().runTask(this, () -> {
                    org.bukkit.entity.Player player = Bukkit.getPlayer(playerId);
                    if (player != null) visibilityManager.refresh(player);
                });
            } catch (IllegalArgumentException ignored) { }
        });

        getLogger().info(MessageStyle.log("tc", "LOBBY", "<gray>Tropicube Lobby activé !"));
    }

    public MenuTemplateRegistry getMenuTemplates() { return menuTemplates; }

    @Override
    public void onDisable() {
        if (cosmeticEffects != null) cosmeticEffects.close();
        if (cosmeticMenus != null) cosmeticMenus.close();
        if (discoveryMenus != null) discoveryMenus.close();
        if (beaconHunt != null) beaconHunt.close();
        if (core != null && core.getPlayerCenterMenu() != null) core.getPlayerCenterMenu().clearLobbyOpeners();
        if (getServer().getPluginManager().getPlugin("TropicubeCore") instanceof TropicubeCore corePlugin) corePlugin.backendStopped();
        getServer().getScheduler().cancelTasks(this);
        getServer().getAsyncScheduler().cancelTasks(this);
        if (clanMenus != null) clanMenus.close();
        if (core != null && core.getPlayerCenterMenu() != null) core.getPlayerCenterMenu().clearSettingsOpener();
        if (scoreboardManager != null) scoreboardManager.clearAll();
        if (lobbyServerManager != null) lobbyServerManager.close();
        if (guiManager != null) guiManager.clearAll();
        if (redisManager != null) Thread.ofPlatform().daemon(false).name("tropicube-backend-close").start(redisManager::close);
        instance = null;
        getLogger().info(MessageStyle.log("tc", "LOBBY", "<gray>Tropicube Lobby désactivé."));
    }

    private void notifyPlayer(String uuidStr, String langKey) {
        try {
            java.util.UUID uuid = java.util.UUID.fromString(uuidStr);
            Bukkit.getScheduler().runTask(this, () -> {
                org.bukkit.entity.Player player = Bukkit.getPlayer(uuid);
                if (player != null)
                    player.sendMessage(fr.tropicube.lobby.utils.LangHelper.component(player, langKey));
            });
        } catch (IllegalArgumentException e) {
            getLogger().warning(MessageStyle.log("tc", "LOBBY", "<yellow>Réponse proxy avec UUID invalide : " + uuidStr));
        }
    }

    private void registerCommands() {
        Objects.requireNonNull(getCommand("spawn"), "Commande spawn absente de plugin.yml").setExecutor(new HubCommand(this));
        Objects.requireNonNull(getCommand("play"), "Commande play absente de plugin.yml").setExecutor(new ServersCommand(this));
        Objects.requireNonNull(getCommand("languages"), "Commande languages absente de plugin.yml").setExecutor(new LangCommand(this));
        Objects.requireNonNull(getCommand("vip"), "Commande vip absente de plugin.yml").setExecutor(new VipCommand(this));
        Objects.requireNonNull(getCommand("fly"), "Commande fly absente de plugin.yml").setExecutor(new FlyModeCommand(this));
        Objects.requireNonNull(getCommand("replay"), "Commande replay absente de plugin.yml").setExecutor(new PlayNextCommand(this));
        Objects.requireNonNull(getCommand("replayconfirm"), "Commande replayconfirm absente de plugin.yml")
                .setExecutor(new ReplayConfirmCommand(this));
        var rejoinCommand = new SheepwarsRejoinCommand(this);
        Objects.requireNonNull(getCommand("rejoin"), "Commande rejoin absente de plugin.yml").setExecutor(rejoinCommand);
        var queueCommand = new SheepWarsQueueCommand(this);
        Objects.requireNonNull(getCommand("quickplay"), "Commande quickplay absente de plugin.yml").setExecutor(queueCommand);
        Objects.requireNonNull(getCommand("competitive"), "Commande competitive absente de plugin.yml").setExecutor(queueCommand);
    }

    public static TropicubeLobby getInstance() { return instance; }
    public RedisManager getRedisManager() { return redisManager; }
    private String environmentOrConfig(String environmentName, String configPath) {
        String value = System.getenv(environmentName);
        return value == null || value.isBlank() ? getConfig().getString(configPath, "") : value;
    }
    public LobbyServerManager getLobbyServerManager() { return lobbyServerManager; }
    public fr.tropicube.lobby.gui.GameDiscoveryMenus getDiscoveryMenus() { return discoveryMenus; }
    public fr.tropicube.lobby.managers.PartyBeaconHunt getBeaconHunt() { return beaconHunt; }
    public fr.tropicube.lobby.gui.CosmeticMenus getCosmeticMenus() { return cosmeticMenus; }
    public fr.tropicube.lobby.cosmetic.CosmeticEffects getCosmeticEffects() { return cosmeticEffects; }
    public GuiManager getGuiManager() { return guiManager; }
    public PlayerLobbyListener getPlayerLobbyListener() { return playerLobbyListener; }
    public LobbyScoreboardManager getScoreboardManager() { return scoreboardManager; }
    public LobbyVisibilityManager getVisibilityManager() { return visibilityManager; }
    public TropicubeCore getCore() { return core; }
    public int getAutoReplayBatchSize() {
        return Math.max(1, Math.min(100, getConfig().getInt("auto-replay.batch-size", 5)));
    }
}
