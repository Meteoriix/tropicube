package fr.tropicube.fallenkingdoms;

import fr.tropicube.fallenkingdoms.config.FallenKingdomsSettings;
import fr.tropicube.fallenkingdoms.game.GameState;
import fr.tropicube.fallenkingdoms.game.GameStateMachine;
import fr.tropicube.fallenkingdoms.game.GameSession;
import fr.tropicube.fallenkingdoms.listener.GameListener;
import fr.tropicube.fallenkingdoms.listener.ProtectionListener;
import fr.tropicube.fallenkingdoms.listener.LobbyMenuListener;
import fr.tropicube.fallenkingdoms.listener.PlayerIdentityListener;
import fr.tropicube.fallenkingdoms.listener.WorldBalanceListener;
import fr.tropicube.fallenkingdoms.listener.LootChestListener;
import fr.tropicube.fallenkingdoms.map.MapCatalog;
import fr.tropicube.fallenkingdoms.persistence.FallenKingdomsPreferenceService;
import fr.tropicube.core.TropicubeCore;
import fr.tropicube.language.PlaceholderValues;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.event.HandlerList;
import fr.tropicube.docker.model.ServerInstance;
import fr.tropicube.core.statistics.GameStatisticsService;
import fr.tropicube.core.statistics.NetworkGameResult;
import fr.tropicube.fallenkingdoms.game.GameResult;
import fr.tropicube.fallenkingdoms.game.PlayerSession;
import fr.tropicube.fallenkingdoms.game.EndCause;
import java.util.Collection;
import java.util.UUID;
import java.util.stream.Collectors;
import java.nio.file.Path;
import java.nio.file.Files;
import java.io.UncheckedIOException;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.CompletableFuture;
import fr.tropicube.core.util.BackendIo;
import fr.tropicube.core.util.GameCompletion;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import java.io.File;
import java.util.function.Consumer;
import fr.tropicube.core.ui.MenuTemplateRegistry;
import fr.tropicube.core.ui.UiReloadParticipant;
import fr.tropicube.core.protection.ProtectedBlockInteractionPolicy;
import org.bukkit.entity.Player;
import org.bukkit.plugin.ServicePriority;

