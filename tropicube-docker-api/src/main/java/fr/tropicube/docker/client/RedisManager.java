package fr.tropicube.docker.client;

import fr.tropicube.docker.model.PartyDisconnectResult;
import fr.tropicube.docker.model.PartyMember;
import fr.tropicube.docker.model.PartySnapshot;
import fr.tropicube.docker.model.ServerInstance;
import redis.clients.jedis.ConnectionPoolConfig;
import redis.clients.jedis.DefaultJedisClientConfig;
import redis.clients.jedis.JedisClientConfig;
import redis.clients.jedis.JedisPubSub;
import redis.clients.jedis.RedisClient;
import redis.clients.jedis.params.ScanParams;
import redis.clients.jedis.params.SetParams;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Central Redis manager for Tropicube inter-service communication.
 * <p>
 * Two main responsibilities:
 * 1. Key-value storage — persist shared state (server instances, player data, templates)
 * 2. Pub/Sub Messaging — broadcast real-time events between services (servers, players, commands)
 * <p>
 * All keys are prefixed with "tropicube:" to avoid collisions
 * with other applications on the same Redis server.
 */
public class RedisManager {

    private static final System.Logger LOGGER = System.getLogger(RedisManager.class.getName());

    // ── Namespace ──────────────────────────────────────────────────────────────

    /** Common prefix applied to all keys and channels to avoid naming conflicts. */
    private static final String KEY_PREFIX = "tropicube:";

    // ── Canaux Pub/Sub ─────────────────────────────────────────────────────────

    /** Channel for server lifecycle events (start, stop, update, etc.). */
    private static final String CHANNEL_SERVERS  = KEY_PREFIX + "servers";

    /** Channel for player events (connection, disconnection, server change, etc.). */
    private static final String CHANNEL_PLAYERS  = KEY_PREFIX + "players";

