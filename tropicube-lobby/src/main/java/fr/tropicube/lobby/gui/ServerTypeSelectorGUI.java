package fr.tropicube.lobby.gui;

import fr.tropicube.core.TropicubeCore;
import fr.tropicube.core.menu.NetworkMenuStyle;
import fr.tropicube.lobby.TropicubeLobby;
import fr.tropicube.lobby.managers.LobbyServerManager;
import fr.tropicube.lobby.utils.ItemBuilder;
import fr.tropicube.lobby.utils.LangHelper;
import me.arcaniax.hdb.api.HeadDatabaseAPI;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.jspecify.annotations.NonNull;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Main menu: choice of server type (Survival, PvP, Skyblock, etc.).
 *
 * Type icons are loaded from the {@code server-types} section of the
 * config.yml of the lobby, with caching after the first successful load.
 */
public class ServerTypeSelectorGUI {

    private static final int SIZE = 36;
    static final int BETA_SLOT = 30;
    static final int CUSTOM_GAME_SLOT = 32;
    private static final int FAVORITES_SLOT = 31;
    private static final int REJOIN_SLOT = 34;
    private static final int CLOSE_SLOT = 35;

    /** Centered positions for one to nine types; the following types are not displayed. */
    private static final int[][] LAYOUTS = {
        {},
        {13},
        {11, 15},
        {10, 13, 16},
        {10, 12, 14, 16},
        {9, 11, 13, 15, 17},
        {2, 4, 6, 20, 22, 24},
        {1, 3, 5, 7, 20, 22, 24},
        {1, 3, 5, 7, 19, 21, 23, 25},
        {2, 4, 6, 11, 13, 15, 20, 22, 24},
    };

    // Icons by type — loaded lazily from config + HDB, then cached.
    private static final Map<String, ItemStack> TYPE_ICON_CACHE = new ConcurrentHashMap<>();

    public static final class Holder implements InventoryHolder {
        private final Map<Integer, String> slotToType;
        private final boolean customGameAllowed;
        private Inventory inventory;

        private Holder(Map<Integer, String> slotToType, boolean customGameAllowed) {
            this.slotToType = Collections.unmodifiableMap(slotToType);
            this.customGameAllowed = customGameAllowed;
        }

        public String getTypeForSlot(int slot) { return slotToType.get(slot); }
        public boolean isCloseSlot(int slot)   { return slot == CLOSE_SLOT; }
        public boolean isCustomGameSlot(int slot) { return slot == CUSTOM_GAME_SLOT; }
        public boolean isFavoritesSlot(int slot) { return slot == FAVORITES_SLOT; }
        public boolean isRejoinSlot(int slot) { return slot == REJOIN_SLOT; }
        public boolean isCustomGameAllowed() { return customGameAllowed; }

        @Override public @NonNull Inventory getInventory() { return inventory; }
        private void setInventory(Inventory inventory)     { this.inventory = inventory; }
    }

    public static Inventory build(TropicubeLobby plugin, Player player) {
        Set<String> types = plugin.getLobbyServerManager().getAvailableTemplateTypes();
        Map<Integer, String> slotToType = layoutTypes(types);

        boolean customGameAllowed = customGameAllowed(player);
        Holder holder = new Holder(slotToType, customGameAllowed);
        Inventory inv = Bukkit.createInventory(holder, LangHelper.menuSize("server-type-selector"),
                LangHelper.menuTitle(player, "server-type-selector"));
        holder.setInventory(inv);

        NetworkMenuStyle.applyFrame(inv, player, LangHelper.menuFrame("server-type-selector"));

        for (Map.Entry<Integer, String> e : slotToType.entrySet()) {
            inv.setItem(e.getKey(), buildTypeItem(plugin, player, e.getValue()));
        }

        inv.setItem(CUSTOM_GAME_SLOT, customGameAllowed
                ? new ItemBuilder(Material.COMMAND_BLOCK)
                        .name(LangHelper.get(player, "lobby.selector-custom-name"))
                        .lore(LangHelper.get(player, "lobby.selector-custom-lore"), "",
                                LangHelper.get(player, "lobby.selector-custom-click")).glow(player).build()
                : new ItemBuilder(Material.IRON_DOOR)
                        .name(LangHelper.get(player, "lobby.selector-custom-locked-name"))
                        .lore(LangHelper.get(player, "lobby.selector-custom-locked-lore")).build());

        inv.setItem(FAVORITES_SLOT, new ItemBuilder(Material.NETHER_STAR)
                .name(LangHelper.get(player, "lobby.game-favorites"))
                .lore(LangHelper.get(player, "lobby.game-favorites-action")).build());
        if (plugin.getPlayerLobbyListener().hasRejoinTarget(player.getUniqueId())) {
            inv.setItem(REJOIN_SLOT, new ItemBuilder(Material.ENDER_PEARL)
                    .name(LangHelper.get(player, "lobby.game-rejoin"))
                    .lore(LangHelper.get(player, "lobby.game-rejoin-action")).build());
        }
        inv.setItem(CLOSE_SLOT, ItemBuilder.closeButton(player));
        return inv;
    }

