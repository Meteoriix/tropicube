package fr.tropicube.velocity.managers;

import fr.tropicube.velocity.util.MessageStyle;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.ConnectionRequestBuilder;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ServerConnection;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.api.proxy.server.ServerInfo;
import fr.tropicube.docker.client.DockerManager;
import fr.tropicube.docker.client.RedisManager;
import com.google.gson.Gson;
import fr.tropicube.docker.model.MatchmakingRequest;
import fr.tropicube.docker.model.MatchmakingStatus;
import fr.tropicube.docker.model.ServerInstance;
import fr.tropicube.docker.model.InstanceMode;
import fr.tropicube.docker.model.ServerTemplate;
import fr.tropicube.docker.model.WhitelistUpdateProtocol;
import org.slf4j.Logger;
import org.spongepowered.configurate.ConfigurationNode;

import java.net.InetSocketAddress;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

/**
 * Manages the complete lifecycle of dynamic Minecraft servers.
 * Creates/deletes Docker containers and registers/deregisters them with Velocity.
 */
public class TropiServerManager {

    private final ProxyServer proxy;
    private final DockerManager dockerManager;
    private final RedisManager redisManager;
    private final ConfigurationNode config;
    private final Logger logger;
    private final VelocityLanguageManager languageManager;

    // Available templates (loaded from config)
    private final Map<String, ServerTemplate> templates = new ConcurrentHashMap<>();
    // Instances actives : instanceId -> ServerInstance
    private final Map<String, ServerInstance> activeInstances = new ConcurrentHashMap<>();
    private final Set<UUID> sheepWarsRejoins = ConcurrentHashMap.newKeySet();
    private final Map<String, AtomicInteger> pendingCreations = new ConcurrentHashMap<>();
    private final InFlightCreationRegistry<String, ServerInstance> matchmakingCreations =
            new InFlightCreationRegistry<>();
    private final MatchmakingWaitlist matchmakingWaitlist = new MatchmakingWaitlist();
    private final Map<UUID, MatchmakingRequest> rankedRequests = new HashMap<>();
    private final Set<String> rankedCreations = new HashSet<>();
    private final Gson gson = new Gson();
    private final Map<String, Long> lastHealthyAt = new ConcurrentHashMap<>();
    private final Map<String, Long> emptySince = new ConcurrentHashMap<>();
    private final Map<String, CompletableFuture<Boolean>> finishingGames = new ConcurrentHashMap<>();
    private final Set<String> returningGames = ConcurrentHashMap.newKeySet();
    private final Map<String, ServerInstance> pendingRemovals = new ConcurrentHashMap<>();
    private final Map<UUID, SoloTestSession> soloTests = new ConcurrentHashMap<>();
    private final Map<String, InstanceDiagnostics> diagnostics = new ConcurrentHashMap<>();
    // Scheduled executor for periodic tasks
    private final ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(4);

    public TropiServerManager(ProxyServer proxy,
                              DockerManager dockerManager, RedisManager redisManager,
                              ConfigurationNode config, Logger logger,
                              VelocityLanguageManager languageManager) {
        this.proxy = proxy;
        this.dockerManager = dockerManager;
        this.redisManager = redisManager;
        this.config = config;
        this.logger = logger;
        this.languageManager = languageManager;
    }

    public void initialize() {
        loadTemplates();
        restoreActiveInstances();
        cleanupOrphanContainers();
        ensureMinInstances();
        startAutoScaler();
        startHealthChecker();
        scheduler.scheduleWithFixedDelay(this::retryPendingRemovals, 15, 15, TimeUnit.SECONDS);
        scheduler.scheduleWithFixedDelay(this::reconcileGameReturns, 1, 3, TimeUnit.SECONDS);
        scheduler.scheduleWithFixedDelay(this::expireSoloTests, 15, 15, TimeUnit.SECONDS);
        scheduler.scheduleAtFixedRate(() -> {
            try {
                processRankedQueues();
                publishRankedStats();
            } catch (RuntimeException failure) {
                logger.warn("Échec du traitement des files classées", failure);
            }
        }, 5, 5, TimeUnit.SECONDS);
        subscribeToProxyCommands();
        publishTemplates();
        logger.info(MessageStyle.log("PROXY", "<gray>TropiServerManager initialisé avec {} templates."), templates.size());
    }

    private void subscribeToProxyCommands() {
        redisManager.subscribeToCommands(message -> {
            if (message.startsWith("PROXY:REJOIN_SHEEPWARS:")) {
                String[] parts = message.split(":", 4);
                if (parts.length == 4) {
                    UUID playerId = UUID.fromString(parts[2]);
                    scheduler.execute(() -> rejoinSheepWars(playerId, parts[3]));
                }
                return;
            }
            // Format: "PROXY:CONNECT:<uuid>:<serverName>"
            if (message.startsWith("PROXY:CONNECT:")) {
                String rest = message.substring("PROXY:CONNECT:".length());
                int sep = rest.indexOf(':');
                if (sep < 0) return;
                String uuidStr = rest.substring(0, sep);
                String serverName = rest.substring(sep + 1);
                try {
                    UUID uuid = UUID.fromString(uuidStr);
                    Optional<RegisteredServer> target = "lobby".equalsIgnoreCase(serverName)
                            ? getBestLobby()
                            : proxy.getServer(serverName);
                    proxy.getPlayer(uuid).ifPresent(player ->
                            target.ifPresent(srv -> {
                                redisManager.set("transfer:" + uuidStr, "1", 10);
                                trackTransfer(player, srv).whenComplete((result, error) -> {
                                    boolean success = error == null && result != null && result.isSuccessful();
                                    if (!success && !scheduler.isShutdown()) scheduler.execute(() -> {
                                        redisManager.delete("transfer:" + uuidStr);
                                        logger.warn(MessageStyle.log("PROXY", "<yellow>Échec du transfert de {} vers {}"),
                                                player.getUsername(), srv.getServerInfo().getName(), error);
                                    });
                                });
                            }));
                } catch (Exception e) {
                    logger.warn(MessageStyle.log("PROXY", "<yellow>Erreur traitement commande CONNECT: {}"), e.getMessage());
                }
                return;
            }

            // Format: "PROXY:CREATE_HOST:<uuid>:<templateId>:<whitelisted>"
            if (message.startsWith("PROXY:CREATE_HOST:")) {
                String rest = message.substring("PROXY:CREATE_HOST:".length());
                String[] args = rest.split(":",4);
                if (args.length < 3) return;
                String uuidStr = args[0];
                String templateId = args[1];
                boolean whitelisted = Boolean.parseBoolean(args[2]);
                String creationKey = "host-creation:" + uuidStr;
                boolean creationReserved = false;
                try {
                    ServerTemplate tpl = templates.get(templateId);
                    if (tpl == null || !tpl.isEnabled() || "LOBBY".equalsIgnoreCase(tpl.getServerType())) {
                        logger.warn(MessageStyle.log("PROXY", "<yellow>CREATE_HOST refusé pour template invalide/lobby : {}"), templateId);
                        redisManager.publishCommand("LOBBY", "CREATE_HOST_FAILED:" + uuidStr);
                        return;
                    }
                    // NX lock also covers double clicks and processed requests
                    // simultaneously before the host:<uuid> key can be created.
                    creationReserved = redisManager.reserveUnlessBlocked(
                            creationKey, "host:" + uuidStr, templateId, 300);
                    if (!creationReserved) {
                        redisManager.publishCommand("LOBBY", "CREATE_HOST_EXISTS:" + uuidStr);
                        return;
                    }
                    Map<String,String> extraEnv=new HashMap<>();
                    extraEnv.put("IS_HOST","true");extraEnv.put("HOST_UUID",uuidStr);extraEnv.put("CUSTOM_GAME_PRIVATE",Boolean.toString(whitelisted));
                    if(args.length==4){if(!"FALLENKINGDOMS".equalsIgnoreCase(tpl.getServerType()))throw new IllegalArgumentException("Options FK sur un autre type de serveur");extraEnv.putAll(FallenKingdomsCustomEnvironment.parse(args[3]));}
                    createServer(templateId, null, whitelisted, extraEnv)
                            .thenAccept(instance -> {
                                if (whitelisted) {
                                    instance.addWhitelistedPlayer(UUID.fromString(uuidStr));
                                    redisManager.saveInstance(instance);
                                }
                                redisManager.set("host:" + uuidStr, instance.getInstanceId(), 14400);
                                redisManager.delete(creationKey);
                                redisManager.publishCommand("PROXY", "CONNECT:" + uuidStr + ":" + instance.getServerName());
                            })
                            .exceptionally(ex -> {
                                redisManager.delete(creationKey);
                                logger.warn(MessageStyle.log("PROXY", "<yellow>Échec création partie personnalisée pour {} : {}"), uuidStr, ex.getMessage());
                                redisManager.publishCommand("LOBBY", "CREATE_HOST_FAILED:" + uuidStr);
                                return null;
                            });
                } catch (Exception e) {
                    if (creationReserved) redisManager.delete(creationKey);
                    logger.warn(MessageStyle.log("PROXY", "<yellow>Erreur commande CREATE_HOST: {}"), e.getMessage());
                    redisManager.publishCommand("LOBBY", "CREATE_HOST_FAILED:" + uuidStr);
                }
            }

            // Format: "PROXY:CREATE_GAME:<templateId>:<sourceInstanceId>"
            if (message.startsWith("PROXY:CREATE_GAME:")) {
                String rest = message.substring("PROXY:CREATE_GAME:".length());
                int sep = rest.indexOf(':');
                if (sep < 0) return;
                String templateId = rest.substring(0, sep);
                String sourceInstanceId = rest.substring(sep + 1);
                ServerTemplate tpl = templates.get(templateId);
                if (tpl == null || !tpl.isEnabled() || isRankedTemplate(templateId)) {
                    logger.warn(MessageStyle.log("PROXY", "<yellow>CREATE_GAME refusé pour template invalide : {}"), templateId);
                    return;
                }
                ensureMatchmakingCreation(templateId)
                        .thenAccept(instance -> {
                            redisManager.set("sw:next-game:" + sourceInstanceId, instance.getServerName(), 7200);
                            logger.info(MessageStyle.log("PROXY", "<gray>Prochain jeu préparé : {} pour instance {}"), instance.getServerName(), sourceInstanceId);
                        })
                        .exceptionally(ex -> {
                            logger.warn(MessageStyle.log("PROXY", "<yellow>Échec CREATE_GAME pour {} : {}"), sourceInstanceId, ex.getMessage());
                            return null;
                        });
                return;
            }

            if (message.startsWith("PROXY:REQUEST_MATCHMAKING:")) {
                acceptMatchmakingRequest(message.substring("PROXY:REQUEST_MATCHMAKING:".length()));
                return;
            }

            // Format: "PROXY:START_GAME:<templateId>:<playerUuid>"
            if (message.startsWith("PROXY:START_GAME:")) {
                String rest = message.substring("PROXY:START_GAME:".length());
                int sep = rest.indexOf(':');
                if (sep < 0) return;
                String templateId = rest.substring(0, sep);
                String uuidStr = rest.substring(sep + 1);
                ServerTemplate tpl = templates.get(templateId);
                if (tpl == null || !tpl.isEnabled()) {
                    redisManager.publishCommand("LOBBY", "GAME_START_FAILED:" + uuidStr);
                    return;
                }
                try {
                    queueForMatchmaking(templateId, UUID.fromString(uuidStr));
                } catch (IllegalArgumentException e) {
                    logger.warn(MessageStyle.log("PROXY", "<yellow>UUID invalide dans START_GAME : {}"), uuidStr);
                    redisManager.publishCommand("LOBBY", "GAME_START_FAILED:" + uuidStr);
                }
                return;
            }

            if (message.startsWith("PROXY:CANCEL_MATCHMAKING:")) {
                try {
                    cancelMatchmaking(UUID.fromString(message.substring("PROXY:CANCEL_MATCHMAKING:".length())));
                } catch (IllegalArgumentException ignored) { }
                return;
            }

            if (message.startsWith("PROXY:SHEEPWARS_TRAINING:")) {
                UUID playerId = UUID.fromString(message.substring("PROXY:SHEEPWARS_TRAINING:".length()));
                proxy.getPlayer(playerId).ifPresent(player -> {
                    if (!trainingEnabled()) {
                        player.sendMessage(languageManager.getComponent(playerId, "proxy.training-disabled"));
                        return;
                    }
                    var origin = player.getCurrentServer().map(ServerConnection::getServer);
                    if (!inLobby(player)) return;
                    joinPrivateSession(player, "sheepwars", true).whenComplete((joined, failure) -> {
                        if (!Boolean.TRUE.equals(joined) && player.isActive()
                                && origin.equals(player.getCurrentServer().map(ServerConnection::getServer))) {
                            player.sendMessage(languageManager.getComponent(playerId, "proxy.training-unavailable"));
                        }
                    });
                });
                return;
            }

            // Format: "PROXY:FINISH_GAME:<instanceId>"
            if (message.startsWith("PROXY:FINISH_GAME:")) {
                String instanceId = message.substring("PROXY:FINISH_GAME:".length());
                finishGameServer(instanceId).exceptionally(error -> {
                    logger.error(MessageStyle.log("PROXY", "<red>Échec de destruction après fin de partie : {}"), instanceId, error);
                    return false;
                });
                return;
            }

            // Format: "PROXY:STOP_HOST:<uuid>"
            if (message.startsWith("PROXY:STOP_HOST:")) {
                String uuidStr = message.substring("PROXY:STOP_HOST:".length());
                String instanceId = redisManager.get("host:" + uuidStr);
                if (instanceId == null || redisManager.exists("sw:game-started:" + instanceId)) {
                    redisManager.publishCommand("LOBBY", "STOP_HOST_FAILED:" + uuidStr);
                    return;
                }
                stopServer(instanceId)
                        .thenAccept(ok -> {
                            if (ok) {
                                redisManager.delete("host:" + uuidStr);
                            } else {
                                redisManager.publishCommand("LOBBY", "STOP_HOST_FAILED:" + uuidStr);
                            }
                        })
                        .exceptionally(ex -> {
                            logger.warn(MessageStyle.log("PROXY", "<yellow>Échec arrêt partie hôte pour {} : {}"), uuidStr, ex.getMessage());
                            redisManager.publishCommand("LOBBY", "STOP_HOST_FAILED:" + uuidStr);
                            return null;
                        });
                return;
            }

            var whitelistRequest = WhitelistUpdateProtocol.parseRequestMessage(message);
            if (whitelistRequest.isPresent()) {
                var request = whitelistRequest.get();
                WhitelistUpdate update = updateHostedWhitelist(request.hostId(), request.target(), request.add());
                proxy.getPlayer(request.hostId()).ifPresent(player -> player.sendMessage(
                        languageManager.getComponent(request.hostId(), update.messageKey(), update.targetName())));
                redisManager.publishCommand("SHEEPWARS",
                        WhitelistUpdateProtocol.resultCommand(request.hostId(), request.requestId()));
                return;
            }
        });
    }

