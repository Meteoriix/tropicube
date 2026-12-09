package fr.tropicube.lobby.gui;

import fr.tropicube.core.menu.NetworkMenuStyle;
import fr.tropicube.core.network.GameFavorites;
import fr.tropicube.core.network.GameFavorites.Mode;
import fr.tropicube.docker.model.InstanceMode;
import fr.tropicube.lobby.TropicubeLobby;
import fr.tropicube.lobby.utils.LangHelper;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.*;
import org.bukkit.inventory.*;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** Lobby discovery screens with inventory identity checks for asynchronous results. */
public final class GameDiscoveryMenus implements Listener, AutoCloseable {
    private volatile boolean closed;
    private final TropicubeLobby plugin;
    private final GameFavorites favorites;
    private final Map<UUID, CompletableFuture<Void>> favoriteWrites = new HashMap<>();
    private static final List<InstanceMode> PLAYABLE_MODES = List.of(
            InstanceMode.QUICK_PLAY, InstanceMode.RANKED_4V4, InstanceMode.RANKED_8V8);
    private static final int FAVORITES_PAGE_SIZE = 7;

    public GameDiscoveryMenus(TropicubeLobby plugin) {
        this.plugin = plugin;
        this.favorites = new GameFavorites(plugin.getCore().getDatabaseManager());
        for (String id : List.of("player-guide", "player-progression", "player-loading", "game-modes", "game-favorites")) {
            if (plugin.getMenuTemplates().menu(id).rows() != 6)
                throw new IllegalArgumentException("menus." + id + ".rows: expected 6 for discovery navigation");
        }
    }
    private static final int[] CONTENT = {10,11,12,13,14,15,16,19,20,21,22,23,24,25,28,29,30,31,32,33,34};
    /** Holder binds actions to this exact rendered snapshot, never to an item supplied by a player. */
    private static final class Screen implements InventoryHolder {
        private Inventory inventory;
        private final Map<Integer, Runnable> actions = new HashMap<>();
        private Runnable refresh;
        private boolean showsQueue;
        private final fr.tropicube.core.ui.MenuSession session = new fr.tropicube.core.ui.MenuSession();
        public Inventory getInventory() { return inventory; }
    }
    private Screen screen(Player player, String template, Runnable refresh, Runnable back, Object... titleArgs) {
        var definition = plugin.getMenuTemplates().menu(template);
        Screen screen = new Screen(); screen.refresh = refresh;
        screen.inventory = Bukkit.createInventory(screen, definition.rows() * 9,
                LangHelper.component(player, definition.titleKey(), titleArgs));
        NetworkMenuStyle.applyFrame(screen.inventory, player, LangHelper.menuFrame(template));
        button(player, screen, 45, Material.ARROW, "cosmetics.back", back);
        button(player, screen, 53, Material.BARRIER, "cosmetics.close", player::closeInventory);
        player.openInventory(screen.inventory);
        return screen;
    }
    private void button(Player player, Screen screen, int slot, Material material, String key, Runnable action, Object... args) {
        Component label = LangHelper.component(player, key, args);
        screen.inventory.setItem(slot, NetworkMenuStyle.item(material, label,
                LangHelper.component(player, "cosmetics.action", NetworkMenuStyle.actionPlaceholders(label))));
        screen.actions.put(slot, action);
    }