/** Boots one ephemeral Fallen Kingdoms Paper instance. */
public final class TropicubeFallenKingdoms extends JavaPlugin {
    private final GameStateMachine stateMachine = new GameStateMachine();
    private BackendIo io;
    private BackendIo preferenceIo;
    private FallenKingdomsPreferenceService preferences;
    private FallenKingdomsSettings settings;
    private GameSession session;
    private GameListener gameListener;
    private ProtectionListener protectionListener;
    private LobbyMenuListener lobbyMenuListener;
    private WorldBalanceListener worldBalanceListener;
    private LootChestListener lootChestListener;
    private MenuTemplateRegistry menuTemplates;
    private Consumer<String> languageChangeHandler;
    private ProtectedBlockInteractionPolicy blockInteractionPolicy;
    @Override public void onEnable() {
        saveDefaultConfig();
        TropicubeCore core = (TropicubeCore) getServer().getPluginManager().getPlugin("TropicubeCore");
        if (core == null) { getServer().getPluginManager().disablePlugin(this); return; }
        io = new BackendIo(this);
        core.initializeBackend(this, () -> {
            if (Files.exists(sessionMarker())) {
                throw new IllegalArgumentException("ce volume contient une ancienne session; recréez l'instance");
            }
        }, () -> finishStartup(core));
    }
    private void finishStartup(TropicubeCore core) {
        try {
            preferenceIo = new BackendIo(this);
            preferences = new FallenKingdomsPreferenceService(core.getDatabaseManager(), preferenceIo);
            menuTemplates = new MenuTemplateRegistry(this);
            getServer().getServicesManager().register(UiReloadParticipant.class, menuTemplates, this,
                    ServicePriority.Normal);
            blockInteractionPolicy = (player, block) -> session != null && session.mayUseProtectedBlock(player, block);
            getServer().getServicesManager().register(ProtectedBlockInteractionPolicy.class,
                    blockInteractionPolicy, this, ServicePriority.Normal);
            loadSession();
            getServer().getPluginManager().registerEvents(new PlayerIdentityListener(this), this);
            subscribeLanguageChanges();
            updateInstanceStatus(ServerInstance.Status.GAME_WAITING);
        }
        catch (IllegalArgumentException exception) { getLogger().severe("Configuration Fallen Kingdoms invalide: " + exception.getMessage()); getServer().getPluginManager().disablePlugin(this); }
    }
    private void loadSession() { loadSession(getConfig()); }
    private void loadSession(FileConfiguration config) {
        FallenKingdomsSettings loadedSettings = FallenKingdomsSettings.load(config);
        MapCatalog maps = MapCatalog.load(config);
        String selectedMap = System.getenv("MAP_ID");
        if (selectedMap == null || selectedMap.isBlank()) selectedMap = config.getString("game.default-map", "");
        GameSession loadedSession = new GameSession(this, stateMachine, maps, selectedMap, loadedSettings, config, preferences);
        if (gameListener != null) HandlerList.unregisterAll(gameListener);
        if (protectionListener != null) HandlerList.unregisterAll(protectionListener);
        if (lobbyMenuListener != null) { HandlerList.unregisterAll(lobbyMenuListener); lobbyMenuListener.unregister(); }
        if (worldBalanceListener != null) HandlerList.unregisterAll(worldBalanceListener);
        if (lootChestListener != null) HandlerList.unregisterAll(lootChestListener);
        if (session != null) session.shutdown();
        settings = loadedSettings;
        session = loadedSession;
        gameListener = new GameListener(session);
        protectionListener = new ProtectionListener(session);
        lobbyMenuListener = new LobbyMenuListener(this, session);
        worldBalanceListener = new WorldBalanceListener(session, settings.spawns(), settings.drops());
        lootChestListener = new LootChestListener(session);
        getServer().getPluginManager().registerEvents(gameListener, this);
        getServer().getPluginManager().registerEvents(protectionListener, this);
        getServer().getPluginManager().registerEvents(lobbyMenuListener, this);
        getServer().getPluginManager().registerEvents(worldBalanceListener, this);
        getServer().getPluginManager().registerEvents(lootChestListener, this);
        lobbyMenuListener.refreshViewers();
    }
    private void subscribeLanguageChanges(){
        TropicubeCore core=(TropicubeCore)getServer().getPluginManager().getPlugin("TropicubeCore");
        if(core!=null){languageChangeHandler=message->{
            if(!message.startsWith("LANG_CHANGED:")
                    && !message.startsWith("GRADE_LOADED:") && !message.startsWith("GRADE_CHANGED:"))return;
            if(!isEnabled())return;
            String[] parts=message.split(":",3);if(parts.length<2)return;
            try{java.util.UUID playerId=java.util.UUID.fromString(parts[1]);getServer().getScheduler().runTask(this,()->{var player=getServer().getPlayer(playerId);if(player!=null){session.refreshIdentity(player);lobbyMenuListener.refresh(player);}});}catch(IllegalArgumentException ignored){}
        };core.getRedisManager().subscribeToPlayerEvents(languageChangeHandler);}
    }
    @Override public void onDisable() {
        if (lobbyMenuListener != null) lobbyMenuListener.unregister();
        if (menuTemplates != null) getServer().getServicesManager().unregister(UiReloadParticipant.class, menuTemplates);
        if (blockInteractionPolicy != null) getServer().getServicesManager().unregister(
                ProtectedBlockInteractionPolicy.class, blockInteractionPolicy);
        if (session != null) session.abortForShutdown();
        if (session != null) session.shutdown();
        if (io != null) io.close();
        if (getServer().getPluginManager().getPlugin("TropicubeCore") instanceof TropicubeCore core) {
            if(languageChangeHandler!=null)core.getRedisManager().unsubscribeFromPlayerEvents(languageChangeHandler);
            if (preferenceIo != null) core.finishBackendIo(preferenceIo, java.time.Duration.ofSeconds(5), getLogger());
            core.backendStopped();
        } else if (preferenceIo != null) {
            preferenceIo.close();
        }
    }
    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String action = args.length == 0 ? "status" : args[0].toLowerCase(java.util.Locale.ROOT);
        boolean host=isHost(sender);
        boolean hostAction = host && (java.util.Set.of("status", "start", "cancel").contains(action)
                || (isSoloTest() && action.equals("next")));
        if (!sender.hasPermission("fallenkingdoms.admin") && !hostAction) { message(sender, "fk.permission-denied"); return true; }
        if (action.equals("status")) status(sender);
        else if (action.equals("start")) message(sender, session.startCountdown() ? "fk.countdown-started" : "fk.transition-refused");
        else if (action.equals("cancel")) message(sender, session.cancelCountdown() ? "fk.countdown-cancelled" : "fk.transition-refused");
        else if (action.equals("next") && isSoloTest())
            message(sender, session.advanceSoloPhase() ? "fk.solo-phase-advanced" : "fk.transition-refused");
        else if (action.equals("stop")) { session.abort(); message(sender, "fk.stopped"); }
        else if (action.equals("reload") && stateMachine.state() == GameState.WAITING) {
            try {
                FileConfiguration candidate=YamlConfiguration.loadConfiguration(new File(getDataFolder(),"config.yml"));
                loadSession(candidate);reloadConfig();message(sender, "fk.reloaded");
            }
            catch (IllegalArgumentException exception) { message(sender, "fk.reload-failed", PlaceholderValues.of("error", exception.getMessage())); }
        }
        else message(sender, "fk.usage");
        return true;
    }
    private boolean isHost(CommandSender sender){
        if(!(sender instanceof Player player))return false;
        return isHost(player);
    }
    public boolean isHost(Player player){
        String host=System.getenv("HOST_UUID");return host!=null&&host.equalsIgnoreCase(player.getUniqueId().toString());
    }
    public boolean isSoloTest() {
        return "TEST".equals(System.getenv("GAME_MODE")) && System.getenv("HOST_UUID") != null;
    }
    public MenuTemplateRegistry menuTemplates() { return menuTemplates; }
    public void refreshWaitingRoom(Player player) {
        if (lobbyMenuListener != null && player.isOnline()) lobbyMenuListener.refresh(player);
    }
    public void refreshWaitingRoomViewers() {
        if (lobbyMenuListener != null) lobbyMenuListener.refreshViewers();
    }
    /** Reapplies game-owned UI after Core has finished changing a player identity. */
    public void refreshPlayerIdentity(UUID playerId) {
        Player player = getServer().getPlayer(playerId);
        if (player == null || session == null) return;
        session.refreshIdentity(player);
        if (lobbyMenuListener != null) lobbyMenuListener.refresh(player);
    }
    public FallenKingdomsSettings settings() { return settings; }
    public GameStateMachine stateMachine() { return stateMachine; }
    /** Freezes result data on Paper and arranges persistence and player return independently. */
    public void finishInstance(GameResult result, Collection<PlayerSession> players, long presentationTicks) {
        if (!isEnabled()) return;
        TropicubeCore core = (TropicubeCore) getServer().getPluginManager().getPlugin("TropicubeCore");
        if (core == null) return;
        String instanceId = System.getenv("INSTANCE_ID");
        String mode = Boolean.parseBoolean(System.getenv("IS_HOST")) ? "CUSTOM"
                : System.getenv().getOrDefault("RESULT_MODE", "QUICK_PLAY");
        var networkResult = new NetworkGameResult(result.sessionId(), "fallenkingdoms", mode, result.cause().name(),
                result.winners().stream().map(Enum::name).collect(Collectors.toUnmodifiableSet()), result.endedAt(),
                players.stream().map(player -> new NetworkGameResult.PlayerResult(player.playerId(),
                        result.winners().contains(player.kingdom()), result.cause() == EndCause.DRAW,
                        player.eliminations(), player.deaths(), player.objectives())).toList());
        var statistics = new GameStatisticsService(core.getDatabaseManager(), core.getRedisManager());
        new GameCompletion(this, io, result.sessionId(),
                () -> result.cause() == EndCause.ADMIN_ABORT || isSoloTest()
                        ? CompletableFuture.completedFuture(null)
                        : statistics.persist(networkResult, instanceId, result.endedAt().toEpochMilli() + presentationTicks * 50),
                () -> {
                    if (instanceId != null && !instanceId.isBlank()) core.getRedisManager().requestGameReturn(instanceId, false);
                },
                () -> {
                    if (instanceId != null && !instanceId.isBlank()) core.getRedisManager().requestGameReturn(instanceId, true);
                }).start(presentationTicks);
    }

    private Path sessionMarker() {
        return getDataFolder().toPath().resolve("active-session.lock");
    }

    /** Claims the disposable world before the Paper thread mutates it. */
    public CompletableFuture<Void> lockSessionWorld(java.util.UUID sessionId) {
        Path marker = sessionMarker();
        return io.submit(() -> {
            try {
                Files.writeString(marker, sessionId.toString(), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            } catch (java.io.IOException failure) {
                throw new UncheckedIOException(failure);
            }
        });
    }

    /** Publishes game transitions in Paper event order on the game's I/O lane. */
    public void updateInstanceStatus(ServerInstance.Status status) {
        TropicubeCore core = (TropicubeCore) getServer().getPluginManager().getPlugin("TropicubeCore");
        String instanceId = System.getenv("INSTANCE_ID");
        if (core == null || instanceId == null || instanceId.isBlank()) return;
        io.run(() -> core.getRedisManager().updateGameStatus(instanceId, status));
    }
    private void message(CommandSender sender, String key, Object... arguments) {
        TropicubeCore core = (TropicubeCore) getServer().getPluginManager().getPlugin("TropicubeCore");
        if (core != null) sender.sendMessage(core.getLanguageManager().getComponent(
                sender instanceof org.bukkit.entity.Player player ? player.getUniqueId() : null, key, arguments));
    }
    private void status(CommandSender sender) {
        TropicubeCore core = (TropicubeCore) getServer().getPluginManager().getPlugin("TropicubeCore");
        if (core != null) sender.sendMessage(core.getLanguageManager().getComponent(
                sender instanceof org.bukkit.entity.Player player ? player.getUniqueId() : null, "fk.status",
                PlaceholderValues.builder().putComponent("state", core.getLanguageManager().getComponent(
                                sender instanceof org.bukkit.entity.Player player ? player.getUniqueId() : null,
                                stateDisplayKey(stateMachine.state())))
                        .putComponent("map", core.getLanguageManager().getComponent(
                                sender instanceof org.bukkit.entity.Player player ? player.getUniqueId() : null,
                                session.mapDisplayNameKey()))
                        .put("players", session.participantCount())
                        .put("session",session.sessionId()).put("time",session.remainingTime(session.elapsedSeconds())).build()));
    }
    private static String stateDisplayKey(GameState state) {
        return switch (state) {
            case WAITING -> "fk.state-waiting";
            case COUNTDOWN -> "fk.state-countdown";
            case PREPARATION -> "fk.state-preparation";
            case PVP -> "fk.state-pvp";
            case ASSAULT -> "fk.state-assault";
            case SUDDEN_DEATH -> "fk.state-sudden-death";
            case ENDING -> "fk.state-ending";
            case ENDED -> "fk.state-ended";
        };
    }
}
