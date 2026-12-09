package fr.tropicube.sheepwars.listener;

import fr.tropicube.sheepwars.TropicubeSheepwars;
import fr.tropicube.sheepwars.game.GameState;
import fr.tropicube.sheepwars.game.LegacyCombatRules;
import fr.tropicube.sheepwars.game.CombatShieldRules;
import fr.tropicube.sheepwars.player.GamePlayer;
import fr.tropicube.sheepwars.player.PlayerKit;
import fr.tropicube.sheepwars.sheep.SheepType;
import fr.tropicube.sheepwars.util.LangHelper;
import fr.tropicube.sheepwars.util.PlayerDisplayName;
import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Bukkit;
import org.bukkit.entity.AbstractArrow;
import org.bukkit.entity.IronGolem;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityRegainHealthEvent;
import org.bukkit.event.entity.EntityShootBowEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractAtEntityEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.plugin.IllegalPluginAccessException;
import org.bukkit.util.Vector;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Level;

/** Applies SheepWars connection, combat, death and interaction rules. */
public class PlayerListener implements Listener {

    private final TropicubeSheepwars plugin;
    private final Map<UUID, Integer> nextMedicHealTick = new HashMap<>();
    private final Map<UUID, Integer> nextCombatFeedbackTick = new HashMap<>();

    public PlayerListener(TropicubeSheepwars plugin) {
        this.plugin = plugin;
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        event.joinMessage(null);
        plugin.getCorePlugin().getNetworkProgressionService().suppressDisplay(player);

        UUID playerId = player.getUniqueId();
        CompletableFuture.allOf(plugin.getPlayerDataManager().loadPlayer(player),
                plugin.getProgressionService().loadMasteries(playerId)).whenComplete((ignored, failure) -> {
            if (failure != null && plugin.isEnabled()) {
                plugin.getLogger().log(Level.WARNING, "Chargement de la maîtrise SheepWars impossible pour " + playerId, failure);
            }
            try {
                plugin.getServer().getScheduler().runTask(plugin, () -> finishJoin(playerId, player));
            } catch (IllegalPluginAccessException ignoredShutdown) {
                // Paper disabled the plugin before the SQL reads finished.
            }
        });
        plugin.getProgressionService().loadSummaryVisibility(playerId);
    }

    private void finishJoin(UUID playerId, Player player) {
        if (plugin.getServer().getPlayer(playerId) != player) return;
        var game = plugin.getGameManager();
        if (game.getGameMaps().isEmpty()) {
            if (player.hasPermission("sheepwars.admin")) {
                plugin.getServer().getScheduler().runTaskLater(plugin, () -> {
                    if (plugin.getServer().getPlayer(playerId) == player) {
                        player.sendMessage(LangHelper.component(player, "sw.arena-not-configured-msg"));
                    }
                }, 20L);
            }
        } else if (game.canJoin()) {
            game.addPlayer(player);
        }
    }

