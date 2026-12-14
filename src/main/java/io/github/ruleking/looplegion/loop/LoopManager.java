package io.github.ruleking.looplegion.loop;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.entity.FakePlayer;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.clock.ClockTimeMarkers;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.BucketItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Runs the time loop: a stopwatch counts up, the player dies when it ends, and after the respawn
 * a clone replays every earlier loop while the world is put back to how it was.
 */
public final class LoopManager {
	public static final LoopManager INSTANCE = new LoopManager();

	private static final int TICKS_PER_SECOND = 20;
	private static final int DEFAULT_LOOP_SECONDS = 600;
	/** The world is put back this many ticks after the death, once the dropped inventory is in the world. */
	private static final int RESET_DELAY_TICKS = 2;
	/** How long a /timeloop reset waits for its confirmation. */
	private static final int RESET_CONFIRM_TICKS = 30 * TICKS_PER_SECOND;
	/** The stopwatch starts once the player is this far (squared, horizontal) from the respawn spot. */
	private static final double START_MOVE_DISTANCE_SQR = 0.01;

	private enum State {
		/** Respawned, stopwatch at zero, waiting for the player to move. */
		WAITING,
		/** Stopwatch running, recording the player, clones replaying. */
		RUNNING,
		/** The player died and has not respawned yet. */
		DEAD
	}

	/** The loop of one player. */
	private static final class PlayerLoop {
		private State state = State.WAITING;
		private int tick;
		private int deadTicks;
		private Vec3 waitPos = Vec3.ZERO;
		private Recording current = new Recording();
		private final List<Recording> past = new ArrayList<>();
		private final List<Clone> clones = new ArrayList<>();
		private final List<Recording.Action> pendingActions = new ArrayList<>();
		private ItemStack lastMainHand = ItemStack.EMPTY;
		private ItemStack lastOffHand = ItemStack.EMPTY;
		private LivingEntity.@Nullable SwingDescription lastSwing;
	}

	private final Map<UUID, PlayerLoop> loops = new HashMap<>();
	private final WorldTracker tracker = new WorldTracker();
	private final Set<Entity> cloneEntities = Collections.newSetFromMap(new IdentityHashMap<>());
	private final List<Entity> strayClones = new ArrayList<>();
	private final Map<UUID, Integer> resetAskedAt = new HashMap<>();
	private int loopTicks = DEFAULT_LOOP_SECONDS * TICKS_PER_SECOND;

	private LoopManager() {
	}

	public WorldTracker tracker() {
		return this.tracker;
	}

	public void registerCloneEntity(final Entity entity) {
		this.cloneEntities.add(entity);
	}

	public void unregisterCloneEntity(final Entity entity) {
		this.cloneEntities.remove(entity);
	}

