package com.holidayseasons.gametest;

import com.holidayseasons.EverFest;
import com.holidayseasons.ai.FollowGroupTask;
import com.holidayseasons.ai.TrickOrTreatGroup;
import com.holidayseasons.ai.TrickOrTreatTask;
import com.holidayseasons.block.EverFestBlocks;
import com.holidayseasons.block.entity.CandyBowlBlockEntity;
import com.holidayseasons.commitment.Commitment;
import com.holidayseasons.commitment.CommitmentBook;
import com.holidayseasons.commitment.CommitmentData;
import com.holidayseasons.commitment.CommitmentDefinition;
import com.holidayseasons.commitment.CommitmentRegistry;
import com.holidayseasons.commitment.CommitmentService;
import com.holidayseasons.home.HomeRecord;
import com.holidayseasons.item.EverFestItems;
import com.holidayseasons.server.EverFestServer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.schedule.Activity;
import net.minecraft.world.entity.schedule.Schedule;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.UUID;

/**
 * In-world tests for festival roles (Milestone 1). Each test uses its own made-up occurrence and village key, and tells
 * the role service to treat that occurrence as open, so the real calendar and other tests are never touched.
 */
@GameTestHolder(EverFest.MOD_ID)
@PrefixGameTestTemplate(false)
public final class CommitmentGameTests {
    private static final String ROUTE_ID = "holidayseasons:route_captain";
    private static final String CANDY_ID = "holidayseasons:candy_keeper";

    private CommitmentGameTests() {
    }

    private static CommitmentDefinition def(GameTestHelper helper, String id) {
        CommitmentDefinition d = CommitmentRegistry.definitions().get(id);
        helper.assertTrue(d != null && d.enabled(), "the built-in role " + id + " is loaded");
        return d;
    }

    private static Villager child(GameTestHelper helper, BlockPos pos) {
        Villager v = helper.spawn(EntityType.VILLAGER, pos);
        v.setAge(-24000 * 5);
        v.getBrain().setSchedule(Schedule.EMPTY);
        v.getBrain().setActiveActivityIfPossible(Activity.IDLE);
        return v;
    }

