package fr.tropicube.lobby.managers;

import fr.tropicube.core.util.BackendIo;
import fr.tropicube.docker.model.PartyMember;
import fr.tropicube.docker.model.PartySnapshot;
import fr.tropicube.lobby.TropicubeLobby;
import fr.tropicube.lobby.utils.LangHelper;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/** Voluntary lobby activity using shared progress for local members of a party. */
public final class PartyBeaconHunt implements Listener, AutoCloseable {
    private static final String[] ARROWS = {"↑", "↗", "→", "↘", "↓", "↙", "←", "↖"};
    private final TropicubeLobby plugin;
    private final BackendIo io;
    private final Settings settings;
    private final BukkitTask ticker;
    private final Map<String, Hunt> hunts = new HashMap<>();
    private final Map<UUID, Hunt> participants = new HashMap<>();
    private final Set<UUID> pending = new HashSet<>();

    public PartyBeaconHunt(TropicubeLobby plugin) {
        this.plugin = plugin;
        this.settings = Settings.load(plugin.getConfig());
        this.io = new BackendIo(plugin);
        this.ticker = enabled() ? Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 10, 10) : null;
    }

    public boolean enabled() { return settings.enabled(); }

    public boolean isActive(UUID player) { return participants.containsKey(player); }

    public void act(Player player, boolean leaving) {
        UUID id = player.getUniqueId();
        Hunt active = participants.get(id);
        if (leaving) {
            if (active != null) {
                leave(id, active);
                tell(player, "lobby.hunt-left");
            }
            player.closeInventory();
            return;
        }
        if (active != null || !enabled() || !pending.add(id)) return;
        var view = player.getOpenInventory().getTopInventory();
        tell(player, "lobby.hunt-checking");
        lookup(id, (party, failure) -> {
            pending.remove(id);
            if (Bukkit.getPlayer(id) != player || player.getOpenInventory().getTopInventory() != view) return;
            if (failure != null) {
                tell(player, "general.operation-failed");
                return;
            }
            if (party == null || !party.isLeader(id)) {
                tell(player, "lobby.hunt-leader-only");
                return;
            }
            start(player, party);
        });
    }

    private void start(Player leader, PartySnapshot party) {
        if (hunts.containsKey(party.partyId())) {
            tell(leader, "lobby.hunt-already-running");
            return;
        }
        Set<UUID> members = party.members().stream().map(PartyMember::playerId)
                .filter(id -> !participants.containsKey(id))
                .filter(id -> {
                    Player player = Bukkit.getPlayer(id);
                    return player != null && inLobbyWorld(player);
                }).collect(Collectors.toCollection(HashSet::new));
        if (!members.contains(leader.getUniqueId()) || members.size() < 2) {
            tell(leader, "lobby.hunt-need-party");
            return;
        }
        Hunt hunt = new Hunt(party.partyId(), members, new ArrayList<>(settings.beacons()),
                System.nanoTime() + TimeUnit.SECONDS.toNanos(settings.durationSeconds()));
        hunts.put(party.partyId(), hunt);
        members.forEach(id -> participants.put(id, hunt));
        notify(hunt, "lobby.hunt-started", settings.beacons().size());
        leader.closeInventory();
    }

    private void tick() {
        long now = System.nanoTime();
        for (Hunt hunt : List.copyOf(hunts.values())) {
            for (UUID id : List.copyOf(hunt.members)) {
                Player player = Bukkit.getPlayer(id);
                if (player == null || !inLobbyWorld(player)) leave(id, hunt);
            }
            if (hunts.get(hunt.partyId) != hunt) continue;
            if (now >= hunt.deadline) {
                finish(hunt, "lobby.hunt-expired");
                continue;
            }
            if (now >= hunt.nextMembershipCheck) revalidate(hunt, now);
            for (UUID id : hunt.members) {
                Player player = Bukkit.getPlayer(id);
                if (player != null && updatePlayer(hunt, player)) break;
            }
        }
    }

    private boolean updatePlayer(Hunt hunt, Player player) {
        Location position = player.getLocation();
        Beacon nearest = hunt.remaining.stream().min(java.util.Comparator.comparingDouble(beacon ->
                distanceSquared(position.getX(), position.getZ(), beacon))).orElseThrow();
        double distance = Math.sqrt(distanceSquared(position.getX(), position.getZ(), nearest));
        if (distance <= settings.radius()) {
            hunt.remaining.remove(nearest);
            if (hunt.remaining.isEmpty()) {
                finish(hunt, "lobby.hunt-complete");
                return true;
            }
            notify(hunt, "lobby.hunt-found", settings.beacons().size() - hunt.remaining.size(), settings.beacons().size());
            return false;
        }
        if (distance <= 48) {
            player.spawnParticle(Particle.END_ROD, nearest.x(), position.getY() + 1.5, nearest.z(),
                    5, 0.3, 0.7, 0.3, 0);
        }
        player.sendActionBar(LangHelper.component(player, "lobby.hunt-hint",
                settings.beacons().size() - hunt.remaining.size(), settings.beacons().size(),
                direction(position, nearest), (int) Math.ceil(distance)));
        return false;
    }

    private void revalidate(Hunt hunt, long now) {
        if (hunt.checkingMembership) return;
        hunt.checkingMembership = true;
        hunt.nextMembershipCheck = now + TimeUnit.SECONDS.toNanos(5);
        UUID anchor = hunt.members.iterator().next();
        lookup(anchor, (party, failure) -> {
            if (hunts.get(hunt.partyId) != hunt) return;
            hunt.checkingMembership = false;
            if (failure != null) return;
            if (party == null || !hunt.partyId.equals(party.partyId())) {
                leave(anchor, hunt);
                return;
            }
            Set<UUID> members = party.members().stream().map(PartyMember::playerId).collect(Collectors.toSet());
            for (UUID id : List.copyOf(hunt.members)) {
                if (!members.contains(id)) leave(id, hunt);
            }
        });
    }

    private void lookup(UUID id, java.util.function.BiConsumer<PartySnapshot, Throwable> callback) {
        var result = new java.util.concurrent.atomic.AtomicReference<PartySnapshot>();
        io.submit(() -> result.set(plugin.getRedisManager().getParty(id))).orTimeout(5, TimeUnit.SECONDS)
                .whenComplete((_, error) -> {
                    if (plugin.isEnabled()) Bukkit.getScheduler().runTask(plugin, () -> callback.accept(result.get(), error));
                });
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        Hunt hunt = participants.get(id);
        if (hunt != null) leave(id, hunt);
    }

    private void leave(UUID id, Hunt hunt) {
        if (!participants.remove(id, hunt)) return;
        hunt.members.remove(id);
        if (hunt.members.size() < 2) finish(hunt, "lobby.hunt-ended");
    }

    private void finish(Hunt hunt, String key) {
        if (!hunts.remove(hunt.partyId, hunt)) return;
        notify(hunt, key);
        hunt.members.forEach(id -> participants.remove(id, hunt));
    }

    private void notify(Hunt hunt, String key, Object... args) {
        for (UUID id : hunt.members) {
            Player player = Bukkit.getPlayer(id);
            if (player != null) tell(player, key, args);
        }
    }

    private boolean inLobbyWorld(Player player) {
        return player.getWorld().getName().equals(settings.world());
    }

    private static void tell(Player player, String key, Object... args) {
        player.sendMessage(LangHelper.component(player, key, args));
    }

    private static double distanceSquared(double x, double z, Beacon beacon) {
        double dx = beacon.x() - x;
        double dz = beacon.z() - z;
        return dx * dx + dz * dz;
    }

    private static String direction(Location position, Beacon beacon) {
        double bearing = Math.toDegrees(Math.atan2(position.getX() - beacon.x(), beacon.z() - position.getZ()));
        return ARROWS[Math.floorMod(Math.round((bearing - position.getYaw()) / 45), ARROWS.length)];
    }

    @Override public void close() {
        if (ticker != null) ticker.cancel();
        hunts.clear();
        participants.clear();
        pending.clear();
        io.close();
    }

    private static final class Hunt {
        private final String partyId;
        private final Set<UUID> members;
        private final List<Beacon> remaining;
        private final long deadline;
        private long nextMembershipCheck = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        private boolean checkingMembership;

        private Hunt(String partyId, Set<UUID> members, List<Beacon> remaining, long deadline) {
            this.partyId = partyId;
            this.members = members;
            this.remaining = remaining;
            this.deadline = deadline;
        }
    }

    private record Beacon(double x, double z) {}

    private record Settings(boolean enabled, String world, int radius, int durationSeconds, List<Beacon> beacons) {
        private static Settings load(FileConfiguration config) {
            String path = "beacon-hunt.";
            String world = config.getString("lobby.spawn.world", "world");
            boolean enabled = config.getBoolean(path + "enabled", true);
            int radius = config.getInt(path + "radius-blocks", 3);
            int duration = config.getInt(path + "duration-seconds", 300);
            List<?> offsets = config.getList(path + "offsets");
            if (radius < 1 || radius > 5 || duration < 60 || duration > 900
                    || offsets == null || offsets.size() < 3 || offsets.size() > 8)
                throw new IllegalArgumentException("Invalid beacon-hunt radius, duration or number of offsets");
            double x = config.getDouble("lobby.spawn.x");
            double z = config.getDouble("lobby.spawn.z");
            List<Beacon> beacons = new ArrayList<>();
            for (Object value : offsets) {
                if (!(value instanceof List<?> pair) || pair.size() != 2
                        || !(pair.get(0) instanceof Integer dx) || !(pair.get(1) instanceof Integer dz)
                        || Math.abs((long) dx) > 64 || Math.abs((long) dz) > 64
                        || Math.hypot(dx, dz) <= radius
                        || beacons.stream().anyMatch(beacon -> distanceSquared(x + dx, z + dz, beacon) <= 4 * radius * radius))
                    throw new IllegalArgumentException("Invalid or overlapping beacon-hunt offset: " + value);
                beacons.add(new Beacon(x + dx, z + dz));
            }
            return new Settings(enabled, world, radius, duration, List.copyOf(beacons));
        }
    }
}