    /** Channel for remote commands sent to specific server instances. */
    private static final String CHANNEL_COMMANDS = KEY_PREFIX + "commands";
    private static final String SAVE_INSTANCE_SCRIPT = """
            redis.call('SET', KEYS[1], ARGV[1], 'EX', ARGV[3])
            redis.call('SADD', KEYS[2], ARGV[2])
            redis.call('SADD', KEYS[3], ARGV[2])
            return 1
            """;
    private static final String UPDATE_INSTANCE_SCRIPT = """
            if redis.call('GET', KEYS[1]) ~= ARGV[1] then return 0 end
            redis.call('SET', KEYS[1], ARGV[2], 'KEEPTTL')
            return 1
            """;
    private static final String GAME_RETURN_SCRIPT = """
            if redis.call('EXISTS', KEYS[1]) == 0 then return 0 end
            if redis.call('GET', KEYS[2]) ~= 'READY' then
                redis.call('SET', KEYS[2], ARGV[1], 'EX', 86400)
            end
            return 1
            """;
    private static final String REMOVE_INSTANCE_SCRIPT = """
            redis.call('DEL', KEYS[1])
            redis.call('SREM', KEYS[2], ARGV[1])
            redis.call('SREM', KEYS[3], ARGV[1])
            redis.call('DEL', KEYS[4], KEYS[5], KEYS[6])
            return 1
            """;
    private static final List<String> INSTANCE_REFERENCE_PATTERNS = List.of(
            "host:*", "player:server:*", "sw:rejoin:*", "sw:left-game:*",
            "sw:next-game:*", "post-game:*");
    private static final String DELETE_IF_VALUE_MATCHES_SCRIPT = """
            if redis.call('GET', KEYS[1]) == ARGV[1] then
                return redis.call('DEL', KEYS[1])
            end
            return 0
            """;
    private static final String RESERVE_UNLESS_BLOCKED_SCRIPT = """
            if redis.call('EXISTS', KEYS[1]) == 1 or redis.call('EXISTS', KEYS[2]) == 1 then
                return 0
            end
            redis.call('SET', KEYS[1], ARGV[1], 'EX', ARGV[2])
            return 1
            """;
    private static final int PARTY_TTL_SECONDS = 86_400;
    private static final String CREATE_PARTY_SCRIPT = """
            local existing = redis.call('GET', KEYS[1])
            if existing then return existing end
            redis.call('SET', KEYS[1], ARGV[1], 'EX', ARGV[3])
            redis.call('SET', KEYS[2], ARGV[2], 'EX', ARGV[3])
            redis.call('HSET', KEYS[3], ARGV[2], '1')
            redis.call('EXPIRE', KEYS[3], ARGV[3])
            return ARGV[1]
            """;
    private static final String INVITE_PARTY_SCRIPT = """
            if redis.call('GET', KEYS[1]) ~= ARGV[1] then return 'NOT_LEADER' end
            if redis.call('GET', KEYS[2]) == ARGV[5] then return 'ALREADY_MEMBER' end
            if redis.call('HLEN', KEYS[3]) >= tonumber(ARGV[3]) then return 'FULL' end
            redis.call('HSET', KEYS[4], ARGV[1], ARGV[5])
            redis.call('EXPIRE', KEYS[4], ARGV[4])
            redis.call('HSET', KEYS[5], ARGV[2], ARGV[5])
            redis.call('EXPIRE', KEYS[5], ARGV[4])
            return 'OK'
            """;
    private static final String ACCEPT_PARTY_SCRIPT = """
            local partyId = redis.call('HGET', KEYS[1], ARGV[1])
            if not partyId then return 'NO_INVITE' end
            if partyId ~= ARGV[5] then
                redis.call('HDEL', KEYS[1], ARGV[1])
                redis.call('HDEL', KEYS[5], ARGV[2])
                return 'EXPIRED'
            end
            local oldPartyId = redis.call('GET', KEYS[2])
            if oldPartyId == partyId then
                redis.call('HDEL', KEYS[1], ARGV[1])
                redis.call('HDEL', KEYS[5], ARGV[2])
                return 'ALREADY_MEMBER'
            end
            if redis.call('GET', KEYS[3]) ~= ARGV[1] then
                redis.call('HDEL', KEYS[1], ARGV[1])
                redis.call('HDEL', KEYS[5], ARGV[2])
                return 'EXPIRED'
            end
            if redis.call('HLEN', KEYS[4]) >= tonumber(ARGV[3]) then return 'FULL' end
            if oldPartyId then
                local oldLeaderKey = ARGV[6] .. 'party:' .. oldPartyId .. ':leader'
                local oldMembersKey = ARGV[6] .. 'party:' .. oldPartyId .. ':members'
                redis.call('HDEL', oldMembersKey, ARGV[2])
                if redis.call('HLEN', oldMembersKey) == 0 then
                    redis.call('DEL', oldLeaderKey, oldMembersKey)
                elseif redis.call('GET', oldLeaderKey) == ARGV[2] then
                    local nextLeader = redis.call('HKEYS', oldMembersKey)[1]
                    redis.call('SET', oldLeaderKey, nextLeader, 'EX', ARGV[4])
                end
            end
            redis.call('HDEL', KEYS[1], ARGV[1])
            redis.call('HDEL', KEYS[5], ARGV[2])
            redis.call('SET', KEYS[2], partyId, 'EX', ARGV[4])
            redis.call('HSET', KEYS[4], ARGV[2], '1')
            redis.call('EXPIRE', KEYS[3], ARGV[4])
            redis.call('EXPIRE', KEYS[4], ARGV[4])
            return partyId
            """;
    private static final String DENY_PARTY_INVITE_SCRIPT = """
            redis.call('HDEL', KEYS[1], ARGV[1])
            redis.call('HDEL', KEYS[2], ARGV[2])
            return 'OK'
            """;
    private static final String LEAVE_PARTY_SCRIPT = """
            local partyId = redis.call('GET', KEYS[1])
            if not partyId then return 'NOT_MEMBER' end
            redis.call('DEL', KEYS[1])
            redis.call('HDEL', KEYS[3], ARGV[1])
            if redis.call('HLEN', KEYS[3]) == 0 then
                redis.call('DEL', KEYS[2], KEYS[3])
                return 'DISBANDED'
            end
            if redis.call('GET', KEYS[2]) == ARGV[1] then
                local nextLeader = redis.call('HKEYS', KEYS[3])[1]
                redis.call('SET', KEYS[2], nextLeader, 'EX', ARGV[2])
                return 'PROMOTED:' .. nextLeader
            end
            return 'LEFT'
            """;
    private static final String KICK_PARTY_SCRIPT = """
            if redis.call('GET', KEYS[1]) ~= ARGV[1] then return 'NOT_LEADER' end
            if ARGV[1] == ARGV[2] then return 'SELF' end
            if redis.call('HDEL', KEYS[2], ARGV[2]) == 0 then return 'NOT_MEMBER' end
            redis.call('DEL', KEYS[3])
            return 'OK'
            """;
    private static final String DISBAND_PARTY_SCRIPT = """
            if redis.call('GET', KEYS[1]) ~= ARGV[1] then return 'NOT_LEADER' end
            local members = redis.call('HKEYS', KEYS[2])
            for _, member in ipairs(members) do redis.call('DEL', ARGV[2] .. member) end
            redis.call('DEL', KEYS[1], KEYS[2])
            return 'OK'
            """;
    private static final String RECONCILE_PARTY_DISCONNECT_SCRIPT = """
            if redis.call('EXISTS', KEYS[1]) == 1 then
                redis.call('DEL', KEYS[2])
                return 'ONLINE'
            end
            local disconnectedAt = tonumber(redis.call('GET', KEYS[2]))
            if not disconnectedAt then return 'WAITING' end
            local partyId = redis.call('GET', KEYS[3])
            if not partyId then
                redis.call('DEL', KEYS[2])
                return 'NOT_MEMBER'
            end
            local leaderKey = ARGV[2] .. 'party:' .. partyId .. ':leader'
            local membersKey = ARGV[2] .. 'party:' .. partyId .. ':members'
            local members = redis.call('HKEYS', membersKey)
            if redis.call('HEXISTS', membersKey, ARGV[1]) == 0 then
                redis.call('DEL', KEYS[2], KEYS[3])
                return 'NOT_MEMBER'
            end
            local onlineMembers = {}
            for _, member in ipairs(members) do
                if member ~= ARGV[1]
                        and redis.call('EXISTS', ARGV[2] .. 'player:online:' .. member) == 1 then
                    table.insert(onlineMembers, member)
                end
            end
            if #onlineMembers == 0 then
                for _, member in ipairs(members) do
                    redis.call('DEL', ARGV[2] .. 'party:member:' .. member)
                    redis.call('DEL', ARGV[2] .. 'party:offline:' .. member)
                end
                redis.call('DEL', leaderKey, membersKey)
                return 'DISBANDED'
            end
            if disconnectedAt > tonumber(ARGV[3]) then return 'WAITING' end
            redis.call('HDEL', membersKey, ARGV[1])
            redis.call('DEL', KEYS[2], KEYS[3])
            redis.call('EXPIRE', membersKey, ARGV[4])
            if redis.call('GET', leaderKey) == ARGV[1] then
                local nextLeader = onlineMembers[1]
                redis.call('SET', leaderKey, nextLeader, 'EX', ARGV[4])
                return 'PROMOTED:' .. nextLeader
            end
            redis.call('EXPIRE', leaderKey, ARGV[4])
            return 'LEFT'
            """;
    private static final String CONSUME_AUTO_REPLAY_SCRIPT = """
            local value = redis.call('GET', KEYS[1])
            if not value or value == 'OFF' then return -1 end
            local remaining = tonumber(value)
            if not remaining or remaining <= 0 then return -2 end
            remaining = remaining - 1
            redis.call('SET', KEYS[1], tostring(remaining))
            return remaining
            """;

    // ── Connection settings ──────────────────────── ────────────────────────

    private final String host;
    private final int    port;
    private final String password; // null ou vide → pas d'authentification

    /** The Jedis client encapsulating the connection pool. Initialized by initialize(). */
    private volatile RedisClient client;
    private final AtomicBoolean closed = new AtomicBoolean();

    // ── Infrastructure Pub/Sub ─────────────────────────────────────────────────