    private void loadTemplates() {
        ConfigurationNode templatesNode = config.node("templates");
        if (templatesNode.virtual()) return;

        templatesNode.childrenMap().forEach((key, node) -> {
            try {
                ServerTemplate template = new ServerTemplate();
                template.setId(key.toString());
                template.setName(node.node("name").getString(key.toString()));
                template.setDockerImage(node.node("image").getString("itzg/minecraft-server:latest"));
                template.setServerType(node.node("type").getString("SURVIVAL").toUpperCase(Locale.ROOT));
                template.setGameType(node.node("game-type").getString(template.getServerType()).toUpperCase(Locale.ROOT));
                String gameFormat = node.node("game-format").getString();
                template.setGameFormat(gameFormat == null || gameFormat.isBlank() ? null : gameFormat.trim());
                template.setMinPort(node.node("port-min").getInt(25600));
                template.setMaxPort(node.node("port-max").getInt(25700));
                template.setMaxPlayers(node.node("max-players").getInt(50));
                template.setSpectatorSlots(node.node("spectator-slots").getInt(0));
                template.setMinRam(node.node("ram-min").getInt(512));
                template.setMaxRam(node.node("ram-max").getInt(1024));
                template.setMemoryOverheadMiB(node.node("memory-overhead-mib").getInt(0));
                template.setEnabled(node.node("enabled").getBoolean(true));
                if ("LOBBY".equalsIgnoreCase(template.getServerType()) && !template.isEnabled()) {
                    logger.warn(MessageStyle.log("PROXY", "<yellow>Template lobby '{}' ne peut pas être désactivé — forcé à enabled."), template.getId());
                    template.setEnabled(true);
                }
                template.setAutoStart(node.node("auto-start").getBoolean(false));
                template.setAutoStop(node.node("auto-stop").getBoolean(true));
                template.setAutoStopDelay(node.node("auto-stop-delay").getInt(120));
                template.setMinInstances(node.node("min-instances").getInt(0));
                template.setMaxInstances(node.node("max-instances").getInt(5));

                // Variables d'environnement
                ConfigurationNode envNode = node.node("environment");
                if (!envNode.virtual()) {
                    Map<String, String> env = new HashMap<>();
                    envNode.childrenMap().forEach((k, v) -> env.put(k.toString(), v.getString("")));
                    template.setEnvironmentVariables(env);
                }

                // Volumes (bind mounts, absolute paths on Docker host)
                ConfigurationNode volumesNode = node.node("volumes");
                if (!volumesNode.virtual()) {
                    List<String> volumes = new ArrayList<>();
                    volumesNode.childrenList().forEach(v -> {
                        String vol = v.getString("");
                        if (!vol.isEmpty()) volumes.add(vol);
                    });
                    template.setVolumes(volumes);
                }

                templates.put(template.getId(), template);
                logger.info(MessageStyle.log("PROXY", "<gray>Template chargé : {}"), template.getId());
            } catch (Exception e) {
                logger.error(MessageStyle.log("PROXY", "<red>Erreur chargement template {}"), key, e);
            }
        });
    }

