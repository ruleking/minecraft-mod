package io.github.ruleking.looplegion.test;

import io.github.ruleking.looplegion.loop.Clone;
import io.github.ruleking.looplegion.loop.LoopManager;
import java.util.List;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.client.gametest.v1.world.TestWorldSave;
import net.minecraft.client.gui.screens.DeathScreen;
import net.minecraft.commands.arguments.EntityAnchorArgument;
import net.minecraft.core.Holder;
import net.minecraft.world.clock.ClockTimeMarkers;
import net.minecraft.world.clock.WorldClock;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.animal.pig.Pig;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.core.Direction;
import net.minecraft.util.Prediction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.phys.Vec3;

/**
 * Plays a few short loops in a real singleplayer world: the player walks to a block and breaks it,
 * the stopwatch kills them, and the clones of the next loops must repeat that in a reset world.
 */
public class TimeLoopClientTest implements FabricClientGameTest {
	private static final int LOOP_SECONDS = 20;
	private static final String PIG_TAG = "looplegion_test_pig";

	@Override
	public void runTest(final ClientGameTestContext context) {
		TestWorldSave save;
		try (TestSingleplayerContext singleplayer = context.worldBuilder().create()) {
			save = singleplayer.getWorldSave();
			TestServerContext server = singleplayer.getServer();
			singleplayer.getConnection().waitForChunksRender();
			server.runCommand("gamemode survival @a");
			server.runCommand("timeloop length " + LOOP_SECONDS);

			// A dirt block a few steps south of the player, at eye height and one below.
			BlockPos start = server.computeOnServer(s -> player(s).blockPosition());
			BlockPos target = start.offset(0, 1, 4);
			BlockPos placed = start.offset(2, 0, 3);
			// A hole of one block, so poured water stays where it is.
			BlockPos pit = start.offset(-4, -1, 1);
			// A pig that stands still, for the player to kill in loop 1 and the clone in loop 2.
			BlockPos pigPos = start.offset(4, 0, -3);
			server.runCommand("summon minecraft:pig " + (pigPos.getX() + 0.5) + " " + pigPos.getY() + " " + (pigPos.getZ() + 0.5) + " {NoAI:1b,Tags:[\"" + PIG_TAG + "\"]}");
			server.runOnServer(s -> {
				ServerLevel level = player(s).level();
				check(countPigs(level) == 1, "the test pig should be there, found " + countPigs(level));
				level.setBlockAndUpdate(pit, Blocks.AIR.defaultBlockState());
				level.setBlockAndUpdate(target, Blocks.DIRT.defaultBlockState());
				level.setBlockAndUpdate(target.below(), Blocks.DIRT.defaultBlockState());
				// The test blocks and the pig are part of the world the loop goes back to.
				LoopManager.INSTANCE.rebaseWorld(s);
			});
			context.waitTicks(20);
			context.takeScreenshot("1-before-first-move");

			// Loop 1: walk towards the block and break it.
			context.getInput().lookAt(0.0F, 0.0F);
			context.getInput().holdKeyFor(options -> options.keyUp, 8);
			context.getInput().lookAt(target);
			context.waitTicks(20);
			// Mouse input needs a focused window, so the break goes through the server's own
			// "player breaks block" path instead.
			server.runOnServer(s -> player(s).gameMode.destroyBlock(target));
			context.waitTicks(5);
			// Place a block on the ground and throw an item, both through the server's player paths.
			server.runOnServer(s -> {
				ServerPlayer player = player(s);
				ItemStack cobblestone = new ItemStack(Items.COBBLESTONE);
				player.setItemInHand(InteractionHand.MAIN_HAND, cobblestone);
				BlockHitResult ground = new BlockHitResult(Vec3.atCenterOf(placed.below()).add(0.0, 0.5, 0.0), Direction.UP, placed.below(), false);
				player.gameMode.useItemOn(player, player.level(), cobblestone, InteractionHand.MAIN_HAND, ground);
				player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
				player.drop(new ItemStack(Items.DIAMOND), true, Prediction.SERVER_ONLY);
				check(player.level().getBlockState(placed).is(Blocks.COBBLESTONE), "player should have placed the block in loop 1");
				Pig pig = pigs(player.level()).getFirst();
				pig.hurtServer(player.level(), player.level().damageSources().playerAttack(player), 100.0F);
			});
			context.waitTicks(20);
			context.takeScreenshot("2-loop1-block-broken");
			server.runOnServer(s -> {
				check(player(s).level().getBlockState(target).isAir(), "player should have broken the block in loop 1");
				check(countPigs(player(s).level()) == 0, "player should have killed the pig in loop 1");
			});

			// Late in the loop: step to the edge of the hole and pour a bucket of water into it.
			context.waitTicks(140);
			server.runOnServer(s -> {
				ServerPlayer player = player(s);
				player.teleportTo(pit.getX() + 0.5, pit.getY() + 1.0, pit.getZ() + 1.2);
				player.lookAt(EntityAnchorArgument.Anchor.EYES, Vec3.atCenterOf(pit.below()).add(0.0, 0.5, 0.0));
				ItemStack bucket = new ItemStack(Items.WATER_BUCKET);
				player.setItemInHand(InteractionHand.MAIN_HAND, bucket);
				player.gameMode.useItem(player, player.level(), bucket, InteractionHand.MAIN_HAND);
				player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
				check(player.level().getBlockState(pit).is(Blocks.WATER), "player should have poured water into the hole in loop 1");
				// Night falls during loop 1: the next loop must start in the morning again.
				Holder<WorldClock> clock = s.overworld().dimensionTypeRegistration().value().defaultClock().orElseThrow();
				s.clockManager().moveToTimeMarker(clock, ClockTimeMarkers.NIGHT);
			});
			context.waitTicks(5);
			context.takeScreenshot("2b-loop1-water-poured");

			this.dieAndRespawn(context);
			server.runOnServer(s -> {
				ServerLevel level = player(s).level();
				check(level.getBlockState(pit).isAir(), "world reset should remove the water poured in loop 1");
				check(ticksSinceMorning(s) < 200, "loop 2 should start in the morning, but it is " + ticksSinceMorning(s) + " ticks after it");
				check(countPigs(level) == 1, "the pig killed in loop 1 should be back in loop 2, found " + countPigs(level));
				int experience = player(s).totalExperience + level.getEntities(EntityTypeTest.forClass(ExperienceOrb.class), orb -> true).stream().mapToInt(ExperienceOrb::getValue).sum();
				check(experience > 0, "the experience of loop 1 should still be there in loop 2");
				// The stopwatch runs from the respawn on: the clone is on its way though the player has not moved.
				double walked = clones(level).getFirst().position().distanceTo(Vec3.atBottomCenterOf(start));
				check(walked > 0.5, "the loop should run right after the respawn, but the clone moved only " + walked);
				check(level.getBlockState(target).is(Blocks.DIRT), "world reset should put the broken block back");
				check(countClones(level) == 1, "one clone expected in loop 2, found " + countClones(level));
				check(player(s).getInventory().isEmpty(), "player should start loop 2 with an empty inventory");
				check(countItems(level) == 0, "loose items should be gone after the reset, found " + describeItems(level));
				check(level.getBlockState(placed).isAir(), "world reset should remove the block placed in loop 1");
			});
			context.waitTicks(10);
			context.getInput().lookAt(target);
			context.takeScreenshot("3-loop2-clone-waiting");

			// Loop 2: only step sideways and watch the clone do the work.
			context.getInput().holdKeyFor(options -> options.keyLeft, 6);
			context.getInput().lookAt(target);
			context.waitTicks(20);
			context.takeScreenshot("4-loop2-clone-mining");
			context.waitTicks(40);
			server.runOnServer(s -> {
				ServerLevel level = player(s).level();
				check(level.getBlockState(target).isAir(), "clone should have broken the block in loop 2");
				check(countPigs(level) == 0, "clone should have killed the pig in loop 2");
				check(countItems(level, Items.DIRT) == 0, "a block broken by a clone must not drop an item, found " + describeItems(level));
				check(level.getBlockState(placed).is(Blocks.COBBLESTONE), "clone should have placed the block in loop 2");
				check(countItems(level, Items.DIAMOND) == 1, "clone should have thrown the item in loop 2, found " + describeItems(level));
			});
			context.takeScreenshot("5-loop2-clone-broke-block");

			// A clone must not pick up an item that lies right where it stands.
			server.runOnServer(s -> {
				ServerLevel level = player(s).level();
				Mannequin clone = clones(level).getFirst();
				ItemEntity emerald = new ItemEntity(level, clone.getX(), clone.getY(), clone.getZ(), new ItemStack(Items.EMERALD));
				emerald.setNoPickUpDelay();
				emerald.setDeltaMovement(Vec3.ZERO);
				level.addFreshEntity(emerald);
			});
			context.waitTicks(40);
			server.runOnServer(s -> {
				ServerLevel level = player(s).level();
				Mannequin clone = clones(level).getFirst();
				ItemEntity emerald = level.getEntities(EntityTypeTest.forClass(ItemEntity.class), entity -> entity.getItem().is(Items.EMERALD)).getFirst();
				check(emerald.distanceTo(clone) < 1.0, "the item should still lie at the clone's feet, distance " + emerald.distanceTo(clone));
				check(countItems(level, Items.EMERALD) == 1, "clone must not pick up the item at its feet, found " + describeItems(level));
				check(countItems(level, Items.DIAMOND) == 1, "clone must not pick up the item it threw, found " + describeItems(level));
				check(!clone.getMainHandItem().is(Items.EMERALD) && !clone.getOffhandItem().is(Items.EMERALD), "clone must not hold the item");
			});
			context.takeScreenshot("5b-loop2-item-at-clone-feet");

			// The live player picks up both: the item the clone threw and the loose item.
			for (Item item : List.of(Items.DIAMOND, Items.EMERALD)) {
				server.runOnServer(s -> {
					ServerPlayer player = player(s);
					// Items lie close together, so an earlier stop may already have picked this one up.
					player.level()
						.getEntities(EntityTypeTest.forClass(ItemEntity.class), e -> e.getItem().is(item))
						.stream()
						.findFirst()
						.ifPresent(entity -> player.teleportTo(entity.getX(), entity.getY(), entity.getZ()));
				});
				context.waitTicks(15);
				server.runOnServer(s -> {
					ServerPlayer player = player(s);
					check(player.getInventory().contains(stack -> stack.is(item)), "player should have picked up " + item + ", world has " + describeItems(player.level()));
					check(countItems(player.level(), item) == 0, item + " should be gone from the ground after the player picked it up");
				});
			}

			context.takeScreenshot("5c-loop2-player-picked-up");

			// Standing inside a clone, the crosshair must go through it to the block behind.
			server.runOnServer(s -> {
				Mannequin clone = clones(player(s).level()).getFirst();
				player(s).teleportTo(clone.getX(), clone.getY(), clone.getZ());
			});
			context.waitTicks(5);
			context.getInput().lookAt(0.0F, 50.0F);
			context.waitTicks(5);
			context.takeScreenshot("5d-loop2-player-inside-clone");
			HitResult.Type aimedAt = context.computeOnClient(client -> client.hitResult == null ? HitResult.Type.MISS : client.hitResult.getType());
			check(aimedAt == HitResult.Type.BLOCK, "inside a clone the crosshair should reach a block, but it hit " + aimedAt);

			// The player can place a block right where a clone stands.
			server.runOnServer(s -> {
				ServerPlayer player = player(s);
				ServerLevel level = player.level();
				BlockPos inClone = clones(level).getFirst().blockPosition();
				player.teleportTo(player.getX() + 3.0, player.getY(), player.getZ());
				ItemStack cobblestone = new ItemStack(Items.COBBLESTONE);
				player.setItemInHand(InteractionHand.MAIN_HAND, cobblestone);
				BlockHitResult ground = new BlockHitResult(Vec3.atCenterOf(inClone.below()).add(0.0, 0.5, 0.0), Direction.UP, inClone.below(), false);
				player.gameMode.useItemOn(player, level, cobblestone, InteractionHand.MAIN_HAND, ground);
				check(level.getBlockState(inClone).is(Blocks.COBBLESTONE), "player should be able to place a block where a clone stands");
			});
			context.takeScreenshot("5e-loop2-block-placed-in-clone");

			// Later in the loop the clone pours its water, as the player did.
			boolean poured = false;
			for (int i = 0; i < 60 && !poured; i++) {
				context.waitTicks(5);
				poured = server.computeOnServer(s -> player(s).level().getBlockState(pit).is(Blocks.WATER));
			}

			check(poured, "clone should have poured water into the hole in loop 2");
			context.takeScreenshot("5f-loop2-clone-poured-water");

			this.dieAndRespawn(context);
			server.runOnServer(s -> {
				ServerLevel level = player(s).level();
				check(level.getBlockState(target).is(Blocks.DIRT), "world reset should put the block back again");
				check(countClones(level) == 2, "two clones expected in loop 3, found " + countClones(level));
				check(countPigs(level) == 1, "the pig killed by the clone should be back in loop 3, found " + countPigs(level));
			});
			context.waitTicks(40);
			Vec3 respawnPos = server.computeOnServer(s -> player(s).position());
			context.waitTicks(20);
			server.runOnServer(s -> {
				check(player(s).position().distanceTo(respawnPos) < 0.01, "clones at the respawn spot should not push the player");
			});
			context.getInput().lookAt(target);
			context.takeScreenshot("6-loop3-two-clones");

			// /timeloop reset asks first, and only the confirmation removes the clones.
			server.runOnServer(s -> {
				ServerPlayer player = player(s);
				s.getCommands().performPrefixedCommand(player.createCommandSourceStack(), "timeloop reset");
				check(countClones(player.level()) == 2, "reset without confirmation must not remove clones");
				Holder<WorldClock> clock = s.overworld().dimensionTypeRegistration().value().defaultClock().orElseThrow();
				s.clockManager().moveToTimeMarker(clock, ClockTimeMarkers.NIGHT);
				check(!s.clockManager().isAtTimeMarker(clock, ClockTimeMarkers.DAY), "it should be night before the reset");
				s.getCommands().performPrefixedCommand(player.createCommandSourceStack(), "timeloop reset confirm");
				check(countClones(player.level()) == 0, "confirmed reset should remove all clones, found " + countClones(player.level()));
				check(s.clockManager().isAtTimeMarker(clock, ClockTimeMarkers.DAY), "confirmed reset should put the clock back to the start of the day");
			});
			context.waitTicks(10);
			context.takeScreenshot("7-after-reset");

			// The loop after a reset is loop 1 again: after it, there is exactly one clone.
			context.getInput().holdKeyFor(options -> options.keyUp, 8);
			this.dieAndRespawn(context);
			server.runOnServer(s -> {
				check(countClones(player(s).level()) == 1, "one clone expected after the first loop following a reset, found " + countClones(player(s).level()));
			});
		}

		// Save and quit, then open the same world again: the clone must still be there and replay.
		try (TestSingleplayerContext singleplayer = save.open()) {
			TestServerContext server = singleplayer.getServer();
			singleplayer.getConnection().waitForChunksRender();
			context.waitTicks(20);
			Vec3 cloneStart = server.computeOnServer(s -> {
				ServerLevel level = player(s).level();
				check(countClones(level) == 1, "the clone should be back after leaving and rejoining the world, found " + countClones(level));
				return clones(level).getFirst().position();
			});
			context.takeScreenshot("8-rejoined-clone-waiting");
			context.getInput().holdKeyFor(options -> options.keyLeft, 6);
			context.waitTicks(20);
			server.runOnServer(s -> {
				ServerLevel level = player(s).level();
				check(countClones(level) == 1, "the clone should still be there once the loop runs, found " + countClones(level));
				double moved = clones(level).getFirst().position().distanceTo(cloneStart);
				check(moved > 0.5, "the clone should replay its saved loop after a rejoin, but it moved only " + moved);
			});
			context.takeScreenshot("9-rejoined-clone-replaying");
		}
	}