    /**
     * Virtual thread executor used to isolate blocking subscribe() calls
     * without tying up the main thread or creating an unbounded native thread pool.
     */
    private final ExecutorService subscriberExecutor;
    private final RedisOptions options;

    /**
     * Register of all active message handlers, grouped by channel name.
     * <p>
     * Structure: channel → [handler1, handler2, …]
     * <p>
     * ConcurrentHashMap is used as the main thread (registration of handlers)
     * and subscribed background threads (message delivery) access it at the same time.
     */
    private final Map<String, List<Consumer<String>>> subscribers = new ConcurrentHashMap<>();
    private final Map<String, JedisPubSub> activeSubscriptions = new ConcurrentHashMap<>();
    private final Set<String> subscriptionRunners = ConcurrentHashMap.newKeySet();

    // ── Constructeur ───────────────────────────────────────────────────────────

    public RedisManager(String host, int port, String password) {
        this(host, port, password, RedisOptions.defaults());
    }

    /** Creates a Redis client with explicit validated pool limits. */
    public RedisManager(String host, int port, String password, RedisOptions options) {
        this.options = Objects.requireNonNull(options);
        if (host == null || host.isBlank()) throw new IllegalArgumentException("host est obligatoire");
        if (port < 1 || port > 65_535) throw new IllegalArgumentException("port doit être compris entre 1 et 65535");
        this.host     = host;
        this.port     = port;
        this.password = password;
        this.subscriberExecutor = Executors.newThreadPerTaskExecutor(
                Thread.ofVirtual().name("tropicube-redis-sub-", 0).factory());
    }

    // ── Initialisation ─────────────────────────────────────────────────────────

    /**
     * Builds the Jedis client with a connection pool and connects to Redis.
     * Must be called only once before any other method.
     */
    public synchronized void initialize() {
        if (closed.get()) throw new IllegalStateException("RedisManager est fermé");
        if (client != null) throw new IllegalStateException("RedisManager est déjà initialisé");
        // Build the per-connection configuration (timeouts and optional authentication)
        DefaultJedisClientConfig.Builder configBuilder = DefaultJedisClientConfig.builder()
                .connectionTimeoutMillis(options.connectTimeoutMillis()) // délai max pour établir une connexion TCP
                .socketTimeoutMillis(options.socketTimeoutMillis());    // délai max pour attendre une réponse

        if (password != null && !password.isEmpty()) {
            configBuilder.password(password);
        }

        JedisClientConfig clientConfig = configBuilder.build();

        // Pool configuration: pre-opens connections and reuses them to avoid the cost of creating each call
        ConnectionPoolConfig poolConfig = new ConnectionPoolConfig();
        poolConfig.setMaxTotal(options.maxTotal());       // limite stricte de connexions simultanées
        poolConfig.setMaxIdle(options.maxIdle());        // garde au maximum 10 connexions inactives ouvertes
        poolConfig.setMinIdle(options.minIdle());         // garde toujours au minimum 2 connexions prêtes
        poolConfig.setMaxWait(java.time.Duration.ofMillis(options.borrowTimeoutMillis()));
        poolConfig.setTestOnBorrow(true); // vérifie la connexion avant de la prêter (ping)

        RedisClient candidate = RedisClient.builder()
                .hostAndPort(host, port)
                .clientConfig(clientConfig)
                .poolConfig(poolConfig)
                .build();

        // RedisClient is lazy: a PING actually forces the connection and
        // causes startup to fail immediately if Redis is unavailable.
        try {
            String response = candidate.ping();
            if (!"PONG".equalsIgnoreCase(response)) {
                throw new IllegalStateException("Réponse Redis inattendue: " + response);
            }
            this.client = candidate;
        } catch (RuntimeException e) {
            candidate.close();
            throw new IllegalStateException("Impossible de se connecter à Redis " + host + ":" + port, e);
        }
    }

    private RedisClient redis() {
        RedisClient current = client;
        if (current == null) {
            throw new IllegalStateException(closed.get() ? "RedisManager est fermé" : "RedisManager n'est pas initialisé");
        }
        return current;
    }

    // ===== INSTANCES =====

    /**
     * Persists a ServerInstance in Redis under three structures:
     * - tropicube:instance:<id> → complete JSON data (TTL 24h)
     * - tropicube:instances:active → set of all active instance IDs
     * - tropicube:instances:type:<type> → set of IDs grouped by server type
     * <p>
     * Both sets allow efficient searches like "give me all active LOBBYs"
     * without having to go through all the keys.
     */
    public void saveInstance(ServerInstance instance) {
        Objects.requireNonNull(instance, "instance");
        if (instance.getInstanceId() == null || instance.getInstanceId().isBlank()) {
            throw new IllegalArgumentException("instance.instanceId est obligatoire");
        }
        if (instance.getServerType() == null || instance.getServerType().isBlank()) {
            throw new IllegalArgumentException("instance.serverType est obligatoire");
        }
        RedisClient redis = redis();
        String key = KEY_PREFIX + "instance:" + instance.getInstanceId();
        redis.eval(SAVE_INSTANCE_SCRIPT,
                List.of(key, KEY_PREFIX + "instances:active", KEY_PREFIX + "instances:type:" + instance.getServerType()),
                List.of(instance.toJson(), instance.getInstanceId(), "86400"));
    }

    /**
     * Updates an existing snapshot with compare-and-set. The mutation may run again after a
     * concurrent write. Returning false from the mutation declines an invalid transition.
     */
    public boolean updateExistingInstance(String instanceId, java.util.function.Predicate<ServerInstance> mutation) {
        requireText(instanceId, "instanceId");
        String key = KEY_PREFIX + "instance:" + instanceId;
        RedisClient redis = redis();
        for (int attempt = 0; attempt < 8; attempt++) {
            String current = redis.get(key);
            if (current == null) return false;
            ServerInstance instance = ServerInstance.fromJson(current);
            if (!mutation.test(instance)) return false;
            if (Long.valueOf(1).equals(redis.eval(UPDATE_INSTANCE_SCRIPT, List.of(key),
                    List.of(current, instance.toJson())))) return true;
        }
        throw new IllegalStateException("Concurrent instance updates did not settle: " + instanceId);
    }