    private void cleanupOrphanContainers() {
        Set<String> knownIds = activeInstances.values().stream()
                .map(ServerInstance::getContainerId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        dockerManager.cleanupOrphanContainers(knownIds);
        logger.info(MessageStyle.log("PROXY", "<gray>Nettoyage orphelins terminé ({} instances connues)."), knownIds.size());
    }

    private void restoreActiveInstances() {
        List<ServerInstance> redisInstances = redisManager.getAllInstances();
        for (ServerInstance instance : redisInstances) {
            if (instance.getStatus() == ServerInstance.Status.STOPPING
                    || instance.getStatus() == ServerInstance.Status.STOPPED
                    || instance.getStatus() == ServerInstance.Status.ERROR) {
                if (instance.getContainerId() != null) {
                    trackPendingRemoval(instance);
                } else {
                    purgeRedisInstance(instance);
                }
                continue;
            }
            if (instance.getStatus() == ServerInstance.Status.GAME_WAITING || instance.getStatus() == ServerInstance.Status.GAME_STARTING ||
                    instance.getStatus() == ServerInstance.Status.GAME_PLAYING || instance.getStatus() == ServerInstance.Status.GAME_ENDING ||
                    instance.getStatus() == ServerInstance.Status.STARTING) {
                try {
                    if (instance.getContainerId() == null
                            || !dockerManager.isContainerRunning(instance.getContainerId())) {
                        if (instance.getContainerId() != null) {
                            trackPendingRemoval(instance);
                        } else {
                            purgeRedisInstance(instance);
                        }
                        continue;
                    }
                    dockerManager.reservePorts(instance);
                    activeInstances.put(instance.getInstanceId(), instance);
                    if (instance.getOnlinePlayers() == 0) {
                        emptySince.put(instance.getInstanceId(), System.currentTimeMillis() / 1000);
                    }
                    registerServerToVelocity(instance);
                    logger.info(MessageStyle.log("PROXY", "<gray>Instance restaurée : {}"), instance.getServerName());
                } catch (RuntimeException e) {
                    purgeRedisInstance(instance);
                    logger.error(MessageStyle.log("PROXY", "<red>Instance restaurée invalide, elle sera nettoyée : {}"),
                            instance.getServerName(), e);
                }
            }
        }
    }

    private void ensureMinInstances() {
        templates.values().forEach(template -> {
            if (!template.isEnabled() || !template.isAutoStart() || template.getMinInstances() <= 0) return;
            long current = activeInstances.values().stream()
                    .filter(i -> i.getTemplateId().equals(template.getId()))
                    .filter(i -> i.getStatus() != ServerInstance.Status.ERROR
                              && i.getStatus() != ServerInstance.Status.STOPPED)
                    .count();
            for (long i = current; i < template.getMinInstances(); i++) {
                createServer(template.getId(), null, false)
                        .exceptionally(ex -> {
                            logger.error(MessageStyle.log("PROXY", "<red>Échec création instance {} au démarrage"), template.getId(), ex);
                            return null;
                        });
            }
        });
    }

    /**
     * Creates a new server from a template.
     * @return CompletableFuture with the created instance
     */
    public CompletableFuture<ServerInstance> createServer(String templateId, String customName, boolean whitelisted) {
        return createServer(templateId, customName, whitelisted, Collections.emptyMap());
    }

    /**
     * Creates a new server with additional environment variables
     * that are added to (and may override) the template values.
     */
    public CompletableFuture<ServerInstance> createServer(String templateId, String customName, boolean whitelisted,
                                                          Map<String, String> extraEnv) {
        long startNanos = System.nanoTime();
        return CompletableFuture.supplyAsync(() -> {
            ServerTemplate template = templates.get(templateId);
            if (template == null) throw new IllegalArgumentException("Template introuvable : " + templateId);
            if (!template.isEnabled()) throw new IllegalStateException("Template désactivé : " + templateId);
            if (template.isMaintenanceMode()) throw new IllegalStateException("Template en maintenance.");

            AtomicInteger pending = pendingCreations.computeIfAbsent(templateId, _ -> new AtomicInteger());
            synchronized (template) {
                long instanceCount = activeInstances.values().stream()
                        .filter(i -> i.getTemplateId().equals(templateId))
                        .filter(i -> i.getStatus() != ServerInstance.Status.ERROR
                                && i.getStatus() != ServerInstance.Status.STOPPED)
                        .count();
                if (instanceCount + pending.get() >= template.getMaxInstances()) {
                    throw new IllegalStateException("Nombre maximum d'instances atteint pour : " + templateId);
                }
                pending.incrementAndGet();
            }

            String instanceId = UUID.randomUUID().toString();
            String serverName = customName != null ? customName :
                    template.getName() + "-" + instanceId.substring(0, 8);

            ServerInstance instance = null;
            try {
                dockerManager.pullImageIfAbsent(template.getDockerImage());
                instance = dockerManager.createServer(template, instanceId, serverName, whitelisted, extraEnv);
                instance.setServerType(template.getServerType());
                if (instance.getMode() != InstanceMode.TEST)
                    instance.setMode(resolveInstanceMode(template, extraEnv));

                activeInstances.put(instanceId, instance);
                redisManager.saveInstance(instance);
                return instance;

            } catch (Exception e) {
                if (instance != null) {
                    try {
                        removeStoppedInstance(instance);
                    } catch (RuntimeException cleanupError) {
                        e.addSuppressed(cleanupError);
                    }
                }
                if (!(e instanceof fr.tropicube.docker.client.MemoryBudget.CapacityExceededException))
                    logger.error(MessageStyle.log("PROXY", "<red>Erreur création serveur {}"), serverName, e);
                throw new RuntimeException(e);
            } finally {
                pending.decrementAndGet();
            }
        }, scheduler).thenCompose(instance -> waitForServerReady(instance).thenApply(_ -> {
            registerServerToVelocity(instance);
            redisManager.publishServerEvent("SERVER_STARTED",
                    instance.getInstanceId() + ":" + instance.getServerName() + ":" + instance.getServerType());
            logger.info(MessageStyle.log("PROXY", "<gray>Serveur démarré : {} (port {})"), instance.getServerName(), instance.getPort());
            return instance;
        })).whenComplete((instance, failure) -> {
            if (templates.containsKey(templateId)) diagnostics.computeIfAbsent(templateId, id -> new InstanceDiagnostics())
                    .creation(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos), failure == null);
        });
    }

    private CompletableFuture<ConnectionRequestBuilder.Result> trackTransfer(Player player, RegisteredServer target) {
        var instance = getInstanceByName(target.getServerInfo().getName()).orElse(null);
        InstanceDiagnostics stats = instance == null ? null
                : diagnostics.computeIfAbsent(instance.getTemplateId(), _ -> new InstanceDiagnostics());
        if (stats != null) stats.startTransfer();
        CompletableFuture<ConnectionRequestBuilder.Result> connection;
        try {
            connection = player.createConnectionRequest(target).connect();
        } catch (RuntimeException error) {
            connection = CompletableFuture.failedFuture(error);
        }
        return connection.whenComplete((result, error) -> {
            if (stats != null) stats.finishTransfer(error == null && result != null && result.isSuccessful());
        });
    }

    private void rejoinSheepWars(UUID playerId, String instanceId) {
        var player = proxy.getPlayer(playerId).orElse(null);
        if (player == null || !inLobby(player) || !sheepWarsRejoins.add(playerId)) return;
        try {
            ServerInstance instance = activeInstances.get(instanceId);
            if (instance == null || !"SHEEPWARS".equalsIgnoreCase(instance.getServerType())
                    || instance.getStatus() != ServerInstance.Status.GAME_PLAYING
                    || !instanceId.equals(redisManager.get("sw:left-game:" + playerId))) {
                sheepWarsRejoins.remove(playerId);
                return;
            }
            var target = proxy.getServer(instance.getServerName());
            if (target.isEmpty()) {
                sheepWarsRejoins.remove(playerId);
                return;
            }
            redisManager.set("transfer:" + playerId, "1", 10);
            trackTransfer(player, target.get()).whenComplete((result, failure) -> sheepWarsRejoins.remove(playerId));
        } catch (RuntimeException failure) {
            sheepWarsRejoins.remove(playerId);
            logger.warn("SheepWars rejoin could not be completed for {}", playerId, failure);
        }
    }

    public record TemplateDiagnostic(String template, long creating, long waitingForPaper, long ready,
                                     long creationFailures, long lastMillis, long averageMillis,
                                     long transferring, long transfers, long transferFailures) {}

    /** Returns active startup stages and operation counters without Docker or Redis calls. */
    public List<TemplateDiagnostic> templateDiagnostics() {
        return templates.keySet().stream().sorted().map(template -> {
            var totals = diagnostics.getOrDefault(template, new InstanceDiagnostics()).snapshot();
            AtomicInteger creating = pendingCreations.get(template);
            long waiting = activeInstances.values().stream()
                    .filter(instance -> template.equals(instance.getTemplateId()))
                    .filter(instance -> instance.getStatus() == ServerInstance.Status.CREATING
                            || instance.getStatus() == ServerInstance.Status.STARTING)
                    .count();
            return new TemplateDiagnostic(template, creating == null ? 0 : creating.get(), waiting, totals.ready(),
                    totals.creationFailures(), totals.lastReadyMillis(), totals.averageReadyMillis(),
                    totals.transferring(), totals.transferred(), totals.transferFailures());
        }).toList();
    }

    public CompletableFuture<Long> probeRedis() {
        return CompletableFuture.supplyAsync(() -> {
            long started = System.nanoTime();
            redisManager.getTemplatesJson();
            return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
        }, scheduler);
    }

    public static boolean soloTestsEnabled() {
        return "true".equals(System.getenv("TROPICUBE_SOLO_TESTS"));
    }

    private static final class SoloTestSession {
        private final String templateId;
        private final boolean training;
        private final CompletableFuture<ServerInstance> instance;
        private CompletableFuture<Boolean> transfer;
        private boolean stopping;

        private SoloTestSession(String templateId, boolean training, CompletableFuture<ServerInstance> instance) {
            this.templateId = templateId;
            this.training = training;
            this.instance = instance;
        }
    }

    /** Starts a private session or reconnects its owner to the current session. */
    public CompletableFuture<Boolean> joinSoloTest(Player owner, String templateId) {
        if (!soloTestsEnabled() || !Set.of("sheepwars", "fallenkingdoms").contains(templateId))
            return CompletableFuture.completedFuture(false);
        return joinPrivateSession(owner, templateId, false);
    }

    public static boolean trainingEnabled() {
        return Boolean.parseBoolean(System.getenv().getOrDefault("TROPICUBE_SHEEPWARS_TRAINING", "true"));
    }

    private boolean inLobby(Player player) {
        return player.getCurrentServer().flatMap(connection -> getInstanceByName(connection.getServerInfo().getName()))
                .filter(instance -> "LOBBY".equalsIgnoreCase(instance.getServerType())).isPresent();
    }

