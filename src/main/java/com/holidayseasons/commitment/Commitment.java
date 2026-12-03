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

    public boolean started() {
        return !done.isEmpty();
    }

    /** Progress needed to complete: every picked stop for a route, otherwise the definition's target. */
    public int needed(CommitmentDefinition def) {
        return def.action() == CommitmentDefinition.Action.ROUTE_STOPS ? homes.size() : def.target();
    }

    /** Compact, versioned text form: {@code v1;def;village;state;claimed;reported;homes;done}. */
    public String encode() {
        StringBuilder b = new StringBuilder("v1;");
        b.append(definitionId).append(';').append(village).append(';').append(state.name()).append(';')
                .append(claimed ? 1 : 0).append(';').append(reported ? 1 : 0).append(';');
        b.append(String.join(",", homes.stream().map(UUID::toString).toList())).append(';');
        b.append(String.join(",", done));
        return b.toString();
    }

    /** Reads {@link #encode()} output; returns null for anything malformed so a bad entry can be dropped, never crash. */
    public static Commitment decode(String s) {
        if (s == null || !s.startsWith("v1;")) return null;
        String[] p = s.split(";", -1);
        if (p.length != 8) return null;
        try {
            Commitment c = new Commitment(p[1], p[2]);
            c.state = State.valueOf(p[3]);
            c.claimed = "1".equals(p[4]);
            c.reported = "1".equals(p[5]);
            if (!p[6].isEmpty()) for (String h : p[6].split(",")) {
                if (c.homes.size() < CommitmentDefinition.MAX_TARGET) c.homes.add(UUID.fromString(h));
            }
            if (!p[7].isEmpty()) for (String d : p[7].split(",")) {
                if (c.done.size() < CommitmentDefinition.MAX_TARGET) c.done.add(d);
            }
            return c;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
