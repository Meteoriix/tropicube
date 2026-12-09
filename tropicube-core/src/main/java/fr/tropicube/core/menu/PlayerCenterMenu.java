package fr.tropicube.core.menu;

import fr.tropicube.core.TropicubeCore;
import fr.tropicube.core.network.NotificationService;
import fr.tropicube.core.network.ProfileService.MatchEntry;
import fr.tropicube.core.network.ProfileService.MatchGame;
import fr.tropicube.core.progression.MissionService;
import fr.tropicube.core.util.ComponentLines;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** Localized network center and paginated seven-day notification inbox. */
public final class PlayerCenterMenu implements Listener {
    private static final int PAGE_SIZE = 36;
    private static final int[] MISSION_SLOTS = {10, 11, 12, 13, 14, 15, 16, 19};
    private static final List<String> FILTERS = List.of("ALL", "CLAN", "SOCIAL", "SYSTEM", "MISSION", "MODERATION");
    private final TropicubeCore plugin;
    private final NamespacedKey actionKey;
    private final NamespacedKey idKey;
    private final NamespacedKey hotbarKey;
    private final Map<UUID, State> states = new ConcurrentHashMap<>();
    private volatile Consumer<Player> settingsOpener;
    private Consumer<Player> wardrobeOpener, progressionOpener, guideOpener;

    public PlayerCenterMenu(TropicubeCore plugin) {
        this.plugin = plugin;
        this.actionKey = new NamespacedKey(plugin, "center_action");
        this.idKey = new NamespacedKey(plugin, "notification_id");
        this.hotbarKey = new NamespacedKey(plugin, "center_hotbar");
    }

    /** Builds the same localized player-center entry point for every game waiting area. */
    public ItemStack createHotbarItem(Player player) {
        ItemStack item = NetworkMenuStyle.playerHead(player,
                message(player, "center.profile-hotbar-name"), message(player, "center.profile-hotbar-lore"));
        var skullMeta = item.getItemMeta();
        skullMeta.getPersistentDataContainer().set(hotbarKey, PersistentDataType.BYTE, (byte) 1);
        item.setItemMeta(skullMeta);
        return item;
    }