    /** Updates a Paper game status without reviving or replacing a terminal instance. */
    public boolean updateGameStatus(String instanceId, ServerInstance.Status next) {
        return updateExistingInstance(instanceId, instance -> {
            if (!instance.getStatus().allowsGameStatus(next)) return false;
            instance.setStatus(next);
            return true;
        });
    }

    /** Requests player return immediately and grants teardown only after the result is durable. */
    public void requestGameReturn(String instanceId, boolean persisted) {
        requireText(instanceId, "instanceId");
        redis().eval(GAME_RETURN_SCRIPT,
                List.of(KEY_PREFIX + "instance:" + instanceId, KEY_PREFIX + "game:return:" + instanceId),
                List.of(persisted ? "READY" : "PENDING"));
    }

    /** Returns the current handoff of a game, if its backend requested a return to the lobby. */
    public String getGameReturn(String instanceId) {
        return get("game:return:" + instanceId);
    }

    /**
     * Deletes a stopped instance of the three Redis structures.
     * serverType is required because the instance data may already have been deleted.
     */
    public void removeInstance(String instanceId, String serverType) {
        requireText(instanceId, "instanceId");
        requireText(serverType, "serverType");
        RedisClient redis = redis();
        redis.eval(REMOVE_INSTANCE_SCRIPT,
                List.of(KEY_PREFIX + "instance:" + instanceId, KEY_PREFIX + "instances:active",
                        KEY_PREFIX + "instances:type:" + serverType,
                        KEY_PREFIX + "sw:game-started:" + instanceId,
                        KEY_PREFIX + "sw:next-game:" + instanceId,
                        KEY_PREFIX + "game:return:" + instanceId),
                List.of(instanceId));
    }

    /**
     * Purge the instance and any known Redis references that could make it visible after deletion.
     * <p>
     * The removal of the main register and direct markers is atomic. Historical inverse indexes
     * not existing, the player/host references are scanned with {@code SCAN} then deleted so
     * idempotent; a new concurrent entry therefore remains visible instead of being deleted by mistake.
     *
     * @return number of secondary references deleted
     */
    public int purgeInstance(String instanceId, String serverType, String serverName) {
        requireText(instanceId, "instanceId");
        requireText(serverType, "serverType");
        requireText(serverName, "serverName");
        removeInstance(instanceId, serverType);

        RedisClient redis = redis();
        int removedReferences = 0;
        for (String pattern : INSTANCE_REFERENCE_PATTERNS) {
            String cursor = "0";
            ScanParams params = new ScanParams().match(KEY_PREFIX + pattern).count(100);
            do {
                var result = redis.scan(cursor, params);
                cursor = result.getCursor();
                for (String key : result.getResult()) {
                    String value = redis.get(key);
                    if (isInstanceReference(key, value, instanceId, serverName)) {
                        Object removed = redis.eval(
                                DELETE_IF_VALUE_MATCHES_SCRIPT, List.of(key), List.of(value));
                        removedReferences += ((Number) removed).intValue();
                    }
                }
            } while (!"0".equals(cursor));
        }
        return removedReferences;
    }

    static boolean isInstanceReference(String key, String value, String instanceId, String serverName) {
        if (key == null || value == null) return false;
        if (key.startsWith(KEY_PREFIX + "sw:next-game:")) return value.equals(serverName);
        if (key.startsWith(KEY_PREFIX + "post-game:")) return value.startsWith(serverName + "|");
        return value.equals(instanceId);
    }

    /**
     * Retrieves and deserializes an instance by its ID.
     * Returns null if the key does not exist or has expired.
     */
    public ServerInstance getInstance(String instanceId) {
        requireText(instanceId, "instanceId");
        String data = redis().get(KEY_PREFIX + "instance:" + instanceId);
        return data != null ? ServerInstance.fromJson(data) : null;
    }

    /**
     * Returns all currently active instances.
     * Reads the "active" set to get the IDs, then retrieves each instance individually.
     * Note: a race condition is possible between reading the set and retrieving the data
     * (an instance could be deleted in between), hence the null check.
     */
    public List<ServerInstance> getAllInstances() {
        List<ServerInstance> instances = new ArrayList<>();
        RedisClient redis = redis();
        Set<String> ids = redis.smembers(KEY_PREFIX + "instances:active");
        for (String id : ids) {
            String data = redis.get(KEY_PREFIX + "instance:" + id);
            if (data == null) {
                redis.srem(KEY_PREFIX + "instances:active", id);
                continue;
            }
            try {
                instances.add(ServerInstance.fromJson(data));
            } catch (RuntimeException e) {
                redis.del(KEY_PREFIX + "instance:" + id);
                redis.srem(KEY_PREFIX + "instances:active", id);
                LOGGER.log(System.Logger.Level.WARNING, "Instance Redis invalide supprimée : " + id, e);
            }
        }
        return instances;
    }

    // ===== PLAYERS =====

    /** Records which instance a player is on. TTL: 1 hour (automatically cleans when disconnected). */
    public void setPlayerServer(String playerUuid, String instanceId) {
        requireText(playerUuid, "playerUuid");
        requireText(instanceId, "instanceId");
        redis().set(KEY_PREFIX + "player:server:" + playerUuid, instanceId, SetParams.setParams().ex(3600L));
    }

    /** Returns the ID of the instance the player is on, or null if the player is not connected. */
    public String getPlayerServer(String playerUuid) {
        requireText(playerUuid, "playerUuid");
        return redis().get(KEY_PREFIX + "player:server:" + playerUuid);
    }

    /** Deletes the player's location (called at logout). */
    public void removePlayerServer(String playerUuid) {
        requireText(playerUuid, "playerUuid");
        redis().del(KEY_PREFIX + "player:server:" + playerUuid);
    }

    /** Saves the player's preferred language. TTL: 24h. */
    public void setPlayerLanguage(String playerUuid, String lang) {
        requireText(playerUuid, "playerUuid");
        requireText(lang, "lang");
        redis().set(KEY_PREFIX + "player:lang:" + playerUuid, lang, SetParams.setParams().ex(86400L));
    }

