package io.github.ruleking.looplegion.loop;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Everything one player did during one loop, one frame per server tick. A player who joins while
 * a loop is under way starts later than tick 0.
 */
public final class Recording {
	/** Something the player did to the world, replayed by the clone at the same tick. */
	public sealed interface Action {
	}

	/** The player broke a block. */
	public record Break(BlockPos pos, Block block) implements Action {
	}

	/** The player damaged a living entity (melee or projectile). */
	public record Hit(EntityType<?> type, Vec3 targetPos, float damage) implements Action {
	}

	/** The player right-clicked a block, with the item in that hand: placing a block, opening a door, tilling soil. */
	public record Use(BlockPos pos, Block block, Direction side, Vec3 location, InteractionHand hand, ItemStack stack, boolean sneaking) implements Action {
	}

	/** The player threw an item out of the inventory. */
	public record Drop(ItemStack stack) implements Action {
	}

	/**
	 * The player used a bucket: pouring out or scooping up water or lava. The game works out the
	 * target from where the player looks, so the eye position and view direction are kept.
	 */
	public record UseItem(Vec3 eyePos, float yRot, float xRot, InteractionHand hand, ItemStack stack) implements Action {
	}

	public record Frame(
		ResourceKey<Level> dimension,
		double x,
		double y,
		double z,
		float yRot,
		float xRot,
		float yHeadRot,
		Pose pose,
		ItemStack mainHand,
		ItemStack offHand,
		@Nullable InteractionHand swing,
		List<Action> actions
	) {
	}

	private final List<Frame> frames = new ArrayList<>();
	private final int startTick;

	public Recording() {
		this(0);
	}

	public Recording(final int startTick) {
		this.startTick = startTick;
	}

	public void add(final Frame frame) {
		this.frames.add(frame);
	}

	/** The loop tick of the first frame. */
	public int startTick() {
		return this.startTick;
	}

	/** The loop tick after the last frame. */
	public int endTick() {
		return this.startTick + this.frames.size();
	}

	/** The frame of the given loop tick, which lies from the start tick up to the end tick. */
	public Frame frame(final int tick) {
		return this.frames.get(tick - this.startTick);
	}

	public boolean isEmpty() {
		return this.frames.isEmpty();
	}
}