    /** Opens the game sheet with primary-click actions for both editions. */
    public void openGame(Player player, String type) {
        Screen screen = screen(player, "game-modes", () -> openGame(player, type),
                () -> plugin.getGuiManager().openServerTypeSelector(player),
                ServerTypeSelectorGUI.displayType(player, type));
        screen.showsQueue = true;
        refreshQueue(player);
        button(player, screen, 39, Material.COMPASS, "lobby.game-public",
                () -> plugin.getGuiManager().openServerSelector(player, type, 0));
        if ("SHEEPWARS".equalsIgnoreCase(type)) {
            if (plugin.getPlayerLobbyListener().hasRejoinTarget(player.getUniqueId())) {
                button(player, screen, 40, Material.ENDER_PEARL, "lobby.game-rejoin", () -> {
                    player.closeInventory();
                    player.performCommand("rejoin");
                });
            }
            button(player, screen, 42, Material.TARGET, "lobby.game-training", () -> {
                player.closeInventory();
                player.sendMessage(LangHelper.component(player, "lobby.game-training-request"));
                plugin.getLobbyServerManager().publishProxyCommand(player.getUniqueId(),
                        "SHEEPWARS_TRAINING:" + player.getUniqueId(), "lobby.game-start-failed");
            });
        }
        if (!plugin.getLobbyServerManager().getRankedTemplatesForType(type).isEmpty()) {
            button(player, screen, 41, Material.CLOCK, "lobby.game-ranked-queues",
                    () -> plugin.getGuiManager().openRankedSelector(player, type));
        }
        for (int index = 0; index < PLAYABLE_MODES.size(); index++) {
            Mode mode = new Mode(type, PLAYABLE_MODES.get(index));
            int slot = 11 + 2 * index;
            if (plugin.getGuiManager().isModeAvailable(mode)) {
                button(player, screen, slot, modeIcon(mode.mode()), modeKey(mode.mode()),
                        () -> plugin.getGuiManager().playMode(player, mode));
            }
        }
        screen.inventory.setItem(31, NetworkMenuStyle.item(Material.CLOCK, LangHelper.component(player, "cosmetics.loading")));
        UUID playerId = player.getUniqueId();
        afterFavoriteWrite(playerId).thenCompose(ignored -> favorites.forGame(playerId, type))
                .orTimeout(5, TimeUnit.SECONDS).whenComplete((saved, error) -> onServer(() -> {
                    if (!current(player, screen)) return;
                    screen.inventory.setItem(31, null);
                    if (error != null) {
                        failureAt(player, screen, 31, error);
                        return;
                    }
                    for (int index = 0; index < PLAYABLE_MODES.size(); index++) {
                        Mode mode = new Mode(type, PLAYABLE_MODES.get(index));
                        boolean selected = saved.contains(mode);
                        boolean available = plugin.getGuiManager().isModeAvailable(mode);
                        int slot = 11 + 2 * index;
                        if (!available && selected) {
                            screen.inventory.setItem(slot, NetworkMenuStyle.item(Material.GRAY_DYE,
                                    LangHelper.component(player, modeKey(mode.mode())),
                                    LangHelper.component(player, "lobby.game-mode-unavailable")));
                        }
                        if (!available && !selected) continue;
                        button(player, screen, slot + 9, selected ? Material.NETHER_STAR : Material.PAPER,
                                selected ? "lobby.game-favorite-remove" : "lobby.game-favorite-add",
                                () -> changeFavorite(player, screen, mode, !selected),
                                LangHelper.get(player, modeKey(mode.mode())));
                    }
                }));
    }

    /** Redraws the queue indicator on the same inventory, preserving selection and navigation. */
    public void refreshQueue(Player player) {
        if (!(player.getOpenInventory().getTopInventory().getHolder() instanceof Screen screen) || !screen.showsQueue) return;
        var servers = plugin.getLobbyServerManager();
        var status = servers.getMatchmakingStatus(player.getUniqueId()).orElse(null);
        int slot = 37;
        if (status == null) {
            screen.inventory.setItem(slot, null);
            screen.inventory.setItem(49, null);
            screen.actions.remove(49);
            return;
        }
        if (status.phase() != fr.tropicube.docker.model.MatchmakingStatus.Phase.TRANSFERRING) {
            if (!screen.actions.containsKey(49)) {
                button(player, screen, 49, Material.RED_DYE, "lobby.game-queue-leave",
                        () -> servers.cancelMatchmaking(player));
            }
        } else {
            screen.inventory.setItem(49, null);
            screen.actions.remove(49);
        }
        var definition = servers.getTemplate(status.templateId()).orElse(null);
        Component lore = definition == null ? Component.empty()
                : fr.tropicube.core.util.MessageStyle.component(ServerTypeSelectorGUI.displayType(player, definition.gameType()));
        screen.inventory.setItem(slot, NetworkMenuStyle.item(Material.CLOCK, LangHelper.component(player, fr.tropicube.lobby.managers.LobbyServerManager.queuePhaseKey(status.phase())), lore));
    }