    /** Returns the player's preferred language, or null if not set. */
    public String getPlayerLanguage(String playerUuid) {
        requireText(playerUuid, "playerUuid");
        return redis().get(KEY_PREFIX + "player:lang:" + playerUuid);
    }

    /** Caches the player's MiniMessage-formatted grade for proxy-side language placeholders. TTL: 24h. */
    public void setPlayerGradeDisplay(String playerUuid, String gradeDisplay) {
        requireText(playerUuid, "playerUuid");
        requireText(gradeDisplay, "gradeDisplay");
        redis().set(KEY_PREFIX + "player:grade-display:" + playerUuid, gradeDisplay,
                SetParams.setParams().ex(86400L));
    }

    /** Returns the player's MiniMessage-formatted grade, or null when it has not been cached yet. */
    public String getPlayerGradeDisplay(String playerUuid) {
        requireText(playerUuid, "playerUuid");
        return redis().get(KEY_PREFIX + "player:grade-display:" + playerUuid);
    }

    /** Removes player language from Redis (called at logout).*/
    public void removePlayerLanguage(String playerUuid) {
        requireText(playerUuid, "playerUuid");
        redis().del(KEY_PREFIX + "player:lang:" + playerUuid);
    }

    // ===== PARTIES =====

    /** Creates a party for the player if necessary and returns its identifier. */
    public String createOrGetParty(UUID leaderId) {
        Objects.requireNonNull(leaderId, "leaderId");
        String generatedId = UUID.randomUUID().toString();
        Object result = redis().eval(CREATE_PARTY_SCRIPT,
                List.of(partyMemberKey(leaderId), partyLeaderKey(generatedId), partyMembersKey(generatedId)),
                List.of(generatedId, leaderId.toString(), Integer.toString(PARTY_TTL_SECONDS)));
        return String.valueOf(result);
    }

    /** Creates or refreshes an invitation after validating leader and party capacity. */
    public String inviteToParty(UUID leaderId, UUID targetId, int maxSize, int ttlSeconds) {
        Objects.requireNonNull(leaderId, "leaderId");
        Objects.requireNonNull(targetId, "targetId");
        if (maxSize < 2) throw new IllegalArgumentException("maxSize doit être au moins égal à 2");
        if (ttlSeconds <= 0) throw new IllegalArgumentException("ttlSeconds doit être positif");
        String partyId = createOrGetParty(leaderId);
        Object result = redis().eval(INVITE_PARTY_SCRIPT,
                List.of(partyLeaderKey(partyId), partyMemberKey(targetId), partyMembersKey(partyId),
                        partyInvitesKey(targetId), partySentInvitesKey(leaderId)),
                List.of(leaderId.toString(), targetId.toString(), Integer.toString(maxSize),
                        Integer.toString(ttlSeconds), partyId));
        return String.valueOf(result);
    }

    /** Accepts the invitation sent by the named leader. The returned value is a result code or party id. */
    public String acceptPartyInvite(UUID targetId, UUID leaderId, int maxSize) {
        Objects.requireNonNull(targetId, "targetId");
        Objects.requireNonNull(leaderId, "leaderId");
        String partyId = getPartyId(leaderId);
        if (partyId == null) {
            denyPartyInvite(targetId, leaderId);
            return "EXPIRED";
        }
        Object result = redis().eval(ACCEPT_PARTY_SCRIPT,
                List.of(partyInvitesKey(targetId), partyMemberKey(targetId), partyLeaderKey(partyId),
                        partyMembersKey(partyId), partySentInvitesKey(leaderId)),
                List.of(leaderId.toString(), targetId.toString(), Integer.toString(maxSize),
                        Integer.toString(PARTY_TTL_SECONDS), partyId, KEY_PREFIX));
        return String.valueOf(result);
    }

    public void denyPartyInvite(UUID targetId, UUID leaderId) {
        Objects.requireNonNull(targetId, "targetId");
        Objects.requireNonNull(leaderId, "leaderId");
        redis().eval(DENY_PARTY_INVITE_SCRIPT,
                List.of(partyInvitesKey(targetId), partySentInvitesKey(leaderId)),
                List.of(leaderId.toString(), targetId.toString()));
    }

    public Map<UUID, String> getPartyInvites(UUID targetId) {
        Objects.requireNonNull(targetId, "targetId");
        Map<UUID, String> result = new LinkedHashMap<>();
        redis().hgetAll(partyInvitesKey(targetId)).forEach((leader, party) -> {
            try { result.put(UUID.fromString(leader), party); } catch (IllegalArgumentException ignored) { }
        });
        return Map.copyOf(result);
    }

    /** Returns invitations sent by one party leader, indexed by target player. */
    public Map<UUID, String> getSentPartyInvites(UUID leaderId) {
        Objects.requireNonNull(leaderId, "leaderId");
        Map<UUID, String> result = new LinkedHashMap<>();
        redis().hgetAll(partySentInvitesKey(leaderId)).forEach((target, party) -> {
            try { result.put(UUID.fromString(target), party); } catch (IllegalArgumentException ignored) { }
        });
        return Map.copyOf(result);
    }

    public String getPartyId(UUID playerId) {
        Objects.requireNonNull(playerId, "playerId");
        return redis().get(partyMemberKey(playerId));
    }

    public PartySnapshot getParty(UUID playerId) {
        String partyId = getPartyId(playerId);
        if (partyId == null) return null;
        String leader = redis().get(partyLeaderKey(partyId));
        Map<String, String> rawMembers = redis().hgetAll(partyMembersKey(partyId));
        if (leader == null || rawMembers.isEmpty()) {
            redis().del(partyMemberKey(playerId));
            return null;
        }
        try {
            List<PartyMember> members = rawMembers.entrySet().stream()
                    .map(entry -> new PartyMember(UUID.fromString(entry.getKey()), "1".equals(entry.getValue())))
                    .toList();
            return new PartySnapshot(partyId, UUID.fromString(leader), members);
        } catch (IllegalArgumentException exception) {
            LOGGER.log(System.Logger.Level.WARNING, "Party Redis invalide : " + partyId, exception);
            return null;
        }
    }

