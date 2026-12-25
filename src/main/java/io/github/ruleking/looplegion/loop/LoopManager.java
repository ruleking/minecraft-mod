package io.github.ruleking.looplegion.loop;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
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
import net.minecraft.commands.arguments.EntityArgument;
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
 * Runs the time loop. All players in the world share one loop: one stopwatch counts up, everyone
 * dies when it ends or when one of them dies, and after the respawn a clone replays every earlier
 * loop of every player while the world is put back to how it was.
 */
public final class LoopManager {
	public static final LoopManager INSTANCE = new LoopManager();

	private static final int TICKS_PER_SECOND = 20;
	private static final int DEFAULT_LOOP_SECONDS = 600;
	/** The world is put back this many ticks after the deaths, once the dropped inventories are in the world. */
	private static final int RESET_DELAY_TICKS = 2;
	/** How long a /timeloop reset waits for its confirmation. */
	private static final int RESET_CONFIRM_TICKS = 30 * TICKS_PER_SECOND;
	/** A waiting stopwatch starts once a player is this far (squared, horizontal) from where they stood. */
	private static final double START_MOVE_DISTANCE_SQR = 0.01;

	private enum Phase {
		/** Stopwatch at zero, waiting for a player to move or act: after joining a world and after a reset command. */
		WAITING,
		/** Stopwatch running, recording the players, clones replaying. */
		RUNNING,
		/** The loop ended and everyone died. The next loop starts once all players have respawned. */
		ENDED
	}

	/** One player in the loop. */
	private static final class Participant {
		private Vec3 waitPos = Vec3.ZERO;
		/** The recording of the current loop, once the player is in it alive. */
		private @Nullable Recording current;
		private final List<Recording> past = new ArrayList<>();
		private final List<Clone> clones = new ArrayList<>();
		private final List<Recording.Action> pendingActions = new ArrayList<>();
		private ItemStack lastMainHand = ItemStack.EMPTY;
		private ItemStack lastOffHand = ItemStack.EMPTY;
		private LivingEntity.@Nullable SwingDescription lastSwing;
	}

	/** A /timeloop reset that waits for its confirmation. Without a target it is about everyone. */
	private record ResetRequest(int askedAt, @Nullable UUID target, String targetName) {
	}

	private final Map<UUID, Participant> participants = new LinkedHashMap<>();
	private final WorldTracker tracker = new WorldTracker();
	private final EntityTracker entities = new EntityTracker();
	private final Set<Entity> cloneEntities = Collections.newSetFromMap(new IdentityHashMap<>());
	private final List<Entity> strayClones = new ArrayList<>();
	private final Map<UUID, ResetRequest> resetRequests = new HashMap<>();
	private Phase phase = Phase.WAITING;
	private int tick;
	private int endedTicks;
	private int loopTicks = DEFAULT_LOOP_SECONDS * TICKS_PER_SECOND;

	private LoopManager() {
	}

	public WorldTracker tracker() {
		return this.tracker;
	}

	public EntityTracker entities() {
		return this.entities;
	}

	/** Makes the world as it is now the state every loop goes back to: blocks and entities. */
	public void rebaseWorld(final MinecraftServer server) {
		this.tracker.forget();
		this.entities.snapshotAll(server);
	}

	public void registerCloneEntity(final Entity entity) {
		this.cloneEntities.add(entity);
	}

	public void unregisterCloneEntity(final Entity entity) {
		this.cloneEntities.remove(entity);
	}

