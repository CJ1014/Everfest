package com.holidayseasons.commitment;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * All commitment rules, with no Minecraft types: choosing, switching and abandoning roles, picking homes, counting
 * distinct progress, idempotent reward claims, bounded storage and pruning. One record per player per occurrence, so a
 * player can never hold two reward-bearing roles in the same holiday (in any village).
 */
public final class CommitmentBook {
    public static final int DEFAULT_MAX_RECORDS = 512;

    public enum Choose { CHOSEN, SWITCHED, ALREADY, LOCKED, FULL, DISABLED }

    public enum Pick { ADDED, REMOVED, REPLACED, TOO_MANY, NO_ROLE, STARTED }

    public enum Abandon { DROPPED, ABANDONED, NO_ROLE, COMPLETED }

    public enum Credit { IGNORED, DUPLICATE, PROGRESS, COMPLETED }

    private final Map<String, Commitment> records = new LinkedHashMap<>();
    private final int maxRecords;

    public CommitmentBook() {
        this(DEFAULT_MAX_RECORDS);
    }

    public CommitmentBook(int maxRecords) {
        this.maxRecords = Math.max(1, maxRecords);
    }

    public static String key(String occurrence, UUID player) {
        return occurrence + "|" + player;
    }

    public Map<String, Commitment> records() {
        return Collections.unmodifiableMap(records);
    }

    public int size() {
        return records.size();
    }

    public Commitment get(String occurrence, UUID player) {
        return records.get(key(occurrence, player));
    }

    /** Restores a saved record; malformed keys, duplicates and excess entries are skipped. Returns false if skipped. */
    public boolean restore(String key, Commitment c) {
        if (key == null || c == null || records.size() >= maxRecords || records.containsKey(key)) return false;
        int bar = key.lastIndexOf('|');
        if (bar <= 0 || parse(key.substring(bar + 1)) == null) return false;
        records.put(key, c);
        return true;
    }

    /** A record still counts only while it is active and its definition is loaded, matching and enabled. */
    static boolean live(Commitment c, CommitmentDefinition def) {
        return c != null && def != null && def.enabled() && c.definitionId.equals(def.id()) && c.state == Commitment.State.ACTIVE;
    }

    /**
     * Takes a role. Switching is free until the first qualifying action; after that the player must abandon first, and
     * after abandoning a started role or completing one, no other role is offered this occurrence. Never evicts an
     * active record: when storage is full a new sign-up is refused instead.
     */
    public Choose choose(String occurrence, UUID player, String village, CommitmentDefinition def) {
        if (def == null || !def.enabled()) return Choose.DISABLED;
        String k = key(occurrence, player);
        Commitment cur = records.get(k);
        if (cur != null) {
            if (cur.state != Commitment.State.ACTIVE || cur.started()) {
                boolean same = cur.definitionId.equals(def.id()) && cur.village.equals(village) && cur.state == Commitment.State.ACTIVE;
                return same ? Choose.ALREADY : Choose.LOCKED;
            }
            if (cur.definitionId.equals(def.id()) && cur.village.equals(village)) return Choose.ALREADY;
            records.put(k, new Commitment(def.id(), village));
            return Choose.SWITCHED;
        }
        if (records.size() >= maxRecords) return Choose.FULL;
        records.put(k, new Commitment(def.id(), village));
        return Choose.CHOSEN;
    }

    /**
     * Picks (or un-picks) a home for the player's role. Single-home roles replace their pick. Picks are fixed once the
     * role has started so progress can never be moved to another home.
     */
    public Pick pickHome(String occurrence, UUID player, CommitmentDefinition def, UUID home) {
        Commitment c = records.get(key(occurrence, player));
        if (!live(c, def)) return Pick.NO_ROLE;
        if (c.started()) return Pick.STARTED;
        if (c.homes.remove(home)) return Pick.REMOVED;
        int max = def.maxHomes();
        if (max == 1 && !c.homes.isEmpty()) {
            c.homes.clear();
            c.homes.add(home);
            return Pick.REPLACED;
        }
        if (c.homes.size() >= max) return Pick.TOO_MANY;
        c.homes.add(home);
        return Pick.ADDED;
    }

    public Abandon abandon(String occurrence, UUID player) {
        String k = key(occurrence, player);
        Commitment c = records.get(k);
        if (c == null || c.state == Commitment.State.ABANDONED) return Abandon.NO_ROLE;
        if (c.state == Commitment.State.COMPLETED) return Abandon.COMPLETED;
        if (!c.started()) {
            records.remove(k);
            return Abandon.DROPPED;
        }
        c.state = Commitment.State.ABANDONED;
        return Abandon.ABANDONED;
    }

    /**
     * Counts one distinct qualifying action. Route roles only count their picked stops; serve roles only count at their
     * picked home (the caller checks the home) and each child once.
     */
    public Credit credit(String occurrence, UUID player, CommitmentDefinition def, String target) {
        Commitment c = records.get(key(occurrence, player));
        if (!live(c, def) || target == null) return Credit.IGNORED;
        if (c.homes.isEmpty()) return Credit.IGNORED;
        if (def.action() == CommitmentDefinition.Action.ROUTE_STOPS && !c.homes.contains(parse(target))) return Credit.IGNORED;
        if (c.done.contains(target)) return Credit.DUPLICATE;
        if (c.done.size() >= CommitmentDefinition.MAX_TARGET) return Credit.IGNORED;
        c.done.add(target);
        if (c.done.size() >= c.needed(def)) {
            c.state = Commitment.State.COMPLETED;
            return Credit.COMPLETED;
        }
        return Credit.PROGRESS;
    }

