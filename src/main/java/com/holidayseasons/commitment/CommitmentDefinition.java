package com.holidayseasons.commitment;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.Locale;

/**
 * One role a player can commit to for a holiday, loaded from {@code data/<ns>/everfest/commitment/<name>.json}.
 * Pure data with no Minecraft types so the rules can be unit tested anywhere.
 *
 * @param id        resource id of the file, e.g. {@code holidayseasons:route_captain}
 * @param holidayId holiday the role belongs to, e.g. {@code holidayseasons:halloween}
 * @param action    what the player does to make progress
 * @param target    how many distinct things complete the role (for {@link Action#ROUTE_STOPS}: most stops you may pick)
 * @param reward    name of an existing reputation action granted once on completion, lower case (e.g. {@code community_objective})
 * @param enabled   false hides the role without deleting the file
 */
public record CommitmentDefinition(String id, String holidayId, Action action, int target, String reward, boolean enabled) {
    public static final int MAX_TARGET = 8;

    /** What a role asks the player to do. New actions need code; unknown ones disable just that role. */
    public enum Action {
        /** Pick up to {@code target} of your homes; the role completes when trick-or-treaters have visited every picked stop. */
        ROUTE_STOPS,
        /** Hand candy yourself to {@code target} different children waiting at your picked home. */
        SERVE_CHILDREN;

        /** How many homes the player picks for this action. */
        public int maxHomes(int target) {
            return this == ROUTE_STOPS ? target : 1;
        }
    }

    /** Result of parsing one file: a definition, or an error that disables only that role. */
    public record Parsed(CommitmentDefinition definition, String error) {
        public boolean ok() {
            return definition != null;
        }
    }

    public String path() {
        int i = id.indexOf(':');
        return i < 0 ? id : id.substring(i + 1);
    }

    /** Translation key for the role's name, e.g. {@code holidayseasons.commitment.route_captain}. */
    public String nameKey() {
        return "holidayseasons.commitment." + path();
    }

    public int maxHomes() {
        return action.maxHomes(target);
    }

    public static Parsed parse(String id, JsonElement json) {
        if (id == null || !id.matches("[a-z0-9_.-]+:[a-z0-9_./-]+")) return new Parsed(null, "bad id " + id);
        if (json == null || !json.isJsonObject()) return new Parsed(null, "not a JSON object");
        JsonObject o = json.getAsJsonObject();
        try {
            String holiday = string(o, "holiday", null);
            if (holiday == null || !holiday.contains(":")) return new Parsed(null, "missing or invalid \"holiday\"");
            String actionName = string(o, "action", null);
            if (actionName == null) return new Parsed(null, "missing \"action\"");
            Action action;
            try {
                action = Action.valueOf(actionName.toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                return new Parsed(null, "unknown action \"" + actionName + "\"");
            }
            int target = o.has("target") ? o.get("target").getAsInt() : 3;
            if (target < 1 || target > MAX_TARGET) return new Parsed(null, "\"target\" must be 1 to " + MAX_TARGET);
            String reward = string(o, "reward", "festival_participation").toLowerCase(Locale.ROOT);
            if (!reward.matches("[a-z_]+")) return new Parsed(null, "invalid \"reward\"");
            boolean enabled = !o.has("enabled") || o.get("enabled").getAsBoolean();
            return new Parsed(new CommitmentDefinition(id, holiday, action, target, reward, enabled), null);
        } catch (RuntimeException e) {
            return new Parsed(null, "invalid value: " + e.getMessage());
        }
    }

    private static String string(JsonObject o, String key, String fallback) {
        return o.has(key) && o.get(key).isJsonPrimitive() ? o.get(key).getAsString() : fallback;
    }
}