	private void dieAndRespawn(final ClientGameTestContext context) {
		// A whole loop may still lie ahead, which is longer than the default wait.
		context.waitFor(client -> client.gui.screen() instanceof DeathScreen, (LOOP_SECONDS + 10) * 20);
		context.waitTicks(30);
		context.clickScreenButton("deathScreen.respawn");
		context.waitFor(client -> client.gui.screen() == null && client.player != null && client.player.isAlive());
		context.waitTicks(20);
	}

	/** How far the day-night cycle is past the start of the day, in ticks of a 24000 tick day. */
	private static long ticksSinceMorning(final net.minecraft.server.MinecraftServer server) {
		Holder<WorldClock> clock = server.overworld().dimensionTypeRegistration().value().defaultClock().orElseThrow();
		return Math.floorMod(server.clockManager().getInstance(clock).totalTicks() - 1000L, 24000L);
	}

	private static ServerPlayer player(final net.minecraft.server.MinecraftServer server) {
		return server.getPlayerList().getPlayers().getFirst();
	}

	private static List<? extends Mannequin> clones(final ServerLevel level) {
		return level.getEntities(EntityTypeTest.forClass(Mannequin.class), entity -> entity.getType() == EntityTypes.MANNEQUIN && entity.entityTags().contains(Clone.TAG));
	}

	private static List<? extends Pig> pigs(final ServerLevel level) {
		return level.getEntities(EntityTypeTest.forClass(Pig.class), pig -> pig.isAlive() && pig.entityTags().contains(PIG_TAG));
	}

	private static int countPigs(final ServerLevel level) {
		return pigs(level).size();
	}

	private static int countClones(final ServerLevel level) {
		return clones(level).size();
	}

	private static int countItems(final ServerLevel level) {
		return level.getEntities(EntityTypeTest.forClass(ItemEntity.class), entity -> true).size();
	}

	private static int countItems(final ServerLevel level, final Item item) {
		return level.getEntities(EntityTypeTest.forClass(ItemEntity.class), entity -> entity.getItem().is(item)).size();
	}

	private static String describeItems(final ServerLevel level) {
		return level.getEntities(EntityTypeTest.forClass(ItemEntity.class), entity -> true)
			.stream()
			.map(item -> item.getItem() + " age " + item.getAge() + " at " + item.blockPosition())
			.toList()
			.toString();
	}

	private static void check(final boolean condition, final String message) {
		if (!condition) {
			throw new AssertionError(message);
		}
	}
}
