package fr.tropicube.lobby.listeners;

import fr.tropicube.core.util.MessageStyle;
import fr.tropicube.core.TropicubeCore;
import fr.tropicube.core.network.GameFavorites.Mode;
import fr.tropicube.lobby.TropicubeLobby;
import fr.tropicube.lobby.gui.*;
import fr.tropicube.lobby.utils.LangHelper;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.InventoryHolder;

import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Handles all clicks in Tropicube Lobby GUIs.
 *
 * <p> GUI detection is based on the custom {@link InventoryHolder} of each inventory
 * rather than on the GuiManager map {@code openGuis}. This ensures that the event is
 * always canceled as soon as one of our inventories is visible, even if the map would be out of sync.
 */
public class GuiClickListener implements Listener {

    enum TypeSelectorAction {
        GAME_DETAILS,
        RANKED,
        PUBLIC_INSTANCES,
        NONE
    }

    private final TropicubeLobby plugin;

    public GuiClickListener(TropicubeLobby plugin) {
        this.plugin = plugin;
    }

    // ── Inventory Events ─────────────────────── ───────────────────────

    @EventHandler
    public void onInventoryClick(InventoryClickEvent e) {
        if (!(e.getWhoClicked() instanceof Player player)) return;

        // Identification by holder — reliable even if the GuiManager map is out of sync.
        InventoryHolder holder = e.getInventory().getHolder();
        if (!isOurGui(holder)) return;

        // Cancel BEFORE any filtering: prevents picking up of items, shift-click, etc.
        e.setCancelled(true);

        if (e.getCurrentItem() == null) return;

        // Click in the lower part (player inventory) → canceled but without GUI action.
        if (e.getClickedInventory() == null || e.getClickedInventory() == player.getInventory()) return;

        int slot = e.getRawSlot();

        switch (holder) {
            case ServerTypeSelectorGUI.Holder typeHolder -> handleTypeSelector(player, slot, typeHolder, e.getClick());
            case ServerSelectorGUI.Holder serverHolder -> {
                if (e.getClick() != ClickType.LEFT) return;
                String selected = serverHolder.getServerForSlot(slot);
                whileViewing(player, serverHolder, () -> {
                    if (Objects.equals(selected, serverHolder.getServerForSlot(slot))) handleServerSelector(player, slot, serverHolder);
                });
            }
            case RankedSelectorGUI.Holder rankedHolder -> {
                if (e.getClick() != ClickType.LEFT) return;
                String selected = rankedHolder.templateAt(slot);
                whileViewing(player, rankedHolder, () -> {
                    if (Objects.equals(selected, rankedHolder.templateAt(slot))) handleRankedSelector(player, slot, rankedHolder);
                });
            }
            case BetaQueueSelectorGUI.Holder betaHolder -> handleBetaSelector(player, slot, betaHolder);
            case LanguageSelectorGUI.Holder _ -> handleLanguageSelector(player, slot);
            case SettingsGUI.Holder _ -> handleSettings(player, slot);
            case VipShopGUI.Holder shopHolder -> handleVipShop(player, slot, shopHolder);
            case CustomGameGUI.Holder customHolder -> handleCustomGame(player, slot, customHolder);
            case FallenKingdomsCustomGameGUI.Holder fkHolder -> handleFallenKingdomsCustomGame(player,slot,fkHolder,e.getClick());
            case CustomGameTypeGUI.Holder customTypeHolder -> handleCustomGameType(player, slot, customTypeHolder);
            case SocialGUI.Holder socialHolder -> handleSocial(player, slot, socialHolder, e.getClick());
            case FriendRequestsGUI.Holder requestsHolder ->
                    handleFriendRequests(player, slot, requestsHolder, e.getClick());
            case PartyInvitesGUI.Holder invitesHolder ->
                    handlePartyInvites(player, slot, invitesHolder, e.getClick());
            default -> {
            }
        }
    }