	public void register() {
		ServerPlayerEvents.JOIN.register(player -> {
			MinecraftServer server = player.level().getServer();
			PlayerLoop loop = new PlayerLoop();
			this.loops.put(player.getUUID(), loop);
			// The clones of earlier loops were saved with the world.
			loop.past.addAll(RecordingStore.load(server, player.getUUID()));
			this.spawnClones(server, player, loop);
			this.startWaiting(player, loop);
		});
		ServerPlayerEvents.LEAVE.register(player -> {
			PlayerLoop loop = this.loops.remove(player.getUUID());
			if (loop != null) {
				this.abandonLoop(player, loop);
				this.tracker.restore(player.level().getServer());
			}
		});
		ServerPlayerEvents.AFTER_RESPAWN.register((oldPlayer, newPlayer, alive) -> {
			PlayerLoop loop = this.loops.get(newPlayer.getUUID());
			if (loop != null && !alive) {
				this.startNextLoop(newPlayer, loop);
			}
		});
		ServerLivingEntityEvents.AFTER_DEATH.register((entity, source) -> {
			if (entity instanceof ServerPlayer player) {
				this.onPlayerDeath(player);
			}
		});
		ServerLivingEntityEvents.ALLOW_DAMAGE.register(this::onDamage);
		PlayerBlockBreakEvents.AFTER.register((level, player, pos, state, blockEntity) -> {
			PlayerLoop loop = this.runningLoop(player);
			if (loop != null) {
				loop.pendingActions.add(new Recording.Break(pos.immutable(), state.getBlock()));
			}
		});
		UseItemCallback.EVENT.register((player, level, hand) -> {
			PlayerLoop loop = this.runningLoop(player);
			ItemStack stack = player.getItemInHand(hand);
			// Buckets act on the block the player looks at, not on a clicked block.
			if (loop != null && !player.isSpectator() && stack.getItem() instanceof BucketItem) {
				loop.pendingActions.add(new Recording.UseItem(player.getEyePosition(), player.getYRot(), player.getXRot(), hand, stack.copy()));
			}

			return InteractionResult.PASS;
		});
		UseBlockCallback.EVENT.register((player, level, hand, hitResult) -> {
			PlayerLoop loop = this.runningLoop(player);
			if (loop != null && !player.isSpectator()) {
				loop.pendingActions.add(
					new Recording.Use(
						hitResult.getBlockPos().immutable(),
						level.getBlockState(hitResult.getBlockPos()).getBlock(),
						hitResult.getDirection(),
						hitResult.getLocation(),
						hand,
						player.getItemInHand(hand).copy(),
						player.isSecondaryUseActive()
					)
				);
			}

			return InteractionResult.PASS;
		});
		ServerEntityEvents.ENTITY_LOAD.register((entity, level) -> {
			// A clone saved with a chunk earlier (for example after a crash) is no longer ours.
			if (entity.entityTags().contains(Clone.TAG) && !this.cloneEntities.contains(entity)) {
				this.strayClones.add(entity);
			}
		});
		ServerTickEvents.END_SERVER_TICK.register(this::tick);
		ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
			this.loops.forEach((id, loop) -> {
				ServerPlayer player = server.getPlayerList().getPlayer(id);
				if (player != null) {
					this.abandonLoop(player, loop);
				} else {
					loop.clones.forEach(Clone::remove);
				}
			});
			this.loops.clear();
			this.tracker.restore(server);
			this.cloneEntities.clear();
			this.strayClones.clear();
			this.resetAskedAt.clear();
		});
		CommandRegistrationCallback.EVENT
			.register(
				(dispatcher, registryAccess, environment) -> dispatcher.register(
					Commands.literal("timeloop")
						.then(
							Commands.literal("reset")
								.executes(context -> this.askReset(context.getSource().getPlayerOrException()))
								.then(Commands.literal("confirm").executes(context -> this.confirmReset(context.getSource().getPlayerOrException())))
						)
						.then(
							Commands.literal("length")
								.requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
								.then(Commands.argument("seconds", IntegerArgumentType.integer(5, 3600)).executes(context -> {
									int seconds = IntegerArgumentType.getInteger(context, "seconds");
									this.loopTicks = seconds * TICKS_PER_SECOND;
									context.getSource().sendSuccess(() -> Component.literal("Time loop length is now " + formatTime(this.loopTicks)), true);
									return seconds;
								}))
						)
				)
			);
	}

	private int askReset(final ServerPlayer player) {
		this.resetAskedAt.put(player.getUUID(), player.level().getServer().getTickCount());
		player.sendSystemMessage(
			Component.literal("This removes all your clones and starts over from loop 1. Type /timeloop reset confirm within 30 seconds.")
				.withStyle(ChatFormatting.YELLOW)
		);
		return 1;
	}

	private int confirmReset(final ServerPlayer player) {
		MinecraftServer server = player.level().getServer();
		Integer askedAt = this.resetAskedAt.remove(player.getUUID());
		PlayerLoop loop = this.loops.get(player.getUUID());
		if (loop == null || askedAt == null || server.getTickCount() - askedAt > RESET_CONFIRM_TICKS) {
			player.sendSystemMessage(Component.literal("Nothing to confirm. Type /timeloop reset first.").withStyle(ChatFormatting.RED));
			return 0;
		}

		int clones = loop.past.size();
		loop.past.clear();
		RecordingStore.clear(server, player.getUUID());
		// Same as a new loop, but with no recordings left: no clones, world put back, empty inventory.
		this.startNextLoop(player, loop);
		player.sendSystemMessage(Component.literal("Time loop reset: " + clones + " clones removed. Move to start loop 1.").withStyle(ChatFormatting.GOLD));
		return 1;
	}

	private @Nullable PlayerLoop runningLoop(final Player player) {
		if (!(player instanceof ServerPlayer) || player instanceof FakePlayer) {
			return null;
		}

		PlayerLoop loop = this.loops.get(player.getUUID());
		return loop != null && loop.state == State.RUNNING ? loop : null;
	}

	/** Called by the player mixin when a player throws an item out of the inventory. */
	public void onItemThrown(final ServerPlayer player, final ItemStack stack) {
		PlayerLoop loop = this.runningLoop(player);
		if (loop != null && player.isAlive()) {
			loop.pendingActions.add(new Recording.Drop(stack.copy()));
		}
	}

	/** Records hits by the player, and keeps clones from being hurt. */
	private boolean onDamage(final LivingEntity target, final net.minecraft.world.damagesource.DamageSource source, final float amount) {
		if (target.entityTags().contains(Clone.TAG)) {
			return false;
		}

		if (source.getEntity() instanceof Player attacker && !(target instanceof Player)) {
			PlayerLoop loop = this.runningLoop(attacker);
			if (loop != null) {
				loop.pendingActions.add(new Recording.Hit(target.getType(), target.position(), amount));
			}
		}

		return true;
	}

	private void onPlayerDeath(final ServerPlayer player) {
		PlayerLoop loop = this.loops.get(player.getUUID());
		if (loop == null) {
			return;
		}

		if (loop.state == State.RUNNING) {
			if (!loop.current.isEmpty()) {
				RecordingStore.save(player.level().getServer(), player.getUUID(), loop.past.size(), loop.current);
				loop.past.add(loop.current);
			}

			// One line for the whole loop, however many clones there are.
			int clones = loop.clones.size();
			String who = switch (clones) {
				case 0 -> "You died.";
				case 1 -> "You and your clone died.";
				default -> "You and all " + clones + " clones died.";
			};
			String why = loop.tick >= this.loopTicks ? "Time is up. " : "Loop ended early. ";
			player.sendSystemMessage(Component.literal(why + who).withStyle(ChatFormatting.GOLD));
		}

		loop.state = State.DEAD;
		loop.deadTicks = 0;
	}

	/** After a respawn: world back to its old state, empty inventory, one clone per earlier loop. */
	private void startNextLoop(final ServerPlayer player, final PlayerLoop loop) {
		MinecraftServer server = player.level().getServer();
		loop.clones.forEach(Clone::remove);
		loop.clones.clear();
		this.tracker.restore(server);
		resetDayTime(server);
		player.getInventory().clearContent();
		this.spawnClones(server, player, loop);
		this.startWaiting(player, loop);
	}

	/**
	 * Moves the day-night cycle to the start of the day. Every loop runs from the same time of day,
	 * so the clones repeat their loop in the light they had the first time.
	 */
	private static void resetDayTime(final MinecraftServer server) {
		server.overworld()
			.dimensionTypeRegistration()
			.value()
			.defaultClock()
			.ifPresent(clock -> server.clockManager().moveToTimeMarker(clock, ClockTimeMarkers.DAY));
	}

	private void spawnClones(final MinecraftServer server, final ServerPlayer player, final PlayerLoop loop) {
		for (Recording recording : loop.past) {
			Clone clone = new Clone(recording, player.getGameProfile());
			clone.pose(server, 0);
			loop.clones.add(clone);
		}
	}

	/**
	 * The player leaves the world. A loop that is under way is dropped and starts again from 00:00
	 * on the next join: the world goes back, so what was gathered in it goes too.
	 */
	private void abandonLoop(final ServerPlayer player, final PlayerLoop loop) {
		loop.clones.forEach(Clone::remove);
		loop.clones.clear();
		if (loop.state != State.WAITING) {
			player.getInventory().clearContent();
		}
	}

	private void startWaiting(final ServerPlayer player, final PlayerLoop loop) {
		loop.state = State.WAITING;
		loop.tick = 0;
		loop.waitPos = player.position();
		loop.current = new Recording();
		loop.pendingActions.clear();
		loop.lastSwing = player.getCurrentSwing();
	}

	private void tick(final MinecraftServer server) {
		if (!this.strayClones.isEmpty()) {
			this.strayClones.forEach(Entity::discard);
			this.strayClones.clear();
		}

		for (Map.Entry<UUID, PlayerLoop> entry : this.loops.entrySet()) {
			ServerPlayer player = server.getPlayerList().getPlayer(entry.getKey());
			if (player != null) {
				this.tick(server, player, entry.getValue());
			}
		}
	}

	private void tick(final MinecraftServer server, final ServerPlayer player, final PlayerLoop loop) {
		switch (loop.state) {
			case WAITING -> {
				loop.clones.forEach(clone -> clone.pose(server, 0));
				Vec3 pos = player.position();
				double dx = pos.x - loop.waitPos.x;
				double dz = pos.z - loop.waitPos.z;
				if (dx * dx + dz * dz > START_MOVE_DISTANCE_SQR) {
					// Time went on while the player stood still: the stopwatch and the day start together.
					resetDayTime(server);
					loop.state = State.RUNNING;
				} else if (server.getTickCount() % TICKS_PER_SECOND == 0) {
					this.showStopwatch(player, 0);
				}
			}
			case RUNNING -> {
				loop.current.add(this.capture(player, loop));
				for (Clone clone : loop.clones) {
					clone.replay(server, loop.tick);
				}

				loop.tick++;
				if (loop.tick % (TICKS_PER_SECOND / 2) == 0) {
					this.showStopwatch(player, loop.tick);
				}

				if (loop.tick >= this.loopTicks) {
					this.killQuietly(player);
				}
			}
			case DEAD -> {
				// Reset while the area around the death is still loaded: at the respawn itself the
				// game briefly hides nearby entities, and dropped items would be missed.
				if (++loop.deadTicks == RESET_DELAY_TICKS) {
					loop.clones.forEach(Clone::remove);
					this.tracker.restore(server);
				}
			}
		}
	}

	/** Ends the loop without the game's own death line in chat: the loop summary replaces it. */
	private void killQuietly(final ServerPlayer player) {
		GameRules rules = player.level().getGameRules();
		boolean showDeathMessages = rules.get(GameRules.SHOW_DEATH_MESSAGES);
		rules.set(GameRules.SHOW_DEATH_MESSAGES, false, null);
		try {
			player.kill(player.level());
		} finally {
			rules.set(GameRules.SHOW_DEATH_MESSAGES, showDeathMessages, null);
		}
	}

	private Recording.Frame capture(final ServerPlayer player, final PlayerLoop loop) {
		// Keep one copy per held item and reuse it while the hand does not change.
		if (!ItemStack.matches(loop.lastMainHand, player.getMainHandItem())) {
			loop.lastMainHand = player.getMainHandItem().copy();
		}

		if (!ItemStack.matches(loop.lastOffHand, player.getOffhandItem())) {
			loop.lastOffHand = player.getOffhandItem().copy();
		}

		InteractionHand swing = null;
		LivingEntity.SwingDescription currentSwing = player.getCurrentSwing();
		if (currentSwing != null && currentSwing != loop.lastSwing) {
			swing = currentSwing.hand();
		}

		loop.lastSwing = currentSwing;

		List<Recording.Action> actions = loop.pendingActions.isEmpty() ? List.of() : List.copyOf(loop.pendingActions);
		loop.pendingActions.clear();
		ServerLevel level = player.level();
		return new Recording.Frame(
			level.dimension(),
			player.getX(),
			player.getY(),
			player.getZ(),
			player.getYRot(),
			player.getXRot(),
			player.getYHeadRot(),
			player.getPose(),
			loop.lastMainHand,
			loop.lastOffHand,
			swing,
			actions
		);
	}

	private void showStopwatch(final ServerPlayer player, final int tick) {
		boolean almostOver = this.loopTicks - tick <= 10 * TICKS_PER_SECOND;
		player.sendOverlayMessage(
			Component.literal(formatTime(tick) + " / " + formatTime(this.loopTicks)).withStyle(almostOver ? ChatFormatting.RED : ChatFormatting.WHITE)
		);
	}

	private static String formatTime(final int ticks) {
		int seconds = ticks / TICKS_PER_SECOND;
		return String.format("%02d:%02d", seconds / 60, seconds % 60);
	}
}
