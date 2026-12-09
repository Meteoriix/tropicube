package fr.tropicube.lobby.managers;

import fr.tropicube.docker.model.MatchmakingStatus;
import fr.tropicube.lobby.TropicubeLobby;
import fr.tropicube.lobby.gui.ServerTypeSelectorGUI;
import fr.tropicube.lobby.utils.LangHelper;
import fr.tropicube.core.ui.ScoreboardTemplate;
import fr.tropicube.core.ui.TablistTemplate;
import fr.tropicube.core.ui.UiReloadParticipant;
import fr.tropicube.core.util.MessageStyle;
import fr.tropicube.language.PlaceholderValues;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.scoreboard.*;
import org.bukkit.plugin.ServicePriority;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Builds and updates the personal scoreboard displayed in the lobby. */
public class LobbyScoreboardManager implements UiReloadParticipant {

    private final TropicubeLobby plugin;
    private final Map<UUID, Scoreboard> boards = new HashMap<>();
    private final Map<UUID, String> balances = new ConcurrentHashMap<>();
    private final Set<UUID> balanceRefreshes = ConcurrentHashMap.newKeySet();
    private final Map<UUID, QueueSnapshot> queueSnapshots = new ConcurrentHashMap<>();
    private final Set<UUID> queueRefreshes = ConcurrentHashMap.newKeySet();
    private volatile ScoreboardTemplate template;
    private volatile TablistTemplate tablistTemplate;

    public LobbyScoreboardManager(TropicubeLobby plugin) {
        this.plugin = plugin;
        prepareReload().run();
        Bukkit.getServicesManager().register(UiReloadParticipant.class, this, plugin, ServicePriority.Normal);
    }

    public void setup(Player player) {
        Scoreboard board = boards.computeIfAbsent(player.getUniqueId(),
                _ -> Bukkit.getScoreboardManager().getNewScoreboard());

        Objective old = board.getObjective("lobby");
        if (old != null) old.unregister();

        Objective obj = board.registerNewObjective("lobby", Criteria.DUMMY,
                LangHelper.component(player, template.titleKey()));
        obj.setDisplaySlot(DisplaySlot.SIDEBAR);

        UUID playerId = player.getUniqueId();
        String visibleName = LangHelper.getVisibleName(player);
        String formattedName = LangHelper.getDisplayFormattedName(playerId, visibleName);
        String balance = balances.getOrDefault(playerId, LangHelper.get(player, "lobby.sb-loading"));
        int networkPlayers = plugin.getLobbyServerManager().getTotalPlayers();
        long visibleGames = plugin.getLobbyServerManager().getAllServers().stream()
                .filter(server -> !"lobby".equalsIgnoreCase(server.type()))
                .filter(LobbyServerManager.ServerInfo::isListed)
                .filter(server -> server.isVisibleTo(playerId))
                .count();

        QueueSnapshot queue = queueSnapshots.get(playerId);
        boolean queued = queue != null && queue.templateId() != null;
        PlaceholderValues.Builder values = PlaceholderValues.builder()
                .putComponent("profile", MessageStyle.component(formattedName))
                .put("balance", balance)
                .put("online_players", networkPlayers)
                .put("visible_games", visibleGames)
                .put("instance_number", System.getenv().getOrDefault("INSTANCE_ID", Bukkit.getServer().getName()));
        if (queued) {
            String gameName = ServerTypeSelectorGUI.displayType(player, queue.display().gameType());
            values.putComponent("queue", MessageStyle.component(queue.display().decorate(gameName)))
                    .putComponent("queue_phase", LangHelper.component(player, QueueDisplay.phaseKey(queue.phase())))
                    .put("reserved_players", queue.reservedPlayers())
                    .put("max_players", queue.capacity())
                    .put("wait_seconds", queue.waitSeconds());
        }
        PlaceholderValues resolvedValues = values.build();
        int line = 15;
        for (ScoreboardTemplate.Line definition : template.lines(queued ? "queued" : "idle")) {
            Component display = definition.blank() ? Component.empty()
                    : LangHelper.component(player, queued && "lobby.sb-queue-state".equals(definition.key())
                            && (queue.phase() != MatchmakingStatus.Phase.QUEUED
                                || queue.capacity() == 0) ? "lobby.sb-queue-phase" : definition.key(), resolvedValues);
            setLine(obj, line--, display);
        }

        player.setScoreboard(board);

        // Tablist
        updateTablist(player);
        if (!balances.containsKey(playerId)) refreshBalance(playerId);
        if (!queueSnapshots.containsKey(playerId)) refreshQueue(playerId);
    }