    /** Prevents items from being dragged into our inventories. */
    @EventHandler
    public void onInventoryDrag(InventoryDragEvent e) {
        if (!(e.getWhoClicked() instanceof Player)) return;
        if (isOurGui(e.getInventory().getHolder())) e.setCancelled(true);
    }

    @EventHandler
    public void onInventoryClose(InventoryCloseEvent e) {
        if (!(e.getPlayer() instanceof Player player)) return;
        if (!isOurGui(e.getView().getTopInventory().getHolder())) return;

        // Delayed by one tick: if another GUI opens in the same transition (ex: TypeSelector → ServerSelector),
        // its holder will be visible on the next tick → we do not clean it wrongly.
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (!isOurGui(player.getOpenInventory().getTopInventory().getHolder())) {
                plugin.getGuiManager().closeGui(player);
            }
        });
    }

    // ── Identification ───────────────────────────────────────────────────────

    /** @return true if this holder belongs to one of our Tropicube GUIs. */
    public static boolean isOurGui(InventoryHolder holder) {
        return holder instanceof ServerTypeSelectorGUI.Holder
            || holder instanceof ServerSelectorGUI.Holder
            || holder instanceof LanguageSelectorGUI.Holder
            || holder instanceof SettingsGUI.Holder
            || holder instanceof VipShopGUI.Holder
            || holder instanceof CustomGameGUI.Holder
            || holder instanceof FallenKingdomsCustomGameGUI.Holder
            || holder instanceof CustomGameTypeGUI.Holder
            || holder instanceof SocialGUI.Holder
            || holder instanceof FriendRequestsGUI.Holder
            || holder instanceof PartyInvitesGUI.Holder
            || holder instanceof RankedSelectorGUI.Holder
            || holder instanceof BetaQueueSelectorGUI.Holder;
    }

    // ── Handlers ────────────────────────────────────────────────────────────

    private void handleTypeSelector(Player player, int slot, ServerTypeSelectorGUI.Holder typeHolder,
                                    ClickType click) {
        if (typeHolder.isCloseSlot(slot)) {
            player.closeInventory();
            return;
        }

        if (typeHolder.isFavoritesSlot(slot)) {
            if (click == ClickType.LEFT) whileViewing(player, typeHolder,
                    () -> plugin.getDiscoveryMenus().openFavorites(player, 0));
            return;
        }
        if (typeHolder.isRejoinSlot(slot)) {
            if (click == ClickType.LEFT && plugin.getPlayerLobbyListener().hasRejoinTarget(player.getUniqueId())) whileViewing(player, typeHolder, () -> {
                player.closeInventory();
                player.performCommand("rejoin");
            });
            return;
        }

        if (typeHolder.isCustomGameSlot(slot)) {
            if (typeHolder.isCustomGameAllowed()) plugin.getGuiManager().openCustomGameTypeMenu(player);
            else player.sendMessage(LangHelper.component(player, "lobby.selector-custom-locked-message"));
            return;
        }

        String type = typeHolder.getTypeForSlot(slot);
        if (type == null) return;

        if (BetaQueueSelectorGUI.TYPE.equalsIgnoreCase(type)) {
            if (typeSelectorAction(click) != TypeSelectorAction.NONE) plugin.getGuiManager().openBetaSelector(player);
            return;
        }

        switch (typeSelectorAction(click)) {
            case GAME_DETAILS -> whileViewing(player, typeHolder, () -> plugin.getDiscoveryMenus().openGame(player, type));
            case RANKED -> {
                if (plugin.getLobbyServerManager().getRankedTemplatesForType(type).isEmpty()) {
                    player.sendMessage(LangHelper.component(player, "lobby.ranked-unavailable-for-game"));
                } else {
                    plugin.getGuiManager().openRankedSelector(player, type);
                }
            }
            case PUBLIC_INSTANCES -> plugin.getGuiManager().openServerSelector(player, type, 0);
            case NONE -> {
            }
        }
    }

    private void whileViewing(Player player, InventoryHolder holder, Runnable action) {
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (player.isOnline() && player.getOpenInventory().getTopInventory().getHolder() == holder) action.run();
        });
    }

    /**
     * Resolves the game-menu action without depending on a live Paper inventory.
     * Shift-left must be checked before {@link ClickType#isLeftClick()} because Paper
     * includes it in left clicks. Middle click remains as a defensive compatibility path,
     * although the vanilla client only sends that action in creative mode.
     */
    static TypeSelectorAction typeSelectorAction(ClickType click) {
        if (click == ClickType.SHIFT_LEFT || click == ClickType.MIDDLE) {
            return TypeSelectorAction.PUBLIC_INSTANCES;
        }
        if (click.isLeftClick()) return TypeSelectorAction.GAME_DETAILS;
        if (click.isRightClick()) return TypeSelectorAction.RANKED;
        return TypeSelectorAction.NONE;
    }

    private void handleRankedSelector(Player player, int slot, RankedSelectorGUI.Holder holder) {
        if (slot == RankedSelectorGUI.CLOSE_SLOT) { player.closeInventory(); return; }
        if (slot == RankedSelectorGUI.BACK_SLOT) { plugin.getGuiManager().openServerTypeSelector(player); return; }
        if (slot == RankedSelectorGUI.CANCEL_SLOT) {
            plugin.getLobbyServerManager().cancelMatchmaking(player);
            player.sendMessage(LangHelper.component(player, "lobby.ranked-cancelled"));
            var origin = player.getOpenInventory().getTopInventory();
            Bukkit.getScheduler().runTaskLater(plugin, () -> {
                if (player.isOnline() && player.getOpenInventory().getTopInventory() == origin)
                    plugin.getGuiManager().openRankedSelector(player, holder.type());
            }, 2L);
            return;
        }
        String template = holder.templateAt(slot);
        if (template == null) return;
        plugin.getLobbyServerManager().getTemplate(template)
                .ifPresent(info -> plugin.getGuiManager().playMode(player, new Mode(holder.type(), info.mode())));
    }

    private void handleServerSelector(Player player, int slot, ServerSelectorGUI.Holder serverHolder) {
        switch (slot) {
            case ServerSelectorGUI.SLOT_CLOSE -> {
                player.closeInventory();
                return;
            }
            case ServerSelectorGUI.SLOT_BACK -> {
                plugin.getGuiManager().openServerTypeSelector(player);
                return;
            }
            case ServerSelectorGUI.SLOT_BEST -> {
                if (serverHolder.getFilter() == ServerSelectorGUI.Filter.CUSTOM) return;
                plugin.getLobbyServerManager().getBestQuickPlayServer(
                        serverHolder.getType(), player.getUniqueId()).ifPresentOrElse(
                        s -> {
                            player.closeInventory();
                            player.sendMessage(LangHelper.component(player, "lobby.game-connecting", s.templateName()));
                            plugin.getLobbyServerManager().connectToServer(player, s.id());
                        },
                        () -> player.sendMessage(LangHelper.component(player, "lobby.no-server"))
                );
                return;
            }
            case ServerSelectorGUI.SLOT_FILTER -> {
                serverHolder.nextFilter();
                plugin.getGuiManager().openServerSelector(
                        player, serverHolder.getType(), 0, serverHolder.getFilter());
                return;
            }
            case ServerSelectorGUI.SLOT_PREV -> {
                if (serverHolder.hasPrevPage()) {
                    plugin.getGuiManager().openServerSelector(
                            player, serverHolder.getType(), serverHolder.getPage() - 1, serverHolder.getFilter());
                }
                return;
            }
            case ServerSelectorGUI.SLOT_NEXT -> {
                if (serverHolder.hasNextPage()) {
                    plugin.getGuiManager().openServerSelector(
                            player, serverHolder.getType(), serverHolder.getPage() + 1, serverHolder.getFilter());
                }
                return;
            }
        }

        // Click on a server
        String serverId = serverHolder.getServerForSlot(slot);
        if (serverId == null) return;

        plugin.getLobbyServerManager().getServer(serverId).ifPresentOrElse(
                s -> {
                    if (!s.isVisibleTo(player.getUniqueId())) {
                        player.sendMessage(LangHelper.component(player, "lobby.server-not-found"));
                        return;
                    }
                    if (!s.isOnline()) {
                        player.sendMessage(LangHelper.component(player, "lobby.server-offline"));
                        return;
                    }
                    if (s.isFull()) {
                        player.sendMessage(LangHelper.component(player, "lobby.server-full", s.templateName()));
                        return;
                    }
                    if (!s.isJoinable()) {
                        player.sendMessage(LangHelper.component(player, "lobby.server-unavailable"));
                        return;
                    }
                    player.closeInventory();
                    player.sendMessage(LangHelper.component(player, "lobby.game-connecting", s.templateName()));
                    plugin.getLobbyServerManager().connectToServer(player, serverId);
                },
                () -> player.sendMessage(LangHelper.component(player, "lobby.server-not-found"))
        );
    }

    private void handleLanguageSelector(Player player, int slot) {
        if (slot == LanguageSelectorGUI.CLOSE_SLOT) {
            player.closeInventory();
            return;
        }

        String langCode = LanguageSelectorGUI.getLangForSlot(slot);
        if (langCode == null) return;

        boolean changed = setPlayerLanguage(player, langCode);
        player.closeInventory();
        player.sendMessage(LangHelper.component(player, changed ? "lobby.lang-changed" : "lobby.lang-unavailable"));
        if (changed) {
            plugin.getPlayerLobbyListener().setupHotbar(player);
            plugin.getScoreboardManager().setup(player);
        }
    }

    private void handleSettings(Player player, int slot) {
        if (slot == SettingsGUI.CLOSE_SLOT) {
            player.closeInventory();
            return;
        }
        if (slot == SettingsGUI.LANGUAGE_SLOT) {
            plugin.getGuiManager().openLanguageSelector(player);
            return;
        }
        if (slot == SettingsGUI.VISIBILITY_SLOT || slot == SettingsGUI.HINTS_SLOT
                || slot == SettingsGUI.PROFILE_VISIBILITY_SLOT || slot == SettingsGUI.MESSAGE_PRIVACY_SLOT
                || slot == SettingsGUI.GLOBAL_CHAT_SLOT || slot == SettingsGUI.EFFECTS_SLOT) {
            if (!(Bukkit.getPluginManager().getPlugin("TropicubeCore") instanceof TropicubeCore core)) return;
            UUID playerId = player.getUniqueId();
            core.getPlayerPreferenceService().load(playerId).thenCompose(current -> {
                var visibility = current.lobbyVisibility();
                if (slot == SettingsGUI.VISIBILITY_SLOT) {
                    var values = fr.tropicube.core.network.PlayerPreferenceService.LobbyVisibility.values();
                    visibility = values[(visibility.ordinal() + 1) % values.length];
                }
                var profileVisibility = current.profileVisibility();
                if (slot == SettingsGUI.PROFILE_VISIBILITY_SLOT) {
                    var values = fr.tropicube.core.network.PlayerPreferenceService.ProfileVisibility.values();
                    profileVisibility = values[(profileVisibility.ordinal() + 1) % values.length];
                }
                var messagePrivacy = current.messagePrivacy();
                if (slot == SettingsGUI.MESSAGE_PRIVACY_SLOT) {
                    var values = fr.tropicube.core.network.PlayerPreferenceService.MessagePrivacy.values();
                    messagePrivacy = values[(messagePrivacy.ordinal() + 1) % values.length];
                }
                var updated = new fr.tropicube.core.network.PlayerPreferenceService.Preferences(
                        profileVisibility, messagePrivacy,
                        slot == SettingsGUI.GLOBAL_CHAT_SLOT ? !current.globalChatEnabled() : current.globalChatEnabled(),
                        visibility, slot == SettingsGUI.HINTS_SLOT ? !current.contextualHelp() : current.contextualHelp(),
                        slot == SettingsGUI.EFFECTS_SLOT ? !current.lobbyEffectsEnabled() : current.lobbyEffectsEnabled());
                return core.getPlayerPreferenceService().save(playerId, updated);
            }).thenRun(() -> {
                core.getRedisManager().publishPlayerEvent("PREFERENCES_CHANGED", playerId.toString());
                Bukkit.getScheduler().runTask(plugin, () -> {
                    Player online = Bukkit.getPlayer(playerId);
                    if (online != null) plugin.getGuiManager().openSettings(online);
                });
            });
            return;
        }
        if (slot != SettingsGUI.AUTO_REPLAY_SLOT) return;
        UUID playerId = player.getUniqueId();
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            int current = plugin.getRedisManager().getAutoReplayRemaining(playerId);
            plugin.getRedisManager().setAutoReplay(playerId, current < 0, plugin.getAutoReplayBatchSize());
            Bukkit.getScheduler().runTask(plugin, () -> {
                Player online = Bukkit.getPlayer(playerId);
                if (online != null) plugin.getGuiManager().openSettings(online);
            });
        });
    }

    private void handleVipShop(Player player, int slot, VipShopGUI.Holder holder) {
        if (holder.view() == VipShopGUI.View.CONFIRM) {
            if (slot == VipShopGUI.CONFIRM_CLOSE_SLOT) player.closeInventory();
            else if (slot == VipShopGUI.CONFIRM_CANCEL_SLOT) plugin.getGuiManager().openVipGrades(player);
            else if (slot == VipShopGUI.CONFIRM_SLOT) purchaseVipGrade(player, holder.gradeKey());
            return;
        }
        if (holder.view() == VipShopGUI.View.HOME) {
            if (slot == VipShopGUI.HOME_CLOSE_SLOT) player.closeInventory();
            else if (slot == VipShopGUI.HOME_COSMETICS_SLOT) plugin.getCosmeticMenus().openShop(player);
            else if (slot == VipShopGUI.HOME_GRADES_SLOT) plugin.getGuiManager().openVipGrades(player);
            return;
        }
        if (slot == VipShopGUI.GRADES_CLOSE_SLOT) {
            player.closeInventory();
            return;
        }
        if (slot == VipShopGUI.GRADES_BACK_SLOT) {
            plugin.getGuiManager().openVipShop(player);
            return;
        }

        String gradeKey = VipShopGUI.getEntryForSlot(slot);
        if (gradeKey == null) return;

        String currentGrade = coreGrade(player.getUniqueId());
        int price = VipShopGUI.getUpgradePrice(currentGrade, gradeKey);
        if (price <= 0) {
            plugin.getGuiManager().openVipGrades(player);
            return;
        }
        plugin.getGuiManager().openVipGradeConfirmation(player, gradeKey, price);
    }

    private void handleBetaSelector(Player player, int slot, BetaQueueSelectorGUI.Holder holder) {
        if (slot == BetaQueueSelectorGUI.CLOSE_SLOT) {
            player.closeInventory();
            return;
        }
        if (slot == BetaQueueSelectorGUI.BACK_SLOT) {
            plugin.getGuiManager().openServerTypeSelector(player);
            return;
        }
        if (slot == BetaQueueSelectorGUI.CANCEL_SLOT) {
            plugin.getLobbyServerManager().cancelMatchmaking(player);
            player.sendMessage(LangHelper.component(player, "lobby.beta-cancelled"));
            plugin.getGuiManager().openBetaSelector(player);
            return;
        }
        String template = holder.templateAt(slot);
        if (template == null) return;
        player.closeInventory();
        player.sendMessage(LangHelper.component(player, "lobby.beta-joining",
                BetaQueueSelectorGUI.displayNamePlaceholder(
                        BetaQueueSelectorGUI.displayNameComponent(plugin, player, template))));
        plugin.getLobbyServerManager().requestStartTemplate(player, template);
    }

    private void purchaseVipGrade(Player player, String gradeKey) {
        var playerId = player.getUniqueId();
        player.closeInventory();
        player.sendMessage(LangHelper.component(player, "lobby.vip-processing"));
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            String currentGrade = coreGrade(playerId);
            int price = VipShopGUI.getUpgradePrice(currentGrade, gradeKey);
            var result = new fr.tropicube.core.network.GradePurchaseService(getCore())
                    .purchase(playerId, currentGrade, gradeKey, price).join();
            Bukkit.getScheduler().runTask(plugin, () -> {
                Player onlinePlayer = Bukkit.getPlayer(playerId);
                if (onlinePlayer == null) return;
                switch (result) {
                    case PURCHASED -> onlinePlayer.sendMessage(LangHelper.component(onlinePlayer, "lobby.vip-bought",
                            VipShopGUI.getDisplayNameForGrade(gradeKey)));
                    case INSUFFICIENT_FUNDS -> onlinePlayer.sendMessage(LangHelper.component(onlinePlayer,
                            "lobby.vip-no-funds", VipShopGUI.formatCoins(price)));
                    case ALREADY_OWNED -> { }
                    case STALE_GRADE, INVALID -> onlinePlayer.sendMessage(LangHelper.component(onlinePlayer,
                            "general.operation-failed"));
                }
                plugin.getGuiManager().openVipGrades(onlinePlayer);
            });
        });
    }

    private void handleCustomGame(Player player, int slot, CustomGameGUI.Holder holder) {
        if (holder.isCloseSlot(slot)) {
            player.closeInventory();
            return;
        }

        if (holder.isStopSlot(slot)) {
            player.closeInventory();
            player.sendMessage(LangHelper.component(player, "lobby.host-stop-requested"));
            plugin.getLobbyServerManager().publishProxyCommand(player.getUniqueId(),
                    "STOP_HOST:" + player.getUniqueId(), "lobby.host-stop-failed");
            return;
        }

        String templateId = holder.getTemplateForSlot(slot);
        if (templateId == null) return;

        if (plugin.getGuiManager().hasCustomGameOrCreation(player.getUniqueId())) {
            player.closeInventory();
            player.sendMessage(LangHelper.component(player, "lobby.host-already-exists"));
            return;
        }

        if(templateId.equalsIgnoreCase("fallenkingdoms")){plugin.getGuiManager().openFallenKingdomsCustomGame(player,new FallenKingdomsCustomGameGUI.Holder(templateId,holder.isWhitelisted()));return;}
        player.closeInventory();
        player.sendMessage(LangHelper.component(player, "lobby.custom-game-creating"));
        plugin.getLobbyServerManager().publishProxyCommand(player.getUniqueId(),
                "CREATE_HOST:" + player.getUniqueId() + ":" + templateId + ":" + holder.isWhitelisted(),
                "lobby.custom-game-failed");
    }

    private void handleFallenKingdomsCustomGame(Player player,int slot,FallenKingdomsCustomGameGUI.Holder holder,ClickType click){
        if(slot==FallenKingdomsCustomGameGUI.CLOSE_SLOT){player.closeInventory();return;}
        if(slot==FallenKingdomsCustomGameGUI.BACK_SLOT){plugin.getGuiManager().openCustomGameMenu(player,holder.whitelisted());return;}
        if(slot==FallenKingdomsCustomGameGUI.CREATE_SLOT){
            if(plugin.getGuiManager().hasCustomGameOrCreation(player.getUniqueId())){player.closeInventory();player.sendMessage(LangHelper.component(player,"lobby.host-already-exists"));return;}
            player.closeInventory();player.sendMessage(LangHelper.component(player,"lobby.custom-game-creating"));
            plugin.getLobbyServerManager().publishProxyCommand(player.getUniqueId(),
                    "CREATE_HOST:" + player.getUniqueId() + ":" + holder.templateId() + ":"
                            + holder.whitelisted() + ":" + holder.encodedOptions(), "lobby.custom-game-failed");
            return;
        }
        holder.cycle(slot,click.isRightClick());plugin.getGuiManager().openFallenKingdomsCustomGame(player,holder);
    }

    private void handleCustomGameType(Player player, int slot, CustomGameTypeGUI.Holder holder) {
        if(holder.isCloseSlot(slot)) {
            player.closeInventory();
            return;
        }

        if (holder.isPublicGameSlot(slot)) {
            plugin.getGuiManager().openCustomGameMenu(player, false);
            return;
        }

        if (holder.isPrivateGameSlot(slot)) {
            plugin.getGuiManager().openCustomGameMenu(player, true);
        }

    }

    private void handleSocial(Player player, int slot, SocialGUI.Holder holder, ClickType click) {
        if (slot == SocialGUI.CLOSE_SLOT) {
            player.closeInventory();
            return;
        }
        SocialGUI.Action action = holder.action(slot, click);
        if (action == null) return;
        switch (action.type()) {
            case OPEN_CLANS -> plugin.getClanMenus().open(player);
            case OPEN_FRIENDS -> plugin.getGuiManager().openSocial(player, SocialGUI.View.FRIENDS);
            case OPEN_PARTY -> plugin.getGuiManager().openSocial(player, SocialGUI.View.PARTY);
            case FRIEND_JOIN -> player.performCommand("friend join " + action.argument());
            case PARTY_INVITE -> player.performCommand("party invite " + action.argument());
            case OPEN_FRIEND_REQUESTS -> plugin.getGuiManager().openFriendRequests(player, 0);
            case OPEN_PARTY_REQUESTS -> plugin.getGuiManager().openPartyInvites(player);
            case FOLLOW_TOGGLE -> player.performCommand("party follow " + action.argument());
            case PARTY_WARP -> player.performCommand("party warp");
            case PARTY_WARP_MEMBER -> player.performCommand("party warp " + action.argument());
            case PARTY_KICK -> player.performCommand("party kick " + action.argument());
            case BEACON_HUNT -> {
                plugin.getBeaconHunt().act(player, "leave".equals(action.argument()));
                return;
            }
        }
        if (action.type() == SocialGUI.ActionType.OPEN_CLANS
                || action.type() == SocialGUI.ActionType.OPEN_FRIENDS
                || action.type() == SocialGUI.ActionType.OPEN_PARTY
                || action.type() == SocialGUI.ActionType.OPEN_FRIEND_REQUESTS
                || action.type() == SocialGUI.ActionType.OPEN_PARTY_REQUESTS) {
            return;
        }
        if (action.type() == SocialGUI.ActionType.FRIEND_JOIN || action.type() == SocialGUI.ActionType.PARTY_WARP) {
            player.closeInventory();
        } else {
            Bukkit.getScheduler().runTaskLater(plugin, () -> {
                if (player.isOnline() && player.getOpenInventory().getTopInventory().getHolder() == holder) {
                    plugin.getGuiManager().openSocial(player, holder.view());
                }
            }, 5L);
        }
    }

    private void handlePartyInvites(Player player, int slot, PartyInvitesGUI.Holder holder, ClickType click) {
        if (slot == PartyInvitesGUI.CLOSE_SLOT) {
            player.closeInventory();
            return;
        }
        if (slot == PartyInvitesGUI.BACK_SLOT) {
            plugin.getGuiManager().openSocial(player, SocialGUI.View.PARTY);
            return;
        }
        if (slot == PartyInvitesGUI.PREVIOUS_SLOT && holder.hasPrevious()) {
            plugin.getGuiManager().openPartyInvites(player, holder.page() - 1);
            return;
        }
        if (slot == PartyInvitesGUI.NEXT_SLOT && holder.hasNext()) {
            plugin.getGuiManager().openPartyInvites(player, holder.page() + 1);
            return;
        }
        PartyInvitesGUI.Action action = holder.action(slot, click);
        if (action == null) return;
        if (action.type() == PartyInvitesGUI.ActionType.CANCEL) {
            TropicubeCore core = getCore();
            if (core == null) {
                player.sendMessage(LangHelper.component(player, "general.operation-failed"));
                return;
            }
            CompletableFuture.runAsync(() -> core.getSocialService().cancelPartyInvite(
                            player.getUniqueId(), action.playerId()))
                    .whenComplete((ignored, error) -> Bukkit.getScheduler().runTask(plugin, () -> {
                        Player online = Bukkit.getPlayer(player.getUniqueId());
                        if (online == null) return;
                        if (error != null) {
                            plugin.getLogger().log(java.util.logging.Level.WARNING,
                                    "Impossible d'annuler l'invitation de party", error);
                            online.sendMessage(LangHelper.component(online, "general.operation-failed"));
                            return;
                        }
                        plugin.getGuiManager().openPartyInvites(online, holder.page());
                    }));
            return;
        }
        switch (action.type()) {
            case ACCEPT -> player.performCommand("party accept " + action.username());
            case DENY -> player.performCommand("party deny " + action.username());
            case CANCEL -> { }
        }
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (action.type() == PartyInvitesGUI.ActionType.ACCEPT) {
                plugin.getGuiManager().openSocial(player, SocialGUI.View.PARTY);
            } else {
                plugin.getGuiManager().openPartyInvites(player, holder.page());
            }
        }, 5L);
    }

    private void handleFriendRequests(Player player, int slot, FriendRequestsGUI.Holder holder, ClickType click) {
        if (slot == FriendRequestsGUI.CLOSE_SLOT) {
            player.closeInventory();
            return;
        }
        if (slot == FriendRequestsGUI.BACK_SLOT) {
            plugin.getGuiManager().openSocial(player);
            return;
        }
        if (slot == FriendRequestsGUI.PREVIOUS_SLOT && holder.hasPrevious()) {
            plugin.getGuiManager().openFriendRequests(player, holder.page() - 1);
            return;
        }
        if (slot == FriendRequestsGUI.NEXT_SLOT && holder.hasNext()) {
            plugin.getGuiManager().openFriendRequests(player, holder.page() + 1);
            return;
        }
        FriendRequestsGUI.Action action = holder.action(slot, click);
        if (action == null) return;
        switch (action.type()) {
            case ACCEPT -> player.performCommand("friend accept " + action.username());
            case DENY -> player.performCommand("friend deny " + action.username());
            case CANCEL -> player.performCommand("friend cancel " + action.username());
        }
        Bukkit.getScheduler().runTaskLater(plugin,
                () -> plugin.getGuiManager().openFriendRequests(player, holder.page()), 5L);
    }

    /** @return true if the language has been changed. */
    private boolean setPlayerLanguage(Player player, String lang) {
        TropicubeCore core = getCore();
        if (core == null) return false;
        try {
            core.getLanguageManager().setPlayerLanguage(player.getUniqueId(), lang, true);
            return true;
        } catch (RuntimeException ex) {
            plugin.getLogger().warning(MessageStyle.log("tc", "GUI_CLICK", "<yellow>Erreur changement de langue : " + ex.getMessage()));
            return false;
        }
    }

    private String coreGrade(UUID playerId) {
        TropicubeCore core = getCore();
        return core == null ? "JOUEUR" : core.getPermissionManager().getGrade(playerId);
    }

    private TropicubeCore getCore() {
        var corePlugin = Bukkit.getPluginManager().getPlugin("TropicubeCore");
        return corePlugin instanceof TropicubeCore core ? core : null;
    }
}