    private CompletableFuture<Boolean> joinPrivateSession(Player owner, String templateId, boolean training) {
        UUID ownerId = owner.getUniqueId();
        synchronized (soloTests) {
            SoloTestSession session = findSoloTest(ownerId);
            if (session != null && (session.stopping || session.training != training || !session.templateId.equals(templateId)))
                return CompletableFuture.completedFuture(false);
            if (session == null) {
                // A creation owns the slot before Docker registers the instance and until cleanup.
                if (soloTests.values().stream().anyMatch(test -> !test.instance.isDone())
                        || activeInstances.values().stream().anyMatch(instance -> instance.getMode() == InstanceMode.TEST)
                        || pendingRemovals.values().stream().anyMatch(instance -> instance.getMode() == InstanceMode.TEST))
                    return CompletableFuture.completedFuture(false);
                if (!inLobby(owner)) return CompletableFuture.completedFuture(false);
                session = new SoloTestSession(templateId, training, createServer(templateId, null, true,
                        Map.of("GAME_MODE", "TEST", "IS_HOST", "true", "HOST_UUID", ownerId.toString(),
                                "SHEEPWARS_TRAINING", Boolean.toString(training))));
                soloTests.put(ownerId, session);
            }
            if (session.transfer != null && !session.transfer.isDone()) return session.transfer;
            SoloTestSession current = session;
            var origin = owner.getCurrentServer().map(ServerConnection::getServer);
            session.transfer = session.instance.thenComposeAsync(instance -> {
                synchronized (soloTests) {
                    if (current.stopping || !owner.isActive()) return CompletableFuture.completedFuture(false);
                    var target = proxy.getServer(instance.getServerName());
                    var location = owner.getCurrentServer().map(ServerConnection::getServer);
                    if (target.isEmpty() || !instance.getStatus().acceptsGameUpdates()
                            || instance.getStatus() == ServerInstance.Status.GAME_ENDING)
                        return CompletableFuture.completedFuture(false);
                    if (location.equals(target)) return CompletableFuture.completedFuture(true);
                    if (!location.equals(origin)) return CompletableFuture.completedFuture(false);
                    return trackTransfer(owner, target.get())
                            .handle((result, error) -> error == null && result != null && result.isSuccessful());
                }
            }, scheduler);
            return session.transfer;
        }
    }

    /** Stops an owner's session, including a creation that has not finished yet. */
    public CompletableFuture<Boolean> stopSoloTest(UUID ownerId) {
        synchronized (soloTests) {
            SoloTestSession session = findSoloTest(ownerId);
            if (session == null || session.stopping) return CompletableFuture.completedFuture(false);
            session.stopping = true;
            var transfer = session.transfer == null ? CompletableFuture.completedFuture(false) : session.transfer;
            return transfer.handle((_, failure) -> null)
                    .thenCompose(_ -> session.instance)
                    .thenComposeAsync(instance -> finishGameServer(instance.getInstanceId()), scheduler)
                    .whenComplete((stopped, failure) -> {
                        synchronized (soloTests) {
                            session.stopping = false;
                            if (Boolean.TRUE.equals(stopped)) soloTests.remove(ownerId, session);
                        }
                    });
        }
    }

    private SoloTestSession findSoloTest(UUID ownerId) {
        SoloTestSession session = soloTests.get(ownerId);
        if (session != null && (session.stopping || !session.instance.isDone())) return session;
        if (session != null && !session.instance.isCompletedExceptionally()
                && activeInstances.containsKey(session.instance.join().getInstanceId())) return session;
        soloTests.remove(ownerId);
        return activeInstances.values().stream()
                .filter(instance -> instance.getMode() == InstanceMode.TEST && instance.isOnline())
                .filter(instance -> instance.isWhitelistedPlayer(ownerId))
                .findFirst().map(instance -> {
                    var restored = new SoloTestSession(instance.getTemplateId(), instance.isTraining(),
                            CompletableFuture.completedFuture(instance));
                    soloTests.put(ownerId, restored);
                    return restored;
                }).orElse(null);
    }

    private void expireSoloTests() {
        try {
            reconcileSoloTests();
        } catch (RuntimeException error) {
            logger.warn("Solo test cleanup will retry", error);
        }
    }

    private void reconcileSoloTests() {
        long cutoff = System.currentTimeMillis() / 1000 - 120;
        activeInstances.values().stream()
                .filter(instance -> instance.getMode() == InstanceMode.TEST && instance.isOnline())
                .filter(instance -> !finishingGames.containsKey(instance.getInstanceId()))
                .filter(instance -> emptySince.getOrDefault(instance.getInstanceId(), Long.MAX_VALUE) <= cutoff)
                .filter(instance -> !hasConnectedPlayers(instance))
                .forEach(instance -> finishGameServer(instance.getInstanceId()).exceptionally(error -> {
                    logger.warn("Échec du nettoyage de l'instance de test {}", instance.getInstanceId(), error);
                    return false;
                }));
        synchronized (soloTests) {
            soloTests.entrySet().removeIf(entry -> {
                SoloTestSession session = entry.getValue();
                return !session.stopping && session.instance.isDone()
                        && (session.instance.isCompletedExceptionally()
                            || !activeInstances.containsKey(session.instance.join().getInstanceId()));
            });
        }
    }

    private void acceptMatchmakingRequest(String rawId) {
        UUID requestId = UUID.fromString(rawId);
        String payload = redisManager.get(MatchmakingRequest.REQUEST_PREFIX + requestId);
        if (payload == null || !redisManager.deleteIfValueMatches(MatchmakingRequest.REQUEST_PREFIX + requestId, payload)) return;
        MatchmakingRequest request = gson.fromJson(payload, MatchmakingRequest.class);
        ServerTemplate template = templates.get(request.templateId());
        boolean accepted = template != null && template.isEnabled() && !template.isMaintenanceMode()
                && proxy.getPlayer(request.playerId()).isPresent()
                && (!isRankedTemplate(template.getId()) || isCurrentRankedGroup(request, template));
        if (accepted) queueForMatchmaking(template.getId(), request.playerId(), request);
        redisManager.set(MatchmakingRequest.REPLY_PREFIX + requestId, Boolean.toString(accepted),
                MatchmakingRequest.REQUEST_TTL_SECONDS);
    }

    private boolean isCurrentRankedGroup(MatchmakingRequest request, ServerTemplate template) {
        var party = redisManager.getParty(request.playerId());
        if (party != null && !party.isLeader(request.playerId())) return false;
        if (request.members().size() > Math.max(1, template.getMaxPlayers() / 4)) return false;
        if (!Set.copyOf(request.members()).equals(Set.copyOf(
                MatchmakingRequest.followingMembers(party, request.playerId())))) return false;
        return request.members().stream().allMatch(id -> proxy.getPlayer(id).isPresent()
                && redisManager.get("sw:ranked-penalty:" + id) == null);
    }

    /**
     * Adds a player to the queue of a classic template. An already reachable instance is used as a priority;
     * otherwise all players share the same creation in progress and will be transferred when it is ready.
     */
    private void queueForMatchmaking(String templateId, UUID playerId) {
        queueForMatchmaking(templateId, playerId, null);
    }

    private void queueForMatchmaking(String templateId, UUID playerId, MatchmakingRequest request) {
        synchronized (matchmakingWaitlist) {
            matchmakingWaitlist.remove(playerId);
            rankedRequests.remove(playerId);
            clearQueuePhase(playerId);
            redisManager.set("matchmaking:player:" + playerId, templateId, MatchmakingRequest.QUEUE_TTL_SECONDS);
            if (isRankedTemplate(templateId)) {
                rankedRequests.put(playerId, Objects.requireNonNull(request));
                redisManager.set("sw:queue-since:" + playerId, Long.toString(request.queuedAt()),
                        MatchmakingRequest.QUEUE_TTL_SECONDS);
            }
            matchmakingWaitlist.add(templateId, playerId);
        }
        if (isRankedTemplate(templateId)) return;
        findJoinableMatchmakingInstance(templateId, playerId).ifPresentOrElse(
                instance -> dispatchMatchmakingPlayers(templateId, instance),
                () -> ensureMatchmakingCreation(templateId));
    }

    private void processRankedQueues() {
        templates.keySet().stream().filter(this::isRankedTemplate).forEach(this::processRankedQueue);
    }

    /** Claims one exact-capacity batch before issuing its dedicated Docker creation. */
    private void processRankedQueue(String templateId) {
        ServerTemplate template = templates.get(templateId);
        if (template == null || !template.isEnabled() || template.isMaintenanceMode()) return;
        List<MatchmakingRequest> batch;
        synchronized (matchmakingWaitlist) {
            if (rankedCreations.contains(templateId)) return;
            List<MatchmakingRequest> candidates = new ArrayList<>();
            long now = System.currentTimeMillis();
            for (UUID playerId : matchmakingWaitlist.snapshot(templateId)) {
                MatchmakingRequest request = rankedRequests.get(playerId);
                if (request == null || now - request.queuedAt() >= MatchmakingRequest.QUEUE_TTL_SECONDS * 1000L
                        || !isCurrentRankedGroup(request, template)) {
                    failRankedRequest(templateId, playerId);
                } else {
                    candidates.add(request);
                }
            }
            batch = RankedBatch.select(candidates, template.getMaxPlayers(),
                    request -> ratingRange(now - request.queuedAt()));
            if (batch.isEmpty()) return;
            rankedCreations.add(templateId);
            matchmakingWaitlist.remove(templateId, batch.stream().map(MatchmakingRequest::playerId).toList());
            batch.forEach(request -> publishPreparing(templateId, request.playerId()));
        }
        CompletableFuture<ServerInstance> creation;
        try {
            creation = createServer(templateId, null, false, Collections.emptyMap());
        } catch (RuntimeException failure) {
            creation = CompletableFuture.failedFuture(failure);
        }
        creation.whenComplete((instance, error) -> completeRankedCreation(template, batch, instance, error));
    }

    private void completeRankedCreation(ServerTemplate template, List<MatchmakingRequest> batch,
                                        ServerInstance instance, Throwable failure) {
        try {
            synchronized (matchmakingWaitlist) {
                if (scheduler.isShutdown()) return;
                boolean valid = failure == null && instance.getMaxPlayers() >= template.getMaxPlayers()
                        && batch.stream().allMatch(request -> rankedRequests.get(request.playerId()) == request
                                && isCurrentRankedGroup(request, template));
                if (!valid) {
                    batch.forEach(request -> finishRankedRequest(request, false));
                    finishRankedBatch(template.getId(), instance, false);
                    return;
                }
            }
            transferRankedBatch(template, instance, batch, 1, false);
        } catch (RuntimeException error) {
            logger.warn("Échec de préparation du lot classé {}", template.getId(), error);
            finishRankedBatch(template.getId(), instance, false);
        }
    }

