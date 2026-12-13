package io.github.ruleking.looplegion.test;

import io.github.ruleking.looplegion.loop.Clone;
import io.github.ruleking.looplegion.loop.LoopManager;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.gui.screens.DeathScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.core.Direction;
import net.minecraft.util.Prediction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.phys.Vec3;

/**
 * Plays three short loops in a real singleplayer world: the player walks to a block and breaks it,
 * the stopwatch kills them, and the clones of the next loops must repeat that in a reset world.
 */
public class TimeLoopClientTest implements FabricClientGameTest {
	private static final int LOOP_SECONDS = 12;

	@Override
	public void runTest(final ClientGameTestContext context) {
		try (TestSingleplayerContext singleplayer = context.worldBuilder().create()) {
			TestServerContext server = singleplayer.getServer();
			singleplayer.getConnection().waitForChunksRender();
			server.runCommand("gamemode survival @a");
			server.runCommand("timeloop length " + LOOP_SECONDS);

			// A dirt block a few steps south of the player, at eye height and one below.
			BlockPos start = server.computeOnServer(s -> player(s).blockPosition());
			BlockPos target = start.offset(0, 1, 4);
			BlockPos placed = start.offset(2, 0, 3);
			server.runOnServer(s -> {
				ServerLevel level = player(s).level();
				level.setBlockAndUpdate(target, Blocks.DIRT.defaultBlockState());
				level.setBlockAndUpdate(target.below(), Blocks.DIRT.defaultBlockState());
				// The test blocks are part of the world the loop goes back to.
				LoopManager.INSTANCE.tracker().forget();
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
			});
			context.waitTicks(20);
			context.takeScreenshot("2-loop1-block-broken");
			server.runOnServer(s -> {
				check(player(s).level().getBlockState(target).isAir(), "player should have broken the block in loop 1");
			});

			this.dieAndRespawn(context);
			server.runOnServer(s -> {
				ServerLevel level = player(s).level();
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
				check(countItems(level, Items.DIRT) == 1, "the block the clone broke should lie on the ground, found " + describeItems(level));
				check(level.getBlockState(placed).is(Blocks.COBBLESTONE), "clone should have placed the block in loop 2");
				check(countItems(level, Items.DIAMOND) == 1, "clone should have thrown the item in loop 2, found " + describeItems(level));
				check(!player(s).getInventory().contains(Items.DIRT.getDefaultInstance()), "player has not picked up the dirt yet");
			});
			context.takeScreenshot("5-loop2-clone-broke-block");

			this.dieAndRespawn(context);
			server.runOnServer(s -> {
				ServerLevel level = player(s).level();
				check(level.getBlockState(target).is(Blocks.DIRT), "world reset should put the block back again");
				check(countClones(level) == 2, "two clones expected in loop 3, found " + countClones(level));
			});
			context.waitTicks(40);
			Vec3 respawnPos = server.computeOnServer(s -> player(s).position());
			context.waitTicks(20);
			server.runOnServer(s -> {
				check(player(s).position().distanceTo(respawnPos) < 0.01, "clones at the respawn spot should not push the player");
			});
			context.getInput().lookAt(target);
			context.takeScreenshot("6-loop3-two-clones");
		}
	}

	private void dieAndRespawn(final ClientGameTestContext context) {
		context.waitForScreen(DeathScreen.class);
		context.waitTicks(30);
		context.clickScreenButton("deathScreen.respawn");
		context.waitFor(client -> client.gui.screen() == null && client.player != null && client.player.isAlive());
		context.waitTicks(20);
	}

	private static ServerPlayer player(final net.minecraft.server.MinecraftServer server) {
		return server.getPlayerList().getPlayers().getFirst();
	}

	private static int countClones(final ServerLevel level) {
		return level.getEntities(EntityTypeTest.forClass(Mannequin.class), entity -> entity.getType() == EntityTypes.MANNEQUIN && entity.entityTags().contains(Clone.TAG))
			.size();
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