    /** Loads the player's saved shortcuts, including ones whose mode was disabled. */
    public void openFavorites(Player player, int page) {
        Runnable back = () -> plugin.getGuiManager().openServerTypeSelector(player);
        Screen screen = screen(player, "game-favorites", () -> openFavorites(player, page), back, page + 1);
        screen.inventory.setItem(22, NetworkMenuStyle.item(Material.CLOCK, LangHelper.component(player, "cosmetics.loading")));
        UUID playerId = player.getUniqueId();
        afterFavoriteWrite(playerId).thenCompose(ignored -> favorites.page(playerId, page, FAVORITES_PAGE_SIZE))
                .orTimeout(5, TimeUnit.SECONDS).whenComplete((result, error) -> onServer(() -> {
                    if (!current(player, screen)) return;
                    if (error != null) {
                        failure(player, screen, error);
                        return;
                    }
                    if (page > 0 && result.modes().isEmpty()) {
                        openFavorites(player, page - 1);
                        return;
                    }
                    screen.inventory.setItem(22, null);
                    if (result.modes().isEmpty()) screen.inventory.setItem(22, NetworkMenuStyle.item(Material.PAPER,
                            LangHelper.component(player, "lobby.game-favorites-empty"),
                            LangHelper.component(player, "lobby.game-favorites-empty-lore")));
                    for (int index = 0; index < result.modes().size(); index++) {
                        Mode mode = result.modes().get(index);
                        int slot = 10 + index;
                        String game = ServerTypeSelectorGUI.displayType(player, mode.gameType());
                        String modeLabel = LangHelper.get(player, modeKey(mode.mode()));
                        boolean available = plugin.getGuiManager().isModeAvailable(mode);
                        if (available) {
                            button(player, screen, slot, modeIcon(mode.mode()), "lobby.game-favorite-entry",
                                    () -> plugin.getGuiManager().playMode(player, mode), game, modeLabel);
                        } else {
                            screen.inventory.setItem(slot, NetworkMenuStyle.item(Material.GRAY_DYE,
                                    LangHelper.component(player, "lobby.game-favorite-entry", game, modeLabel),
                                    LangHelper.component(player, "lobby.game-mode-unavailable")));
                        }
                        button(player, screen, slot + 9, Material.NETHER_STAR, "lobby.game-favorite-remove",
                                () -> changeFavorite(player, screen, mode, false), modeLabel);
                    }
                    if (page > 0) button(player, screen, 48, Material.ARROW, "center.previous", () -> openFavorites(player, page - 1));
                    if (result.hasNext()) button(player, screen, 50, Material.ARROW, "center.next", () -> openFavorites(player, page + 1));
                }));
    }

    private CompletableFuture<Void> afterFavoriteWrite(UUID playerId) {
        CompletableFuture<Void> write = favoriteWrites.get(playerId);
        return write == null ? CompletableFuture.completedFuture(null) : write.handle((unused, failure) -> null);
    }

    private void changeFavorite(Player player, Screen screen, Mode mode, boolean saved) {
        UUID playerId = player.getUniqueId();
        if (!screen.session.beginAction()) return;
        if (saved && !plugin.getGuiManager().isModeAvailable(mode)) {
            screen.refresh.run();
            return;
        }
        screen.inventory.setItem(31, NetworkMenuStyle.item(Material.CLOCK, LangHelper.component(player, "cosmetics.loading")));
        CompletableFuture<Void> write = favorites.set(playerId, mode, saved);
        favoriteWrites.put(playerId, write);
        write.whenComplete((unused, error) -> onServer(() -> {
            favoriteWrites.remove(playerId, write);
            if (!screen.session.completeAction() || !current(player, screen)) return;
            if (error == null) screen.refresh.run();
            else failureAt(player, screen, 31, error);
        }));
    }

    private static Material modeIcon(InstanceMode mode) {
        return switch (mode) {
            case RANKED_4V4 -> Material.IRON_SWORD;
            case RANKED_8V8 -> Material.DIAMOND_SWORD;
            default -> Material.COMPASS;
        };
    }

