package com.holidayseasons.commitment;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** One player's role for one holiday occurrence. Bounded: at most {@link CommitmentDefinition#MAX_TARGET} homes and targets. */
public final class Commitment {
    public enum State { ACTIVE, COMPLETED, ABANDONED }

    public final String definitionId;
    public final String village;
    final List<UUID> homes = new ArrayList<>();
    final Set<String> done = new LinkedHashSet<>();
    State state = State.ACTIVE;
    boolean claimed;
    boolean reported;
    /** The completion message and Collection Book credit reached the player (they may have been offline). */
    boolean notified;

    public Commitment(String definitionId, String village) {
        if (definitionId.contains(";") || definitionId.contains(",")) throw new IllegalArgumentException("bad id " + definitionId);
        if (village.contains(";")) throw new IllegalArgumentException("bad village " + village);
        this.definitionId = definitionId;
        this.village = village;
    }

    public List<UUID> homes() {
        return Collections.unmodifiableList(homes);
    }

    public Set<String> done() {
        return Collections.unmodifiableSet(done);
    }

    public State state() {
        return state;
    }

    public boolean claimed() {
        return claimed;
    }

    public boolean reported() {
        return reported;
    }

    public boolean notified() {
        return notified;
    }

    public boolean started() {
        return !done.isEmpty();
    }

    /** Progress needed to complete: every picked stop for a route, otherwise the definition's target. */
    public int needed(CommitmentDefinition def) {
        return def.action() == CommitmentDefinition.Action.ROUTE_STOPS ? homes.size() : def.target();
    }

    /** Compact, versioned text form: {@code v2;def;village;state;claimed;reported;notified;homes;done}. */
    public String encode() {
        StringBuilder b = new StringBuilder("v2;");
        b.append(definitionId).append(';').append(village).append(';').append(state.name()).append(';')
                .append(claimed ? 1 : 0).append(';').append(reported ? 1 : 0).append(';').append(notified ? 1 : 0).append(';');
        b.append(String.join(",", homes.stream().map(UUID::toString).toList())).append(';');
        b.append(String.join(",", done));
        return b.toString();
    }

    /**
     * Reads {@link #encode()} output (and the older v1 form, which had no notified flag: a claimed v1 record counts as
     * notified so nobody is messaged twice). Returns null for anything malformed so a bad entry is dropped, never a crash.
     */
    public static Commitment decode(String s) {
        if (s == null) return null;
        boolean v1 = s.startsWith("v1;");
        if (!v1 && !s.startsWith("v2;")) return null;
        String[] p = s.split(";", -1);
        if (p.length != (v1 ? 8 : 9)) return null;
        int at = v1 ? 6 : 7;
        try {
            Commitment c = new Commitment(p[1], p[2]);
            c.state = State.valueOf(p[3]);
            c.claimed = "1".equals(p[4]);
            c.reported = "1".equals(p[5]);
            c.notified = v1 ? c.claimed : "1".equals(p[6]);
            if (!p[at].isEmpty()) for (String h : p[at].split(",")) {
                if (c.homes.size() < CommitmentDefinition.MAX_TARGET) c.homes.add(UUID.fromString(h));
            }
            if (!p[at + 1].isEmpty()) for (String d : p[at + 1].split(",")) {
                if (c.done.size() < CommitmentDefinition.MAX_TARGET) c.done.add(d);
            }
            return c;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
