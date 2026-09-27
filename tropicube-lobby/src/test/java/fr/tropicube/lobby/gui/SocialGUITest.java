package fr.tropicube.lobby.gui;

import io.papermc.paper.datacomponent.item.ResolvableProfile;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.event.inventory.ClickType;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

class SocialGUITest {

    @Test
    void socialTabsUseTheConfiguredSlots() {
        assertEquals(2, SocialGUI.FRIENDS_TAB_SLOT);
        assertEquals(4, SocialGUI.PARTY_TAB_SLOT);
        assertEquals(6, SocialGUI.CLANS_TAB_SLOT);
    }

    @Test
    void socialTabHeadsFollowTheFirstVisibleLetterInEveryLanguage() {
        Map<String, Map<String, String>> expected = Map.of(
                "fr", Map.of("social.menu-friends", "117080", "social.menu-party", "117095", "clan-ui.tab", "117082"),
                "en", Map.of("social.menu-friends", "117085", "social.menu-party", "117095", "clan-ui.tab", "117082"),
                "de", Map.of("social.menu-friends", "117085", "social.menu-party", "117095", "clan-ui.tab", "117082"),
                "es", Map.of("social.menu-friends", "117080", "social.menu-party", "117086", "clan-ui.tab", "117082")
        );

        expected.forEach((language, keys) -> {
            YamlConfiguration translations = YamlConfiguration.loadConfiguration(Path.of(
                    "../tropicube-core/src/main/resources/languages/" + language + ".yml").toFile());
            keys.forEach((key, headId) -> assertEquals(headId,
                    SocialGUI.headIdForLocalizedLabel(translations.getString(key)), language + ":" + key));
        });
    }

    @Test
    void unsupportedInitialUsesTheGenericHeadFallback() {
        assertNull(SocialGUI.headIdForLocalizedLabel("<green>Друзья"));
    }

    @Test
    void friendEntriesKeepTheResolvedProfileRequiredByPlayerHeads() {
        UUID playerId = UUID.randomUUID();
        ResolvableProfile profile = (ResolvableProfile) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{ResolvableProfile.class},
                (proxy, method, arguments) -> null);

        SocialGUI.FriendEntry entry = new SocialGUI.FriendEntry(playerId, "Ami", true, profile);

        assertEquals(playerId, entry.playerId());
        assertEquals("Ami", entry.username());
        assertSame(profile, entry.profile());
    }

    @Test
    void inventoryShortcutsCannotTriggerSocialActions() {
        var action = new SocialGUI.Action(SocialGUI.ActionType.OPEN_CLANS, "");
        for (ClickType click : java.util.List.of(ClickType.MIDDLE, ClickType.NUMBER_KEY, ClickType.DROP, ClickType.SWAP_OFFHAND))
            org.junit.jupiter.api.Assertions.assertNull(SocialGUI.actionForClick(action, null, click));
    }

    @Test
    void friendClicksSelectJoinOrPartyInvitation() {
        SocialGUI.Action join = new SocialGUI.Action(SocialGUI.ActionType.FRIEND_JOIN, "Ami");
        SocialGUI.Action invite = new SocialGUI.Action(SocialGUI.ActionType.PARTY_INVITE, "Ami");

        assertSame(join, SocialGUI.actionForClick(join, invite, ClickType.LEFT));
        assertSame(invite, SocialGUI.actionForClick(join, invite, ClickType.RIGHT));
        assertSame(invite, SocialGUI.actionForClick(join, invite, ClickType.SHIFT_RIGHT));
        assertSame(join, SocialGUI.actionForClick(join, null, ClickType.RIGHT));
    }
}