    public boolean setPartyFollow(UUID playerId, boolean enabled) {
        PartySnapshot party = getParty(playerId);
        if (party == null) return false;
        redis().hset(partyMembersKey(party.partyId()), playerId.toString(), enabled ? "1" : "0");
        redis().expire(partyMembersKey(party.partyId()), PARTY_TTL_SECONDS);
        return true;
    }

    public String leaveParty(UUID playerId) {
        PartySnapshot party = getParty(playerId);
        if (party == null) return "NOT_MEMBER";
        Object result = redis().eval(LEAVE_PARTY_SCRIPT,
                List.of(partyMemberKey(playerId), partyLeaderKey(party.partyId()), partyMembersKey(party.partyId())),
                List.of(playerId.toString(), Integer.toString(PARTY_TTL_SECONDS)));
        return String.valueOf(result);
    }

    public String kickPartyMember(UUID leaderId, UUID targetId) {
        PartySnapshot party = getParty(leaderId);
        if (party == null) return "NOT_MEMBER";
        Object result = redis().eval(KICK_PARTY_SCRIPT,
                List.of(partyLeaderKey(party.partyId()), partyMembersKey(party.partyId()), partyMemberKey(targetId)),
                List.of(leaderId.toString(), targetId.toString()));
        return String.valueOf(result);
    }

    public boolean promotePartyMember(UUID leaderId, UUID targetId) {
        PartySnapshot party = getParty(leaderId);
        if (party == null || !party.isLeader(leaderId)
                || party.members().stream().noneMatch(member -> member.playerId().equals(targetId))) return false;
        redis().set(partyLeaderKey(party.partyId()), targetId.toString(), SetParams.setParams().ex(PARTY_TTL_SECONDS));
        return true;
    }

    public boolean disbandParty(UUID leaderId) {
        PartySnapshot party = getParty(leaderId);
        if (party == null) return false;
        Object result = redis().eval(DISBAND_PARTY_SCRIPT,
                List.of(partyLeaderKey(party.partyId()), partyMembersKey(party.partyId())),
                List.of(leaderId.toString(), KEY_PREFIX + "party:member:"));
        return "OK".equals(String.valueOf(result));
    }

    /** Persists the disconnect instant so reconciliation survives a proxy restart. */
    public void markPartyMemberDisconnected(UUID playerId, long disconnectedAtEpochSecond) {
        Objects.requireNonNull(playerId, "playerId");
        if (disconnectedAtEpochSecond < 0) throw new IllegalArgumentException("Instant de déconnexion invalide");
        redis().set(partyOfflineKey(playerId), Long.toString(disconnectedAtEpochSecond),
                SetParams.setParams().ex(PARTY_TTL_SECONDS));
    }

    /** Clears a pending party departure when the player reconnects during the grace period. */
    public void clearPartyMemberDisconnected(UUID playerId) {
        Objects.requireNonNull(playerId, "playerId");
        redis().del(partyOfflineKey(playerId));
    }

    /**
     * Atomically removes an offline member whose grace period elapsed. The script rechecks
     * presence, transfers leadership only to an online member and disbands an entirely offline party.
     */
    public PartyDisconnectResult reconcilePartyMemberDisconnect(UUID playerId, long cutoffEpochSecond) {
        Objects.requireNonNull(playerId, "playerId");
        Object result = redis().eval(RECONCILE_PARTY_DISCONNECT_SCRIPT,
                List.of(KEY_PREFIX + "player:online:" + playerId, partyOfflineKey(playerId), partyMemberKey(playerId)),
                List.of(playerId.toString(), KEY_PREFIX, Long.toString(cutoffEpochSecond),
                        Integer.toString(PARTY_TTL_SECONDS)));
        return parsePartyDisconnectResult(String.valueOf(result));
    }

    /** Returns disconnect markers old enough to reconcile, using bounded Redis SCAN batches. */
    public List<UUID> getExpiredPartyDisconnects(long cutoffEpochSecond) {
        List<UUID> result = new ArrayList<>();
        String cursor = "0";
        ScanParams params = new ScanParams().match(KEY_PREFIX + "party:offline:*").count(100);
        do {
            var scan = redis().scan(cursor, params);
            cursor = scan.getCursor();
            for (String key : scan.getResult()) {
                String rawTimestamp = redis().get(key);
                try {
                    if (rawTimestamp != null && Long.parseLong(rawTimestamp) <= cutoffEpochSecond) {
                        result.add(UUID.fromString(key.substring((KEY_PREFIX + "party:offline:").length())));
                    }
                } catch (IllegalArgumentException ignored) {
                    redis().del(key);
                }
            }
        } while (!"0".equals(cursor));
        return List.copyOf(result);
    }

    static PartyDisconnectResult parsePartyDisconnectResult(String rawResult) {
        return switch (rawResult) {
            case "ONLINE", "WAITING", "NOT_MEMBER" ->
                    new PartyDisconnectResult(PartyDisconnectResult.Status.UNCHANGED, null);
            case "LEFT" -> new PartyDisconnectResult(PartyDisconnectResult.Status.REMOVED, null);
            case "DISBANDED" -> new PartyDisconnectResult(PartyDisconnectResult.Status.DISBANDED, null);
            default -> {
                if (!rawResult.startsWith("PROMOTED:")) {
                    throw new IllegalStateException("Résultat de réconciliation party inconnu : " + rawResult);
                }
                yield new PartyDisconnectResult(PartyDisconnectResult.Status.PROMOTED,
                        UUID.fromString(rawResult.substring("PROMOTED:".length())));
            }
        };
    }

    private static String partyMemberKey(UUID playerId) { return KEY_PREFIX + "party:member:" + playerId; }
    private static String partyLeaderKey(String partyId) { return KEY_PREFIX + "party:" + partyId + ":leader"; }
    private static String partyMembersKey(String partyId) { return KEY_PREFIX + "party:" + partyId + ":members"; }
    static String partyInvitesKey(UUID playerId) { return KEY_PREFIX + "party:invites:" + playerId; }
    static String partySentInvitesKey(UUID leaderId) { return KEY_PREFIX + "party:invites:sent:" + leaderId; }
    private static String partyOfflineKey(UUID playerId) { return KEY_PREFIX + "party:offline:" + playerId; }

