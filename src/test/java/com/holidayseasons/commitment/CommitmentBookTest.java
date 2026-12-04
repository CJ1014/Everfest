package com.holidayseasons.commitment;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class CommitmentBookTest {
    static final String OCC = "holidayseasons:halloween|gregorian|2026";
    static final String VILLAGE = "minecraft:overworld|bell|10,64,20";
    static final CommitmentDefinition ROUTE = def("holidayseasons:route_captain", "{\"holiday\":\"holidayseasons:halloween\",\"action\":\"route_stops\",\"target\":3,\"reward\":\"community_objective\"}");
    static final CommitmentDefinition CANDY = def("holidayseasons:candy_keeper", "{\"holiday\":\"holidayseasons:halloween\",\"action\":\"serve_children\",\"target\":3,\"reward\":\"community_objective\"}");
    static final Map<String, CommitmentDefinition> DEFS = Map.of(ROUTE.id(), ROUTE, CANDY.id(), CANDY);

    static CommitmentDefinition def(String id, String json) {
        CommitmentDefinition.Parsed p = CommitmentDefinition.parse(id, JsonParser.parseString(json));
        assertTrue(p.ok(), p.error());
        return p.definition();
    }

    @Test
    void parsesDefinitionsAndRejectsBadOnesWithoutThrowing() {
        assertEquals(CommitmentDefinition.Action.ROUTE_STOPS, ROUTE.action());
        assertEquals(3, ROUTE.maxHomes());
        assertEquals(1, CANDY.maxHomes());
        assertEquals("holidayseasons.commitment.route_captain", ROUTE.nameKey());
        assertTrue(ROUTE.enabled());
        assertFalse(CommitmentDefinition.parse("x:y", JsonParser.parseString("{\"holiday\":\"a:b\",\"action\":\"parade\"}")).ok(), "unknown action");
        assertFalse(CommitmentDefinition.parse("x:y", JsonParser.parseString("{\"holiday\":\"a:b\",\"action\":\"route_stops\",\"target\":0}")).ok(), "target too small");
        assertFalse(CommitmentDefinition.parse("x:y", JsonParser.parseString("{\"holiday\":\"a:b\",\"action\":\"route_stops\",\"target\":99}")).ok(), "target too big");
        assertFalse(CommitmentDefinition.parse("x:y", JsonParser.parseString("{\"action\":\"route_stops\"}")).ok(), "no holiday");
        assertFalse(CommitmentDefinition.parse("x:y", JsonParser.parseString("[]")).ok(), "not an object");
        assertFalse(CommitmentDefinition.parse("x:y", JsonParser.parseString("{\"holiday\":\"a:b\",\"action\":\"route_stops\",\"target\":\"lots\"}")).ok(), "bad number");
        assertFalse(CommitmentDefinition.parse("Bad Id", JsonParser.parseString("{\"holiday\":\"a:b\",\"action\":\"route_stops\"}")).ok(), "bad id");
        CommitmentDefinition off = def("x:off", "{\"holiday\":\"a:b\",\"action\":\"serve_children\",\"enabled\":false}");
        assertFalse(off.enabled());
        assertEquals(CommitmentBook.Choose.DISABLED, new CommitmentBook().choose(OCC, UUID.randomUUID(), VILLAGE, off));
    }

    @Test
    void switchingIsFreeUntilTheFirstQualifyingAction() {
        CommitmentBook b = new CommitmentBook();
        UUID p = UUID.randomUUID();
        UUID home = UUID.randomUUID();
        assertEquals(CommitmentBook.Choose.CHOSEN, b.choose(OCC, p, VILLAGE, ROUTE));
        assertEquals(CommitmentBook.Choose.ALREADY, b.choose(OCC, p, VILLAGE, ROUTE));
        assertEquals(CommitmentBook.Choose.SWITCHED, b.choose(OCC, p, VILLAGE, CANDY));
        assertEquals(CommitmentBook.Pick.ADDED, b.pickHome(OCC, p, CANDY, home));
        assertEquals(CommitmentBook.Credit.PROGRESS, b.credit(OCC, p, CANDY, "child-1"));
        assertEquals(CommitmentBook.Choose.LOCKED, b.choose(OCC, p, VILLAGE, ROUTE), "no switching after progress");
        assertEquals(CommitmentBook.Pick.STARTED, b.pickHome(OCC, p, CANDY, UUID.randomUUID()), "picks are fixed after progress");
        assertEquals(CommitmentBook.Abandon.ABANDONED, b.abandon(OCC, p));
        assertEquals(CommitmentBook.Choose.LOCKED, b.choose(OCC, p, VILLAGE, ROUTE), "no second reward-bearing role after abandoning");
        assertEquals(CommitmentBook.Credit.IGNORED, b.credit(OCC, p, CANDY, "child-2"), "abandoned roles stop counting");
        assertFalse(b.claim(OCC, p), "abandoning gives no reward");
    }

    @Test
    void abandoningBeforeStartingJustDropsTheRole() {
        CommitmentBook b = new CommitmentBook();
        UUID p = UUID.randomUUID();
        b.choose(OCC, p, VILLAGE, ROUTE);
        assertEquals(CommitmentBook.Abandon.DROPPED, b.abandon(OCC, p));
        assertNull(b.get(OCC, p));
        assertEquals(CommitmentBook.Choose.CHOSEN, b.choose(OCC, p, VILLAGE, CANDY));
        assertEquals(CommitmentBook.Abandon.NO_ROLE, b.abandon(OCC, UUID.randomUUID()));
    }

    @Test
    void oneRolePerPlayerPerOccurrenceAcrossVillages() {
        CommitmentBook b = new CommitmentBook();
        UUID p = UUID.randomUUID();
        b.choose(OCC, p, VILLAGE, CANDY);
        b.pickHome(OCC, p, CANDY, UUID.randomUUID());
        b.credit(OCC, p, CANDY, "c1");
        assertEquals(CommitmentBook.Choose.LOCKED, b.choose(OCC, p, "minecraft:overworld|bell|500,64,500", CANDY));
        assertEquals(CommitmentBook.Choose.CHOSEN, b.choose("holidayseasons:halloween|gregorian|2027", p, VILLAGE, CANDY), "next year is a new choice");
    }

    @Test
    void routePicksAreBoundedAndToggle() {
        CommitmentBook b = new CommitmentBook();
        UUID p = UUID.randomUUID();
        UUID[] h = {UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID()};
        assertEquals(CommitmentBook.Pick.NO_ROLE, b.pickHome(OCC, p, ROUTE, h[0]));
        b.choose(OCC, p, VILLAGE, ROUTE);
        for (int i = 0; i < 3; i++) assertEquals(CommitmentBook.Pick.ADDED, b.pickHome(OCC, p, ROUTE, h[i]));
        assertEquals(CommitmentBook.Pick.TOO_MANY, b.pickHome(OCC, p, ROUTE, h[3]));
        assertEquals(CommitmentBook.Pick.REMOVED, b.pickHome(OCC, p, ROUTE, h[1]));
        assertEquals(2, b.get(OCC, p).homes().size());
        assertEquals(CommitmentBook.Pick.NO_ROLE, b.pickHome(OCC, p, CANDY, h[1]), "can't pick for a role you don't hold");
    }

    @Test
    void candyKeeperReplacesItsSingleHome() {
        CommitmentBook b = new CommitmentBook();
        UUID p = UUID.randomUUID();
        UUID a = UUID.randomUUID(), c = UUID.randomUUID();
        b.choose(OCC, p, VILLAGE, CANDY);
        assertEquals(CommitmentBook.Pick.ADDED, b.pickHome(OCC, p, CANDY, a));
        assertEquals(CommitmentBook.Pick.REPLACED, b.pickHome(OCC, p, CANDY, c));
        assertEquals(java.util.List.of(c), b.get(OCC, p).homes());
    }

    @Test
    void candyKeeperCountsDistinctChildrenOnceAndCompletesAtTarget() {
        CommitmentBook b = new CommitmentBook();
        UUID p = UUID.randomUUID();
        b.choose(OCC, p, VILLAGE, CANDY);
        assertEquals(CommitmentBook.Credit.IGNORED, b.credit(OCC, p, CANDY, "c1"), "no home picked yet");
        b.pickHome(OCC, p, CANDY, UUID.randomUUID());
        assertEquals(CommitmentBook.Credit.PROGRESS, b.credit(OCC, p, CANDY, "c1"));
        assertEquals(CommitmentBook.Credit.DUPLICATE, b.credit(OCC, p, CANDY, "c1"), "same child twice");
        assertEquals(CommitmentBook.Credit.PROGRESS, b.credit(OCC, p, CANDY, "c2"));
        assertEquals(CommitmentBook.Credit.COMPLETED, b.credit(OCC, p, CANDY, "c3"));
        assertEquals(CommitmentBook.Credit.IGNORED, b.credit(OCC, p, CANDY, "c4"), "nothing counts after completion");
        assertEquals(3, b.get(OCC, p).done().size());
        assertEquals(CommitmentBook.Abandon.COMPLETED, b.abandon(OCC, p));
        assertEquals(CommitmentBook.Credit.IGNORED, b.credit(OCC, p, ROUTE, "c5"), "wrong role");
    }

    @Test
    void routeCountsOnlyPickedStopsAndCompletesWhenAllAreVisited() {
        CommitmentBook b = new CommitmentBook();
        UUID p = UUID.randomUUID();
        UUID a = UUID.randomUUID(), c = UUID.randomUUID(), other = UUID.randomUUID();
        b.choose(OCC, p, VILLAGE, ROUTE);
        b.pickHome(OCC, p, ROUTE, a);
        b.pickHome(OCC, p, ROUTE, c);
        assertEquals(java.util.Set.of(a, c), b.pendingStops(OCC, VILLAGE, DEFS));
        assertTrue(b.pendingStops(OCC, "elsewhere", DEFS).isEmpty());
        assertEquals(java.util.List.of(p), b.routeCaptainsFor(OCC, VILLAGE, a, DEFS));
        assertTrue(b.routeCaptainsFor(OCC, VILLAGE, other, DEFS).isEmpty());
        assertEquals(CommitmentBook.Credit.IGNORED, b.credit(OCC, p, ROUTE, other.toString()), "not a picked stop");
        assertEquals(CommitmentBook.Credit.IGNORED, b.credit(OCC, p, ROUTE, "not-a-uuid"));
        assertEquals(CommitmentBook.Credit.PROGRESS, b.credit(OCC, p, ROUTE, a.toString()));
        assertEquals(java.util.Set.of(c), b.pendingStops(OCC, VILLAGE, DEFS), "visited stops stop being prioritised");
        assertEquals(CommitmentBook.Credit.DUPLICATE, b.credit(OCC, p, ROUTE, a.toString()), "a second group at the same stop");
        assertEquals(CommitmentBook.Credit.COMPLETED, b.credit(OCC, p, ROUTE, c.toString()));
        assertTrue(b.pendingStops(OCC, VILLAGE, DEFS).isEmpty());
    }

    @Test
    void overlappingCaptainsEachGetCreditWithoutExtraVisits() {
        CommitmentBook b = new CommitmentBook();
        UUID p1 = UUID.randomUUID(), p2 = UUID.randomUUID(), shared = UUID.randomUUID();
        for (UUID p : new UUID[]{p1, p2}) {
            b.choose(OCC, p, VILLAGE, ROUTE);
            b.pickHome(OCC, p, ROUTE, shared);
        }
        assertEquals(1, b.pendingStops(OCC, VILLAGE, DEFS).size(), "a shared stop is one destination");
        assertEquals(2, b.routeCaptainsFor(OCC, VILLAGE, shared, DEFS).size());
    }

    @Test
    void rewardIsClaimedExactlyOnceAndSurvivesASaveReload() {
        CommitmentBook b = new CommitmentBook();
        UUID p = UUID.randomUUID();
        b.choose(OCC, p, VILLAGE, CANDY);
        b.pickHome(OCC, p, CANDY, UUID.randomUUID());
        assertFalse(b.claim(OCC, p), "not complete yet");
        for (String c : new String[]{"c1", "c2", "c3"}) b.credit(OCC, p, CANDY, c);
        assertTrue(b.claim(OCC, p));
        assertFalse(b.claim(OCC, p));
        CommitmentBook reloaded = reload(b);
        assertFalse(reloaded.claim(OCC, p), "a restart can't pay twice");
        assertEquals(Commitment.State.COMPLETED, reloaded.get(OCC, p).state());
    }

    @Test
    void progressSurvivesASaveReloadMidRole() {
        CommitmentBook b = new CommitmentBook();
        UUID p = UUID.randomUUID(), a = UUID.randomUUID(), c = UUID.randomUUID();
        b.choose(OCC, p, VILLAGE, ROUTE);
        b.pickHome(OCC, p, ROUTE, a);
        b.pickHome(OCC, p, ROUTE, c);
        b.credit(OCC, p, ROUTE, a.toString());
        CommitmentBook r = reload(b);
        Commitment back = r.get(OCC, p);
        assertEquals(java.util.List.of(a, c), back.homes());
        assertEquals(java.util.Set.of(a.toString()), back.done());
        assertEquals(VILLAGE, back.village);
        assertEquals(CommitmentBook.Credit.COMPLETED, r.credit(OCC, p, ROUTE, c.toString()));
    }

    @Test
    void malformedSavedEntriesAreDroppedNotFatal() {
        assertNull(Commitment.decode(null));
        assertNull(Commitment.decode(""));
        assertNull(Commitment.decode("v0;x;y;ACTIVE;0;0;;"));
        assertNull(Commitment.decode("v1;x:y;v;NOPE;0;0;;"));
        assertNull(Commitment.decode("v1;x:y;v;ACTIVE;0;0;not-a-uuid;"));
        assertNull(Commitment.decode("v1;x:y;v;ACTIVE;0;0"));
        assertThrows(IllegalArgumentException.class, () -> new Commitment("a;b", VILLAGE));
    }

    @Test
    void storageIsBoundedAndNeverEvictsAnActiveRecord() {
        CommitmentBook b = new CommitmentBook(3);
        UUID[] ps = {UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID()};
        for (int i = 0; i < 3; i++) assertEquals(CommitmentBook.Choose.CHOSEN, b.choose(OCC, ps[i], VILLAGE, CANDY));
        assertEquals(CommitmentBook.Choose.FULL, b.choose(OCC, ps[3], VILLAGE, CANDY));
        assertEquals(3, b.size());
        for (int i = 0; i < 3; i++) assertNotNull(b.get(OCC, ps[i]), "existing roles kept");
        assertEquals(CommitmentBook.Choose.SWITCHED, b.choose(OCC, ps[0], VILLAGE, ROUTE), "switching works when full");
    }

    @Test
    void aNewOccurrencePrunesOnlyThatHolidaysOldRecords() {
        CommitmentBook b = new CommitmentBook();
        UUID p = UUID.randomUUID();
        b.choose(OCC, p, VILLAGE, CANDY);
        b.choose("holidayseasons:christmas|gregorian|2026", p, VILLAGE, CANDY);
        assertEquals(1, b.pruneHoliday("holidayseasons:halloween", "holidayseasons:halloween|gregorian|2027"));
        assertNull(b.get(OCC, p));
        assertNotNull(b.get("holidayseasons:christmas|gregorian|2026", p), "other holidays untouched");
        assertEquals(0, b.pruneHoliday("holidayseasons:christmas", "holidayseasons:christmas|gregorian|2026"), "keeps the current occurrence");
    }

    @Test
    void summariesAreSentOncePerOccurrenceAndWaitForOfflinePlayers() {
        CommitmentBook b = new CommitmentBook();
        UUID online = UUID.randomUUID();
        UUID offline = UUID.randomUUID();
        b.choose(OCC, online, VILLAGE, CANDY);
        b.choose(OCC, offline, VILLAGE, ROUTE);
        assertEquals(2, b.unreported(OCC).size());
        b.markReported(OCC, online);
        assertEquals(1, b.unreported(OCC).size(), "only the delivered summary is marked");
        assertTrue(reload(b).unreported(OCC).containsKey(offline), "an undelivered summary survives a restart");
        assertTrue(b.summariesOwed(offline, OCC).isEmpty(), "nothing is owed while that holiday is still open");
        assertEquals(1, b.summariesOwed(offline, "").size(), "after it ends, the offline player is owed one summary");
        b.markReported(OCC, offline);
        assertTrue(b.summariesOwed(offline, "").isEmpty(), "and only once");
        assertTrue(reload(b).unreported(OCC).isEmpty(), "nor again after a restart");
    }

    @Test
    void offlineCompletionIsDeliveredExactlyOnce() {
        CommitmentBook b = new CommitmentBook();
        UUID p = UUID.randomUUID();
        UUID home = UUID.randomUUID();
        b.choose(OCC, p, VILLAGE, ROUTE);
        b.pickHome(OCC, p, ROUTE, home);
        assertEquals(CommitmentBook.Credit.COMPLETED, b.credit(OCC, p, ROUTE, home.toString()));
        assertTrue(b.completionsOwed(p).isEmpty(), "nothing owed before the reward is paid");
        assertTrue(b.claim(OCC, p));
        CommitmentBook after = reload(b);
        assertEquals(1, after.completionsOwed(p).size(), "an offline completion is still owed after a restart");
        assertFalse(after.claim(OCC, p), "but the reward itself is never paid again");
        assertTrue(after.markNotified(OCC, p));
        assertFalse(after.markNotified(OCC, p), "the message and Book credit go out once");
        assertTrue(reload(after).completionsOwed(p).isEmpty(), "and stay delivered after a restart");
    }

    @Test
    void disabledDefinitionsStopCountingForExistingRecords() {
        CommitmentBook b = new CommitmentBook();
        UUID captain = UUID.randomUUID();
        UUID keeper = UUID.randomUUID();
        UUID stop = UUID.randomUUID();
        b.choose(OCC, captain, VILLAGE, ROUTE);
        b.pickHome(OCC, captain, ROUTE, stop);
        b.choose(OCC, keeper, VILLAGE, CANDY);
        b.pickHome(OCC, keeper, CANDY, UUID.randomUUID());
        CommitmentDefinition routeOff = def(ROUTE.id(), "{\"holiday\":\"holidayseasons:halloween\",\"action\":\"route_stops\",\"target\":3,\"enabled\":false}");
        CommitmentDefinition candyOff = def(CANDY.id(), "{\"holiday\":\"holidayseasons:halloween\",\"action\":\"serve_children\",\"target\":3,\"enabled\":false}");
        Map<String, CommitmentDefinition> off = Map.of(ROUTE.id(), routeOff, CANDY.id(), candyOff);
        assertTrue(b.pendingStops(OCC, VILLAGE, off).isEmpty(), "a disabled route no longer jumps the queue");
        assertTrue(b.routeCaptainsFor(OCC, VILLAGE, stop, off).isEmpty(), "nor earns visits");
        assertEquals(CommitmentBook.Credit.IGNORED, b.credit(OCC, keeper, candyOff, "child-1"), "a disabled keeper doesn't count");
        assertEquals(CommitmentBook.Pick.NO_ROLE, b.pickHome(OCC, captain, routeOff, UUID.randomUUID()), "nor can homes be picked");
        assertTrue(b.pendingStops(OCC, VILLAGE, Map.of()).isEmpty(), "a removed definition is ignored too");
        assertEquals(1, b.pendingStops(OCC, VILLAGE, DEFS).size(), "turning it back on resumes the same record");
    }

    @Test
    void restoreRejectsMalformedKeysAndDuplicates() {
        CommitmentBook b = new CommitmentBook();
        Commitment c = new Commitment(ROUTE.id(), VILLAGE);
        UUID p = UUID.randomUUID();
        assertFalse(b.restore("no-player-here", c), "key without a player");
        assertFalse(b.restore(OCC + "|not-a-uuid", c), "bad player id");
        assertFalse(b.restore("|" + p, c), "empty occurrence");
        assertTrue(b.restore(CommitmentBook.key(OCC, p), c));
        assertFalse(b.restore(CommitmentBook.key(OCC, p), new Commitment(CANDY.id(), VILLAGE)), "a duplicate never overwrites");
        assertEquals(ROUTE.id(), b.get(OCC, p).definitionId);
    }

    @Test
    void readsTheOlderSaveFormat() {
        Commitment old = Commitment.decode("v1;" + ROUTE.id() + ";" + VILLAGE + ";COMPLETED;1;0;;a,b");
        assertNotNull(old);
        assertTrue(old.claimed() && old.notified(), "a claimed v1 record isn't messaged again");
        assertEquals(2, old.done().size());
        assertNull(Commitment.decode("v1;" + ROUTE.id() + ";" + VILLAGE + ";COMPLETED;1;0;0;;a"), "v2 field count under v1 is malformed");
        assertNull(Commitment.decode("v3;x"), "unknown versions are dropped");
    }

    @Test
    void manySimulatedYearsStayBounded() {
        CommitmentBook b = new CommitmentBook();
        for (int year = 2026; year < 2126; year++) {
            String occ = "holidayseasons:halloween|gregorian|" + year;
            b.pruneHoliday("holidayseasons:halloween", occ);
            for (int i = 0; i < 4; i++) b.choose(occ, UUID.randomUUID(), VILLAGE, CANDY);
        }
        assertEquals(4, b.size());
    }

    static CommitmentBook reload(CommitmentBook b) {
        CommitmentBook r = new CommitmentBook();
        b.records().forEach((k, v) -> assertTrue(r.restore(k, Commitment.decode(v.encode()))));
        return r;
    }
}