    /** Keeps Beta in the footer and centers the regular game categories independently. */
    static Map<Integer, String> layoutTypes(Collection<String> availableTypes) {
        String betaType = availableTypes.stream()
                .filter(BetaQueueSelectorGUI.TYPE::equalsIgnoreCase)
                .findFirst()
                .orElse(null);
        List<String> sortedTypes = availableTypes.stream()
                .filter(type -> !BetaQueueSelectorGUI.TYPE.equalsIgnoreCase(type))
                .sorted()
                .limit(LAYOUTS.length - 1L)
                .toList();

        int[] slots = LAYOUTS[sortedTypes.size()];
        Map<Integer, String> slotToType = new LinkedHashMap<>();
        for (int i = 0; i < sortedTypes.size(); i++) slotToType.put(slots[i], sortedTypes.get(i));
        if (betaType != null) slotToType.put(BETA_SLOT, betaType);
        return slotToType;
    }

    /** Refreshes all type-icon items in an already-open inventory (in-place, no flicker). */
    public static void refresh(TropicubeLobby plugin, Player player) {
        var topInv = player.getOpenInventory().getTopInventory();
        if (!(topInv.getHolder() instanceof Holder holder)) return;
        for (Map.Entry<Integer, String> e : holder.slotToType.entrySet()) {
            topInv.setItem(e.getKey(), buildTypeItem(plugin, player, e.getValue()));
        }
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    private static ItemStack buildTypeItem(TropicubeLobby plugin, Player player, String type) {
        if (BetaQueueSelectorGUI.TYPE.equalsIgnoreCase(type)) {
            return new ItemBuilder(getTypeIcon(type))
                    .name(LangHelper.get(player, "lobby.game-type-beta"))
                    .lore(
                            LangHelper.get(player, "lobby.beta-category-lore"),
                            LangHelper.get(player, "lobby.beta-category-queues",
                                    plugin.getLobbyServerManager().getTemplatesForType(type).size()),
                            "",
                            LangHelper.get(player, "lobby.beta-category-click"))
                    .glow(player)
                    .build();
        }
        List<LobbyServerManager.ServerInfo> servers = plugin.getLobbyServerManager()
                    .getServersByType(type, player.getUniqueId()).stream()
                .filter(LobbyServerManager.ServerInfo::isListed)
                .toList();
        int totalPlayers  = servers.stream().mapToInt(LobbyServerManager.ServerInfo::playerCount).sum();
        int onlineServers = (int) servers.stream().filter(LobbyServerManager.ServerInfo::isOnline).count();

        List<String> lore = new ArrayList<>();
        lore.add(LangHelper.get(player, "lobby.type-lore-online", onlineServers, servers.size()));
        lore.add(LangHelper.get(player, "lobby.type-lore-players", totalPlayers));
        lore.add("");
        lore.add(LangHelper.get(player, "lobby.game-open-detail"));
        if (!plugin.getLobbyServerManager().getRankedTemplatesForType(type).isEmpty()) {
            lore.add(LangHelper.get(player, "lobby.type-lore-right-click"));
        }
        lore.add(LangHelper.get(player, "lobby.type-lore-shift-left-click"));

        ItemBuilder ib = new ItemBuilder(getTypeIcon(type))
                .name("<yellow>" + displayType(player, type))
                .lore(lore);
        if (onlineServers > 0) ib.glow(player);
        return ib.build();
    }

    private static ItemStack getTypeIcon(String type) {
        String key = type.toLowerCase(Locale.ROOT);
        ItemStack cached = TYPE_ICON_CACHE.get(key);
        if (cached != null) return cached.clone();

        TropicubeLobby lobby = TropicubeLobby.getInstance();
        if (lobby == null) return new ItemStack(Material.PAPER);

        var section = lobby.getConfig().getConfigurationSection("server-types." + key);
        if (section == null) return new ItemStack(Material.PAPER);

        String headId = section.getString("head-id");
        if (headId != null) {
            try {
                if (Bukkit.getPluginManager().getPlugin("TropicubeCore") instanceof TropicubeCore core) {
                    HeadDatabaseAPI hdb = core.getHeadDatabaseManager().getHeadDatabaseAPI();
                    ItemStack head = hdb == null ? null : hdb.getItemHead(headId);
                    if (head != null) {
                        TYPE_ICON_CACHE.put(key, head.clone());
                        return head;
                    }
                }
            } catch (Exception _) {}
        }

        String materialName = section.getString("material");
        if (materialName != null) {
            Material material = Material.matchMaterial(materialName);
            if (material != null) {
                ItemStack item = new ItemStack(material);
                TYPE_ICON_CACHE.put(key, item.clone());
                return item;
            }
        }

        return new ItemStack(Material.PAPER);
    }

    public static String displayType(Player player, String type) {
        if ("SHEEPWARS".equalsIgnoreCase(type)) return LangHelper.get(player, "lobby.game-type-sheepwars");
        if ("FALLENKINGDOMS".equalsIgnoreCase(type)) return LangHelper.get(player, "lobby.game-type-fallenkingdoms");
        if (BetaQueueSelectorGUI.TYPE.equalsIgnoreCase(type)) return LangHelper.get(player, "lobby.game-type-beta");
        if (type == null || type.isBlank()) return LangHelper.get(player, "lobby.game-type-unknown");
        String value = type.toLowerCase(Locale.ROOT).replace('_', ' ').replace('-', ' ');
        return Character.toUpperCase(value.charAt(0)) + value.substring(1);
    }

    private static boolean customGameAllowed(Player player) {
        return Bukkit.getPluginManager().getPlugin("TropicubeCore") instanceof TropicubeCore core
                && core.getPermissionManager().hasPermission(player.getUniqueId(), "tropicube.custom-game.create");
    }
}