    // ===== PLAYER SETTINGS =====

    /** Returns {@code -1} when automatic replay is disabled, otherwise the remaining game count. */
    public int getAutoReplayRemaining(UUID playerId) {
        Objects.requireNonNull(playerId, "playerId");
        String value = redis().get(autoReplayKey(playerId));
        if (value == null || value.equals("OFF")) return -1;
        try { return Math.max(0, Integer.parseInt(value)); }
        catch (NumberFormatException ignored) { return -1; }
    }

    /** Enables a fresh replay batch or explicitly disables the setting. */
    public void setAutoReplay(UUID playerId, boolean enabled, int batchSize) {
        Objects.requireNonNull(playerId, "playerId");
        if (batchSize < 1) throw new IllegalArgumentException("batchSize doit être positif");
        redis().set(autoReplayKey(playerId), enabled ? Integer.toString(batchSize) : "OFF");
    }

    /** Atomically consumes one replay ({@code -1}: disabled, {@code -2}: confirmation required). */
    public int consumeAutoReplay(UUID playerId) {
        Objects.requireNonNull(playerId, "playerId");
        return ((Number) redis().eval(CONSUME_AUTO_REPLAY_SCRIPT,
                List.of(autoReplayKey(playerId)), List.of())).intValue();
    }

    private static String autoReplayKey(UUID playerId) { return KEY_PREFIX + "settings:auto-replay:" + playerId; }

    // ===== PUB/SUB =====

    /**
     * Publishes a server event to the dedicated channel.
     * The message is formatted as "TYPE:payload" (ex: "STARTED:abc123").
     */
    public void publishServerEvent(String eventType, String payload) {
        requireText(eventType, "eventType");
        Objects.requireNonNull(payload, "payload");
        publish(CHANNEL_SERVERS, eventType + ":" + payload);
    }

    /**
     * Publish a player event on the dedicated channel.
     * The message is formatted as "TYPE:payload" (ex: "JOIN:player-uuid").
     */
    public void publishPlayerEvent(String eventType, String payload) {
        requireText(eventType, "eventType");
        Objects.requireNonNull(payload, "payload");
        publish(CHANNEL_PLAYERS, eventType + ":" + payload);
    }

    /**
     * Sends a command to a specific target server.
     * The message is formatted as "targetserver:command".
     */
    public void publishCommand(String targetServer, String command) {
        requireText(targetServer, "targetServer");
        requireText(command, "command");
        publish(CHANNEL_COMMANDS, targetServer + ":" + command);
    }

    /** Common internal method of sending: Publishes a raw message to a Redis channel. */
    private void publish(String channel, String message) {
        requireText(channel, "channel");
        Objects.requireNonNull(message, "message");
        redis().publish(channel, message);
    }

    /**
     * Subscribes a handler to a Redis channel.
     * <p>
     * Deux choses se passent :
     * 1. The handler is saved in the “subscribers” map under the channel name,
     * alongside any already existing handlers for this same channel.
     * 2. At the first handler of the channel, a dedicated thread is launched to listen to Redis,
     * because client.subscribe() is blocking (it never returns control).
     * When a message arrives, onMessage() distributes the message to all registered handlers.
     * <p>
     * Additional handlers reuse the same subscription to avoid
     * livraisons en double.
     */
    public void subscribe(String channel, Consumer<String> handler) {
        requireText(channel, "channel");
        Objects.requireNonNull(handler, "handler");
        redis();
        // Adds the handler to the existing list, or creates a new list if the channel is new
        subscribers.computeIfAbsent(channel, _ -> new CopyOnWriteArrayList<>()).add(handler);

        // A single runner per channel maintains the subscription and recreates it after an outage.
        if (subscriptionRunners.add(channel)) {
            subscriberExecutor.submit(() -> runSubscriptionLoop(channel));
        }
    }

