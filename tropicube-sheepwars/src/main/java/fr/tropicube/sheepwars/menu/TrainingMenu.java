package fr.tropicube.sheepwars.menu;

import fr.tropicube.core.menu.NetworkMenuStyle;
import fr.tropicube.sheepwars.TropicubeSheepwars;
import fr.tropicube.sheepwars.game.GameState;
import fr.tropicube.sheepwars.sheep.SheepType;
import fr.tropicube.sheepwars.util.ItemBuilder;
import fr.tropicube.sheepwars.util.LangHelper;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Allows a living trainee to take a particular sheep without altering their persistent loadout. */
public final class TrainingMenu implements Listener {
    private static final List<SheepType> PRACTICE_SHEEP = List.of(
            SheepType.TNT, SheepType.FIRE, SheepType.FRAGMENTATION, SheepType.METEOR, SheepType.BOARDING);
    private final TropicubeSheepwars plugin;
    private final NamespacedKey selector;

    public TrainingMenu(TropicubeSheepwars plugin) {
        this.plugin = plugin;
        selector = new NamespacedKey(plugin, "training_selector");
    }

    public void giveSelector(Player player) {
        player.getInventory().addItem(selectorItem(player));
        player.sendMessage(LangHelper.component(player, "sw.training-guide"));
    }

    private ItemStack selectorItem(Player player) {
        return new ItemBuilder(Material.BOOK)
                .name(LangHelper.component(player, "sw.training-title"))
                .lore(LangHelper.component(player, "sw.training-guide"))
                .persistentData(selector, PersistentDataType.BYTE, (byte) 1).build();
    }

    public void refreshLanguage(Player player) {
        if (!canUse(player)) return;
        for (int slot = 0; slot < player.getInventory().getSize(); slot++) {
            if (isSelector(player.getInventory().getItem(slot))) {
                player.getInventory().setItem(slot, selectorItem(player));
            }
        }
        if (player.getOpenInventory().getTopInventory().getHolder() instanceof Screen) open(player);
    }

    public void open(Player player) {
        if (!canUse(player)) {
            player.sendMessage(LangHelper.component(player, "sw.training-unavailable"));
            return;
        }
        var screen = new Screen();
        screen.inventory = Bukkit.createInventory(screen, 54, LangHelper.component(player, "sw.training-title"));
        NetworkMenuStyle.applyFrame(screen.inventory, player, "network");
        for (int index = 0; index < PRACTICE_SHEEP.size(); index++) {
            int slot = 20 + index;
            SheepType type = PRACTICE_SHEEP.get(index);
            screen.types.put(slot, type);
            screen.inventory.setItem(slot, plugin.getSheepManager().createSheepItem(type, player));
        }
        screen.inventory.setItem(53, NetworkMenuStyle.close(LangHelper.component(player, "lobby.close-button"),
                LangHelper.component(player, "lobby.close-button-lore")));
        player.openInventory(screen.inventory);
    }

    @EventHandler
    public void interact(PlayerInteractEvent event) {
        if (event.getHand() != EquipmentSlot.HAND || !event.getAction().isRightClick() || !isSelector(event.getItem())) return;
        event.setCancelled(true);
        open(event.getPlayer());
    }

    @EventHandler
    public void click(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof Screen screen)) return;
        event.setCancelled(true);
        if (event.getClick() != ClickType.LEFT || !(event.getWhoClicked() instanceof Player player)) return;
        int slot = event.getRawSlot();
        SheepType type = screen.types.get(slot);
        if (type == null && slot != 53) return;
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (player.getOpenInventory().getTopInventory() != screen.inventory) return;
            if (slot == 53 || !canUse(player)) {
                player.closeInventory();
            } else if (plugin.getSheepManager().countStoredSheep(player)
                    >= plugin.getGameplayBalance().integer("global.max-stored-sheep")
                    || !plugin.getGameManager().giveCombatSheep(player, type)) {
                player.sendMessage(LangHelper.component(player, "sw.training-inventory-full"));
            } else {
                player.closeInventory();
            }
        });
    }

    @EventHandler
    public void drag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof Screen) event.setCancelled(true);
    }

    private boolean isSelector(ItemStack item) {
        return item != null && item.hasItemMeta()
                && item.getItemMeta().getPersistentDataContainer().has(selector, PersistentDataType.BYTE);
    }

    private boolean canUse(Player player) {
        var game = plugin.getGameManager();
        var participant = game.getPlayer(player);
        return game.isTraining() && game.getState() == GameState.PLAYING
                && participant != null && participant.isAlive();
    }

    private static final class Screen implements InventoryHolder {
        private final Map<Integer, SheepType> types = new HashMap<>();
        private Inventory inventory;

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }
}