    /** Players with an active route through {@code home} in this village and occurrence. */
    public List<UUID> routeCaptainsFor(String occurrence, String village, UUID home, Map<String, CommitmentDefinition> defs) {
        List<UUID> out = new ArrayList<>();
        String prefix = occurrence + "|";
        for (Map.Entry<String, Commitment> e : records.entrySet()) {
            Commitment c = e.getValue();
            if (!e.getKey().startsWith(prefix) || c.state != Commitment.State.ACTIVE || !c.village.equals(village)) continue;
            CommitmentDefinition def = defs.get(c.definitionId);
            if (!live(c, def) || def.action() != CommitmentDefinition.Action.ROUTE_STOPS || !c.homes.contains(home)) continue;
            UUID p = parse(e.getKey().substring(prefix.length()));
            if (p != null) out.add(p);
        }
        return out;
    }

    /** Homes picked as route stops in this village that no captain has had visited yet. */
    public Set<UUID> pendingStops(String occurrence, String village, Map<String, CommitmentDefinition> defs) {
        Set<UUID> out = new LinkedHashSet<>();
        String prefix = occurrence + "|";
        for (Map.Entry<String, Commitment> e : records.entrySet()) {
            Commitment c = e.getValue();
            if (!e.getKey().startsWith(prefix) || c.state != Commitment.State.ACTIVE || !c.village.equals(village)) continue;
            CommitmentDefinition def = defs.get(c.definitionId);
            if (!live(c, def) || def.action() != CommitmentDefinition.Action.ROUTE_STOPS) continue;
            for (UUID h : c.homes) if (!c.done.contains(h.toString())) out.add(h);
        }
        return out;
    }

    /** Marks the reward as given. Returns true exactly once per record, so restarts and repeats never pay twice. */
    public boolean claim(String occurrence, UUID player) {
        Commitment c = records.get(key(occurrence, player));
        if (c == null || c.state != Commitment.State.COMPLETED || c.claimed) return false;
        c.claimed = true;
        return true;
    }

    /** Records of an occurrence whose end-of-holiday summary has not been delivered yet. Does not mark them. */
    public Map<UUID, Commitment> unreported(String occurrence) {
        Map<UUID, Commitment> out = new LinkedHashMap<>();
        String prefix = occurrence + "|";
        for (Map.Entry<String, Commitment> e : records.entrySet()) {
            if (!e.getKey().startsWith(prefix) || e.getValue().reported) continue;
            UUID p = parse(e.getKey().substring(prefix.length()));
            if (p != null) out.put(p, e.getValue());
        }
        return out;
    }

    /** Marks a summary as delivered. Only called once the player actually received it. */
    public void markReported(String occurrence, UUID player) {
        Commitment c = records.get(key(occurrence, player));
        if (c != null) c.reported = true;
    }

    /** This player's records (occurrence key to record), oldest first. */
    public Map<String, Commitment> recordsOf(UUID player) {
        Map<String, Commitment> out = new LinkedHashMap<>();
        String suffix = "|" + player;
        for (Map.Entry<String, Commitment> e : records.entrySet()) {
            if (e.getKey().endsWith(suffix)) out.put(e.getKey().substring(0, e.getKey().length() - suffix.length()), e.getValue());
        }
        return out;
    }

    /** Summaries owed to a player who was offline when their holiday ended (any occurrence but the live one). */
    public Map<String, Commitment> summariesOwed(UUID player, String liveOccurrence) {
        Map<String, Commitment> out = new LinkedHashMap<>();
        recordsOf(player).forEach((occ, c) -> {
            if (!c.reported && !occ.equals(liveOccurrence)) out.put(occ, c);
        });
        return out;
    }

    /** Completed and paid roles whose completion message and Collection Book credit haven't reached the player. */
    public Map<String, Commitment> completionsOwed(UUID player) {
        Map<String, Commitment> out = new LinkedHashMap<>();
        recordsOf(player).forEach((occ, c) -> {
            if (c.state == Commitment.State.COMPLETED && c.claimed && !c.notified) out.put(occ, c);
        });
        return out;
    }

    /** Marks the completion message and Collection Book credit as delivered. Returns true exactly once. */
    public boolean markNotified(String occurrence, UUID player) {
        Commitment c = records.get(key(occurrence, player));
        if (c == null || !c.claimed || c.notified) return false;
        c.notified = true;
        return true;
    }

    /** Ends all other occurrences of a holiday when a new one starts. Returns how many records were removed. */
    public int pruneHoliday(String holidayId, String keepOccurrence) {
        int before = records.size();
        records.keySet().removeIf(k -> k.startsWith(holidayId + "|") && !k.startsWith(keepOccurrence + "|"));
        return before - records.size();
    }

    private static UUID parse(String s) {
        try {
            return UUID.fromString(s);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
