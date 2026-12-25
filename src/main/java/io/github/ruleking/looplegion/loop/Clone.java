package io.github.ruleking.looplegion.loop;

import com.mojang.authlib.GameProfile;
import io.github.ruleking.looplegion.mixin.MannequinAccessor;
import java.util.Comparator;
import java.util.List;
import net.fabricmc.fabric.api.entity.FakePlayer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Prediction;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ResolvableProfile;
import net.minecraft.world.item.component.SwingAnimation;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.scores.PlayerTeam;
import net.minecraft.world.scores.Scoreboard;
import net.minecraft.world.scores.Team;
import org.jspecify.annotations.Nullable;

/** A copy of the player that replays one recording. Shown as a mannequin with the player's skin. */
public final class Clone {
	/** Marks our mannequins, so leftovers can be found and removed. */
	public static final String TAG = "looplegion_clone";

	private static final String TEAM = "looplegion_clones";

	/** How far from the recorded spot a clone still finds the mob it hit before. */
	private static final double HIT_SEARCH_RADIUS = 6.0;

	private static boolean acting;

	private final Recording recording;
	private final GameProfile profile;
	private @Nullable Mannequin entity;
	private @Nullable ItemStack shownMainHand;
	private @Nullable ItemStack shownOffHand;

	public Clone(final Recording recording, final GameProfile profile) {
		this.recording = recording;
		this.profile = profile;
	}

	/** Moves the clone to the given tick of its recording, without doing that tick's actions. */
	public void pose(final MinecraftServer server, final int tick) {
		this.apply(server, tick, false);
	}

	/** Replays the given tick of the recording: movement and actions. */
	public void replay(final MinecraftServer server, final int tick) {
		this.apply(server, tick, true);
	}

	private void apply(final MinecraftServer server, final int tick, final boolean act) {
		if (tick < this.recording.startTick() || tick >= this.recording.endTick()) {
			// Before the player joined the loop, or after the recording ended (the player died).
			this.remove();
			return;
		}

		Recording.Frame frame = this.recording.frame(tick);
		ServerLevel level = server.getLevel(frame.dimension());
		if (level == null) {
			this.remove();
			return;
		}

		Mannequin mannequin = this.ensureEntity(level, frame);
		if (mannequin == null) {
			return;
		}

		mannequin.snapTo(frame.x(), frame.y(), frame.z(), frame.yRot(), frame.xRot());
		mannequin.setYHeadRot(frame.yHeadRot());
		mannequin.setYBodyRot(frame.yRot());
		mannequin.setPose(frame.pose());

		if (frame.mainHand() != this.shownMainHand) {
			this.shownMainHand = frame.mainHand();
			mannequin.setItemSlot(EquipmentSlot.MAINHAND, frame.mainHand().copy());
		}

		if (frame.offHand() != this.shownOffHand) {
			this.shownOffHand = frame.offHand();
			mannequin.setItemSlot(EquipmentSlot.OFFHAND, frame.offHand().copy());
		}

		if (!act) {
			return;
		}

		if (frame.swing() != null) {
			mannequin.swing(frame.swing(), SwingAnimation.DEFAULT, false);
		}

		for (Recording.Action action : frame.actions()) {
			switch (action) {
				case Recording.Break breakBlock -> this.breakBlock(level, mannequin, breakBlock);
				case Recording.Hit hit -> this.hit(level, mannequin, hit);
				case Recording.Use use -> this.use(level, mannequin, use);
				case Recording.Drop drop -> mannequin.drop(drop.stack().copy(), true, Prediction.SERVER_ONLY);
				case Recording.UseItem useItem -> this.useItem(level, useItem);
			}
		}
	}

	private @Nullable Mannequin ensureEntity(final ServerLevel level, final Recording.Frame frame) {
		if (this.entity != null && !this.entity.isRemoved() && this.entity.level() == level) {
			return this.entity;
		}

		this.remove();
		Mannequin mannequin = EntityTypes.MANNEQUIN.create(level, EntitySpawnReason.COMMAND);
		if (mannequin == null) {
			return null;
		}

		mannequin.setComponent(DataComponents.PROFILE, skinProfile(this.profile));
		((MannequinAccessor)mannequin).looplegion$setImmovable(true);
		((MannequinAccessor)mannequin).looplegion$setHideDescription(true);
		mannequin.setNoGravity(true);
		// The player can place blocks where a clone stands.
		mannequin.blocksBuilding = false;
		mannequin.addTag(TAG);
		mannequin.snapTo(frame.x(), frame.y(), frame.z(), frame.yRot(), frame.xRot());
		LoopManager.INSTANCE.registerCloneEntity(mannequin);
		level.addFreshEntity(mannequin);
		joinNoCollisionTeam(level, mannequin);
		this.entity = mannequin;
		this.shownMainHand = null;
		this.shownOffHand = null;
		return mannequin;
	}