	public void register() {
		ServerPlayerEvents.JOIN.register(this::onJoin);
		ServerPlayerEvents.LEAVE.register(this::onLeave);
		ServerLivingEntityEvents.AFTER_DEATH.register((entity, source) -> {
			if (entity instanceof ServerPlayer player && !(player instanceof FakePlayer)) {
				this.onPlayerDeath(player);
			}
		});
		ServerLivingEntityEvents.ALLOW_DAMAGE.register(this::onDamage);
		PlayerBlockBreakEvents.AFTER.register((level, player, pos, state, blockEntity) -> {
			Participant participant = this.recording(player);
			if (participant != null) {
				participant.pendingActions.add(new Recording.Break(pos.immutable(), state.getBlock()));
			}
		});
		UseItemCallback.EVENT.register((player, level, hand) -> {
			ItemStack stack = player.getItemInHand(hand);
			// Buckets act on the block the player looks at, not on a clicked block.
			if (!player.isSpectator() && stack.getItem() instanceof BucketItem) {
				Participant participant = this.recording(player);
				if (participant != null) {
					participant.pendingActions
						.add(new Recording.UseItem(player.getEyePosition(), player.getYRot(), player.getXRot(), hand, stack.copy()));
				}
			}

			return InteractionResult.PASS;
		});
		UseBlockCallback.EVENT.register((player, level, hand, hitResult) -> {
			Participant participant = player.isSpectator() ? null : this.recording(player);
			if (participant != null) {
				participant.pendingActions
					.add(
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
		ServerEntityEvents.ENTITY_UNLOAD.register((entity, level) -> this.entities.onRemoved(entity));
		ServerTickEvents.END_SERVER_TICK.register(this::tick);
		ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
			this.participants.forEach((id, participant) -> {
				ServerPlayer player = server.getPlayerList().getPlayer(id);
				if (player != null) {
					this.abandon(player, participant);
				} else {
					removeClones(participant);
				}
			});
			this.participants.clear();
			this.restoreWorld(server);
			this.cloneEntities.clear();
			this.strayClones.clear();
			this.resetRequests.clear();
			this.phase = Phase.WAITING;
			this.tick = 0;
		});
		CommandRegistrationCallback.EVENT
			.register(
				(dispatcher, registryAccess, environment) -> dispatcher.register(
					Commands.literal("timeloop")
						.then(
							Commands.literal("reset")
								.executes(context -> {
									ServerPlayer player = context.getSource().getPlayerOrException();
									return this.askReset(player, player);
								})
								.then(Commands.literal("confirm").executes(context -> this.confirmReset(context.getSource().getPlayerOrException())))
								.then(Commands.literal("everyone").executes(context -> this.askReset(context.getSource().getPlayerOrException(), null)))
								.then(
									Commands.argument("player", EntityArgument.player())
										.executes(context -> this.askReset(context.getSource().getPlayerOrException(), EntityArgument.getPlayer(context, "player")))
								)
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

	private void onJoin(final ServerPlayer player) {
		MinecraftServer server = player.level().getServer();
		boolean first = this.participants.isEmpty();
		Participant participant = new Participant();
		this.participants.put(player.getUUID(), participant);
		// The clones of earlier loops were saved with the world.
		participant.past.addAll(RecordingStore.load(server, player.getUUID()));
		if (first) {
			this.phase = Phase.WAITING;
			this.tick = 0;
			this.entities.snapshotAll(server);
		}

		// A player who joins a loop that is under way is in it from this tick on, clones included.
		participant.waitPos = player.position();
		participant.lastSwing = player.getCurrentSwing();
		if (this.phase != Phase.ENDED) {
			this.spawnClones(server, player, participant);
		}
	}

	private void onLeave(final ServerPlayer player) {
		MinecraftServer server = player.level().getServer();
		Participant participant = this.participants.remove(player.getUUID());
		this.resetRequests.remove(player.getUUID());
		if (participant == null) {
			return;
		}

		this.abandon(player, participant);
		if (this.participants.isEmpty()) {
			// Nobody is left: the loop that was under way is dropped and starts again on the next join.
			this.restoreWorld(server);
			this.phase = Phase.WAITING;
			this.tick = 0;
		}
	}

	/**
	 * The player leaves the world. Their part of a loop that is under way is dropped: what they
	 * gathered in it goes too, as the world goes back when the loop ends.
	 */
	private void abandon(final ServerPlayer player, final Participant participant) {
		removeClones(participant);
		participant.current = null;
		if (this.phase != Phase.WAITING) {
			player.getInventory().clearContent();
		}
	}

	private static void removeClones(final Participant participant) {
		participant.clones.forEach(Clone::remove);
		participant.clones.clear();
	}

	private void restoreWorld(final MinecraftServer server) {
		this.tracker.restore(server);
		this.entities.restore(server);
	}

	private int askReset(final ServerPlayer asker, final @Nullable ServerPlayer target) {
		MinecraftServer server = asker.level().getServer();
		boolean self = target == asker;
		String targetName = target == null ? "everyone" : target.getGameProfile().name();
		this.resetRequests.put(asker.getUUID(), new ResetRequest(server.getTickCount(), target == null ? null : target.getUUID(), targetName));
		String what = target == null ? "the clones of everyone" : self ? "all your clones" : "all clones of " + targetName;
		asker.sendSystemMessage(
			Component.literal("This removes " + what + " and starts the loop over. Type /timeloop reset confirm within 30 seconds.")
				.withStyle(ChatFormatting.YELLOW)
		);
		return 1;
	}

	private int confirmReset(final ServerPlayer asker) {
		MinecraftServer server = asker.level().getServer();
		ResetRequest request = this.resetRequests.remove(asker.getUUID());
		if (request == null || server.getTickCount() - request.askedAt() > RESET_CONFIRM_TICKS) {
			asker.sendSystemMessage(Component.literal("Nothing to confirm. Type /timeloop reset first.").withStyle(ChatFormatting.RED));
			return 0;
		}

		int clones = 0;
		if (request.target() == null) {
			for (Participant participant : this.participants.values()) {
				clones += participant.past.size();
				participant.past.clear();
			}

			RecordingStore.clearAll(server);
		} else {
			Participant participant = this.participants.get(request.target());
			if (participant == null) {
				asker.sendSystemMessage(Component.literal(request.targetName() + " is no longer in the world.").withStyle(ChatFormatting.RED));
				return 0;
			}

			clones = participant.past.size();
			participant.past.clear();
			RecordingStore.clear(server, request.target());
		}

		// The loop starts over for everyone: world put back, empty inventories, the clones that are left.
		if (this.allAlive(server)) {
			this.startLoop(server, true);
		} else {
			this.endedTicks = RESET_DELAY_TICKS;
			this.phase = Phase.ENDED;
			this.removeAllClones();
			this.restoreWorld(server);
		}

		String message;
		if (this.participants.size() == 1) {
			message = "Time loop reset: " + clones + " clones removed. Move to start loop 1.";
		} else {
			String whose = request.target() == null ? "everyone" : request.targetName();
			message = asker.getGameProfile().name() + " reset the time loop of " + whose + ": " + clones + " clones removed. Move to start.";
		}

		this.broadcast(server, Component.literal(message).withStyle(ChatFormatting.GOLD));
		return 1;
	}

	/**
	 * The participant to record an action for, if the loop is running. An action while the stopwatch
	 * waits starts it, so a player who mines without taking a step is recorded too.
	 */
	private @Nullable Participant recording(final Player player) {
		if (!(player instanceof ServerPlayer serverPlayer) || player instanceof FakePlayer) {
			return null;
		}

		Participant participant = this.participants.get(player.getUUID());
		if (participant == null || !player.isAlive()) {
			return null;
		}

		if (this.phase == Phase.WAITING) {
			this.startRunning(serverPlayer.level().getServer());
		}

		return this.phase == Phase.RUNNING ? participant : null;
	}

	/** Called by the player mixin when a player throws an item out of the inventory. */
	public void onItemThrown(final ServerPlayer player, final ItemStack stack) {
		Participant participant = this.recording(player);
		if (participant != null) {
			participant.pendingActions.add(new Recording.Drop(stack.copy()));
		}
	}

	/** Records hits by the players, and keeps clones from being hurt. */
	private boolean onDamage(final LivingEntity target, final net.minecraft.world.damagesource.DamageSource source, final float amount) {
		if (target.entityTags().contains(Clone.TAG)) {
			return false;
		}

		if (source.getEntity() instanceof Player attacker && !(target instanceof Player)) {
			Participant participant = this.recording(attacker);
			if (participant != null) {
				participant.pendingActions.add(new Recording.Hit(target.getType(), target.position(), amount));
			}
		}

		return true;
	}

	/** One player died: the loop ends for everyone. */
	private void onPlayerDeath(final ServerPlayer player) {
		if (this.participants.containsKey(player.getUUID()) && this.phase != Phase.ENDED) {
			this.endLoop(player.level().getServer(), player);
		}
	}

	/**
	 * Ends the loop: every recording becomes a clone for the next loops, and everyone who is still
	 * alive dies too. Without a player who died first, the time was up.
	 */
	private void endLoop(final MinecraftServer server, final @Nullable ServerPlayer diedFirst) {
		boolean wasRunning = this.phase == Phase.RUNNING;
		// First of all: the deaths below must not end the loop again.
		this.phase = Phase.ENDED;
		this.endedTicks = 0;

		int clones = 0;
		for (Map.Entry<UUID, Participant> entry : this.participants.entrySet()) {
			Participant participant = entry.getValue();
			clones += participant.clones.size();
			if (participant.current != null && !participant.current.isEmpty()) {
				RecordingStore.save(server, entry.getKey(), participant.past.size(), participant.current);
				participant.past.add(participant.current);
			}

			participant.current = null;
			participant.pendingActions.clear();
		}

		for (ServerPlayer other : this.onlinePlayers(server)) {
			if (other != diedFirst && other.isAlive()) {
				this.killQuietly(other);
			}
		}

		if (wasRunning) {
			// One line for the whole loop, however many clones there are.
			boolean alone = this.participants.size() == 1;
			String who = alone ? "You" : "Everyone";
			String all = switch (clones) {
				case 0 -> who + " died.";
				case 1 -> who + " and " + (alone ? "your" : "the") + " clone died.";
				default -> who + " and all " + clones + " clones died.";
			};
			String why;
			if (diedFirst == null) {
				why = "Time is up. ";
			} else if (alone) {
				why = "Loop ended early. ";
			} else {
				why = diedFirst.getGameProfile().name() + " died, so the loop ended early. ";
			}

			this.broadcast(server, Component.literal(why + all).withStyle(ChatFormatting.GOLD));
		}
	}

	/**
	 * Starts a loop: world and mobs back to their old state, morning, empty inventories, one clone
	 * per earlier loop. The stopwatch runs at once, or waits for the first move.
	 */
	private void startLoop(final MinecraftServer server, final boolean waitForMove) {
		this.removeAllClones();
		this.restoreWorld(server);
		resetDayTime(server);
		this.tick = 0;
		this.phase = waitForMove ? Phase.WAITING : Phase.RUNNING;
		for (Map.Entry<UUID, Participant> entry : this.participants.entrySet()) {
			ServerPlayer player = server.getPlayerList().getPlayer(entry.getKey());
			if (player == null) {
				continue;
			}

			Participant participant = entry.getValue();
			player.getInventory().clearContent();
			participant.current = null;
			participant.pendingActions.clear();
			participant.waitPos = player.position();
			participant.lastSwing = player.getCurrentSwing();
			this.spawnClones(server, player, participant);
			this.showStopwatch(player, 0);
		}
	}

	private void startRunning(final MinecraftServer server) {
		// Time went on while the players stood still: the stopwatch and the day start together.
		resetDayTime(server);
		this.tick = 0;
		this.phase = Phase.RUNNING;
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

	private void spawnClones(final MinecraftServer server, final ServerPlayer player, final Participant participant) {
		removeClones(participant);
		for (Recording recording : participant.past) {
			Clone clone = new Clone(recording, player.getGameProfile());
			clone.pose(server, this.tick);
			participant.clones.add(clone);
		}
	}

	private void removeAllClones() {
		this.participants.values().forEach(LoopManager::removeClones);
	}

	private List<ServerPlayer> onlinePlayers(final MinecraftServer server) {
		List<ServerPlayer> players = new ArrayList<>();
		for (UUID id : this.participants.keySet()) {
			ServerPlayer player = server.getPlayerList().getPlayer(id);
			if (player != null) {
				players.add(player);
			}
		}

		return players;
	}

	private boolean allAlive(final MinecraftServer server) {
		List<ServerPlayer> players = this.onlinePlayers(server);
		return !players.isEmpty() && players.stream().allMatch(LivingEntity::isAlive);
	}

	private void broadcast(final MinecraftServer server, final Component message) {
		this.onlinePlayers(server).forEach(player -> player.sendSystemMessage(message));
	}

	private void tick(final MinecraftServer server) {
		if (!this.strayClones.isEmpty()) {
			this.strayClones.forEach(Entity::discard);
			this.strayClones.clear();
		}

		this.entities.tick();
		if (this.participants.isEmpty()) {
			return;
		}

		List<ServerPlayer> players = this.onlinePlayers(server);
		boolean everySecond = server.getTickCount() % TICKS_PER_SECOND == 0;
		switch (this.phase) {
			case WAITING -> {
				boolean moved = false;
				for (ServerPlayer player : players) {
					Participant participant = this.participants.get(player.getUUID());
					participant.clones.forEach(clone -> clone.pose(server, 0));
					Vec3 pos = player.position();
					double dx = pos.x - participant.waitPos.x;
					double dz = pos.z - participant.waitPos.z;
					moved |= player.isAlive() && dx * dx + dz * dz > START_MOVE_DISTANCE_SQR;
				}

				if (moved) {
					this.startRunning(server);
				} else if (everySecond) {
					players.forEach(player -> this.showStopwatch(player, 0));
				}
			}
			case RUNNING -> {
				for (ServerPlayer player : players) {
					Participant participant = this.participants.get(player.getUUID());
					if (player.isAlive()) {
						if (participant.current == null) {
							participant.current = new Recording(this.tick);
						}

						participant.current.add(this.capture(player, participant));
					}

					for (Clone clone : participant.clones) {
						clone.replay(server, this.tick);
					}
				}

				this.tick++;
				if (this.tick % (TICKS_PER_SECOND / 2) == 0) {
					players.forEach(player -> this.showStopwatch(player, this.tick));
				}

				if (this.tick >= this.loopTicks) {
					this.endLoop(server, null);
				}
			}
			case ENDED -> {
				// Reset while the area around the deaths is still loaded: at a respawn itself the
				// game briefly hides nearby entities, and dropped items would be missed.
				if (++this.endedTicks == RESET_DELAY_TICKS) {
					this.removeAllClones();
					this.restoreWorld(server);
				}

				if (this.endedTicks >= RESET_DELAY_TICKS) {
					if (this.allAlive(server)) {
						// Everyone is back: the stopwatch runs at once, for all players together.
						this.startLoop(server, false);
					} else if (everySecond) {
						for (ServerPlayer player : players) {
							if (player.isAlive()) {
								player.sendOverlayMessage(Component.literal("Waiting for everyone to respawn").withStyle(ChatFormatting.YELLOW));
							}
						}
					}
				}
			}
		}
	}

	/** Kills a player without the game's own death line in chat: the loop summary replaces it. */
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

	private Recording.Frame capture(final ServerPlayer player, final Participant participant) {
		// Keep one copy per held item and reuse it while the hand does not change.
		if (!ItemStack.matches(participant.lastMainHand, player.getMainHandItem())) {
			participant.lastMainHand = player.getMainHandItem().copy();
		}

		if (!ItemStack.matches(participant.lastOffHand, player.getOffhandItem())) {
			participant.lastOffHand = player.getOffhandItem().copy();
		}

		InteractionHand swing = null;
		LivingEntity.SwingDescription currentSwing = player.getCurrentSwing();
		if (currentSwing != null && currentSwing != participant.lastSwing) {
			swing = currentSwing.hand();
		}

		participant.lastSwing = currentSwing;

		List<Recording.Action> actions = participant.pendingActions.isEmpty() ? List.of() : List.copyOf(participant.pendingActions);
		participant.pendingActions.clear();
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
			participant.lastMainHand,
			participant.lastOffHand,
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
