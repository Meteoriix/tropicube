package fr.tropicube.fallenkingdoms.game;

import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class GameDomainTest {
    @Test void publicKingdomCountsRespectContract() {
        assertThrows(IllegalArgumentException.class, () -> KingdomAllocator.kingdomCount(5));
        assertEquals(2, KingdomAllocator.kingdomCount(6));
        assertEquals(2, KingdomAllocator.kingdomCount(7));
        assertEquals(3, KingdomAllocator.kingdomCount(13));
        assertEquals(4, KingdomAllocator.kingdomCount(19));
        assertEquals(5, KingdomAllocator.kingdomCount(25));
        assertThrows(IllegalArgumentException.class, () -> KingdomAllocator.kingdomCount(31));
        assertEquals(4, KingdomAllocator.kingdomCount(16, 4, 5));
        assertThrows(IllegalArgumentException.class, () -> KingdomAllocator.kingdomCount(17, 4, 4));
        assertEquals(2, KingdomAllocator.kingdomCount(2, 1, 1, 2));
        assertEquals(2, KingdomAllocator.kingdomCount(4, 2, 2, 2));
        assertThrows(IllegalArgumentException.class, () -> KingdomAllocator.kingdomCount(3, 2, 2, 2));
        assertEquals(2, KingdomAllocator.kingdomCount(2, 1, 6, 5));
        assertEquals(3, KingdomAllocator.kingdomCount(13, 1, 6, 5));
        assertEquals(2, KingdomAllocator.kingdomCount(4, 2, 6, 5));
        assertEquals(5, KingdomAllocator.kingdomCount(25, 2, 6, 5));
    }
    @Test void everyQuickPlayRosterBetweenSixAndThirtyHasBalancedKingdoms() {
        for (int players = 0; players <= 31; players++) {
            final int rosterSize = players;
            if (players < 6 || players > 30) {
                assertThrows(IllegalArgumentException.class, () -> KingdomAllocator.kingdomCount(rosterSize));
                continue;
            }
            int kingdoms = KingdomAllocator.kingdomCount(players);
            assertTrue(kingdoms >= 2 && kingdoms <= 5);
            assertTrue(players / kingdoms >= 3);
            assertTrue((players + kingdoms - 1) / kingdoms <= 6);
        }
    }
    @Test void allocationIsBalancedAndDeterministic() {
        List<KingdomAllocator.PlayerPreference> players = new ArrayList<>();
        for (int i = 0; i < 13; i++) players.add(new KingdomAllocator.PlayerPreference(new UUID(0, i), KingdomId.BLUE));
        KingdomAllocator allocator = new KingdomAllocator();
        Map<UUID, KingdomId> first = allocator.allocate(players), second = allocator.allocate(players);
        assertEquals(first, second);
        assertEquals(3, first.values().stream().distinct().count());
        Map<KingdomId, Long> sizes = first.values().stream().collect(java.util.stream.Collectors.groupingBy(v -> v, java.util.stream.Collectors.counting()));
        assertTrue(sizes.values().stream().allMatch(size -> size >= 4 && size <= 5));
    }
    @Test void allocationUsesTheSelectedMapLayout() {
        List<KingdomAllocator.PlayerPreference> players = new ArrayList<>();
        for (int index = 0; index < 6; index++) players.add(new KingdomAllocator.PlayerPreference(new UUID(0, index), null));
        Map<UUID, KingdomId> result = new KingdomAllocator().allocate(players, List.of(KingdomId.GREEN, KingdomId.ORANGE));
        assertEquals(Set.of(KingdomId.GREEN, KingdomId.ORANGE), Set.copyOf(result.values()));
        assertThrows(IllegalArgumentException.class,
                () -> new KingdomAllocator().allocate(players, List.of(KingdomId.BLUE, KingdomId.BLUE)));
    }
    @Test void allocationSelectsRequestedKingdomsWithoutBlueRedPriority() {
        List<KingdomAllocator.PlayerPreference> players = new ArrayList<>();
        for (int index = 0; index < 3; index++) {
            players.add(new KingdomAllocator.PlayerPreference(new UUID(0, index), KingdomId.GREEN));
            players.add(new KingdomAllocator.PlayerPreference(new UUID(0, index + 10), KingdomId.ORANGE));
        }
        Map<UUID, KingdomId> result = new KingdomAllocator().allocate(players,
                List.of(KingdomId.BLUE, KingdomId.RED, KingdomId.GREEN, KingdomId.YELLOW, KingdomId.ORANGE),
                2, 3, 6, new Random(7));
        assertEquals(Set.of(KingdomId.GREEN, KingdomId.ORANGE), Set.copyOf(result.values()));
        assertTrue(players.stream().allMatch(player -> result.get(player.player()) == player.preferred()));
    }
    @Test void allocationMaximizesPreferencesAndBalancesOversubscribedKingdoms() {
        List<KingdomAllocator.PlayerPreference> players = new ArrayList<>();
        for (int index = 0; index < 5; index++)
            players.add(new KingdomAllocator.PlayerPreference(new UUID(0, index), KingdomId.YELLOW));
        players.add(new KingdomAllocator.PlayerPreference(new UUID(0, 20), KingdomId.GREEN));
        players.add(new KingdomAllocator.PlayerPreference(new UUID(0, 21), KingdomId.ORANGE));
        Map<UUID, KingdomId> result = new KingdomAllocator().allocate(players,
                List.of(KingdomId.BLUE, KingdomId.RED, KingdomId.GREEN, KingdomId.YELLOW, KingdomId.ORANGE),
                2, 3, 6, new Random(11));
        Map<KingdomId, Long> sizes = result.values().stream().collect(java.util.stream.Collectors.groupingBy(
                value -> value, java.util.stream.Collectors.counting()));
        assertEquals(List.of(3L, 4L), sizes.values().stream().sorted().toList());
        assertTrue(result.values().stream().filter(KingdomId.YELLOW::equals).count() >= 3);
        assertFalse(Set.copyOf(result.values()).contains(KingdomId.BLUE));
        assertFalse(Set.copyOf(result.values()).contains(KingdomId.RED));
    }
    @Test void allocationSupportsExactBetaTeamSizes() {
        List<KingdomAllocator.PlayerPreference> duel = List.of(
                new KingdomAllocator.PlayerPreference(new UUID(0, 1), KingdomId.BLUE),
                new KingdomAllocator.PlayerPreference(new UUID(0, 2), KingdomId.RED));
        Map<UUID, KingdomId> oneVersusOne = new KingdomAllocator().allocate(
                duel, List.of(KingdomId.BLUE, KingdomId.RED), 1, 1);
        assertEquals(Set.of(KingdomId.BLUE, KingdomId.RED), Set.copyOf(oneVersusOne.values()));

        List<KingdomAllocator.PlayerPreference> doubles = new ArrayList<>(duel);
        doubles.add(new KingdomAllocator.PlayerPreference(new UUID(0, 3), KingdomId.BLUE));
        doubles.add(new KingdomAllocator.PlayerPreference(new UUID(0, 4), KingdomId.RED));
        Map<UUID, KingdomId> twoVersusTwo = new KingdomAllocator().allocate(
                doubles, List.of(KingdomId.BLUE, KingdomId.RED), 2, 2);
        assertEquals(2, Collections.frequency(new ArrayList<>(twoVersusTwo.values()), KingdomId.BLUE));
        assertEquals(2, Collections.frequency(new ArrayList<>(twoVersusTwo.values()), KingdomId.RED));
    }
    @Test void allocationSupportsBetaMinimumsOnMoreThanTwoKingdoms() {
        List<KingdomAllocator.PlayerPreference> soloPlayers = new ArrayList<>();
        for (int index = 1; index <= 13; index++) {
            soloPlayers.add(new KingdomAllocator.PlayerPreference(new UUID(0, index), null));
        }
        Map<UUID, KingdomId> solo = new KingdomAllocator().allocate(soloPlayers,
                List.of(KingdomId.BLUE, KingdomId.RED, KingdomId.GREEN), 1, 6);
        assertEquals(3, Set.copyOf(solo.values()).size());

        List<KingdomAllocator.PlayerPreference> duoPlayers = soloPlayers.subList(0, 6);
        Map<UUID, KingdomId> duo = new KingdomAllocator().allocate(duoPlayers,
                List.of(KingdomId.BLUE, KingdomId.RED, KingdomId.GREEN), 2, 6);
        assertEquals(3, Set.copyOf(duo.values()).size());
        for (KingdomId kingdom : Set.copyOf(duo.values())) {
            assertEquals(2, Collections.frequency(new ArrayList<>(duo.values()), kingdom));
        }
    }
    @Test void timelineAndStateMachineHaveExactBoundaries() {
        PhaseTimeline timeline = new PhaseTimeline(600, 1200, 2400, 3600);
        assertEquals(GameState.PREPARATION, timeline.targetAt(599)); assertEquals(GameState.PVP, timeline.targetAt(600));
        assertEquals(GameState.PVP, timeline.targetAt(1199)); assertEquals(GameState.ASSAULT, timeline.targetAt(1200));
        assertEquals(GameState.ASSAULT, timeline.targetAt(2399)); assertEquals(GameState.SUDDEN_DEATH, timeline.targetAt(2400));
        assertEquals(GameState.SUDDEN_DEATH, timeline.targetAt(3599)); assertEquals(GameState.ENDING, timeline.targetAt(3600));
        GameStateMachine machine = new GameStateMachine();
        assertFalse(machine.transitionTo(GameState.ASSAULT)); assertTrue(machine.transitionTo(GameState.COUNTDOWN));
        assertTrue(machine.transitionTo(GameState.PREPARATION)); assertTrue(machine.transitionTo(GameState.PREPARATION));
    }
    @Test void gameDaysHaveExactTenMinuteBoundariesAndStopAtSix() {
        assertEquals(1, GameDay.at(-1));
        assertEquals(1, GameDay.at(599));
        assertEquals(2, GameDay.at(600));
        assertEquals(2, GameDay.at(1199));
        assertEquals(3, GameDay.at(1200));
        assertEquals(4, GameDay.at(1800));
        assertEquals(5, GameDay.at(2400));
        assertEquals(6, GameDay.at(3000));
        assertEquals(6, GameDay.at(3600));
    }
    @Test void placementRulesReserveCommonGroundAndEnemyBasesForTnt() {
        ProtectionRules rules = new ProtectionRules();
        for (GameState state : List.of(GameState.PREPARATION, GameState.PVP,
                GameState.ASSAULT, GameState.SUDDEN_DEATH)) {
            assertTrue(rules.allowsPlacement(state, ProtectionRules.Territory.OWN_BASE, false, false));
            assertFalse(rules.allowsPlacement(state, ProtectionRules.Territory.OWN_BASE, false, true));
            assertFalse(rules.allowsPlacement(state, ProtectionRules.Territory.COMMON, false, false));
            assertTrue(rules.allowsPlacement(state, ProtectionRules.Territory.COMMON, true, false));
            assertFalse(rules.allowsPlacement(state, ProtectionRules.Territory.COMMON, true, true));
            assertFalse(rules.allowsPlacement(state, ProtectionRules.Territory.OUTSIDE, true, false));
        }
        assertFalse(rules.allowsPlacement(GameState.PREPARATION, ProtectionRules.Territory.ENEMY_BASE, true, false));
        assertFalse(rules.allowsPlacement(GameState.PVP, ProtectionRules.Territory.ENEMY_BASE, true, false));
        assertFalse(rules.allowsPlacement(GameState.ASSAULT, ProtectionRules.Territory.ENEMY_BASE, false, false));
        assertTrue(rules.allowsPlacement(GameState.ASSAULT, ProtectionRules.Territory.ENEMY_BASE, true, false));
        assertTrue(rules.allowsPlacement(GameState.SUDDEN_DEATH, ProtectionRules.Territory.ENEMY_BASE, true, false));
    }
    @Test void gateAccessIsReservedUntilTheBaseBecomesNeutral() {
        ProtectionRules rules = new ProtectionRules();
        assertTrue(rules.allowsGateAccess(KingdomId.BLUE, KingdomId.BLUE));
        assertFalse(rules.allowsGateAccess(KingdomId.RED, KingdomId.BLUE));
        assertTrue(rules.allowsGateAccess(KingdomId.RED, null));
    }
    @Test void heartCannotBeDamagedBeforeAssaultOrByTnt() {
        Heart heart = new Heart(KingdomId.BLUE, 500);
        assertEquals(0, heart.damage(KingdomId.RED, 10, false, 100, 20)); heart.makeVulnerable();
        assertEquals(0, heart.damage(KingdomId.BLUE, 10, false, 100, 20));
        assertEquals(0, heart.damage(KingdomId.RED, 10, true, 100, 20));
        assertEquals(500, heart.damage(KingdomId.RED, 600, false, 100, 20));
        assertEquals(HeartState.DESTROYED, heart.state());
    }
    @Test void heartCooldownIsGlobalAndAllowsTheExactBoundary() {
        Heart heart = new Heart(KingdomId.BLUE, 500);
        heart.makeVulnerable();
        assertEquals(10, heart.damage(KingdomId.RED, 10, false, 100, 20));
        assertTrue(heart.damageCooldownActive(119));
        assertEquals(0, heart.damage(KingdomId.GREEN, 10, false, 119, 20));
        assertFalse(heart.damageCooldownActive(120));
        assertEquals(10, heart.damage(KingdomId.GREEN, 10, false, 120, 20));
        assertThrows(IllegalArgumentException.class,
                () -> heart.damage(KingdomId.RED, 10, false, 140, -1));
    }
    @Test void winnerCalculationSupportsTiesAndAdministrativeAbortSemantics() {
        VictoryRules rules = new VictoryRules();
        UUID session = UUID.randomUUID();
        GameResult unique = rules.lastKingdom(session, Map.of(KingdomId.BLUE, 2, KingdomId.RED, 0));
        assertEquals(EndCause.LAST_KINGDOM, unique.cause());
        assertEquals(Set.of(KingdomId.BLUE), unique.winners());
        GameResult tie = rules.timeLimit(session, Map.of(KingdomId.BLUE, 2, KingdomId.RED, 2, KingdomId.GREEN, 1));
        assertEquals(EndCause.DRAW, tie.cause());
        assertEquals(Set.of(KingdomId.BLUE, KingdomId.RED), tie.winners());
    }
    @Test void mapVoteIsOneVotePerPlayerAndDeterministicOnTies(){
        MapVote vote=new MapVote();UUID first=new UUID(1,1),second=new UUID(2,2);
        vote.vote(first,"yeti");vote.vote(first,"cactus");vote.vote(second,"yeti");
        assertEquals(1,vote.count("cactus"));assertEquals(1,vote.count("yeti"));
        assertEquals("cactus",vote.winner("fallback"));
    }
    @Test void legacyKnockbackIsBoundedAndAttackDamageValidated(){
        assertEquals(7.0,LegacyCombatRules.attackDamage(7.0));
        assertThrows(IllegalArgumentException.class,()->LegacyCombatRules.attackDamage(-1));
        assertEquals(8.0,LegacyCombatRules.attackDamage(org.bukkit.Material.DIAMOND_SWORD,7.0));
        assertEquals(6.0,LegacyCombatRules.attackDamage(org.bukkit.Material.DIAMOND_AXE,9.0));
        var knockback=LegacyCombatRules.knockback(0,0,0,1,0,true);
        assertEquals(.5,knockback.x());assertEquals(.4,knockback.y());
    }
    @Test void disconnectedPlayerRemainsARespawnEligibleSurvivor(){
        PlayerSession player=new PlayerSession(UUID.randomUUID(),KingdomId.BLUE);
        player.state(PlayerLifeState.OFFLINE);
        assertTrue(player.surviving());
        player.state(PlayerLifeState.ELIMINATED);
        assertFalse(player.surviving());
    }
}
