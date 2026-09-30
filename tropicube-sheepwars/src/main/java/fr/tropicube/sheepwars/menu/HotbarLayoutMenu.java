package fr.tropicube.sheepwars.menu;

import fr.tropicube.core.menu.NetworkMenuStyle;
import fr.tropicube.sheepwars.TropicubeSheepwars;
import fr.tropicube.sheepwars.game.GameState;
import fr.tropicube.sheepwars.player.HotbarLayout;
import fr.tropicube.sheepwars.util.ItemBuilder;
import fr.tropicube.sheepwars.util.LangHelper;
import fr.tropicube.language.PlaceholderValues;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Waiting-room editor for the four persistent combat item positions. */
public final class HotbarLayoutMenu implements Listener {
    private final TropicubeSheepwars plugin;
    private final NamespacedKey selectorKey;
    private final Map<UUID, Inventory> open = new HashMap<>();
    private final Map<UUID, HotbarLayout.Role> selected = new HashMap<>();

    public HotbarLayoutMenu(TropicubeSheepwars plugin) {
        this.plugin = plugin;
        this.selectorKey = new NamespacedKey(plugin, "combat_hotbar_item");
    }

    public ItemStack createSelectorItem(Player player) {
        return new ItemBuilder(Material.COMPARATOR)
                .name(LangHelper.component(player, "sw.hotbar-selector-name"))
                .lore(LangHelper.component(player, "sw.hotbar-selector-lore"))
                .persistentData(selectorKey, PersistentDataType.BYTE, (byte) 1).build();
    }

    public boolean isSelectorItem(ItemStack item) {
        return item != null && item.hasItemMeta()
                && item.getItemMeta().getPersistentDataContainer().has(selectorKey, PersistentDataType.BYTE);
    }

    public void open(Player player) {
        GameState state = plugin.getGameManager().getState();
        if (state != GameState.WAITING && state != GameState.STARTING) return;
        Inventory inventory = Bukkit.createInventory(null, LangHelper.menuSize("combat-hotbar"),
                LangHelper.menuTitle(player, "combat-hotbar"));
        NetworkMenuStyle.applyFrame(inventory, player, LangHelper.menuFrame("combat-hotbar"));
        selected.put(player.getUniqueId(), HotbarLayout.Role.SWORD);
        open.put(player.getUniqueId(), inventory);
        render(player, inventory);
        player.openInventory(inventory);
    }

    private void render(Player player, Inventory inventory) {
        HotbarLayout layout = plugin.getPlayerDataManager().getLayout(player.getUniqueId());
        HotbarLayout.Role active = selected.get(player.getUniqueId());
        HotbarLayout.Role[] roles = HotbarLayout.Role.values();
        int[] roleSlots = {10, 12, 14, 16};
        Material[] materials = {Material.WOODEN_SWORD, Material.BOW, Material.ARROW, Material.WHITE_WOOL};
        for (int index = 0; index < roles.length; index++) {
            HotbarLayout.Role role = roles[index];
            inventory.setItem(roleSlots[index], NetworkMenuStyle.item(materials[index],
                    LangHelper.component(player, roleKey(role)),
                    LangHelper.component(player, role == active ? "sw.hotbar-role-active" : "sw.hotbar-role-choose"),
                    LangHelper.component(player, "sw.hotbar-current-slot", PlaceholderValues.of("slot", layout.slot(role) + 1))));
        }
        for (int slot = 0; slot < 9; slot++) {
            boolean assigned = layout.slot(active) == slot;
            inventory.setItem(27 + slot, NetworkMenuStyle.item(assigned ? Material.LIME_DYE : Material.GRAY_DYE,
                    LangHelper.component(player, "sw.hotbar-slot-name", PlaceholderValues.of("slot", slot + 1)),
                    LangHelper.component(player, assigned ? "sw.hotbar-slot-current" : "sw.hotbar-slot-choose")));
        }
        inventory.setItem(36, NetworkMenuStyle.back(LangHelper.component(player, "sw.settings-back"),
                LangHelper.component(player, "sw.hotbar-back-lore")));
        inventory.setItem(44, NetworkMenuStyle.close(LangHelper.component(player, "sw.hotbar-close"),
                LangHelper.component(player, "sw.hotbar-close-lore")));
    }

    private String roleKey(HotbarLayout.Role role) {
        return switch (role) {
            case SWORD -> "sw.hotbar-role-sword";
            case BOW -> "sw.hotbar-role-bow";
            case ARROW -> "sw.hotbar-role-arrow";
            case SHEEP -> "sw.hotbar-role-sheep";
        };
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) return;
        Inventory inventory = open.get(player.getUniqueId());
        if (inventory == null || event.getView().getTopInventory() != inventory) return;
        event.setCancelled(true);
        if (event.getClickedInventory() != inventory || !event.isLeftClick()) return;
        GameState state = plugin.getGameManager().getState();
        if (state != GameState.WAITING && state != GameState.STARTING) {
            player.closeInventory();
            return;
        }
        int slot = event.getSlot();
        int[] roleSlots = {10, 12, 14, 16};
        for (int index = 0; index < roleSlots.length; index++) {
            if (slot != roleSlots[index]) continue;
            selected.put(player.getUniqueId(), HotbarLayout.Role.values()[index]);
            render(player, inventory);
            return;
        }
        if (slot >= 27 && slot <= 35) {
            HotbarLayout layout = plugin.getPlayerDataManager().getLayout(player.getUniqueId())
                    .with(selected.get(player.getUniqueId()), slot - 27);
            plugin.getPlayerDataManager().updateLayout(player.getUniqueId(), layout);
            render(player, inventory);
        } else if (slot == 36 || slot == 44) {
            player.closeInventory();
        }
    }

    @EventHandler
    public void onClose(InventoryCloseEvent event) {
        UUID playerId = event.getPlayer().getUniqueId();
        if (open.get(playerId) != event.getInventory()) return;
        open.remove(playerId);
        selected.remove(playerId);
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        Inventory inventory = open.get(event.getWhoClicked().getUniqueId());
        if (inventory != null && event.getView().getTopInventory() == inventory
                && event.getRawSlots().stream().anyMatch(slot -> slot < inventory.getSize())) {
            event.setCancelled(true);
        }
    }

    public void refreshLanguage(Player player) {
        if (open.containsKey(player.getUniqueId())) open(player);
    }
}