	/**
	 * The profile that gives a clone the player's skin. The skin travels in the profile's textures.
	 * When the game could not fetch them at startup the profile has none, and the client then looks
	 * the skin up itself by the player's id instead of showing the default skin.
	 */
	private static ResolvableProfile skinProfile(final GameProfile profile) {
		return profile.properties().containsKey("textures") ? ResolvableProfile.createResolved(profile) : ResolvableProfile.createUnresolved(profile.id());
	}

	/** Keeps clones and players from pushing each other, for example at the shared respawn spot. */
	private static void joinNoCollisionTeam(final ServerLevel level, final Mannequin mannequin) {
		Scoreboard scoreboard = level.getServer().getScoreboard();
		PlayerTeam team = scoreboard.getPlayerTeam(TEAM);
		if (team == null) {
			team = scoreboard.addPlayerTeam(TEAM);
			team.setCollisionRule(Team.CollisionRule.NEVER);
		}

		scoreboard.addPlayerToTeam(mannequin.getScoreboardName(), team);
	}

	/**
	 * Whether the entity is a clone. Works on the client too: it goes by the clone team, which the
	 * game syncs to clients, while entity tags stay on the server.
	 */
	public static boolean isClone(final Entity entity) {
		if (!(entity instanceof Mannequin)) {
			return false;
		}

		Team team = entity.getTeam();
		return team != null && TEAM.equals(team.getName());
	}

	/** Whether a clone is using an item on a block right now. A clone places its block even where someone stands. */
	public static boolean isActing() {
		return acting;
	}

	public void remove() {
		if (this.entity != null) {
			LoopManager.INSTANCE.unregisterCloneEntity(this.entity);
			this.entity.discard();
			this.entity = null;
		}
	}

	private void breakBlock(final ServerLevel level, final Mannequin mannequin, final Recording.Break action) {
		BlockState state = level.getBlockState(action.pos());
		// Whatever stands there now is broken: grass may have grown over the dirt of the first time.
		if (state.isAir() || state.getDestroySpeed(level, action.pos()) < 0.0F) {
			return;
		}

		// The block just disappears: a clone's work must not litter the ground with items.
		level.destroyBlock(action.pos(), false, mannequin);
	}

	private void hit(final ServerLevel level, final Mannequin mannequin, final Recording.Hit action) {
		AABB area = AABB.ofSize(action.targetPos(), 0.0, 0.0, 0.0).inflate(HIT_SEARCH_RADIUS);
		List<Entity> candidates = level.getEntities(
			mannequin,
			area,
			entity -> entity instanceof LivingEntity
				&& entity.getType() == action.type()
				&& entity.isAlive()
				&& !(entity instanceof Player)
				&& !entity.entityTags().contains(TAG)
		);
		candidates.stream()
			.min(Comparator.comparingDouble(entity -> entity.distanceToSqr(action.targetPos())))
			.ifPresent(target -> {
				FakePlayer attacker = this.actor(level, mannequin);
				((LivingEntity)target).hurtServer(level, level.damageSources().playerAttack(attacker), action.damage());
			});
	}

	private void use(final ServerLevel level, final Mannequin mannequin, final Recording.Use action) {
		BlockState state = level.getBlockState(action.pos());
		if (state.getBlock() instanceof BedBlock) {
			return;
		}

		// The clone uses a copy of the item the player held: it places the block, opens the door, tills the soil.
		FakePlayer actor = this.actor(level, mannequin);
		actor.setShiftKeyDown(action.sneaking());
		actor.setItemInHand(action.hand(), action.stack().copy());
		acting = true;
		try {
			BlockHitResult hitResult = new BlockHitResult(action.location(), action.side(), action.pos(), false);
			actor.gameMode.useItemOn(actor, level, actor.getItemInHand(action.hand()), action.hand(), hitResult);
		} finally {
			acting = false;
			actor.getInventory().clearContent();
			actor.setShiftKeyDown(false);
		}
	}

	/** Pours out or scoops up a liquid with a copy of the bucket the player held, aimed the way the player looked. */
	private void useItem(final ServerLevel level, final Recording.UseItem action) {
		FakePlayer actor = FakePlayer.get(level);
		Vec3 eye = action.eyePos();
		actor.snapTo(eye.x, eye.y - actor.getEyeHeight(), eye.z, action.yRot(), action.xRot());
		actor.setItemInHand(action.hand(), action.stack().copy());
		try {
			actor.gameMode.useItem(actor, level, actor.getItemInHand(action.hand()), action.hand());
		} finally {
			actor.getInventory().clearContent();
		}
	}

	/** Stand-in player that performs actions the game only accepts from a player. */
	private FakePlayer actor(final ServerLevel level, final Mannequin mannequin) {
		FakePlayer actor = FakePlayer.get(level);
		actor.snapTo(mannequin.getX(), mannequin.getY(), mannequin.getZ(), mannequin.getYRot(), mannequin.getXRot());
		return actor;
	}
}