    private void transferRankedBatch(ServerTemplate template, ServerInstance instance, List<MatchmakingRequest> batch,
                                     int attempt, boolean alreadyArrived) {
        if (scheduler.isShutdown()) return;
        Map<MatchmakingRequest, CompletableFuture<Boolean>> transfers = new LinkedHashMap<>();
        for (MatchmakingRequest request : batch) {
            synchronized (matchmakingWaitlist) {
                if (rankedRequests.get(request.playerId()) != request) continue;
                try {
                    if (!isCurrentRankedGroup(request, template)) {
                        finishRankedRequest(request, false);
                        continue;
                    }
                    transfers.put(request, connectMatchmaking(instance, request.playerId()));
                } catch (RuntimeException failure) {
                    logger.warn("Transfert classé différé pour {}", request.playerId(), failure);
                    transfers.put(request, CompletableFuture.completedFuture(false));
                }
            }
        }
        CompletableFuture.allOf(transfers.values().toArray(CompletableFuture[]::new)).whenCompleteAsync((ignored, failure) -> {
            boolean arrived = alreadyArrived;
            List<MatchmakingRequest> retry = new ArrayList<>();
            try {
                for (var entry : transfers.entrySet()) {
                    boolean accepted = entry.getValue().getNow(false);
                    arrived |= accepted;
                    synchronized (matchmakingWaitlist) {
                        if (rankedRequests.get(entry.getKey().playerId()) != entry.getKey()) continue;
                        if (accepted || attempt >= 3) finishRankedRequest(entry.getKey(), accepted);
                        else retry.add(entry.getKey());
                    }
                }
                if (!retry.isEmpty()) {
                    boolean keepInstance = arrived;
                    scheduler.schedule(() -> transferRankedBatch(template, instance, retry, attempt + 1, keepInstance),
                            1, TimeUnit.SECONDS);
                    return;
                }
            } catch (RuntimeException error) {
                logger.warn("Finalisation du lot classé incomplète pour {}", template.getId(), error);
            }
            finishRankedBatch(template.getId(), instance, arrived);
        }, scheduler);
    }

    private void publishPreparing(String templateId, UUID playerId) {
        publishQueuePhase(playerId, templateId + ":PREPARING:-", 150);
    }

    private void publishQueuePhase(UUID playerId, String stage, int ttl) {
        try {
            redisManager.set(MatchmakingStatus.KEY_PREFIX + playerId, stage, ttl);
            notifyQueuePhase(playerId);
        } catch (RuntimeException error) {
            logger.debug("Matchmaking status unavailable for {}", playerId, error);
        }
    }

    private void clearQueuePhase(UUID playerId) {
        try {
            redisManager.delete(MatchmakingStatus.KEY_PREFIX + playerId);
            notifyQueuePhase(playerId);
        } catch (RuntimeException error) {
            logger.debug("Matchmaking status unavailable for {}", playerId, error);
        }
    }

    private void notifyQueuePhase(UUID playerId) {
        redisManager.publishCommand("LOBBY", "MATCHMAKING_CHANGED:" + playerId);
    }

    private CompletableFuture<Boolean> connectMatchmaking(ServerInstance instance, UUID playerId) {
        var player = proxy.getPlayer(playerId);
        var server = proxy.getServer(instance.getServerName());
        if (player.isEmpty() || server.isEmpty()) return CompletableFuture.completedFuture(false);
        if (player.get().getCurrentServer().map(connection -> connection.getServer().equals(server.get())).orElse(false)) {
            return CompletableFuture.completedFuture(true);
        }
        String key = MatchmakingStatus.KEY_PREFIX + playerId;
        String stage = instance.getTemplateId() + ":TRANSFERRING:" + UUID.randomUUID();
        CompletableFuture<ConnectionRequestBuilder.Result> connection;
        try {
            redisManager.set("transfer:" + playerId, "1", 10);
            publishQueuePhase(playerId, stage, 15);
            connection = trackTransfer(player.get(), server.get());
        } catch (RuntimeException error) {
            connection = CompletableFuture.failedFuture(error);
        }
        return connection.handleAsync((result, failure) -> {
                    boolean success = failure == null && result != null && result.isSuccessful();
                    try {
                        boolean owned = redisManager.deleteIfValueMatches(key, stage);
                        if (!success && owned) redisManager.delete("transfer:" + playerId);
                        if (owned) notifyQueuePhase(playerId);
                    } catch (RuntimeException error) {
                        logger.warn("Échec du nettoyage de l'état de transfert pour {}", playerId, error);
                    }
                    return success;
                }, scheduler);
    }

    private void finishRankedRequest(MatchmakingRequest request, boolean completed) {
        if (rankedRequests.get(request.playerId()) != request) return;
        if (completed) clearMatchmakingPlayer(request.playerId());
        else failRankedRequest(request.templateId(), request.playerId());
    }

    private void finishRankedBatch(String template, ServerInstance instance, boolean arrived) {
        synchronized (matchmakingWaitlist) {
            rankedCreations.remove(template);
        }
        if (!arrived && instance != null && !scheduler.isShutdown() && !hasConnectedPlayers(instance)) {
            stopServer(instance.getInstanceId());
        }
    }

    private void failRankedRequest(String templateId, UUID playerId) {
        matchmakingWaitlist.remove(templateId, List.of(playerId));
        clearMatchmakingPlayer(playerId);
        redisManager.publishCommand("LOBBY", "GAME_START_FAILED:" + playerId);
    }

    private boolean isRankedTemplate(String templateId) {
        ServerTemplate template = templates.get(templateId);
        if (template == null) return false;
        return template.getEnvironmentVariables().getOrDefault("GAME_MODE", "").startsWith("RANKED_");
    }

    private int ratingRange(long waitingMillis) {
        int initial = Math.max(0, config.node("matchmaking", "ranked", "initial-rating-range").getInt(75));
        int growth = Math.max(0, config.node("matchmaking", "ranked", "growth-per-step").getInt(25));
        int step = Math.max(1, config.node("matchmaking", "ranked", "step-seconds").getInt(15));
        int maximum = Math.max(initial, config.node("matchmaking", "ranked", "maximum-rating-range").getInt(500));
        return (int) Math.min(maximum, initial + Math.max(0, waitingMillis / 1000 / step) * growth);
    }

    /** Releases both a queued request and any reservation held by an in-flight batch. */
    public void removeFromMatchmaking(UUID playerId) {
        cancelMatchmaking(playerId);
    }

    private void cancelMatchmaking(UUID playerId) {
        synchronized (matchmakingWaitlist) {
            matchmakingWaitlist.remove(playerId);
            clearMatchmakingPlayer(playerId);
        }
    }

    private void clearMatchmakingPlayer(UUID playerId) {
        synchronized (matchmakingWaitlist) {
            rankedRequests.remove(playerId);
            redisManager.delete("matchmaking:player:" + playerId);
            clearQueuePhase(playerId);
            redisManager.delete("sw:queue-since:" + playerId);
        }
    }

    private Optional<ServerInstance> findJoinableMatchmakingInstance(String templateId, UUID playerId) {
        return activeInstances.values().stream()
                .filter(instance -> templateId.equals(instance.getTemplateId()))
                .filter(instance -> !instance.isWhitelisted())
                .filter(instance -> instance.getStatus() == ServerInstance.Status.GAME_WAITING
                        || instance.getStatus() == ServerInstance.Status.GAME_STARTING)
                .filter(instance -> instance.isJoinable(playerId))
                .max(Comparator.comparingInt(ServerInstance::getOnlinePlayers));
    }

    /** Returns the only classic creation in progress for this template, or starts one. */
    private CompletableFuture<ServerInstance> ensureMatchmakingCreation(String templateId) {
        CompletableFuture<ServerInstance> creation;
        synchronized (matchmakingWaitlist) {
            matchmakingWaitlist.snapshot(templateId).forEach(id -> publishPreparing(templateId, id));
            creation = matchmakingCreations.getOrCreate(
                    templateId, () -> createServer(templateId, null, false, Collections.emptyMap()));
        }
        creation.whenComplete((instance, error) -> {
            if (matchmakingCreations.remove(templateId, creation)) {
                if (error != null) {
                    Throwable cause = error;
                    while (cause.getCause() != null) cause = cause.getCause();
                    if (cause instanceof fr.tropicube.docker.client.MemoryBudget.CapacityExceededException) {
                        synchronized (matchmakingWaitlist) {
                            matchmakingWaitlist.snapshot(templateId).forEach(id -> {
                                try {
                                    if (redisManager.deleteIfValueMatches(MatchmakingStatus.KEY_PREFIX + id,
                                            templateId + ":PREPARING:-")) notifyQueuePhase(id);
                                } catch (RuntimeException statusError) {
                                    logger.debug("Matchmaking status unavailable for {}", id, statusError);
                                }
                            });
                        }
                        memoryRetryTasks.removeIf(java.util.concurrent.Future::isDone);
                        if (!scheduler.isShutdown()) memoryRetryTasks.add(scheduler.schedule(() -> {
                            if (matchmakingWaitlist.hasPlayers(templateId)) ensureMatchmakingCreation(templateId);
                        }, 5, TimeUnit.SECONDS));
                        return;
                    }
                    List<UUID> failedPlayers;
                    synchronized (matchmakingWaitlist) {
                        failedPlayers = matchmakingWaitlist.removeAll(templateId);
                        failedPlayers.forEach(this::clearMatchmakingPlayer);
                        failedPlayers.forEach(playerId -> redisManager.publishCommand(
                                "LOBBY", "GAME_START_FAILED:" + playerId));
                    }
                    logger.warn(MessageStyle.log("PROXY", "<yellow>Échec de la création matchmaking {} pour {} joueur(s)"),
                            templateId, failedPlayers.size(), error);
                    return;
                }
                dispatchMatchmakingPlayers(templateId, instance);
            }
        });
        return creation;
    }