    private static String modeKey(InstanceMode mode) {
        return switch (mode) {
            case RANKED_4V4 -> "sw.summary-mode-ranked-4v4";
            case RANKED_8V8 -> "sw.summary-mode-ranked-8v8";
            default -> "sw.summary-mode-quick-play";
        };
    }
    /** Reads progression anew on every opening; closing invalidates the pending inventory. */
    public void openProgression(Player player) {
        Screen screen = screen(player, "player-progression", () -> openProgression(player),
                () -> plugin.getCore().getPlayerCenterMenu().openHome(player));
        screen.inventory.setItem(22, NetworkMenuStyle.item(Material.CLOCK, LangHelper.component(player, "cosmetics.loading")));
        plugin.getCore().getNetworkProgressionService().get(player.getUniqueId()).whenComplete((progress, error) -> onServer(() -> {
            if (!current(player, screen)) return;
            if (error != null) { failure(player, screen, error); return; }
            screen.inventory.setItem(22, null);
            screen.inventory.setItem(4, NetworkMenuStyle.item(Material.EXPERIENCE_BOTTLE,
                    LangHelper.component(player, "cosmetics.progress", progress.level(),
                            fr.tropicube.core.progression.NetworkProgressionService.experienceToNextLevel(progress.experience()))));
            button(player, screen, 49, Material.WRITABLE_BOOK, "center.missions", () -> plugin.getCore().getPlayerCenterMenu().openMissions(player));
            var upcoming = plugin.getCore().getCosmeticCatalog().upcoming(progress.level());
            if (upcoming.isEmpty()) screen.inventory.setItem(22, NetworkMenuStyle.item(Material.PAPER,
                    LangHelper.component(player, "cosmetics.progress-complete")));
            for (int index = 0; index < Math.min(CONTENT.length, upcoming.size()); index++) {
                var entry = upcoming.get(index);
                screen.inventory.setItem(CONTENT[index], NetworkMenuStyle.item(
                        entry.category() == fr.tropicube.core.cosmetic.CosmeticCatalog.Category.TRAIL ? Material.FEATHER : Material.NOTE_BLOCK,
                        LangHelper.component(player, entry.nameKey()), LangHelper.component(player, "cosmetics.access-level", entry.requirement())));
            }
        }));
    }
    public void openGuide(Player player) { openGuide(player, null); }
    private void openGuide(Player player, String topic) {
        Screen screen = screen(player, "player-guide", () -> openGuide(player, topic),
                topic == null ? () -> plugin.getCore().getPlayerCenterMenu().openHome(player) : () -> openGuide(player));
        String[] topics = {"play", "progress", "social", "customize"};
        Runnable[] actions = {() -> plugin.getGuiManager().openServerTypeSelector(player),
                () -> openProgression(player),
                () -> plugin.getGuiManager().openSocial(player), () -> plugin.getCosmeticMenus().openWardrobe(player)};
        for (int index = 0; index < topics.length; index++) {
            String selected = topics[index];
            if (topic == null) button(player, screen, 19 + index*2, Material.BOOK, "cosmetics.guide-" + selected, () -> openGuide(player, selected));
            else if (topic.equals(selected)) {
                screen.inventory.setItem(13, NetworkMenuStyle.item(Material.BOOK, LangHelper.component(player, "cosmetics.guide-"+selected),
                        LangHelper.component(player, "cosmetics.help-"+selected)));
                button(player, screen, 22, Material.COMPASS, "cosmetics.open-"+selected, actions[index]);
            }
        }
    }
    public void refreshLanguage(Player player) {
        if (player.getOpenInventory().getTopInventory().getHolder() instanceof Screen screen) screen.refresh.run();
    }
    @EventHandler public void click(InventoryClickEvent event) {
        if (!(event.getInventory().getHolder() instanceof Screen screen)) return;
        event.setCancelled(true);
        if (!screen.session.canInteract() || event.getClick() != ClickType.LEFT || event.getRawSlot() < 0 || event.getRawSlot() >= screen.inventory.getSize()) return;
        Runnable action = screen.actions.get(event.getRawSlot());
        int slot = event.getRawSlot();
        if (action != null && event.getWhoClicked() instanceof Player player) onServer(() -> {
            if (current(player, screen) && screen.session.canInteract()
                    && screen.actions.get(slot) == action) action.run();
        });
    }
    @EventHandler public void drag(InventoryDragEvent event) {
        if (event.getInventory().getHolder() instanceof Screen) event.setCancelled(true);
    }
    private boolean current(Player player, Screen screen) { return !closed && screen.session.isOpen() && player.isOnline() && player.getOpenInventory().getTopInventory() == screen.inventory; }
    private void onServer(Runnable action) { if (!closed && plugin.isEnabled()) Bukkit.getScheduler().runTask(plugin, () -> { if (!closed && plugin.isEnabled()) action.run(); }); }
    /** A visible, cancellable request token for shared Settings, Grades and Ranked adapters. */
    public Inventory loading(Player player, Runnable retry, Runnable back) {
        Screen screen = screen(player, "player-loading", retry, back);
        screen.inventory.setItem(22, NetworkMenuStyle.loading(LangHelper.component(player, "cosmetics.loading"),
                LangHelper.component(player, "cosmetics.back")));
        return screen.inventory;
    }
    public void loadFailed(Player player, Inventory expected, Throwable error) {
        if (expected.getHolder() instanceof Screen screen && current(player, screen)) failure(player, screen, error);
    }
    @EventHandler public void inventoryClosed(InventoryCloseEvent event) {
        if (event.getInventory().getHolder() instanceof Screen screen) screen.session.close();
    }
    @Override public void close() {
        closed = true;
        favoriteWrites.clear();
        org.bukkit.event.HandlerList.unregisterAll(this);
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (player.getOpenInventory().getTopInventory().getHolder() instanceof Screen screen) {
                screen.session.close();
                player.closeInventory();
            }
        }
    }
    private void failure(Player player, Screen screen, Throwable error) {
        failureAt(player, screen, 22, error);
    }

    private void failureAt(Player player, Screen screen, int slot, Throwable error) {
        plugin.getLogger().log(java.util.logging.Level.WARNING, "Player menu failed for " + player.getUniqueId(), error);
        button(player, screen, slot, Material.RED_DYE, "cosmetics.retry", screen.refresh);
    }
}