    /** Opens the global center when a lobby or mini-game places its shared hotbar item. */
    @EventHandler
    public void interact(PlayerInteractEvent event) {
        if (event.getAction() != Action.RIGHT_CLICK_AIR && event.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        ItemStack item = event.getItem();
        if (item == null || !item.hasItemMeta() || !item.getItemMeta().getPersistentDataContainer()
                .has(hotbarKey, PersistentDataType.BYTE)) return;
        event.setCancelled(true);
        openHome(event.getPlayer());
    }

    public void openHome(Player player) {
        Inventory inventory = Bukkit.createInventory(null, menuSize("profile-home"), menuTitle(player, "profile-home"));
        NetworkMenuStyle.applyFrame(inventory, player, menuFrame("profile-home"));
        inventory.setItem(13, playerHead(player, "center.profile", "center.profile-lore",
                "center.profile-action", "PROFILE"));
        inventory.setItem(20, navigationItem(player, Material.WRITABLE_BOOK,
                "center.missions", "cosmetics.loading", "center.missions-action", "MISSIONS"));
        inventory.setItem(22, navigationItem(player, Material.BELL,
                "center.notifications", "cosmetics.loading", "center.notifications-action", "NOTIFICATIONS"));
        inventory.setItem(21, navigationItem(player, Material.CLOCK,
                "center.match-history", "center.match-history-action", "MATCHES"));
        inventory.setItem(31, navigationItem(player, Material.COMPARATOR,
                "center.privacy", "center.privacy-lore", "center.privacy-action", "SETTINGS"));
        inventory.setItem(53, navigationItem(player, Material.BARRIER,
                "lobby.close-button", "lobby.close-button-lore", "CLOSE"));
        if (wardrobeOpener != null) inventory.setItem(24, navigationItem(player, Material.FEATHER, "cosmetics.wardrobe", "cosmetics.wardrobe-action", "WARDROBE"));
        if (progressionOpener != null) inventory.setItem(30, navigationItem(player, Material.EXPERIENCE_BOTTLE, "cosmetics.progression", "cosmetics.progression-action", "PROGRESSION"));
        if (guideOpener != null) inventory.setItem(32, navigationItem(player, Material.BOOK, "cosmetics.guide", "cosmetics.guide-action", "GUIDE"));
        player.openInventory(inventory);
        states.put(player.getUniqueId(), new State(View.HOME, 0, "ALL"));
        plugin.getMissionService().current(player.getUniqueId()).thenCombine(
                plugin.getNotificationService().page(player.getUniqueId(), "ALL", 0, 1),
                (missions, inbox) -> new long[]{missions.stream().filter(m -> m.completed() && !m.rewarded()).count(), inbox.unread()})
                .orTimeout(5, TimeUnit.SECONDS)
                .whenComplete((counts, error) -> {
                    if (!plugin.isEnabled()) return;
                    onServer(() -> {
                        if (!player.isOnline() || player.getOpenInventory().getTopInventory() != inventory) return;
                        if (error != null) {
                            inventory.setItem(20, navigationItem(player, Material.RED_DYE, "center.missions", "general.operation-failed", "cosmetics.retry-action", "RETRY"));
                            inventory.setItem(22, navigationItem(player, Material.RED_DYE, "center.notifications", "general.operation-failed", "cosmetics.retry-action", "RETRY"));
                            plugin.getLogger().log(java.util.logging.Level.WARNING, "Profile counters failed for " + player.getUniqueId(), error);
                            return;
                        }
                        inventory.setItem(20, countedNavigation(player, Material.WRITABLE_BOOK, "center.missions", "cosmetics.mission-count", "center.missions-action", "MISSIONS", counts[0]));
                        inventory.setItem(22, countedNavigation(player, Material.BELL, "center.notifications", "cosmetics.notification-count", "center.notifications-action", "NOTIFICATIONS", counts[1]));
                    });
                });
    }

    /** Registers optional Lobby screens without a Core dependency on the Lobby plugin. */
    public void setLobbyOpeners(Consumer<Player> wardrobe, Consumer<Player> progression, Consumer<Player> guide) {
        wardrobeOpener = wardrobe; progressionOpener = progression; guideOpener = guide;
    }
    public void clearLobbyOpeners() { wardrobeOpener = null; progressionOpener = null; guideOpener = null; }
    public void refreshLanguage(Player player) {
        State state = states.get(player.getUniqueId());
        if (state == null) return;
        switch (state.view()) {
            case HOME -> openHome(player);
            case PROFILE -> openProfile(player);
            case MISSIONS -> openMissions(player);
            case MATCHES -> openMatchHistory(player, state.page(), MatchGame.valueOf(state.filter()));
            case NOTIFICATIONS -> openNotifications(player, state.page(), state.filter());
            case CONFIRM_DELETE_READ -> openDeleteReadConfirmation(player, state.page(), state.filter());
        }
    }

    /** Registers the Lobby-owned graphical settings page while that plugin is active. */
    public void setSettingsOpener(Consumer<Player> settingsOpener) {
        this.settingsOpener = settingsOpener;
    }

    public void clearSettingsOpener() {
        this.settingsOpener = null;
    }

    public void openNotifications(Player player, int page, String filter) {
        Inventory origin = loading(player, View.NOTIFICATIONS, page, filter);
        UUID playerId = player.getUniqueId();
        plugin.getNotificationService().page(playerId, filter, page, PAGE_SIZE).whenComplete((result, error) ->
                onServer(() -> {
                    Player online = Bukkit.getPlayer(playerId);
                    if (online == null || online.getOpenInventory().getTopInventory() != origin) return;
                    if (error != null) {
                        loadFailure(online, origin, error);
                        return;
                    }
                    Inventory inventory = Bukkit.createInventory(null, menuSize("profile-notifications"),
                            menuTitle(online, "profile-notifications", result.page() + 1, result.unread()));
                    NetworkMenuStyle.frame(inventory, online);
                    for (int slot = 0; slot < result.notifications().size(); slot++) {
                        NotificationService.Notification notification = result.notifications().get(slot);
                        Material material = notification.read() ? Material.PAPER : Material.ENCHANTED_BOOK;
                        ItemStack entry = new ItemStack(material);
                        var meta = entry.getItemMeta();
                        meta.itemName(message(online, notification.messageKey(), notification.arguments().toArray()));
                        meta.lore(ComponentLines.splitAll(List.of(message(online, "center.notification-category",
                                        localizedValue(online, "center.notification-category-value-",
                                                notification.category())),
                                message(online, notification.action().type() == NotificationService.ActionType.NONE
                                        ? "center.notification-read" : "center.notification-action"),
                                message(online, "center.notification-delete"))));
                        meta.getPersistentDataContainer().set(idKey, PersistentDataType.LONG, notification.id());
                        entry.setItemMeta(meta);
                        inventory.setItem(9 + slot, entry);
                    }
                    if (result.notifications().isEmpty()) inventory.setItem(22, item(online, Material.PAPER,
                            "center.notification-empty", "NONE"));
                    inventory.setItem(48, actionItem(online, Material.ARROW,
                            "center.previous", "center.previous-action", "PREVIOUS"));
                    inventory.setItem(47, actionItem(online, Material.HOPPER,
                            "center.filter", "center.filter-action", "FILTER",
                            messageText(online, "center.notification-category-value-"
                                    + filter.toLowerCase(Locale.ROOT).replace('_', '-'))));
                    inventory.setItem(45, navigationItem(online, Material.ARROW,
                            "center.back", "lobby.back-button-lore", "BACK"));
                    inventory.setItem(49, actionItem(online, Material.LIME_DYE,
                            "center.mark-all-read", "center.mark-all-read-action", "READ_ALL"));
                    inventory.setItem(51, actionItem(online, Material.LAVA_BUCKET,
                            "center.delete-read", "center.delete-read-action", "DELETE_READ"));
                    inventory.setItem(52, result.hasNext()
                            ? actionItem(online, Material.ARROW, "center.next", "center.next-action", "NEXT")
                            : item(online, Material.GRAY_DYE, "center.next", "NONE"));
                    inventory.setItem(53, navigationItem(online, Material.BARRIER,
                            "lobby.close-button", "lobby.close-button-lore", "CLOSE"));
                    online.openInventory(inventory);
                    states.put(playerId, new State(View.NOTIFICATIONS, result.page(), filter));
                }));
    }

    public void openProfile(Player player) {
        Inventory origin = loading(player, View.PROFILE, 0, "ALL");
        UUID playerId = player.getUniqueId();
        plugin.getProfileService().view(playerId, playerId).whenComplete((profile, error) ->
                onServer(() -> {
                    Player online = Bukkit.getPlayer(playerId);
                    if (online == null || online.getOpenInventory().getTopInventory() != origin) return;
                    if (error != null || profile == null) { loadFailure(online, origin, error); return; }
                    Inventory inventory = Bukkit.createInventory(null, menuSize("profile-details"),
                            menuTitle(online, "profile-details", profile.username()));
                    NetworkMenuStyle.frame(inventory, online);
                    inventory.setItem(4, playerHead(online, "center.profile-identity",
                            "center.profile-identity-lore", "NONE", profile.username()));
                    var grade = plugin.getPermissionManager().getAllGrades().get(profile.grade());
                    String gradeName = grade == null ? humanize(profile.grade()) : grade.displayName();
                    inventory.setItem(10, display(Material.EXPERIENCE_BOTTLE,
                            message(online, "center.profile-network", profile.networkLevel(),
                                    profile.networkExperience(), gradeName)));
                    inventory.setItem(12, display(Material.WHITE_WOOL,
                            message(online, "center.profile-sheepwars", profile.matches(), profile.wins(), profile.kills())));
                    inventory.setItem(14, display(Material.GOLD_INGOT,
                            message(online, "center.profile-details", Math.round(profile.rating()), profile.friends(),
                                    profile.clanName() == null ? "—" : profile.clanName(),
                                    plugin.getEconomyManager().format(profile.balance()))));
                    if (profile.selectedTitleKey() != null) inventory.setItem(16, display(Material.NAME_TAG,
                            message(online, "center.profile-title", plugin.getLanguageManager().get(
                                    playerId, profile.selectedTitleKey()))));
                    int titleSlot = 18;
                    for (var title : profile.titles()) if (titleSlot < 27) {
                        ItemStack titleItem = display(Material.NAME_TAG, message(online, "center.profile-title",
                                        plugin.getLanguageManager().get(playerId, title.displayKey())),
                                message(online, "center.profile-title-action"));
                        titleItem.editMeta(meta -> meta.getPersistentDataContainer().set(actionKey,
                                PersistentDataType.STRING, "TITLE:" + title.id()));
                        inventory.setItem(titleSlot++, titleItem);
                    }
                    int slot = 27;
                    for (var badge : profile.badges()) if (slot < 36) inventory.setItem(slot++, display(
                            Material.NETHER_STAR, message(online, "center.profile-badge",
                                    plugin.getLanguageManager().get(playerId, badge.displayKey()))));
                    slot = 36;
                    for (var archive : profile.seasonArchives()) if (slot < 45) inventory.setItem(slot++, display(
                            Material.CLOCK, message(online, "center.profile-season", archive.seasonKey(),
                                    messageText(online, "center.rank-" + archive.tier().toLowerCase(Locale.ROOT)),
                                    Math.round(archive.rating()), archive.rankedMatches())));
                    inventory.setItem(45, navigationItem(online, Material.ARROW,
                            "center.back", "lobby.back-button-lore", "BACK"));
                    inventory.setItem(53, navigationItem(online, Material.BARRIER,
                            "lobby.close-button", "lobby.close-button-lore", "CLOSE"));
                    online.openInventory(inventory);
                    states.put(playerId, new State(View.PROFILE, 0, "ALL"));
                }));
    }

    private void openMatchHistory(Player player, int page, MatchGame game) {
        Inventory origin = loading(player, View.MATCHES, page, game.name());
        UUID playerId = player.getUniqueId();
        plugin.getProfileService().recentMatches(playerId, game, page, PAGE_SIZE)
                .orTimeout(5, TimeUnit.SECONDS)
                .whenComplete((result, error) -> onServer(() -> {
                    if (!player.isOnline() || player.getOpenInventory().getTopInventory() != origin) return;
                    if (error != null) {
                        loadFailure(player, origin, error);
                        return;
                    }
                    Inventory inventory = Bukkit.createInventory(null, menuSize("profile-match-history"),
                            menuTitle(player, "profile-match-history", page + 1));
                    NetworkMenuStyle.applyFrame(inventory, player, menuFrame("profile-match-history"));
                    DateTimeFormatter time = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT)
                            .withLocale(Locale.forLanguageTag(plugin.getLanguageManager().getPlayerLanguage(playerId)))
                            .withZone(ZoneOffset.UTC);
                    inventory.setItem(3, navigationItem(player, Material.WHITE_WOOL, "center.match-sheepwars",
                            game == MatchGame.SHEEPWARS ? "center.match-selected" : "center.match-filter", "MATCH_SHEEPWARS"));
                    inventory.setItem(5, navigationItem(player, Material.RED_BANNER, "center.match-fallenkingdoms",
                            game == MatchGame.FALLEN_KINGDOMS ? "center.match-selected" : "center.match-filter", "MATCH_FALLEN_KINGDOMS"));
                    for (int index = 0; index < result.matches().size(); index++) {
                        inventory.setItem(9 + index, matchEntry(player, game, result.matches().get(index), time));
                    }
                    if (result.matches().isEmpty()) inventory.setItem(22, item(player, Material.PAPER,
                            "center.match-empty", "NONE"));
                    inventory.setItem(45, navigationItem(player, Material.ARROW,
                            "center.back", "lobby.back-button-lore", "BACK"));
                    if (page > 0) inventory.setItem(48, navigationItem(player, Material.ARROW,
                            "center.previous", "center.previous-action", "MATCH_PREVIOUS"));
                    if (result.hasNext()) inventory.setItem(50, navigationItem(player, Material.ARROW,
                            "center.next", "center.next-action", "MATCH_NEXT"));
                    inventory.setItem(53, navigationItem(player, Material.BARRIER,
                            "lobby.close-button", "lobby.close-button-lore", "CLOSE"));
                    player.openInventory(inventory);
                    states.put(playerId, new State(View.MATCHES, page, game.name()));
                }));
    }