    private void dispatchMatchmakingPlayers(String templateId, ServerInstance instance) {
        synchronized (matchmakingWaitlist) {
            List<UUID> waitingPlayers = matchmakingWaitlist.removeAll(templateId);
            if (waitingPlayers.isEmpty()) return;

            int availableSlots = Math.max(0, instance.getMaxPlayers() - instance.getOnlinePlayers());
            int transferredPlayers = 0;
            for (UUID playerId : waitingPlayers) {
                if (proxy.getPlayer(playerId).isEmpty()) {
                    clearMatchmakingPlayer(playerId);
                    continue;
                }
                if (transferredPlayers < availableSlots) {
                    clearMatchmakingPlayer(playerId);
                    connectMatchmaking(instance, playerId).whenComplete((success, error) -> {
                        if (!Boolean.TRUE.equals(success) && !scheduler.isShutdown())
                            scheduler.execute(() -> redisManager.publishCommand("LOBBY", "GAME_START_FAILED:" + playerId));
                    });
                    transferredPlayers++;
                } else {
                    matchmakingWaitlist.add(templateId, playerId);
                }
            }
        }

        if (matchmakingWaitlist.hasPlayers(templateId)) {
            ensureMatchmakingCreation(templateId);
        }
    }

    private void publishTemplates() {
        StringBuilder sb = new StringBuilder("[");
        boolean first = true;
        for (ServerTemplate t : templates.values()) {
            if (!t.isEnabled()) continue;
            if ("LOBBY".equalsIgnoreCase(t.getServerType())) continue;
            if (!first) sb.append(",");
            first = false;
            sb.append("{\"id\":\"").append(escape(t.getId())).append("\"")
              .append(",\"name\":\"").append(escape(t.getName())).append("\"")
              .append(",\"type\":\"").append(escape(t.getServerType())).append("\"")
              .append(",\"gameType\":\"").append(escape(t.getGameType())).append("\"")
              .append(",\"gameFormat\":\"").append(escape(t.getGameFormat())).append("\"")
              .append(",\"maxPlayers\":").append(t.getMaxPlayers())
              .append(",\"mode\":\"").append(resolveInstanceMode(t, Collections.emptyMap()).name()).append("\"")
              .append("}");
        }
        sb.append("]");
        redisManager.saveTemplatesJson(sb.toString());
        logger.info(MessageStyle.log("PROXY", "<gray>Templates publiés dans Redis ({} templates)."), templates.size());
    }

    private void publishRankedStats() {
        templates.keySet().stream().filter(this::isRankedTemplate).forEach(this::publishRankedStats);
    }

    private void publishRankedStats(String templateId) {
        ServerTemplate template = templates.get(templateId);
        if (template == null || !isRankedTemplate(templateId)) return;
        List<MatchmakingRequest> online;
        synchronized (matchmakingWaitlist) {
            online = matchmakingWaitlist.snapshot(templateId).stream()
                    .filter(playerId -> proxy.getPlayer(playerId).isPresent())
                    .map(rankedRequests::get).filter(Objects::nonNull).toList();
        }
        long now = System.currentTimeMillis();
        int reservedPlayers = online.stream().mapToInt(request -> request.members().size()).sum();
        long oldestSince = online.stream().mapToLong(MatchmakingRequest::queuedAt).min().orElse(now);
        long oldestWaitSeconds = online.isEmpty() ? 0 : Math.max(0, (now - oldestSince) / 1000);
        String json = "{\"version\":1,\"templateId\":\"" + escape(templateId)
                + "\",\"groups\":" + online.size()
                + ",\"reservedPlayers\":" + reservedPlayers
                + ",\"capacity\":" + template.getMaxPlayers()
                + ",\"oldestWaitSeconds\":" + oldestWaitSeconds
                + ",\"updatedAt\":" + now + "}";
        redisManager.set("matchmaking:ranked:stats:" + templateId, json, 15);
    }