    /** Halves the natural health regeneration of players in-game only. */
    @EventHandler
    public void onRegenerate(EntityRegainHealthEvent event) {
        if (!(event.getEntity() instanceof Player player)) return;
        if (plugin.getGameManager().getPlayer(player) == null) return;
        if (event.getRegainReason() == EntityRegainHealthEvent.RegainReason.SATIATED) {
            event.setAmount(event.getAmount() / 2);
        } else if (event.getAmount() > 0 && plugin.getGameManager().getState() == GameState.PLAYING) {
            combatFeedback(player, "sw.combat-healed");
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        GamePlayer gamePlayer = plugin.getGameManager().getPlayer(player);
        if (gamePlayer != null) {
            plugin.getGameManager().disconnectPlayer(player);
        }
        plugin.getScoreboardManager().clear(player);
        plugin.getPlayerDataManager().unloadPlayer(player.getUniqueId());
        nextCombatFeedbackTick.remove(player.getUniqueId());
        plugin.getCorePlugin().getNetworkProgressionService().releaseDisplay(player.getUniqueId());
        event.quitMessage(null);
    }

    @EventHandler(ignoreCancelled = true)
    public void onShootBow(EntityShootBowEvent event) {
        if (!(event.getEntity() instanceof Player player)
                || !(event.getProjectile() instanceof AbstractArrow arrow)
                || plugin.getGameManager().getPlayer(player) == null) return;
        plugin.getGameManager().getTeamPowerUpManager().markPoisonProjectile(event.getConsumable(), arrow);
    }

    @EventHandler
    public void onInteract(PlayerInteractEvent event) {
        if (!event.getAction().isRightClick()) return;
        Player player = event.getPlayer();

        ItemStack item = event.getItem();
        if (item == null || item.getType() == Material.AIR) return;

        if (plugin.getHotbarLayoutMenu().isSelectorItem(item)) {
            event.setCancelled(true);
            plugin.getHotbarLayoutMenu().open(player);
            return;
        }

        // Class selector item
        if (plugin.getClassKitMenu().isSelectorItem(item)) {
            event.setCancelled(true);
            GameState state = plugin.getGameManager().getState();
            if (state == GameState.PLAYING || state == GameState.ENDING) {
                player.sendMessage(LangHelper.component(player, "sw.no-class-change-ingame"));
                return;
            }
            plugin.getClassKitMenu().openClassMenu(player);
            return;
        }

        // Map vote/pick selector item
        if (plugin.getMapVoteMenu().isSelectorItem(item)) {
            event.setCancelled(true);
            GameState state = plugin.getGameManager().getState();
            if (state == GameState.PLAYING || state == GameState.ENDING) {
                player.sendMessage(LangHelper.component(player, "sw.no-class-change-ingame"));
                return;
            }
            plugin.getMapVoteMenu().open(player);
            return;
        }

        // Team selector item
        if (plugin.getTeamMenu().isSelectorItem(item)) {
            event.setCancelled(true);
            GameState state = plugin.getGameManager().getState();
            if (state == GameState.PLAYING || state == GameState.ENDING) {
                player.sendMessage(LangHelper.component(player, "sw.no-class-change-ingame"));
                return;
            }
            plugin.getTeamMenu().open(player);
            return;
        }

        // Settings and launch reserved for the host or administration.
        if (plugin.getWhitelistMenu().isSelectorItem(item)) {
            event.setCancelled(true);
            if (!plugin.getGameManager().getHostUuid().equals(player.getUniqueId())
                    || !plugin.getGameManager().isPrivateCustomGame()) {
                player.sendMessage(LangHelper.component(player, "sw.cmd-no-permission"));
                player.getInventory().remove(item);
                return;
            }
            GameState state = plugin.getGameManager().getState();
            if (state == GameState.ENDING) return;
            plugin.getWhitelistMenu().open(player);
            return;
        }

        // Settings and launch reserved for the host or administration.
        if (plugin.getGameSettingsMenu().isSelectorItem(item)) {
            event.setCancelled(true);
            if (!plugin.getGameManager().getHostUuid().equals(player.getUniqueId())) {
                player.sendMessage(LangHelper.component(player, "sw.cmd-no-permission"));
                player.getInventory().remove(item);
                return;
            }

            GameState state = plugin.getGameManager().getState();
            if (state == GameState.PLAYING || state == GameState.ENDING) {
                player.sendMessage(LangHelper.component(player, "sw.no-settings-change-ingame"));
                return;
            }
            plugin.getGameSettingsMenu().open(player);
            return;
        }

        // The bed always leaves the match for the main lobby.
        if (plugin.getGameManager().isLeaveItem(item)) {
            event.setCancelled(true);
            plugin.getGameManager().abandonPlayer(player);
            plugin.getGameManager().sendToLobby(player);
            return;
        }

        if (plugin.getGameManager().getState() != GameState.PLAYING) return;

        GamePlayer gp = plugin.getGameManager().getPlayer(player);
        if (gp == null || !gp.isAlive()) return;

        SheepType type = plugin.getSheepManager().getSheepType(item);
        if (type == null) return;

        event.setCancelled(true);
        if (player.isSneaking() && plugin.getSheepManager().sheepPassEnabled()) {
            if (event.getHand() == EquipmentSlot.HAND) plugin.getSheepManager().passSheep(player, null);
            return;
        }
        plugin.getSheepManager().launchSheep(player, type);
        gp.addSheepThrown();
        item.setAmount(item.getAmount() - 1);
    }

    @EventHandler(ignoreCancelled = true)
    public void onSheepPass(PlayerInteractEntityEvent event) {
        Player player = event.getPlayer();
        var sheep = plugin.getSheepManager();
        if (plugin.getGameManager().getState() != GameState.PLAYING || !player.isSneaking()
                || !sheep.sheepPassEnabled() || sheep.getSheepType(player.getInventory().getItemInMainHand()) == null) return;
        event.setCancelled(true);
        if (event.getHand() == EquipmentSlot.HAND) {
            sheep.passSheep(player, event.getRightClicked() instanceof Player target ? target : null);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onSheepPassAt(PlayerInteractAtEntityEvent event) {
        onSheepPass(event);
    }

    /** SUPPORT_ARROWS: arrows heal teammates instead of damaging them.
     * Force Sheep increases melee and ranged damage by 15%. */
    @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
    public void onDamageByEntity(EntityDamageByEntityEvent event) {
        if (plugin.getGameManager().getState() != GameState.PLAYING) return;
        if (!(event.getEntity() instanceof Player target)) return;
        if (event.getCause() == EntityDamageEvent.DamageCause.ENTITY_SWEEP_ATTACK) {
            event.setCancelled(true);
            return;
        }
        // SheepManager already applied the configured ability damage with a player source.
        // Reprocessing that event as a sword hit would replace its damage with 5/6 HP.
        if (plugin.getSheepManager().isApplyingSheepDamage()) return;

        Player shooter;
        boolean isArrow;

        if (event.getDamager() instanceof Projectile projectile && projectile.getShooter() instanceof Player p) {
            if (plugin.getSheepManager().isMeteorFireball(projectile.getUniqueId())) {
                event.setCancelled(true);
                return;
            }
            shooter = p;
            isArrow = projectile instanceof AbstractArrow;
        } else if (event.getDamager() instanceof Player p) {
            shooter = p;
            isArrow = false;
        } else {
            return;
        }

        GamePlayer shooterGp = plugin.getGameManager().getPlayer(shooter);
        GamePlayer targetGp  = plugin.getGameManager().getPlayer(target);
        if (targetGp == null) return;
        if (shooterGp == null) {
            event.setCancelled(true);
            return;
        }

        // An allied arrow heals with SUPPORT_ARROWS; otherwise its damage is canceled.
        if (isArrow && shooterGp.getTeam() == targetGp.getTeam()) {
            event.setCancelled(true);
            if (shooterGp.getKit() == PlayerKit.SUPPORT_ARROWS) {
                int currentTick = org.bukkit.Bukkit.getCurrentTick();
                int availableAt = nextMedicHealTick.getOrDefault(target.getUniqueId(), 0);
                if (currentTick >= availableAt) {
                    target.addPotionEffect(new PotionEffect(PotionEffectType.REGENERATION,
                            (int) Math.round(20 * plugin.getGameManager().masteryEffect(shooterGp,
                                    "regeneration-seconds", plugin.getGameplayBalance().decimal(
                                            "kits.medic-regeneration-seconds"))),
                            plugin.getGameplayBalance().integer("kits.medic-regeneration-amplifier")));
                    nextMedicHealTick.put(target.getUniqueId(), currentTick
                            + (int) Math.round(20 * plugin.getGameManager().masteryEffect(shooterGp,
                                    "medic-cooldown-seconds", plugin.getGameplayBalance().decimal(
                                            "kits.medic-cooldown-seconds"))));
                }
            }
            return;
        }

        if (isArrow) {
            event.setDamage(LegacyCombatRules.bowDamage(event.getDamage(),
                    plugin.getGameplayBalance().decimal("pvp.bow-damage-multiplier"))
                    * plugin.getGameManager().masteryEffect(shooterGp, "bow-multiplier", 1.0));
        } else if (event.getDamager() instanceof Player meleeAttacker
                && shooterGp.getTeam() != targetGp.getTeam()) {
            Material weapon = meleeAttacker.getInventory().getItemInMainHand().getType();
            event.setDamage(LegacyCombatRules.meleeDamage(event.getDamage(),
                    weapon == Material.WOODEN_SWORD, weapon == Material.STONE_SWORD,
                    plugin.getGameplayBalance().decimal("pvp.wooden-sword-damage"),
                    plugin.getGameplayBalance().decimal("pvp.stone-sword-damage"))
                    * plugin.getGameManager().masteryEffect(shooterGp, "melee-multiplier", 1.0));
            Vector previous = target.getVelocity().clone();
            double directionX = target.getX() - meleeAttacker.getX();
            double directionZ = target.getZ() - meleeAttacker.getZ();
            boolean sprinting = meleeAttacker.isSprinting();
            Bukkit.getScheduler().runTask(plugin, () -> {
                if (!target.isOnline() || plugin.getGameManager().getState() != GameState.PLAYING) return;
                var knockback = LegacyCombatRules.knockback(previous.getX(), previous.getY(), previous.getZ(),
                        directionX, directionZ, sprinting,
                        plugin.getGameplayBalance().decimal("pvp.knockback-horizontal"),
                        plugin.getGameplayBalance().decimal("pvp.sprint-knockback-horizontal"),
                        plugin.getGameplayBalance().decimal("pvp.knockback-vertical"));
                target.setVelocity(new Vector(knockback.x(), knockback.y(), knockback.z()));
            });
        }

        // STRENGTH SHEEP: +20% damage against enemies
        if (shooterGp.getTeam() != targetGp.getTeam()
                && !plugin.getSheepManager().isApplyingSheepDamage()
                && plugin.getSheepManager().hasStrengthBuff(shooter.getUniqueId())) {
            event.setDamage(event.getDamage()
                    * plugin.getGameplayBalance().decimal("kits.strength-damage-multiplier"));
        }
    }

    /** Applies the configured duration because vanilla divides tipped-arrow durations on impact. */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBonusPoisonArrowHit(EntityDamageByEntityEvent event) {
        if (!(event.getEntity() instanceof Player target)
                || !(event.getDamager() instanceof AbstractArrow arrow)
                || !(arrow.getShooter() instanceof Player shooter)
                || !plugin.getGameManager().getTeamPowerUpManager().isPoisonProjectile(arrow)) return;
        GamePlayer shooterPlayer = plugin.getGameManager().getPlayer(shooter);
        GamePlayer targetPlayer = plugin.getGameManager().getPlayer(target);
        if (plugin.getGameManager().getState() != GameState.PLAYING
                || shooterPlayer == null || targetPlayer == null || !targetPlayer.isAlive()
                || shooterPlayer.getTeam() == targetPlayer.getTeam()) return;
        target.addPotionEffect(plugin.getGameManager().getTeamPowerUpManager().poisonArrowEffect(), true);
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onDeath(PlayerDeathEvent event) {
        Player player = event.getPlayer();
        GamePlayer gp = plugin.getGameManager().getPlayer(player);
        if (gp == null) return;

        event.setCancelled(true);
        event.deathMessage(null);
        event.getDrops().clear();
        event.setDroppedExp(0);

        Player killer = player.getKiller();
        plugin.getGameManager().onPlayerDeath(player, killer);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onDamage(EntityDamageEvent event) {
        if ((event.getEntity() instanceof Player || event.getEntity() == plugin.getGameManager().trainingTarget())
                && plugin.getSheepManager().isCreatingSheepExplosion()
                && (event.getCause() == EntityDamageEvent.DamageCause.BLOCK_EXPLOSION
                || event.getCause() == EntityDamageEvent.DamageCause.ENTITY_EXPLOSION)) {
            event.setCancelled(true);
            return;
        }

        if (!(event.getEntity() instanceof Player player)) return;

        if (plugin.getGameManager().getState() != GameState.PLAYING) {
            event.setCancelled(true);
            return;
        }

        GamePlayer gp = plugin.getGameManager().getPlayer(player);
        if (gp == null) {
            event.setCancelled(true);
            return;
        }
        if (!gp.isAlive()) {
            event.setCancelled(true);
            return;
        }

        Player attacker = hostileAttacker(event);
        boolean hostile = attacker != null && plugin.getGameManager().getPlayer(attacker) != null
                && plugin.getGameManager().getPlayer(attacker).getTeam() != gp.getTeam();
        boolean shielded = plugin.getGameManager().isShielded(player.getUniqueId());
        if (shielded && hostile) {
            event.setDamage(CombatShieldRules.reduce(event.getDamage(),
                    plugin.getGameplayBalance().decimal("sheep.shield.reduction"), true, true));
            combatFeedback(player, "sw.combat-shielded");
        }

        // Everyone takes half fall damage; the tank specialist takes 35% of vanilla.
        if (event.getCause() == EntityDamageEvent.DamageCause.FALL) {
            if (gp.getKit() == PlayerKit.TANK_FALL) {
                event.setDamage(event.getDamage()
                        * plugin.getGameManager().masteryEffect(gp, "fall-damage-multiplier",
                                plugin.getGameplayBalance().decimal("kits.tank-fall-damage-multiplier")));
            } else {
                event.setDamage(event.getDamage()
                        * plugin.getGameplayBalance().decimal("kits.normal-fall-damage-multiplier"));
            }
        }


        if (player.getHealth() - event.getFinalDamage() <= 0) {
            event.setCancelled(true);
            Player killer = event.getDamageSource().getCausingEntity() instanceof Player causingPlayer
                    ? causingPlayer : player.getKiller();
            plugin.getGameManager().onPlayerDeath(player, killer);
        } else if (hostile && event.getFinalDamage() > 0) {
            combatFeedback(attacker, "sw.combat-hit");
        }
    }

    private Player hostileAttacker(EntityDamageEvent event) {
        if (!(event instanceof EntityDamageByEntityEvent entityEvent)) return null;
        if (entityEvent.getDamager() instanceof Player player) return player;
        if (entityEvent.getDamager() instanceof Projectile projectile
                && projectile.getShooter() instanceof Player player) return player;
        if (entityEvent.getDamager() instanceof IronGolem golem) {
            var data = plugin.getSheepManager().getGolem(golem.getUniqueId());
            if (data != null) return Bukkit.getPlayer(data.throwerUUID());
        }
        return null;
    }

    private void combatFeedback(Player player, String key) {
        int tick = Bukkit.getCurrentTick();
        if (tick < nextCombatFeedbackTick.getOrDefault(player.getUniqueId(), 0)) return;
        nextCombatFeedbackTick.put(player.getUniqueId(), tick + 10);
        player.sendActionBar(LangHelper.component(player, key));
        player.playSound(player.getLocation(), org.bukkit.Sound.BLOCK_NOTE_BLOCK_PLING, 0.25F, 1.5F);
    }

    @EventHandler
    public void onMove(PlayerMoveEvent event) {
        // Only recheck the height after an actual vertical block change.
        if (event.getFrom().getBlockY() <= event.getTo().getBlockY()) return;

        GameState state = plugin.getGameManager().getState();

        if (state == GameState.PLAYING) {
            GamePlayer gp = plugin.getGameManager().getPlayer(event.getPlayer());
            var map = plugin.getGameManager().getSelectedMap();
            if (gp != null && gp.isAlive() && map != null
                    && map.getHazards().voidKillEnabled()
                    && event.getTo().getY() < map.getVoidLimit()) {
                plugin.getGameManager().onPlayerDeath(event.getPlayer(), null);
            }
            return;
        }

        if (state != GameState.WAITING && state != GameState.STARTING) return;

        Location lobby = plugin.getGameManager().getLobby();
        if (lobby == null) return;

        if (event.getTo().getY() < plugin.getGameManager().getLobbyVoidLimit()) {
            event.getPlayer().teleport(lobby);
            plugin.getGameManager().clearMomentum(event.getPlayer());
        }
    }

    @EventHandler
    public void onRespawn(PlayerRespawnEvent event) {
        Player player = event.getPlayer();
        GamePlayer gp = plugin.getGameManager().getPlayer(player);
        if (gp != null && plugin.getGameManager().getLobby() != null) {
            event.setRespawnLocation(plugin.getGameManager().getLobby());
        }
    }

    @EventHandler
    public void onChat(AsyncChatEvent event) {
        Player player = event.getPlayer();
        GamePlayer gp = plugin.getGameManager().getPlayer(player);
        if (gp == null || gp.getTeam() == null) return;

        if (plugin.getGameManager().getMode().ranked()) {
            event.viewers().removeIf(viewer -> viewer instanceof Player target
                    && Optional.ofNullable(plugin.getGameManager().getPlayer(target))
                    .map(GamePlayer::getTeam).filter(team -> team == gp.getTeam()).isEmpty());
        }

        Component prefix = Component.text(LangHelper.get(player, gp.getTeam().languageKey()), gp.getTeam().getColor(),
                        TextDecoration.BOLD)
                .append(Component.text(" " + PlayerDisplayName.resolve(player) + " > ", NamedTextColor.DARK_GRAY)
                        .decoration(TextDecoration.BOLD, false));

        event.renderer((_, _, message, _) ->
                prefix.append(message.colorIfAbsent(NamedTextColor.GRAY)));
    }
}