    private ItemStack matchEntry(Player player, MatchGame game, MatchEntry match, DateTimeFormatter time) {
        String mode = switch (match.mode()) {
            case "QUICK_PLAY" -> "sw.summary-mode-quick-play";
            case "RANKED_4V4" -> "sw.summary-mode-ranked-4v4";
            case "RANKED_8V8" -> "sw.summary-mode-ranked-8v8";
            case "CUSTOM" -> "sw.summary-mode-custom";
            case "BETA" -> "center.match-mode-beta";
            case null, default -> "center.match-unknown-mode";
        };
        Material material = switch (match.outcome()) {
            case WIN -> Material.LIME_DYE;
            case LOSS -> Material.RED_DYE;
            case DRAW -> Material.YELLOW_DYE;
        };
        String outcomeKey = switch (match.outcome()) {
            case WIN -> "center.match-win";
            case LOSS -> "center.match-loss";
            case DRAW -> "center.match-draw";
        };
        Component outcome = message(player, outcomeKey);
        Component date = message(player, "center.match-date", time.format(Instant.ofEpochMilli(match.endedAt())));
        String title = game == MatchGame.FALLEN_KINGDOMS ? "center.match-fk-entry" : "center.match-entry";
        Component name = message(player, title, messageText(player, mode));
        if (game == MatchGame.FALLEN_KINGDOMS) {
            return display(material, name, outcome, date,
                    message(player, "center.match-objectives", match.eliminations(), match.deaths(), match.objectives()));
        }
        Long change = match.ratingChange();
        if (change == null) return display(material, name, outcome, date);
        return display(material, name, outcome, date,
                message(player, "center.match-rating", change > 0 ? "+" + change : change.toString()));
    }