    /** Hearth, door and a stocked candy bowl, laid out like the plain Halloween home test. */
    private static HomeRecord home(GameTestHelper helper, EverFestServer s, UUID owner) {
        BlockPos hearthRel = new BlockPos(8, 2, 2);
        BlockPos doorRel = new BlockPos(8, 2, 6);
        helper.setBlock(hearthRel, EverFestBlocks.HOLIDAY_HEARTH.get());
        helper.setBlock(doorRel, Blocks.OAK_DOOR.defaultBlockState().setValue(DoorBlock.FACING, Direction.SOUTH).setValue(DoorBlock.HALF, DoubleBlockHalf.LOWER));
        helper.setBlock(doorRel.above(), Blocks.OAK_DOOR.defaultBlockState().setValue(DoorBlock.FACING, Direction.SOUTH).setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER));
        HomeRecord home = s.homes().register(helper.getLevel(), owner, "Owner", helper.absolutePos(hearthRel));
        helper.setBlock(BOWL, EverFestBlocks.CANDY_BOWL.get());
        ((CandyBowlBlockEntity) helper.getBlockEntity(BOWL)).add(new ItemStack(EverFestItems.CHOCOLATE_BAR.get(), 6));
        return home;
    }

    private static final BlockPos BOWL = new BlockPos(10, 2, 8);

    @GameTest(template = "plot_16x16", timeoutTicks = 1200)
    public static void routeCaptainCompletesFromARealVisitAndIsPaidOnce(GameTestHelper helper) {
        EverFestServer s = EverFestServer.require();
        CommitmentService roles = s.commitments();
        CommitmentDefinition route = def(helper, ROUTE_ID);
        UUID captain = UUID.randomUUID(); // not online: completion message and Book credit must wait for login
        HomeRecord home = home(helper, s, captain);
        String occ = "holidayseasons:halloween|test|" + UUID.randomUUID();
        String village = "test|role|" + UUID.randomUUID();
        CommitmentBook book = roles.book();
        helper.assertTrue(book.choose(occ, captain, village, route) == CommitmentBook.Choose.CHOSEN, "captain takes the role");
        helper.assertTrue(book.pickHome(occ, captain, route, home.id) == CommitmentBook.Pick.ADDED, "and picks the home as a stop");
        int before = s.reputation().get(captain, village);
        roles.openForTest(occ);

        Villager leader = child(helper, new BlockPos(3, 2, 13));
        Villager friend = child(helper, new BlockPos(4, 2, 14));
        TrickOrTreatGroup group = new TrickOrTreatGroup(leader);
        group.members.add(friend);
        TrickOrTreatTask task = new TrickOrTreatTask(occ, village, s.halloween(), group, 3);
        s.director().assign(leader, task);
        s.director().assign(friend, new FollowGroupTask(task.occurrenceKey, village, group));
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(task.isDone(), "the group visits the stop and goes home"))
                .thenExecute(() -> {
                    try {
                        Commitment c = book.get(occ, captain);
                        helper.assertTrue(group.visited.contains("home:" + home.id), "the stop was visited");
                        helper.assertTrue(c.state() == Commitment.State.COMPLETED, "one visit to the only stop completes the route, state " + c.state());
                        helper.assertTrue(c.claimed(), "the reward is marked paid");
                        helper.assertTrue(s.reputation().get(captain, village) > before, "the village reputation reward arrived");
                        int paid = s.reputation().get(captain, village);
                        helper.assertTrue(!book.claim(occ, captain), "a second claim is refused");
                        helper.assertTrue(s.reputation().get(captain, village) == paid, "and pays nothing");
                        helper.assertTrue(book.completionsOwed(captain).containsKey(occ), "the offline captain is owed the message and Book credit");
                        helper.assertTrue(book.pendingStops(occ, village, CommitmentRegistry.definitions()).isEmpty(), "a finished route stops jumping the queue");
                    } finally {
                        roles.closeForTest(occ);
                        book.pruneHoliday(occ, "none"); // only this test's records
                        s.homes().unregister(home.id);
                    }
                })
                .thenSucceed();
    }

    @GameTest(template = "plot_16x16")
    public static void candyKeeperCountsOnlyHandCandyAtThePickedHome(GameTestHelper helper) {
        EverFestServer s = EverFestServer.require();
        CommitmentService roles = s.commitments();
        CommitmentDefinition candy = def(helper, CANDY_ID);
        Player player = helper.makeMockPlayer(GameType.SURVIVAL);
        UUID keeper = player.getUUID();
        HomeRecord home = home(helper, s, keeper);
        String occ = "holidayseasons:halloween|test|" + UUID.randomUUID();
        String village = "test|role|" + UUID.randomUUID();
        CommitmentBook book = roles.book();
        book.choose(occ, keeper, village, candy);
        book.pickHome(occ, keeper, candy, home.id);
        roles.openForTest(occ);
        try {
            Villager a = child(helper, new BlockPos(6, 2, 10));
            Villager b = child(helper, new BlockPos(7, 2, 10));
            Villager c = child(helper, new BlockPos(9, 2, 10));
            TrickOrTreatGroup atHome = waiting(a, home.entrance(), home.id);
            TrickOrTreatGroup elsewhere = waiting(b, home.entrance(), UUID.randomUUID());

            roles.onCandyGiven(player, a, atHome);
            roles.onCandyGiven(player, a, atHome);
            helper.assertTrue(book.get(occ, keeper).done().size() == 1, "the same child counts once");
            roles.onCandyGiven(player, b, elsewhere);
            helper.assertTrue(book.get(occ, keeper).done().size() == 1, "a group waiting at another home doesn't count");
            roles.onCandyGiven(player, b, atHome);
            helper.assertTrue(book.get(occ, keeper).done().size() == 2, "a second child at the picked home counts");

            helper.setBlock(BOWL, Blocks.AIR);
            roles.onCandyGiven(player, c, atHome);
            helper.assertTrue(book.get(occ, keeper).done().size() == 2, "with the candy bowl gone the home no longer qualifies");

            helper.setBlock(BOWL, EverFestBlocks.CANDY_BOWL.get());
            roles.onCandyGiven(player, c, atHome);
            Commitment done = book.get(occ, keeper);
            helper.assertTrue(done.state() == Commitment.State.COMPLETED && done.claimed(), "three different children complete the role, paid once");

            roles.closeForTest(occ);
            Villager late = child(helper, new BlockPos(11, 2, 10));
            roles.onCandyGiven(player, late, atHome);
            helper.assertTrue(book.get(occ, keeper).done().size() == 3, "nothing counts once that occurrence is no longer open");
        } finally {
            roles.closeForTest(occ);
            book.pruneHoliday(occ, "none"); // only this test's records
            s.homes().unregister(home.id);
        }
        helper.succeed();
    }

    @GameTest(template = "plot_16x16")
    public static void staleVisitsNeverCountAndRolesSurviveARestart(GameTestHelper helper) {
        EverFestServer s = EverFestServer.require();
        CommitmentService roles = s.commitments();
        CommitmentDefinition route = def(helper, ROUTE_ID);
        UUID captain = UUID.randomUUID();
        UUID stop = UUID.randomUUID();
        String occ = "holidayseasons:halloween|test|" + UUID.randomUUID();
        String village = "test|role|" + UUID.randomUUID();
        CommitmentBook book = roles.book();
        book.choose(occ, captain, village, route);
        book.pickHome(occ, captain, route, stop);
        book.pickHome(occ, captain, route, UUID.randomUUID());
        TrickOrTreatGroup.Destination door = new TrickOrTreatGroup.Destination("home:" + stop, BlockPos.ZERO, BlockPos.ZERO, stop);
        try {
            roles.onVisit(village, occ, door);
            helper.assertTrue(book.get(occ, captain).done().isEmpty(), "a visit for an occurrence that isn't open doesn't count");
            roles.openForTest(occ);
            roles.onVisit("test|role|elsewhere", occ, door);
            helper.assertTrue(book.get(occ, captain).done().isEmpty(), "a visit in another village doesn't count");
            roles.onVisit(village, occ, door);
            roles.onVisit(village, occ, door);
            helper.assertTrue(book.get(occ, captain).done().size() == 1, "one stop counts once (" + book.get(occ, captain).done() + ")");
            helper.assertTrue(book.get(occ, captain).state() == Commitment.State.ACTIVE, "one of two stops leaves the route open");

            // Save and load through the real world-save format, as a restart does.
            CommitmentData saved = CommitmentData.FACTORY.constructor().get();
            book.records().forEach((k, c) -> saved.book().restore(k, Commitment.decode(c.encode())));
            CompoundTag tag = saved.save(new CompoundTag(), helper.getLevel().registryAccess());
            CommitmentData loaded = CommitmentData.FACTORY.deserializer().apply(tag, helper.getLevel().registryAccess());
            Commitment back = loaded.book().get(occ, captain);
            helper.assertTrue(back != null && back.state() == Commitment.State.ACTIVE && back.done().contains(stop.toString())
                    && back.homes().size() == 2, "progress, picks and state survive a save and load");
            helper.assertTrue(loaded.book().choose(occ, captain, village, def(helper, CANDY_ID)) == CommitmentBook.Choose.LOCKED,
                    "and the role stays locked after a restart");
        } finally {
            roles.closeForTest(occ);
            book.pruneHoliday(occ, "none"); // only this test's records
        }
        helper.succeed();
    }

    private static TrickOrTreatGroup waiting(Villager leader, BlockPos entrance, UUID homeId) {
        TrickOrTreatGroup g = new TrickOrTreatGroup(leader);
        g.phase = TrickOrTreatGroup.Phase.WAITING;
        g.current = new TrickOrTreatGroup.Destination("home:" + homeId, entrance, entrance, homeId);
        return g;
    }
}
