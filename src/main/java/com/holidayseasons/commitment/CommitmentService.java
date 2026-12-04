package com.holidayseasons.commitment;

import com.holidayseasons.EverFest;
import com.holidayseasons.ai.CelebrationDirector;
import com.holidayseasons.ai.TrickOrTreatGroup;
import com.holidayseasons.block.DoorbellBlock;
import com.holidayseasons.block.EverFestBlocks;
import com.holidayseasons.config.ServerConfig;
import com.holidayseasons.holiday.HolidayPhase;
import com.holidayseasons.holiday.HolidayPhaseChangedEvent;
import com.holidayseasons.holiday.HolidayTransition;
import com.holidayseasons.home.HomeRecord;
import com.holidayseasons.reputation.ReputationMath;
import com.holidayseasons.server.EverFestServer;
import com.holidayseasons.village.VillageRecord;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Festival roles (Milestone 1: Halloween's Route Captain and Candy Keeper). Players sign up at a village bell with
 * sneak + right-click and an empty hand, then use clickable chat lines. All state is server-side and only advanced by
 * existing successful actions (a finished trick-or-treat visit, candy handed to a waiting child): no polling, no chunk
 * loading. Turning {@code festivalCommitments} off leaves Halloween exactly as it was.
 */
public final class CommitmentService {
    /** How long a bell click lets the player use the role commands (ticks). */
    static final long BELL_WINDOW_TICKS = 20L * 60 * 5;
    static final int BELL_REACH = 32;

    private final MinecraftServer server;
    private final EverFestServer services;
    private final CommitmentData data;
    private final Map<UUID, BellVisit> lastBell = new HashMap<>();
    /** GameTests only: extra occurrences treated as open, so hooks can be exercised outside the real calendar. */
    private final Set<String> testOccurrences = new HashSet<>();

    record BellVisit(String village, long gameTime) {
    }

    public CommitmentService(MinecraftServer server, EverFestServer services) {
        this.server = server;
        this.services = services;
        this.data = server.overworld().getDataStorage().computeIfAbsent(CommitmentData.FACTORY, CommitmentData.FILE_ID);
    }

    public static boolean enabled() {
        return !ServerConfig.SPEC.isLoaded() || ServerConfig.INSTANCE.festivalCommitments.get();
    }

    public CommitmentBook book() {
        return data.book();
    }

    static Map<String, CommitmentDefinition> defs() {
        return CommitmentRegistry.definitions();
    }

    /** The holiday open for roles right now: preparing or active, never cleanup. */
    @Nullable
    CelebrationDirector.Festival openFestival() {
        if (!enabled()) return null;
        CelebrationDirector.Festival f = services.director().festival();
        return f != null && f.phase().isCelebrating() ? f : null;
    }

    List<CommitmentDefinition> offered(CelebrationDirector.Festival f) {
        List<CommitmentDefinition> out = new ArrayList<>();
        for (CommitmentDefinition d : defs().values()) {
            if (d.enabled() && d.holidayId().equals(f.holiday().id())) out.add(d);
        }
        return out;
    }

    // ------------------------------------------------------------------ signing up

    /** Sneak + right-click on a village bell with an empty hand. Returns true if the role menu was shown. */
    public boolean openMenu(ServerPlayer player, ServerLevel level, BlockPos bell) {
        CelebrationDirector.Festival f = openFestival();
        if (f == null || offered(f).isEmpty()) return false;
        VillageRecord village = services.objectives().villageAtBell(level, bell);
        if (village == null) return false;
        long now = level.getGameTime();
        lastBell.values().removeIf(v -> now - v.gameTime() > BELL_WINDOW_TICKS || now < v.gameTime());
        lastBell.put(player.getUUID(), new BellVisit(village.key, now));
        level.playSound(null, bell, SoundEvents.BELL_BLOCK, SoundSource.BLOCKS, 0.5f, 1.6f);
        showMenu(player, f, village);
        return true;
    }

    void showMenu(ServerPlayer player, CelebrationDirector.Festival f, VillageRecord village) {
        String occ = f.occurrence().key();
        Commitment cur = book().get(occ, player.getUUID());
        player.sendSystemMessage(Component.translatable("holidayseasons.commitment.menu").withStyle(ChatFormatting.GOLD));
        if (cur != null) statusLines(cur, true).forEach(player::sendSystemMessage);
        boolean here = cur == null || cur.village.equals(village.key);
        if (!here && cur.state() == Commitment.State.ACTIVE) {
            player.sendSystemMessage(Component.translatable(cur.started() ? "holidayseasons.commitment.other_village.locked"
                    : "holidayseasons.commitment.other_village.switch").withStyle(ChatFormatting.GRAY));
        }
        boolean canChoose = cur == null || (cur.state() == Commitment.State.ACTIVE && !cur.started());
        if (canChoose) {
            for (CommitmentDefinition d : offered(f)) {
                boolean mine = cur != null && cur.definitionId.equals(d.id());
                MutableComponent line = Component.literal(" ");
                line.append(mine ? Component.translatable("holidayseasons.commitment.current").withStyle(ChatFormatting.GREEN)
                        : button("holidayseasons.commitment.take", "/everfest role choose " + d.path(), d.nameKey() + ".desc"));
                line.append(" ").append(Component.translatable(d.nameKey()).withStyle(ChatFormatting.YELLOW));
                line.append(" - ").append(Component.translatable(d.nameKey() + ".desc", d.target()));
                player.sendSystemMessage(line);
            }
        }
        if (cur != null && cur.state() == Commitment.State.ACTIVE) {
            CommitmentDefinition def = defs().get(cur.definitionId);
            if (def != null && def.enabled() && !cur.started() && here) showHomes(player, def, cur, village);
            player.sendSystemMessage(Component.literal(" ").append(button("holidayseasons.commitment.drop", "/everfest role abandon",
                    "holidayseasons.commitment.drop.hover")));
        }
    }

    private void showHomes(ServerPlayer player, CommitmentDefinition def, Commitment cur, VillageRecord village) {
        List<HomeRecord> owned = services.homes().ownedBy(player.getUUID());
        if (owned.isEmpty()) {
            player.sendSystemMessage(Component.translatable("holidayseasons.commitment.no_homes").withStyle(ChatFormatting.GRAY));
            return;
        }
        player.sendSystemMessage(Component.translatable("holidayseasons.commitment.pick_homes", def.maxHomes(), cur.homes().size())
                .withStyle(ChatFormatting.GRAY));
        for (HomeRecord h : owned) {
            String problem = ineligible(def, h, village);
            MutableComponent line = Component.literal("  ");
            if (cur.homes().contains(h.id)) {
                line.append(button("holidayseasons.commitment.unpick", "/everfest role home " + h.id, "holidayseasons.commitment.unpick.hover"));
            } else if (problem == null) {
                line.append(button("holidayseasons.commitment.pick", "/everfest role home " + h.id, "holidayseasons.commitment.pick.hover"));
            } else {
                line.append(Component.literal("[-]").withStyle(ChatFormatting.DARK_GRAY));
            }
            line.append(" ").append(Component.literal(h.name()));
            if (problem != null && !cur.homes().contains(h.id)) line.append(Component.literal(" (").append(Component.translatable(problem)).append(")")
                    .withStyle(ChatFormatting.DARK_GRAY));
            player.sendSystemMessage(line);
        }
    }

    private static MutableComponent button(String labelKey, String command, String hoverKey) {
        return Component.literal("[").append(Component.translatable(labelKey)).append("]").withStyle(s -> s
                .withColor(ChatFormatting.AQUA)
                .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, command))
                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.translatable(hoverKey))));
    }

    /** Why a home can't be picked for this role, as a translation key, or null if it can. Never loads chunks. */
    @Nullable
    String ineligible(CommitmentDefinition def, HomeRecord h, VillageRecord village) {
        ServerLevel level = server.getLevel(h.dimension);
        if (level == null || !village.key.startsWith(h.dimension.location() + "|")) return "holidayseasons.commitment.why.far";
        int radius = ServerConfig.SPEC.isLoaded() ? ServerConfig.INSTANCE.trickOrTreatRadius.get() : 48;
        if (h.entrance().distSqr(village.centre()) > (double) radius * radius) return "holidayseasons.commitment.why.far";
        if (!h.acceptVisitors()) return "holidayseasons.commitment.why.closed";
        if (!level.isLoaded(h.entrance())) return "holidayseasons.commitment.why.unloaded";
        if (!hasNear(level, h.entrance(), true)) return "holidayseasons.commitment.why.bowl";
        if (def.action() == CommitmentDefinition.Action.ROUTE_STOPS && !hasNear(level, h.entrance(), false)) return "holidayseasons.commitment.why.doorbell";
        return null;
    }

    /** A candy bowl (bowl = true) or doorbell near the entrance, using the same reach the trick-or-treat code uses. */
    private static boolean hasNear(ServerLevel level, BlockPos entrance, boolean bowl) {
        int r = 3;
        for (BlockPos p : BlockPos.betweenClosed(entrance.offset(-r, -1, -r), entrance.offset(r, 2, r))) {
            if (!level.isLoaded(p)) continue;
            BlockState s = level.getBlockState(p);
            if (bowl ? s.is(EverFestBlocks.CANDY_BOWL.get()) : s.getBlock() instanceof DoorbellBlock) return true;
        }
        return false;
    }

    // ------------------------------------------------------------------ commands

    @Nullable
    private VillageRecord bellVillage(ServerPlayer player) {
        BellVisit v = lastBell.get(player.getUUID());
        long now = player.serverLevel().getGameTime();
        if (v == null || now - v.gameTime() > BELL_WINDOW_TICKS || now < v.gameTime()) return null;
        VillageRecord rec = services.director().villages().get(v.village());
        if (rec == null || !v.village().startsWith(player.serverLevel().dimension().location() + "|")) return null;
        if (player.blockPosition().distSqr(rec.centre()) > (double) BELL_REACH * BELL_REACH) return null;
        return rec;
    }

    /** Shows the live role, or after the holiday the last one this player had, so a final result stays readable. */
    public int commandStatus(ServerPlayer player) {
        String occ = liveOccurrence();
        Commitment cur = occ == null ? null : book().get(occ, player.getUUID());
        boolean live = cur != null;
        if (cur == null) {
            for (Commitment c : book().recordsOf(player.getUUID()).values()) cur = c;
        }
        if (cur == null) {
            player.sendSystemMessage(Component.translatable("holidayseasons.commitment.none"));
        } else {
            statusLines(cur, live).forEach(player::sendSystemMessage);
        }
        return 1;
    }

    public int commandChoose(ServerPlayer player, String path) {
        CelebrationDirector.Festival f = openFestival();
        VillageRecord village = bellVillage(player);
        if (f == null || village == null) return fail(player, "holidayseasons.commitment.use_bell");
        CommitmentDefinition def = null;
        for (CommitmentDefinition d : offered(f)) if (d.path().equals(path)) def = d;
        if (def == null) return fail(player, "holidayseasons.commitment.unknown");
        CommitmentBook.Choose r = book().choose(f.occurrence().key(), player.getUUID(), village.key, def);
        data.setDirty();
        String key = "holidayseasons.commitment.choose." + r.name().toLowerCase(Locale.ROOT);
        player.sendSystemMessage(Component.translatable(key, Component.translatable(def.nameKey())));
        if (r == CommitmentBook.Choose.CHOSEN || r == CommitmentBook.Choose.SWITCHED || r == CommitmentBook.Choose.ALREADY) {
            showMenu(player, f, village);
        }
        return 1;
    }

    public int commandPickHome(ServerPlayer player, String rawId) {
        CelebrationDirector.Festival f = openFestival();
        VillageRecord village = bellVillage(player);
        if (f == null || village == null) return fail(player, "holidayseasons.commitment.use_bell");
        String occ = f.occurrence().key();
        Commitment cur = book().get(occ, player.getUUID());
        CommitmentDefinition def = cur == null ? null : defs().get(cur.definitionId);
        if (def == null || !def.enabled()) return fail(player, "holidayseasons.commitment.none");
        if (!cur.village.equals(village.key)) return fail(player, "holidayseasons.commitment.other_village.pick");
        UUID id;
        try {
            id = UUID.fromString(rawId);
        } catch (IllegalArgumentException e) {
            return fail(player, "holidayseasons.commitment.unknown_home");
        }
        HomeRecord home = services.homes().get(id);
        if (home == null || !home.owner.equals(player.getUUID())) return fail(player, "holidayseasons.commitment.unknown_home");
        if (!cur.homes().contains(id)) {
            String problem = ineligible(def, home, village);
            if (problem != null) return fail(player, problem);
        }
        CommitmentBook.Pick r = book().pickHome(occ, player.getUUID(), def, id);
        data.setDirty();
        player.sendSystemMessage(Component.translatable("holidayseasons.commitment.pick." + r.name().toLowerCase(Locale.ROOT), home.name(), def.maxHomes()));
        showMenu(player, f, village);
        return 1;
    }

    /** Drops the role. Dropping one that has already made progress asks for a second click, because it is final. */
    public int commandAbandon(ServerPlayer player, boolean confirmed) {
        CelebrationDirector.Festival f = openFestival();
        if (f == null) return fail(player, "holidayseasons.commitment.none");
        Commitment cur = book().get(f.occurrence().key(), player.getUUID());
        if (!confirmed && cur != null && cur.state() == Commitment.State.ACTIVE && cur.started()) {
            player.sendSystemMessage(Component.translatable("holidayseasons.commitment.drop.warning").withStyle(ChatFormatting.GOLD));
            player.sendSystemMessage(Component.literal(" ").append(button("holidayseasons.commitment.drop.confirm",
                    "/everfest role abandon confirm", "holidayseasons.commitment.drop.hover")));
            return 1;
        }
        CommitmentBook.Abandon r = book().abandon(f.occurrence().key(), player.getUUID());
        data.setDirty();
        player.sendSystemMessage(Component.translatable("holidayseasons.commitment.abandon." + r.name().toLowerCase(Locale.ROOT)));
        return 1;
    }

    private static int fail(ServerPlayer player, String key) {
        player.sendSystemMessage(Component.translatable(key).withStyle(ChatFormatting.RED));
        return 0;
    }

    /** One-line state. {@code live} is false once the holiday has ended, so an unfinished role reads as ended. */
    Component status(Commitment c, boolean live) {
        CommitmentDefinition def = defs().get(c.definitionId);
        Component name = def == null ? Component.literal(c.definitionId) : Component.translatable(def.nameKey());
        int needed = def == null ? 0 : c.needed(def);
        String state = c.state() == Commitment.State.ACTIVE && (!live || def == null || !def.enabled()) ? "ended" : c.state().name().toLowerCase(Locale.ROOT);
        return Component.translatable("holidayseasons.commitment.status." + state, name, c.done().size(), needed).withStyle(ChatFormatting.YELLOW);
    }

    /** Full status: state, village, homes with what each still needs, and when the role ends. */
    List<Component> statusLines(Commitment c, boolean live) {
        List<Component> out = new ArrayList<>();
        out.add(status(c, live));
        VillageRecord v = services.director().villages().get(c.village);
        if (v != null) out.add(Component.translatable("holidayseasons.commitment.status.village", v.centre().getX(), v.centre().getZ())
                .withStyle(ChatFormatting.GRAY));
        CommitmentDefinition def = defs().get(c.definitionId);
        boolean route = def != null && def.action() == CommitmentDefinition.Action.ROUTE_STOPS;
        for (UUID h : c.homes()) {
            HomeRecord home = services.homes().get(h);
            String name = home == null ? "?" : home.name();
            String key = !route ? "holidayseasons.commitment.status.home"
                    : c.done().contains(h.toString()) ? "holidayseasons.commitment.status.stop_done" : "holidayseasons.commitment.status.stop_todo";
            out.add(Component.translatable(key, name).withStyle(ChatFormatting.GRAY));
        }
        if (live && c.state() == Commitment.State.ACTIVE) {
            if (c.homes().isEmpty()) out.add(Component.translatable("holidayseasons.commitment.status.no_home").withStyle(ChatFormatting.GRAY));
            if (def != null) out.add(Component.translatable(route ? "holidayseasons.commitment.rule.route" : "holidayseasons.commitment.rule.keeper")
                    .withStyle(ChatFormatting.GRAY));
            out.add(Component.translatable("holidayseasons.commitment.status.deadline").withStyle(ChatFormatting.GRAY));
        }
        return out;
    }

    // ------------------------------------------------------------------ hooks from existing actions

    /** The real occurrence roles can progress in right now, or null outside preparing/active (or with the feature off). */
    @Nullable
    String liveOccurrence() {
        CelebrationDirector.Festival f = openFestival();
        return f == null ? null : f.occurrence().key();
    }

    /** Whether hooks for this occurrence may count: the live one, or one a GameTest opened. */
    boolean isOpen(@Nullable String occ) {
        return occ != null && enabled() && (testOccurrences.contains(occ) || occ.equals(liveOccurrence()));
    }

    /** GameTests only: treat {@code occurrence} as open until {@link #closeForTest}. */
    public void openForTest(String occurrence) {
        testOccurrences.add(occurrence);
    }

    public void closeForTest(String occurrence) {
        testOccurrences.remove(occurrence);
    }

    /**
     * Puts unvisited Route Captain stops first while keeping the existing distance order inside each group. The list is
     * already filtered by the normal radius, per-house visit cap and visited set, so this never adds a destination.
     */
    public void prioritise(String villageKey, String occ, List<TrickOrTreatGroup.Destination> candidates) {
        if (candidates.size() < 2 || !isOpen(occ)) return;
        Set<UUID> pending = book().pendingStops(occ, villageKey, defs());
        if (pending.isEmpty()) return;
        candidates.sort(Comparator.comparingInt(d -> d.homeId() != null && pending.contains(d.homeId()) ? 0 : 1));
    }

    /** A trick-or-treat group finished a door (treat or trick). Credits every captain whose route includes that home. */
    public void onVisit(String villageKey, String occ, TrickOrTreatGroup.Destination d) {
        // A group from an earlier or later occurrence, or a hook after cleanup, never counts.
        if (d.homeId() == null || !isOpen(occ)) return;
        for (UUID captain : book().routeCaptainsFor(occ, villageKey, d.homeId(), defs())) {
            Commitment c = book().get(occ, captain);
            CommitmentDefinition def = c == null ? null : defs().get(c.definitionId);
            if (def == null) continue;
            handle(occ, captain, def, c, book().credit(occ, captain, def, d.homeId().toString()), d.homeId());
        }
    }

    /** A player handed candy to a child whose group is waiting at {@code group.current}. */
    public void onCandyGiven(Player player, Villager child, TrickOrTreatGroup group) {
        if (!enabled() || group.current == null || group.current.homeId() == null) return;
        List<String> open = new ArrayList<>(testOccurrences);
        String live = liveOccurrence();
        if (live != null && !open.contains(live)) open.add(live);
        for (String occ : open) {
            Commitment c = book().get(occ, player.getUUID());
            CommitmentDefinition def = c == null ? null : defs().get(c.definitionId);
            if (def == null || def.action() != CommitmentDefinition.Action.SERVE_CHILDREN) continue;
            if (!c.homes().contains(group.current.homeId())) continue;
            // The home must still have its candy bowl (checked only where it's loaded; the player is standing at it).
            HomeRecord home = services.homes().get(group.current.homeId());
            ServerLevel level = home == null ? null : server.getLevel(home.dimension);
            if (level == null || !level.isLoaded(home.entrance()) || !hasNear(level, home.entrance(), true)) continue;
            handle(occ, player.getUUID(), def, c, book().credit(occ, player.getUUID(), def, child.getUUID().toString()), group.current.homeId());
        }
    }

    private void handle(String occ, UUID playerId, CommitmentDefinition def, Commitment c, CommitmentBook.Credit r, UUID homeId) {
        if (r == CommitmentBook.Credit.IGNORED || r == CommitmentBook.Credit.DUPLICATE) return;
        data.setDirty();
        ServerPlayer player = server.getPlayerList().getPlayer(playerId);
        if (r == CommitmentBook.Credit.PROGRESS) {
            if (player != null) player.displayClientMessage(Component.translatable("holidayseasons.commitment.progress",
                    Component.translatable(def.nameKey()), c.done().size(), c.needed(def)), true);
            return;
        }
        // Completed: pay once, persistently, before any effect.
        if (!book().claim(occ, playerId)) return;
        data.setDirty();
        ReputationMath.Action reward = rewardAction(def);
        if (reward != null) services.reputation().add(playerId, c.village, reward, services.calendar().snapshot().epochDay());
        HomeRecord home = services.homes().get(homeId);
        if (home != null) {
            ServerLevel level = server.getLevel(home.dimension);
            BlockPos at = home.entrance();
            if (level != null && level.isLoaded(at)) {
                level.sendParticles(ParticleTypes.HAPPY_VILLAGER, at.getX() + 0.5, at.getY() + 1.2, at.getZ() + 0.5, 14, 0.7, 0.5, 0.7, 0.02);
                level.playSound(null, at, SoundEvents.VILLAGER_CELEBRATE, SoundSource.NEUTRAL, 1f, 1.2f);
            }
        }
        // Online: tell them and count it now. Offline: both wait for their next login (onLogin), exactly once.
        if (player != null) deliverCompletion(player, occ, def);
        EverFest.LOGGER.info("EverFest: festival role {} completed by {} in {}", def.id(), playerId, c.village);
    }

    private void deliverCompletion(ServerPlayer player, String occ, CommitmentDefinition def) {
        if (!book().markNotified(occ, player.getUUID())) return;
        data.setDirty();
        player.sendSystemMessage(Component.translatable("holidayseasons.commitment.complete", Component.translatable(def.nameKey()))
                .withStyle(ChatFormatting.GOLD));
        services.collection().count(player, "festival_roles_completed", 1);
    }

    /** A player joined: deliver a completion or end-of-holiday summary they missed while offline. Bounded by their own records. */
    public void onLogin(ServerPlayer player) {
        if (!enabled()) return;
        UUID id = player.getUUID();
        for (Map.Entry<String, Commitment> e : book().completionsOwed(id).entrySet()) {
            CommitmentDefinition def = defs().get(e.getValue().definitionId);
            if (def != null) deliverCompletion(player, e.getKey(), def);
        }
        String live = liveOccurrence();
        for (Map.Entry<String, Commitment> e : book().summariesOwed(id, live == null ? "" : live).entrySet()) {
            sendSummary(player, e.getValue());
            book().markReported(e.getKey(), id);
            data.setDirty();
        }
    }

    @Nullable
    static ReputationMath.Action rewardAction(CommitmentDefinition def) {
        try {
            ReputationMath.Action a = ReputationMath.Action.valueOf(def.reward().toUpperCase(Locale.ROOT));
            return a.points > 0 ? a : null;
        } catch (IllegalArgumentException e) {
            EverFest.LOGGER.warn("EverFest: festival role {} names unknown reward {}; no reputation given", def.id(), def.reward());
            return null;
        }
    }

    // ------------------------------------------------------------------ lifecycle

    /** New occurrence: drop last year's records for this holiday. Cleanup, abort or skip: send each player a summary. */
    public void onPhaseChanged(HolidayPhaseChangedEvent e) {
        HolidayTransition t = e.getTransition();
        if (t.kind() == HolidayTransition.Kind.ENTER && t.to() == HolidayPhase.PREPARING) {
            if (book().pruneHoliday(t.holidayId(), t.occurrenceKey()) > 0) data.setDirty();
        }
        boolean ending = t.kind() != HolidayTransition.Kind.ENTER || t.to() == HolidayPhase.CLEANUP || t.to() == HolidayPhase.COMPLETED;
        if (ending) summarise(t.occurrenceKey());
    }

    /** Sends the end-of-holiday summary to everyone online; offline players get it on their next login. */
    void summarise(String occ) {
        for (Map.Entry<UUID, Commitment> e : book().unreported(occ).entrySet()) {
            ServerPlayer player = server.getPlayerList().getPlayer(e.getKey());
            if (player == null) continue;
            sendSummary(player, e.getValue());
            book().markReported(occ, e.getKey());
            data.setDirty();
        }
    }

    private void sendSummary(ServerPlayer player, Commitment c) {
        player.sendSystemMessage(Component.translatable("holidayseasons.commitment.summary").withStyle(ChatFormatting.GOLD));
        player.sendSystemMessage(status(c, false));
        CommitmentDefinition def = defs().get(c.definitionId);
        if (def == null || def.action() != CommitmentDefinition.Action.ROUTE_STOPS) return;
        for (UUID h : c.homes()) {
            HomeRecord home = services.homes().get(h);
            String key = c.done().contains(h.toString()) ? "holidayseasons.commitment.stop.visited"
                    : home == null || !home.acceptVisitors() ? "holidayseasons.commitment.stop.unavailable"
                    : "holidayseasons.commitment.stop.missed";
            player.sendSystemMessage(Component.translatable(key, home == null ? "?" : home.name()));
        }
    }
}