    public void openMissions(Player player) {
        Inventory origin = loading(player, View.MISSIONS, 0, "ALL");
        UUID playerId = player.getUniqueId();
        plugin.getMissionService().current(playerId).whenComplete((missions, error) ->
                onServer(() -> {
                    Player online = Bukkit.getPlayer(playerId);
                    if (online == null || online.getOpenInventory().getTopInventory() != origin) return;
                    if (error != null) { loadFailure(online, origin, error); return; }
                    Inventory inventory = Bukkit.createInventory(null, menuSize("profile-missions"),
                            menuTitle(online, "profile-missions"));
                    NetworkMenuStyle.frame(inventory, online);
                    for (int index = 0; index < missions.size(); index++) {
                        MissionService.Assignment assignment = missions.get(index);
                        String rotation = messageText(online, "center.mission-rotation-"
                                + assignment.rotation().name().toLowerCase(Locale.ROOT));
                        String eventKey = "center.mission-event-" + assignment.mission().event()
                                .toLowerCase(Locale.ROOT).replace('_', '-');
                        Component rewards = assignment.mission().rerollTokens() > 0
                                ? message(online, "center.mission-rewards-with-token",
                                        assignment.mission().experience(),
                                        plugin.getEconomyManager().format(assignment.mission().currency()),
                                        assignment.mission().rerollTokens())
                                : message(online, "center.mission-rewards",
                                        assignment.mission().experience(),
                                        plugin.getEconomyManager().format(assignment.mission().currency()));
                        String statusKey = assignment.rewarded() ? "center.mission-status-claimed"
                                : assignment.completed() ? "center.mission-status-ready"
                                : "center.mission-status-active";
                        String actionLoreKey = assignment.rewarded() ? "center.mission-actions-none"
                                : assignment.rotation() == MissionService.Rotation.DAILY
                                ? "center.mission-actions-daily" : "center.mission-actions-weekly";
                        ItemStack entry = display(assignment.completed() ? Material.LIME_DYE : Material.WRITABLE_BOOK,
                                message(online, "center.mission-title", rotation, assignment.slot() + 1),
                                message(online, eventKey, assignment.mission().target()),
                                message(online, "center.mission-progress", assignment.progress(),
                                        assignment.mission().target()),
                                rewards,
                                message(online, statusKey),
                                message(online, actionLoreKey));
                        entry.editMeta(meta -> meta.getPersistentDataContainer().set(actionKey, PersistentDataType.STRING,
                                "MISSION:" + assignment.rotation().name() + ":" + assignment.slot()));
                        if (index < MISSION_SLOTS.length) inventory.setItem(MISSION_SLOTS[index], entry);
                    }
                    inventory.setItem(45, navigationItem(online, Material.ARROW,
                            "center.back", "lobby.back-button-lore", "BACK"));
                    inventory.setItem(53, navigationItem(online, Material.BARRIER,
                            "lobby.close-button", "lobby.close-button-lore", "CLOSE"));
                    online.openInventory(inventory);
                    states.put(playerId, new State(View.MISSIONS, 0, "ALL"));
                }));
    }