    private void runSubscriptionLoop(String channel) {
        long retryDelayMillis = 1_000;
        try {
            while (!closed.get() && subscribers.containsKey(channel)) {
                JedisPubSub subscription = new JedisPubSub() {
                    @Override
                    public void onMessage(String receivedChannel, String message) {
                        List<Consumer<String>> handlers = subscribers.get(receivedChannel);
                        if (handlers == null) return;
                        handlers.forEach(h -> {
                            try {
                                h.accept(message);
                            } catch (RuntimeException e) {
                                LOGGER.log(System.Logger.Level.WARNING,
                                        "Un handler Redis a échoué sur le canal " + receivedChannel, e);
                            }
                        });
                    }
                };
                activeSubscriptions.put(channel, subscription);
                try {
                    redis().subscribe(subscription, channel);
                    retryDelayMillis = 1_000;
                } catch (RuntimeException e) {
                    if (!closed.get() && subscribers.containsKey(channel)) {
                        LOGGER.log(System.Logger.Level.WARNING,
                                "Abonnement Redis interrompu sur le canal " + channel
                                        + "; nouvelle tentative dans " + retryDelayMillis + " ms", e);
                    }
                } finally {
                    activeSubscriptions.remove(channel, subscription);
                }

                if (closed.get() || !subscribers.containsKey(channel)) break;
                try {
                    Thread.sleep(retryDelayMillis);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
                retryDelayMillis = Math.min(retryDelayMillis * 2, 30_000);
            }
        } finally {
            subscriptionRunners.remove(channel);
            // Covers the run where a handler is added during runner exit.
            if (!closed.get() && subscribers.containsKey(channel) && subscriptionRunners.add(channel)) {
                subscriberExecutor.submit(() -> runSubscriptionLoop(channel));
            }
        }
    }

    /** Removes a local handler and closes the Redis subscription when it is no longer used. */
    public void unsubscribe(String channel, Consumer<String> handler) {
        requireText(channel, "channel");
        Objects.requireNonNull(handler, "handler");
        List<Consumer<String>> handlers = subscribers.get(channel);
        if (handlers == null) return;
        handlers.remove(handler);
        if (handlers.isEmpty() && subscribers.remove(channel, handlers)) {
            JedisPubSub subscription = activeSubscriptions.remove(channel);
            if (subscription != null) subscription.unsubscribe();
        }
    }

    /** Shortcut to subscribe to player events (tropicube:players channel). */
    public void subscribeToPlayerEvents(Consumer<String> handler) {
        subscribe(CHANNEL_PLAYERS, handler);
    }

    /** Removes a handler previously registered through {@link #subscribeToPlayerEvents(Consumer)}. */
    public void unsubscribeFromPlayerEvents(Consumer<String> handler) {
        unsubscribe(CHANNEL_PLAYERS, handler);
    }

    /** Shortcut to subscribe to remote commands (tropicube:commands channel). */
    public void subscribeToCommands(Consumer<String> handler) {
        subscribe(CHANNEL_COMMANDS, handler);
    }

    // ===== TEMPLATES =====

    /** Saves the list of server templates in JSON format. TTL: 24h. */
    public void saveTemplatesJson(String json) {
        Objects.requireNonNull(json, "json");
        redis().set(KEY_PREFIX + "templates", json, SetParams.setParams().ex(86400L));
    }

    /** Retrieves the list of server templates in JSON format, or null if absent. */
    public String getTemplatesJson() {
        return redis().get(KEY_PREFIX + "templates");
    }

    // ===== GENERIC KEY-VALUE =====

    /** Stores an arbitrary value under a prefixed key, with a TTL in seconds. */
    public void set(String key, String value, int ttlSeconds) {
        requireText(key, "key");
        Objects.requireNonNull(value, "value");
        if (ttlSeconds <= 0) throw new IllegalArgumentException("ttlSeconds doit être strictement positif");
        redis().set(KEY_PREFIX + key, value, SetParams.setParams().ex(ttlSeconds));
    }

    /** Stores a short-lived prefixed value only when no value already exists. */
    public boolean setIfAbsent(String key, String value, int ttlSeconds) {
        requireText(key, "key");
        Objects.requireNonNull(value, "value");
        if (ttlSeconds <= 0) throw new IllegalArgumentException("ttlSeconds doit être strictement positif");
        return "OK".equals(redis().set(KEY_PREFIX + key, value, SetParams.setParams().nx().ex(ttlSeconds)));
    }

    /** Stores an arbitrary prefixed value without expiry; use only for durable coordination state. */
    public void setPersistent(String key, String value) {
        requireText(key, "key");
        Objects.requireNonNull(value, "value");
        redis().set(KEY_PREFIX + key, value);
    }

    /** Atomically prepends a value, caps the list and refreshes its expiry. */
    public void prependCapped(String key, String value, int maximumSize, int ttlSeconds) {
        requireText(key, "key");
        Objects.requireNonNull(value, "value");
        if (maximumSize <= 0 || ttlSeconds <= 0) throw new IllegalArgumentException(
                "maximumSize et ttlSeconds doivent être strictement positifs");
        redis().eval("redis.call('LPUSH', KEYS[1], ARGV[1]); "
                        + "redis.call('LTRIM', KEYS[1], 0, tonumber(ARGV[2]) - 1); "
                        + "redis.call('EXPIRE', KEYS[1], ARGV[3]); return 1",
                List.of(KEY_PREFIX + key), List.of(value, Integer.toString(maximumSize), Integer.toString(ttlSeconds)));
    }

    /** Reads at most {@code maximumSize} most-recent values from a prefixed list. */
    public List<String> recentList(String key, int maximumSize) {
        requireText(key, "key");
        if (maximumSize <= 0) throw new IllegalArgumentException("maximumSize doit être strictement positif");
        return List.copyOf(redis().lrange(KEY_PREFIX + key, 0, maximumSize - 1L));
    }

    /**
     * Creates a reservation only if neither it nor the blocking key
     * do not exist. Control and write form a single Redis operation.
     */
    public boolean reserveUnlessBlocked(String reservationKey, String blockingKey,
                                        String value, int ttlSeconds) {
        requireText(reservationKey, "reservationKey");
        requireText(blockingKey, "blockingKey");
        Objects.requireNonNull(value, "value");
        if (ttlSeconds <= 0) throw new IllegalArgumentException("ttlSeconds doit être strictement positif");
        Object result = redis().eval(RESERVE_UNLESS_BLOCKED_SCRIPT,
                List.of(KEY_PREFIX + reservationKey, KEY_PREFIX + blockingKey),
                List.of(value, Integer.toString(ttlSeconds)));
        return result instanceof Number number && number.longValue() == 1L;
    }

    /** Retrieves a value by its prefixed key. Returns null if the key does not exist or has expired. */
    public String get(String key) {
        requireText(key, "key");
        return redis().get(KEY_PREFIX + key);
    }

    /** Removes a prefixed key from Redis. */
    /** Deletes a value only when it is still owned by the caller. */
    public boolean deleteIfValueMatches(String key, String value) {
        return Long.valueOf(1).equals(redis().eval(DELETE_IF_VALUE_MATCHES_SCRIPT,
                List.of(KEY_PREFIX + key), List.of(value)));
    }

    public void delete(String key) {
        requireText(key, "key");
        redis().del(KEY_PREFIX + key);
    }

    /** Checks if a prefixed key exists in Redis. */
    public boolean exists(String key) {
        requireText(key, "key");
        return redis().exists(KEY_PREFIX + key);
    }

    /**
     * Closes the manager cleanly:
     * 1. Immediately stops all Pub/Sub listening threads
     * 2. Close the Redis client and release the connection pool
     */
    public synchronized void close() {
        if (!closed.compareAndSet(false, true)) return;
        activeSubscriptions.values().forEach(subscription -> {
            try {
                subscription.unsubscribe();
            } catch (RuntimeException ignored) {
                // The connection may already be closed.
            }
        });
        activeSubscriptions.clear();
        subscriptionRunners.clear();
        subscribers.clear();
        subscriberExecutor.shutdownNow();
        RedisClient current = client;
        client = null;
        if (current != null) current.close();
    }

    private static void requireText(String value, String field) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(field + " est obligatoire");
    }
}