    public void updateTablist(Player player) {
        TablistTemplate.Variant tablist = tablistTemplate.variant("default");
        player.playerListName(LangHelper.getFormattedNameComponent(player));
        player.sendPlayerListHeaderAndFooter(
                LangHelper.component(player, tablist.headerKey(), PlaceholderValues.empty()),
                LangHelper.component(player, tablist.footerKey(), PlaceholderValues.builder()
                        .put("online_players", Bukkit.getOnlinePlayers().size())
                        .put("max_players", Bukkit.getMaxPlayers())
                        .build()));
    }

    public void updateAll() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            setup(p);
        }
    }

    /** Refreshes cached economy data and redraws server counters. */
    public void refreshAll() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            refreshBalance(player.getUniqueId());
            refreshQueue(player.getUniqueId());
        }
        updateAll();
    }

    public void clear(Player player) {
        UUID playerId = player.getUniqueId();
        plugin.getLobbyServerManager().forgetMatchmakingStatus(playerId);
        boards.remove(playerId);
        balances.remove(playerId);
        balanceRefreshes.remove(playerId);
        queueSnapshots.remove(playerId);
        queueRefreshes.remove(playerId);
        player.setScoreboard(Bukkit.getScoreboardManager().getMainScoreboard());
        player.sendPlayerListHeaderAndFooter(Component.empty(), Component.empty());
    }

    public void clearAll() {
        for (UUID uuid : List.copyOf(boards.keySet())) {
            Player player = Bukkit.getPlayer(uuid);
            if (player != null) clear(player);
            else boards.remove(uuid);
        }
    }

    @Override
    public Runnable prepareReload() {
        ScoreboardTemplate prepared = ScoreboardTemplate.load(plugin, "scoreboards.yml", "lobby");
        TablistTemplate preparedTablist = TablistTemplate.load(plugin, "tablists.yml", "lobby");
        return () -> {
            template = prepared;
            tablistTemplate = preparedTablist;
        };
    }

    @Override
    public void refreshViewers() {
        updateAll();
    }

    private void setLine(Objective obj, int lineNum, Component display) {
        Score score = obj.getScore("lob_" + lineNum);
        score.setScore(lineNum);
        score.customName(display);
    }

    private void refreshBalance(UUID playerId) {
        if (!balanceRefreshes.add(playerId)) return;
        LangHelper.getFormattedBalanceAsync(playerId).whenComplete((formattedBalance, error) -> {
            balanceRefreshes.remove(playerId);
            balances.put(playerId, formattedBalance == null ? "—" : formattedBalance);
            if (!plugin.isEnabled()) return;
            Bukkit.getScheduler().runTask(plugin, () -> {
                Player player = Bukkit.getPlayer(playerId);
                if (player != null) setup(player);
            });
        });
    }

    public void refreshQueue(UUID playerId) {
        if (!queueRefreshes.add(playerId)) return;
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            try {
                plugin.getLobbyServerManager().refreshPlayerMatchmaking(playerId);
                var status = plugin.getLobbyServerManager().getMatchmakingStatus(playerId).orElse(null);
                if (status == null) {
                    queueSnapshots.put(playerId, QueueSnapshot.none());
                    return;
                }
                String templateId = status.templateId();
                var stats = plugin.getLobbyServerManager().getRankedStats(templateId).orElse(null);
                long since = plugin.getLobbyServerManager().getMatchmakingSince(playerId);
                long wait = since <= 0 ? 0 : Math.max(0, (System.currentTimeMillis() - since) / 1000);
                QueueDisplay display = QueueDisplay.from(plugin.getLobbyServerManager().getTemplate(templateId).orElse(null));
                queueSnapshots.put(playerId, new QueueSnapshot(templateId, display, status.phase(),
                        stats == null ? 0 : stats.reservedPlayers(), stats == null ? 0 : stats.capacity(), wait));
            } finally {
                queueRefreshes.remove(playerId);
                Bukkit.getScheduler().runTask(plugin, () -> {
                    Player online = Bukkit.getPlayer(playerId);
                    if (online != null) {
                        setup(online);
                        plugin.getDiscoveryMenus().refreshQueue(online);
                    } else {
                        queueSnapshots.remove(playerId);
                        plugin.getLobbyServerManager().forgetMatchmakingStatus(playerId);
                    }
                });
            }
        });
    }

    private record QueueSnapshot(String templateId, QueueDisplay display,
                                 MatchmakingStatus.Phase phase, int reservedPlayers, int capacity,
                                 long waitSeconds) {
        private static QueueSnapshot none() {
            return new QueueSnapshot(null, new QueueDisplay("UNKNOWN", QueueDisplay.Kind.QUICK_PLAY, null), null, 0, 0, 0);
        }
    }
}