    @EventHandler
    public void click(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) return;
        State state = states.get(player.getUniqueId());
        if (state == null) return;
        event.setCancelled(true);
        if (event.getRawSlot() < 0 || event.getRawSlot() >= event.getView().getTopInventory().getSize()) return;
        ItemStack clicked = event.getCurrentItem();
        if (clicked == null || !clicked.hasItemMeta()) return;
        Long notificationId = clicked.getItemMeta().getPersistentDataContainer().get(idKey, PersistentDataType.LONG);
        if (notificationId != null && state.view() == View.NOTIFICATIONS) {
            if (event.getClick().isRightClick()) {
                plugin.getNotificationService().delete(player.getUniqueId(), notificationId)
                        .thenRun(() -> refreshAfter(player, state, () -> openNotifications(player, state.page(), state.filter())));
            } else if (event.getClick().isLeftClick()) {
                plugin.getNotificationService().inbox(player.getUniqueId(), 100).thenAccept(values -> values.stream()
                        .filter(value -> value.id() == notificationId).findFirst().ifPresent(value -> {
                            if (value.action().type() == NotificationService.ActionType.SUGGEST_COMMAND) {
                                Bukkit.getScheduler().runTask(plugin, () -> player.sendMessage(
                                        message(player, "center.notification-command", value.action().value())
                                                .clickEvent(ClickEvent.suggestCommand(value.action().value()))));
                            }
                        })).thenCompose(ignored -> plugin.getNotificationService().markRead(
                                player.getUniqueId(), notificationId))
                        .thenRun(() -> refreshAfter(player, state, () -> openNotifications(player, state.page(), state.filter())));
            }
            return;
        }
        String action = clicked.getItemMeta().getPersistentDataContainer().get(actionKey, PersistentDataType.STRING);
        if (action == null || action.equals("NONE")) return;
        boolean missionAction = action.startsWith("MISSION:");
        if (!event.getClick().isLeftClick() && !(missionAction && event.getClick().isRightClick())) return;
        switch (action) {
            case "WARDROBE" -> { if (wardrobeOpener != null) wardrobeOpener.accept(player); }
            case "PROGRESSION" -> { if (progressionOpener != null) progressionOpener.accept(player); }
            case "GUIDE" -> { if (guideOpener != null) guideOpener.accept(player); }
            case "RETRY" -> refreshLanguage(player);
            case "PROFILE" -> openProfile(player);
            case "MISSIONS" -> openMissions(player);
            case "MATCHES", "MATCH_PREVIOUS", "MATCH_NEXT", "MATCH_SHEEPWARS", "MATCH_FALLEN_KINGDOMS" -> {
                if (event.getClick() != ClickType.LEFT) return;
                int page = switch (action) {
                    case "MATCH_PREVIOUS" -> Math.max(0, state.page() - 1);
                    case "MATCH_NEXT" -> state.page() + 1;
                    default -> 0;
                };
                MatchGame game = switch (action) {
                    case "MATCHES", "MATCH_SHEEPWARS" -> MatchGame.SHEEPWARS;
                    case "MATCH_FALLEN_KINGDOMS" -> MatchGame.FALLEN_KINGDOMS;
                    default -> MatchGame.valueOf(state.filter());
                };
                refreshAfter(player, state, () -> openMatchHistory(player, page, game));
            }
            case "NOTIFICATIONS" -> openNotifications(player, 0, "ALL");
            case "SETTINGS" -> {
                Consumer<Player> opener = settingsOpener;
                if (opener == null) dispatch(player, "settings"); else opener.accept(player);
            }
            case "CLOSE" -> player.closeInventory();
            case "BACK" -> openHome(player);
            case "PREVIOUS" -> openNotifications(player, Math.max(0, state.page() - 1), state.filter());
            case "NEXT" -> openNotifications(player, state.page() + 1, state.filter());
            case "FILTER" -> openNotifications(player, 0, nextFilter(state.filter()));
            case "READ_ALL" -> plugin.getNotificationService().markAllRead(player.getUniqueId())
                    .thenRun(() -> refreshAfter(player, state, () -> openNotifications(player, state.page(), state.filter())));
            case "DELETE_READ" -> openDeleteReadConfirmation(player, state.page(), state.filter());
            case "CONFIRM_DELETE_READ" -> plugin.getNotificationService().deleteRead(player.getUniqueId())
                    .thenRun(() -> onServer(() -> openNotifications(player, state.page(), state.filter())));
            case "CANCEL_DELETE_READ" -> openNotifications(player, state.page(), state.filter());
            default -> {
                if (action.startsWith("MISSION:")) handleMission(player, action, event.getClick());
                else if (action.startsWith("TITLE:")) plugin.getProfileService().selectTitle(
                        player.getUniqueId(), action.substring("TITLE:".length())).thenRun(() -> refreshAfter(player, state, () -> openProfile(player)));
            }
        }
    }

    private void onServer(Runnable action) {
        if (plugin.isEnabled()) Bukkit.getScheduler().runTask(plugin, () -> { if (plugin.isEnabled()) action.run(); });
    }
    private void loadFailure(Player player, Inventory inventory, Throwable error) {
        if (error != null) plugin.getLogger().log(java.util.logging.Level.WARNING, "Profile menu load failed for " + player.getUniqueId(), error);
        inventory.setItem(22, navigationItem(player, Material.RED_DYE, "general.operation-failed", "cosmetics.retry-action", "RETRY"));
    }

    private Inventory loading(Player player, View view, int page, String filter) {
        Inventory inventory = Bukkit.createInventory(null, 54, message(player, "cosmetics.loading"));
        NetworkMenuStyle.applyFrame(inventory, player, menuFrame("profile-notifications"));
        inventory.setItem(22, item(player, Material.CLOCK, "cosmetics.loading", "NONE"));
        inventory.setItem(45, navigationItem(player, Material.ARROW, "center.back", "lobby.back-button-lore", "BACK"));
        inventory.setItem(53, navigationItem(player, Material.BARRIER, "lobby.close-button", "lobby.close-button-lore", "CLOSE"));
        player.openInventory(inventory);
        states.put(player.getUniqueId(), new State(view, page, filter));
        return inventory;
    }

    /** Shows the exact irreversible effect before removing the player's read inbox entries. */
    private void openDeleteReadConfirmation(Player player, int page, String filter) {
        Inventory inventory = Bukkit.createInventory(null, menuSize("profile-notification-confirm"),
                menuTitle(player, "profile-notification-confirm"));
        NetworkMenuStyle.applyFrame(inventory, player, menuFrame("profile-notification-confirm"));
        inventory.setItem(13, item(player, Material.LAVA_BUCKET, "center.delete-read-confirm-details", "NONE"));
        inventory.setItem(11, navigationItem(player, Material.LIME_DYE, "center.confirm", "center.confirm-action",
                "CONFIRM_DELETE_READ"));
        inventory.setItem(15, navigationItem(player, Material.RED_DYE, "center.cancel", "center.cancel-action",
                "CANCEL_DELETE_READ"));
        player.openInventory(inventory);
        states.put(player.getUniqueId(), new State(View.CONFIRM_DELETE_READ, page, filter));
    }

    private void refreshAfter(Player player, State expected, Runnable refresh) {
        if (!plugin.isEnabled()) return;
        onServer(() -> {
            if (player.isOnline() && states.get(player.getUniqueId()) == expected) refresh.run();
        });
    }
    @EventHandler public void drag(org.bukkit.event.inventory.InventoryDragEvent event) {
        if (states.containsKey(event.getWhoClicked().getUniqueId())) event.setCancelled(true);
    }
    @EventHandler public void close(InventoryCloseEvent event) {
        states.remove(event.getPlayer().getUniqueId());
    }

    private ItemStack item(Player player, Material material, String key, String action, Object... args) {
        ItemStack item = NetworkMenuStyle.item(material, message(player, key, args));
        var meta = item.getItemMeta();
        meta.getPersistentDataContainer().set(actionKey, PersistentDataType.STRING, action);
        item.setItemMeta(meta);
        return item;
    }

    private ItemStack countedNavigation(Player player, Material material, String title, String countKey,
                                        String clickKey, String action, long count) {
        Component countText = message(player, countKey, count);
        Component click = message(player, clickKey);
        ItemStack item = count > 0 ? NetworkMenuStyle.item(material, countText, click)
                : NetworkMenuStyle.item(material, message(player, title), countText, click);
        item.editMeta(meta -> meta.getPersistentDataContainer().set(actionKey, PersistentDataType.STRING, action));
        return item;
    }

    private ItemStack actionItem(Player player, Material material, String nameKey,
                                 String loreKey, String action, Object... nameArgs) {
        ItemStack item = NetworkMenuStyle.item(material,
                message(player, nameKey, nameArgs), message(player, loreKey));
        item.editMeta(meta -> meta.getPersistentDataContainer().set(actionKey, PersistentDataType.STRING, action));
        return item;
    }

    private ItemStack navigationItem(Player player, Material material, String nameKey,
                                     String descriptionKey, String actionKey, String action) {
        ItemStack item = NetworkMenuStyle.item(material, message(player, nameKey),
                message(player, descriptionKey), Component.empty(), message(player, actionKey));
        item.editMeta(meta -> meta.getPersistentDataContainer().set(this.actionKey, PersistentDataType.STRING, action));
        return item;
    }

    private ItemStack navigationItem(Player player, Material material, String nameKey, String loreKey, String action) {
        ItemStack item = NetworkMenuStyle.item(material, message(player, nameKey), message(player, loreKey));
        item.editMeta(meta -> meta.getPersistentDataContainer().set(this.actionKey, PersistentDataType.STRING, action));
        return item;
    }

    private ItemStack playerHead(Player player, String nameKey, String descriptionKey,
                                 String actionLoreKey, String action, Object... nameArgs) {
        ItemStack item = NetworkMenuStyle.playerHead(player, message(player, nameKey, nameArgs),
                message(player, descriptionKey), Component.empty(), message(player, actionLoreKey));
        var meta = item.getItemMeta();
        meta.getPersistentDataContainer().set(actionKey, PersistentDataType.STRING, action);
        item.setItemMeta(meta);
        return item;
    }

    private ItemStack playerHead(Player player, String nameKey, String loreKey, String action, Object... nameArgs) {
        ItemStack item = NetworkMenuStyle.playerHead(player,
                message(player, nameKey, nameArgs), message(player, loreKey));
        var meta = item.getItemMeta();
        meta.getPersistentDataContainer().set(actionKey, PersistentDataType.STRING, action);
        item.setItemMeta(meta);
        return item;
    }

    private ItemStack display(Material material, Component name, Component... lore) {
        return NetworkMenuStyle.item(material, name, lore);
    }

    private void handleMission(Player player, String action, ClickType click) {
        State expected = states.get(player.getUniqueId());
        String[] fields = action.split(":");
        if (fields.length != 3) return;
        try {
            MissionService.Rotation rotation = MissionService.Rotation.valueOf(fields[1]);
            int slot = Integer.parseInt(fields[2]);
            if (click == ClickType.RIGHT && rotation == MissionService.Rotation.DAILY) {
                int allowance = player.hasPermission("tropicube.missions.reroll.bonus") ? 4 : 2;
                plugin.getMissionService().rerollDaily(player.getUniqueId(), slot, allowance)
                        .thenRun(() -> refreshAfter(player, expected, () -> openMissions(player)));
            } else if (click.isLeftClick()) {
                plugin.getMissionService().claim(player.getUniqueId(), rotation, slot)
                        .thenRun(() -> refreshAfter(player, expected, () -> openMissions(player)));
            }
        } catch (IllegalArgumentException ignored) { }
    }

    private Component message(Player player, String key, Object... args) {
        return plugin.getLanguageManager().getComponent(player.getUniqueId(), key, args);
    }

    private int menuSize(String id) {
        return plugin.getMenuTemplates().menu(id).rows() * 9;
    }

    private Component menuTitle(Player player, String id, Object... args) {
        return message(player, plugin.getMenuTemplates().menu(id).titleKey(), args);
    }

    private String menuFrame(String id) {
        return plugin.getMenuTemplates().menu(id).frame();
    }
    private String messageText(Player player, String key, Object... args) {
        return plugin.getLanguageManager().get(player.getUniqueId(), key, args);
    }
    private Component localizedValue(Player player, String keyPrefix, String raw) {
        return message(player, keyPrefix + raw.toLowerCase(Locale.ROOT).replace('_', '-'));
    }
    private static String humanize(String raw) {
        if (raw == null || raw.isBlank()) return "—";
        String spaced = raw.toLowerCase(Locale.ROOT).replace('_', ' ').replace('-', ' ');
        return Character.toUpperCase(spaced.charAt(0)) + spaced.substring(1);
    }
    private void dispatch(Player player, String command) { player.closeInventory(); Bukkit.dispatchCommand(player, command); }
    private String nextFilter(String current) {
        int index = FILTERS.indexOf(current == null ? "ALL" : current);
        return FILTERS.get((Math.max(0, index) + 1) % FILTERS.size());
    }
    private enum View { HOME, PROFILE, MISSIONS, MATCHES, NOTIFICATIONS, CONFIRM_DELETE_READ }
    private record State(View view, int page, String filter) {}
}