    private static String escape(String s) {
        return s == null ? "" : s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static InstanceMode resolveInstanceMode(ServerTemplate template, Map<String, String> extraEnv) {
        if (Boolean.parseBoolean(extraEnv.getOrDefault("IS_HOST", "false"))) return InstanceMode.CUSTOM;
        String configured = template.getEnvironmentVariables().getOrDefault("GAME_MODE", "QUICK_PLAY");
        try {
            return InstanceMode.valueOf(configured.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ignored) {
            return "LOBBY".equalsIgnoreCase(template.getServerType()) ? InstanceMode.LOBBY : InstanceMode.QUICK_PLAY;
        }
    }

    /**
     * Stops and deletes a server.
     */
    public CompletableFuture<Boolean> stopServer(String instanceId) {
        InstanceStopAttempt preparation = prepareStop(instanceId);
        if (preparation == null) return CompletableFuture.completedFuture(false);
        ServerInstance instance = preparation.instance();
        return transferPlayers(instance, 5).thenApplyAsync(transferred -> {
            if (!transferred || hasConnectedPlayers(instance) || !dockerManager.stopServer(instance)) {
                restoreAfterFailedStop(preparation);
                return false;
            }
            return removeStoppedInstance(instance);
        }, scheduler);
    }

    /** Transfers players before forcibly removing a dynamic instance. */
    public CompletableFuture<Boolean> killServer(String instanceId) {
        InstanceStopAttempt preparation = prepareStop(instanceId);
        if (preparation == null) return CompletableFuture.completedFuture(false);
        ServerInstance instance = preparation.instance();
        return transferPlayers(instance, 3).thenApplyAsync(transferred -> {
            if (!transferred || hasConnectedPlayers(instance)) {
                restoreAfterFailedStop(preparation);
                return false;
            }
            dockerManager.killServer(instance);
            return removeStoppedInstance(instance);
        }, scheduler);
    }

    private boolean removeStoppedInstance(ServerInstance instance) {
        String instanceId = instance.getInstanceId();
        synchronized (instance) {
            if (activeInstances.get(instanceId) != instance) return false;
            pendingRemovals.put(instanceId, instance);
            instance.setStatus(ServerInstance.Status.STOPPING);
            writeInstanceStatus(instance);
            proxy.getServer(instance.getServerName()).ifPresent(s -> proxy.unregisterServer(s.getServerInfo()));
            if (dockerManager.removeServer(instance) != DockerManager.RemovalResult.COMPLETE) return false;
            purgeRedisInstance(instance);
            redisManager.publishServerEvent("SERVER_STOPPED", instanceId + ":" + instance.getServerName());
            activeInstances.remove(instanceId, instance);
            emptySince.remove(instanceId);
            lastHealthyAt.remove(instanceId);
            pendingRemovals.remove(instanceId, instance);
            return true;
        }
    }

    private void trackPendingRemoval(ServerInstance instance) {
        instance.setStatus(ServerInstance.Status.STOPPING);
        activeInstances.put(instance.getInstanceId(), instance);
        pendingRemovals.put(instance.getInstanceId(), instance);
    }

    private void retryPendingRemovals() {
        pendingRemovals.values().forEach(instance -> {
            try {
                removeStoppedInstance(instance);
            } catch (RuntimeException failure) {
                logger.warn("Nettoyage en attente pour {}", instance.getInstanceId(), failure);
            }
        });
    }

    private InstanceStopAttempt prepareStop(String instanceId) {
        ServerInstance instance = activeInstances.get(instanceId);
        if (instance == null || pendingRemovals.containsKey(instanceId)) return null;
        InstanceStopAttempt preparation = InstanceStopAttempt.begin(instance);
        if (preparation != null) {
            try {
                writeInstanceStatus(instance);
            } catch (RuntimeException failure) {
                preparation.restore();
                throw failure;
            }
        }
        return preparation;
    }

    private void writeInstanceStatus(ServerInstance instance) {
        ServerInstance.Status status = instance.getStatus();
        redisManager.updateExistingInstance(instance.getInstanceId(), stored -> {
            stored.setStatus(status);
            return true;
        });
    }

    private void restoreAfterFailedStop(InstanceStopAttempt preparation) {
        ServerInstance instance = preparation.instance();
        if (activeInstances.get(instance.getInstanceId()) != instance) return;
        preparation.restore();
        writeInstanceStatus(instance);
        logger.warn(MessageStyle.log("PROXY", "<yellow>Arrêt échoué pour {} : statut restauré à {}."),
                instance.getServerName(), preparation.previousStatus());
    }

    private void reconcileGameReturns() {
        for (ServerInstance instance : activeInstances.values()) {
            String id = instance.getInstanceId();
            if ("LOBBY".equalsIgnoreCase(instance.getServerType()) || pendingRemovals.containsKey(id)
                    || finishingGames.containsKey(id) || returningGames.contains(id)) continue;
            try {
                String handoff = redisManager.getGameReturn(id);
                if ("READY".equals(handoff)) {
                    finishGameServer(id).exceptionally(failure -> {
                        logger.warn("Finalisation en attente pour {}", id, failure);
                        return false;
                    });
                } else if ("PENDING".equals(handoff)) {
                    synchronized (instance) {
                        if (!instance.getStatus().acceptsGameUpdates()) continue;
                        instance.setStatus(ServerInstance.Status.GAME_ENDING);
                    }
                    if (hasConnectedPlayers(instance) && returningGames.add(id)) {
                        transferPlayers(instance, 3).whenComplete((transferred, failure) -> returningGames.remove(id));
                    }
                }
            } catch (RuntimeException failure) {
                returningGames.remove(id);
                logger.warn("Lecture de la fin de partie impossible pour {}", id, failure);
            }
        }
    }

    /** Actually transfers all players and then immediately destroys a completed minigame instance. */
    public CompletableFuture<Boolean> finishGameServer(String instanceId) {
        ServerInstance instance = activeInstances.get(instanceId);
        if (instance == null || "LOBBY".equalsIgnoreCase(instance.getServerType())) {
            return CompletableFuture.completedFuture(false);
        }
        synchronized (instance) {
            if (instance.getStatus() == ServerInstance.Status.STOPPING
                    || instance.getStatus() == ServerInstance.Status.STOPPED) {
                return CompletableFuture.completedFuture(false);
            }
            instance.setStatus(ServerInstance.Status.GAME_ENDING);
            writeInstanceStatus(instance);
        }

        CompletableFuture<Boolean> created = new CompletableFuture<>();
        CompletableFuture<Boolean> concurrent = finishingGames.putIfAbsent(instanceId, created);
        if (concurrent != null) return concurrent;
        created.whenComplete((_, _) -> finishingGames.remove(instanceId, created));
        attemptFinishedGameTransfer(instance, created, System.nanoTime());
        return created;
    }

    private void attemptFinishedGameTransfer(ServerInstance instance, CompletableFuture<Boolean> completion,
                                             long startedAt) {
        if (activeInstances.get(instance.getInstanceId()) != instance) {
            completion.complete(false);
            return;
        }
        transferPlayers(instance, 3).whenCompleteAsync((transferred, error) -> {
            if (error == null && Boolean.TRUE.equals(transferred) && !hasConnectedPlayers(instance)) {
                try {
                    killServer(instance.getInstanceId()).whenComplete((killed, killError) -> {
                        if (killError != null) completion.completeExceptionally(killError);
                        else completion.complete(killed);
                    });
                } catch (RuntimeException failure) {
                    completion.completeExceptionally(failure);
                }
            } else {
                boolean delayed = System.nanoTime() - startedAt >= TimeUnit.SECONDS.toNanos(60);
                if (delayed) {
                    logger.warn("Retour au lobby bloqué depuis au moins une minute pour {}", instance.getServerName());
                }
                try {
                    scheduler.schedule(() -> attemptFinishedGameTransfer(instance, completion, startedAt),
                            delayed ? 30 : 1, TimeUnit.SECONDS);
                } catch (RejectedExecutionException schedulingError) {
                    completion.completeExceptionally(schedulingError);
                }
            }
        }, scheduler);
    }

    private boolean hasConnectedPlayers(ServerInstance instance) {
        return proxy.getServer(instance.getServerName())
                .map(server -> !server.getPlayersConnected().isEmpty())
                .orElse(false);
    }

    private CompletableFuture<Boolean> transferPlayers(ServerInstance instance, long timeoutSeconds) {
        List<CompletableFuture<Boolean>> transfers = proxy.getAllPlayers().stream()
                .filter(player -> player.getCurrentServer()
                        .map(ServerConnection::getServer)
                        .map(server -> server.getServerInfo().getName().equals(instance.getServerName()))
                        .orElse(false))
                .map(player -> {
                    player.sendMessage(languageManager.getComponent(
                            player.getUniqueId(), "proxy.server-shutdown"));
                    return transferToLobby(player);
                })
                .toList();
        return CompletableFuture.allOf(transfers.toArray(CompletableFuture[]::new))
                .orTimeout(timeoutSeconds, TimeUnit.SECONDS)
                .thenApply(_ -> transfers.stream().allMatch(CompletableFuture::join))
                .exceptionally(error -> {
                    logger.warn(MessageStyle.log("PROXY", "<yellow>Délai dépassé pendant le transfert des joueurs de {}"),
                            instance.getServerName(), error);
                    return false;
                });
    }

    /**
     * Stops manager tasks and, if requested, deletes dynamic servers.
     * A normal proxy restart preserves the containers so they can be restored
     * by {@link #restoreActiveInstances()} at the next startup.
     */
    public void shutdown(boolean stopDynamicServers) {
        matchmakingWaitlist.clear();
        matchmakingCreations.clear();
        if (stopDynamicServers) {
            stopAllServers();
            return;
        }
        logger.info(MessageStyle.log("PROXY", "<gray>Arrêt du proxy : conservation de {} serveur(s) dynamique(s)."),
                activeInstances.size());
        if (healthTelemetryTask != null) healthTelemetryTask.cancel(false);
        memoryRetryTasks.forEach(task -> task.cancel(false));
        memoryRetryTasks.clear();
        scheduler.shutdownNow();
    }

    /**
     * Stops and deletes all dynamic servers.
     * Known stops are parallelized to stay within Compose's stop_grace_period.
     * A final sweep forcibly removes every remaining dynamic container, including those
     * still in CREATING and therefore absent from activeInstances.
     */
    public void stopAllServers() {
        logger.info(MessageStyle.log("PROXY", "<gray>Arrêt de tous les serveurs ({})..."), activeInstances.size());
        if (healthTelemetryTask != null) healthTelemetryTask.cancel(false);
        memoryRetryTasks.forEach(task -> task.cancel(false));
        memoryRetryTasks.clear();
        scheduler.shutdownNow();

        try (var exec = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<?>> futures = activeInstances.values().stream()
                    .map(instance -> exec.submit(() -> {
                        try {
                            dockerManager.stopServer(instance);
                            if (dockerManager.removeServer(instance) == DockerManager.RemovalResult.COMPLETE) {
                                purgeRedisInstance(instance);
                            }
                        } catch (Exception e) {
                            logger.warn(MessageStyle.log("PROXY", "<yellow>Erreur arrêt {}"), instance.getServerName(), e);
                        }
                    }))
                    .collect(Collectors.toList());

            long deadline = System.currentTimeMillis() + 40_000;
            for (Future<?> f : futures) {
                try {
                    long remaining = deadline - System.currentTimeMillis();
                    if (remaining > 0) f.get(remaining, TimeUnit.MILLISECONDS);
                } catch (Exception ignored) {}
            }
        }

        activeInstances.clear();
        emptySince.clear();
        lastHealthyAt.clear();
        pendingCreations.clear();
        soloTests.clear();
        matchmakingCreations.clear();
        matchmakingWaitlist.clear();
        // Final sweep: removes any dynamic container still alive (startup in progress, crash, etc.).
        dockerManager.removeAllDynamicContainers();
    }

    private static final int MINECRAFT_INTERNAL_PORT = 25565;

    private void registerServerToVelocity(ServerInstance instance) {
        InetSocketAddress address = new InetSocketAddress(
                instance.getHost() != null ? instance.getHost() : "127.0.0.1",
                MINECRAFT_INTERNAL_PORT
        );
        ServerInfo info = new ServerInfo(instance.getServerName(), address);
        proxy.getServer(instance.getServerName())
                .ifPresent(server -> proxy.unregisterServer(server.getServerInfo()));
        proxy.registerServer(info);
        logger.info(MessageStyle.log("PROXY", "<gray>Serveur Velocity enregistré : {} -> {}:{}"), instance.getServerName(), address.getHostString(), MINECRAFT_INTERNAL_PORT);
    }

    private CompletableFuture<Boolean> transferToLobby(com.velocitypowered.api.proxy.Player player) {
        Optional<RegisteredServer> lobby = getBestLobby();
        if (lobby.isEmpty()) {
            player.sendMessage(languageManager.getComponent(player.getUniqueId(), "proxy.hub-none"));
            return CompletableFuture.completedFuture(false);
        }
        return player.createConnectionRequest(lobby.orElseThrow()).connect().handle((result, error) -> {
            if (error != null || result == null || !result.isSuccessful()) {
                logger.warn(MessageStyle.log("PROXY", "<yellow>Impossible de transférer {} vers le lobby"),
                        player.getUsername(), error);
                player.sendMessage(languageManager.getComponent(player.getUniqueId(), "proxy.transfer-failed"));
                return false;
            }
            return true;
        });
    }

    private CompletableFuture<Void> waitForServerReady(ServerInstance instance) {
        if (instance.getContainerId() == null) {
            return CompletableFuture.failedFuture(
                    new IllegalStateException("Instance sans identifiant de conteneur : " + instance.getInstanceId()));
        }
        return dockerManager.waitForServerReadyViaLogs(instance.getContainerId(), 120)
                .handleAsync((_, ex) -> {
                    if (ex != null) {
                        instance.setStatus(ServerInstance.Status.ERROR);
                        logger.error(MessageStyle.log("PROXY", "<red>Le serveur {} n'est pas devenu disponible."),
                                instance.getServerName(), ex);
                        removeStoppedInstance(instance);
                        throw new CompletionException(ex);
                    }
                    instance.setStatus(ServerInstance.Status.GAME_WAITING);
                    instance.setStartedAt(System.currentTimeMillis() / 1000);
                    emptySince.put(instance.getInstanceId(), instance.getStartedAt());
                    lastHealthyAt.put(instance.getInstanceId(), instance.getStartedAt());
                    redisManager.saveInstance(instance);
                    return null;
                }, scheduler);
    }

    private java.util.concurrent.ScheduledFuture<?> healthTelemetryTask;
    private final java.util.Set<java.util.concurrent.ScheduledFuture<?>> memoryRetryTasks = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private void startAutoScaler() {
        healthTelemetryTask = scheduler.scheduleAtFixedRate(() -> {
            try {
                long minimum = templates.values().stream().filter(t -> t.isEnabled() && t.isAutoStart())
                        .mapToLong(ServerTemplate::getMinInstances).sum();
                long queued = templates.keySet().stream().mapToLong(id -> matchmakingWaitlist.snapshot(id).size()).sum();
                redisManager.set("health:proxy", "{\"at\":" + System.currentTimeMillis()
                        + ",\"active_instances\":" + activeInstances.size() + ",\"expected_min\":" + minimum
                        + ",\"queued_matchmaking\":" + queued + ",\"reserved_memory_mib\":"
                        + dockerManager.reservedMemoryMiB() + "}", 180);
            } catch (Exception failure) { logger.warn("event=runtime_health dependencies=unavailable"); }
        }, 1, 60, TimeUnit.SECONDS);
        scheduler.scheduleAtFixedRate(() -> templates.values().forEach(template -> {
            if (!template.isEnabled() || template.isMaintenanceMode()) return;
            long current = activeInstances.values().stream()
                    .filter(i -> i.getTemplateId().equals(template.getId()))
                    .filter(i -> i.getStatus() != ServerInstance.Status.ERROR
                              && i.getStatus() != ServerInstance.Status.STOPPED)
                    .count();

            // Scale UP if insufficient (respects auto-start: without auto-start, the min is never forced)
            if (template.isAutoStart() && current < template.getMinInstances()) {
                logger.info(MessageStyle.log("PROXY", "<gray>Auto-scale UP : {}"), template.getId());
                createServer(template.getId(), null, false)
                        .exceptionally(ex -> {
                            logger.error(MessageStyle.log("PROXY", "<red>Échec auto-scale UP pour {}"), template.getId(), ex);
                            return null;
                        });
            }

            // Hitchhiking empty servers
            if (template.isAutoStop()) {
                activeInstances.values().stream()
                        .filter(i -> i.getTemplateId().equals(template.getId()))
                        .filter(i -> i.getOnlinePlayers() == 0)
                        .filter(i -> i.getStatus() == ServerInstance.Status.GAME_WAITING)
                        .filter(i -> System.currentTimeMillis() / 1000
                                - emptySince.getOrDefault(i.getInstanceId(), System.currentTimeMillis() / 1000)
                                > template.getAutoStopDelay())
                        .filter(_ -> current > template.getMinInstances())
                        .filter(i -> i.getMode() != InstanceMode.TEST)
                        .filter(this::canAutoStop)
                        .findFirst()
                        .ifPresent(i -> {
                            try {
                                stopServer(i.getInstanceId()).exceptionally(error -> {
                                    logger.warn("Arrêt automatique différé pour {}", i.getInstanceId(), error);
                                    return false;
                                });
                            } catch (RuntimeException error) {
                                logger.warn("Arrêt automatique différé pour {}", i.getInstanceId(), error);
                            }
                        });
            }
        }), 30, 30, TimeUnit.SECONDS);
    }

    private boolean canAutoStop(ServerInstance instance) {
        try {
            ServerInstance stored = redisManager.getInstance(instance.getInstanceId());
            return stored != null && stored.getStatus() == ServerInstance.Status.GAME_WAITING
                    && redisManager.getGameReturn(instance.getInstanceId()) == null;
        } catch (RuntimeException failure) {
            logger.warn("État Redis indisponible pour {}", instance.getInstanceId(), failure);
            return false;
        }
    }

    private void startHealthChecker() {
        long intervalSeconds = requirePositiveConfig("health-check.interval-seconds", 10);
        long staleTimeoutSeconds = requirePositiveConfig("health-check.stale-timeout-seconds", 60);
        int connectTimeoutMillis = Math.toIntExact(requirePositiveConfig("health-check.connect-timeout-millis", 2000));
        if (staleTimeoutSeconds < intervalSeconds) {
            throw new IllegalArgumentException("health-check.stale-timeout-seconds doit être supérieur ou égal à l'intervalle");
        }
        scheduler.scheduleAtFixedRate(() -> activeInstances.values().forEach(instance -> {
            if (!HealthCheckPolicy.isMonitored(instance.getStatus())) return;
            long now = System.currentTimeMillis() / 1000;
            try (java.net.Socket socket = new java.net.Socket()) {
                socket.connect(new InetSocketAddress(
                        instance.getHost() != null ? instance.getHost() : "127.0.0.1",
                        MINECRAFT_INTERNAL_PORT), connectTimeoutMillis);
                lastHealthyAt.put(instance.getInstanceId(), now);
            } catch (Exception e) {
                long lastHealthy = lastHealthyAt.computeIfAbsent(instance.getInstanceId(), _ -> now);
                long silentSeconds = Math.max(0, now - lastHealthy);
                logger.warn(MessageStyle.log("PROXY", "<yellow>Health check échoué depuis {} s : {}"),
                        silentSeconds, instance.getServerName());
                if (HealthCheckPolicy.isStale(lastHealthy, now, staleTimeoutSeconds)) {
                    try {
                        if (redisManager.getGameReturn(instance.getInstanceId()) != null) return;
                        killServer(instance.getInstanceId()).exceptionally(error -> {
                            logger.warn("Purge différée pour {}", instance.getInstanceId(), error);
                            return false;
                        });
                    } catch (RuntimeException failure) {
                        logger.warn("Purge différée pour {}", instance.getInstanceId(), failure);
                    }
                }
            }
        }), intervalSeconds, intervalSeconds, TimeUnit.SECONDS);
    }

    private long requirePositiveConfig(String path, long fallback) {
        long value = config.node((Object[]) path.split("\\.")).getLong(fallback);
        if (value <= 0) throw new IllegalArgumentException(path + " doit être strictement positif");
        return value;
    }

    private void purgeRedisInstance(ServerInstance instance) {
        int removedReferences = redisManager.purgeInstance(
                instance.getInstanceId(), instance.getServerType(), instance.getServerName());
        if (removedReferences > 0) {
            logger.info(MessageStyle.log("PROXY", "<gray>{} référence(s) Redis secondaire(s) purgée(s) pour {}"),
                    removedReferences, instance.getServerName());
        }
    }

    /**
     * Returns the best available lobby (least loaded).
     */
    public Optional<RegisteredServer> getBestLobby() {
        return activeInstances.values().stream()
                .filter(i -> i.getServerType().equals("LOBBY") && i.isJoinable())
                .min(Comparator.comparingInt(ServerInstance::getOnlinePlayers))
                .flatMap(i -> proxy.getServer(i.getServerName()));
    }

    public Map<String, ServerTemplate> getTemplates() { return Map.copyOf(templates); }
    public Map<String, ServerInstance> getActiveInstances() { return Map.copyOf(activeInstances); }

    public Optional<ServerInstance> getInstanceById(String instanceId) {
        return Optional.ofNullable(activeInstances.get(instanceId));
    }

    public Optional<ServerInstance> getInstanceByName(String name) {
        return activeInstances.values().stream()
                .filter(i -> i.getServerName().equalsIgnoreCase(name))
                .findFirst();
    }

    /**
     * Mutates the private instance owned by a host. This method is the sole whitelist write path.
     * It validates ownership again even for trusted Redis commands coming from a backend.
     */
    public WhitelistUpdate updateHostedWhitelist(UUID hostId, String playerIdentifier, boolean add) {
        Objects.requireNonNull(hostId, "hostId");
        String hostedInstanceId = redisManager.get("host:" + hostId);
        ServerInstance instance = hostedInstanceId == null ? null : activeInstances.get(hostedInstanceId);
        if (instance == null) return new WhitelistUpdate("proxy.whitelist-no-host", "");
        if (!instance.isWhitelisted()) return new WhitelistUpdate("proxy.whitelist-not-private", "");

        UUID targetId = resolveKnownPlayer(playerIdentifier);
        if (targetId == null) return new WhitelistUpdate("proxy.whitelist-player-unknown", playerIdentifier);
        String targetName = resolveKnownPlayerName(targetId, playerIdentifier);
        if (!add && targetId.equals(hostId)) {
            return new WhitelistUpdate("proxy.whitelist-host-protected", targetName);
        }

        synchronized (instance) {
            boolean changed = add
                    ? instance.addWhitelistedPlayer(targetId)
                    : instance.removeWhitelistedPlayer(targetId);
            if (!changed) {
                return new WhitelistUpdate(add
                        ? "proxy.whitelist-already-added"
                        : "proxy.whitelist-not-added", targetName);
            }
            redisManager.updateExistingInstance(instance.getInstanceId(), stored -> {
                if (!stored.getStatus().acceptsGameUpdates()) return false;
                if (add) stored.addWhitelistedPlayer(targetId);
                else stored.removeWhitelistedPlayer(targetId);
                return true;
            });
        }
        return new WhitelistUpdate(add ? "proxy.whitelist-added" : "proxy.whitelist-removed", targetName);
    }

    private UUID resolveKnownPlayer(String identifier) {
        if (identifier == null || identifier.isBlank()) return null;
        try {
            return UUID.fromString(identifier);
        } catch (IllegalArgumentException ignored) {
            // Player names are resolved from the proxy first, then from the durable Redis cache.
        }
        Optional<Player> online = proxy.getPlayer(identifier);
        if (online.isPresent()) return online.get().getUniqueId();
        String cached = redisManager.get("player:uuid:" + identifier.toLowerCase(Locale.ROOT));
        if (cached == null) return null;
        try {
            return UUID.fromString(cached);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private String resolveKnownPlayerName(UUID playerId, String fallback) {
        return proxy.getPlayer(playerId).map(Player::getUsername)
                .orElseGet(() -> {
                    String cached = redisManager.get("player:name:" + playerId);
                    return cached == null || cached.isBlank() ? fallback : cached;
                });
    }

    /** Localized result returned to both the proxy command and the backend GUI. */
    public record WhitelistUpdate(String messageKey, String targetName) {}

    public void updateInstancePlayers(String instanceId, int count) {
        ServerInstance instance = activeInstances.get(instanceId);
        if (instance != null && instance.getOnlinePlayers() != count) {
            instance.setOnlinePlayers(count);
            long now = System.currentTimeMillis() / 1000;
            if (count == 0) emptySince.putIfAbsent(instanceId, now);
            else emptySince.remove(instanceId);
            redisManager.updateExistingInstance(instanceId, stored -> {
                if (!stored.getStatus().acceptsGameUpdates()) return false;
                stored.setOnlinePlayers(count);
                return true;
            });
        }
    }

    public void refreshPlayerCounts() {
        activeInstances.values().forEach(instance -> proxy.getServer(instance.getServerName())
                .ifPresent(server -> updateInstancePlayers(
                        instance.getInstanceId(), server.getPlayersConnected().size())));
    }
}
