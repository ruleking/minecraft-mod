package io.github.ruleking.looplegion.loop;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntitySpawnRequest;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.TagValueOutput;

/**
 * Remembers every mob and other entity as it was when the loops began, so each loop starts with
 * the same animals, monsters and villagers in the same places. Entities that appeared during a
 * loop are removed again, and killed ones come back.
 *
 * <p>Players, clones, loose items and experience orbs are not its business.
 */
public final class EntityTracker {
	private record Saved(ResourceKey<Level> dimension, CompoundTag tag) {
	}

	/** Entities as they were at the start, by the id of the one at the bottom of a riding stack. */
	private final Map<UUID, Saved> snapshots = new HashMap<>();
	/** Every entity that is part of a snapshot: the riders too. */
	private final Set<UUID> known = new HashSet<>();
	/** Entities that appeared during the current loop. */
	private final Set<UUID> spawned = new HashSet<>();
	/** Known entities that were killed or otherwise removed for good during the current loop. */
	private final Set<UUID> destroyed = new HashSet<>();
	/** Entities of earlier loops that sat in unloaded chunks at the reset: removed when they show up. */
	private final Set<UUID> doomed = new HashSet<>();
	private final List<Entity> toDiscard = new ArrayList<>();
	private boolean restoring;

	private static boolean isManaged(final Entity entity) {
		return !(entity instanceof Player) && !(entity instanceof ItemEntity) && !(entity instanceof ExperienceOrb) && !entity.entityTags().contains(Clone.TAG);
	}

	/** Called by the entity manager mixin for every entity that enters a server world. */
	public void onAdded(final Entity entity, final boolean fromSave) {
		if (this.restoring || !(entity.level() instanceof ServerLevel level) || !level.getServer().isSameThread() || !isManaged(entity)) {
			return;
		}

		UUID id = entity.getUUID();
		if (this.known.contains(id)) {
			return;
		}

		if (!fromSave) {
			this.spawned.add(id);
		} else if (this.doomed.remove(id)) {
			// Discarding right here would disturb the chunk that is being loaded.
			this.toDiscard.add(entity);
		} else if (!this.spawned.contains(id) && !entity.isPassenger()) {
			// A chunk we have not seen before: its entities are still as they were at the start.
			this.snapshot(level, entity);
		}
	}

	/** Called when an entity leaves a server world. */
	public void onRemoved(final Entity entity) {
		Entity.RemovalReason reason = entity.getRemovalReason();
		if (!this.restoring && reason != null && reason.shouldDestroy() && this.known.contains(entity.getUUID())) {
			this.destroyed.add(entity.getUUID());
		}
	}

	/** Removes entities of earlier loops that were out of reach at their reset. */
	public void tick() {
		if (!this.toDiscard.isEmpty()) {
			this.toDiscard.forEach(Entity::discard);
			this.toDiscard.clear();
		}
	}

	private void snapshot(final ServerLevel level, final Entity root) {
		TagValueOutput output = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, level.registryAccess());
		if (!root.save(output)) {
			return;
		}

		this.snapshots.put(root.getUUID(), new Saved(level.dimension(), output.buildResult()));
		root.getSelfAndPassengers().forEach(entity -> this.known.add(entity.getUUID()));
	}

	/** Forgets everything: the entities as they are now become the state every loop goes back to. */
	public void snapshotAll(final MinecraftServer server) {
		this.snapshots.clear();
		this.known.clear();
		this.spawned.clear();
		this.destroyed.clear();
		this.doomed.clear();
		this.toDiscard.clear();
		for (ServerLevel level : server.getAllLevels()) {
			for (Entity entity : level.getAllEntities()) {
				if (isManaged(entity) && !entity.isPassenger() && !entity.isRemoved()) {
					this.snapshot(level, entity);
				}
			}
		}
	}

	/** Puts the entities back to how they were at the start. */
	public void restore(final MinecraftServer server) {
		this.restoring = true;
		try {
			Set<UUID> removed = new HashSet<>();
			for (ServerLevel level : server.getAllLevels()) {
				List<Entity> loaded = new ArrayList<>();
				level.getAllEntities().forEach(loaded::add);
				for (Entity entity : loaded) {
					UUID id = entity.getUUID();
					if (isManaged(entity) && !entity.isRemoved() && (this.known.contains(id) || this.spawned.contains(id))) {
						removed.add(id);
						entity.discard();
					}
				}
			}

			for (Map.Entry<UUID, Saved> entry : this.snapshots.entrySet()) {
				// An entity in an unloaded chunk was not touched lately, and stays as it is.
				if (!removed.contains(entry.getKey()) && !this.destroyed.contains(entry.getKey())) {
					continue;
				}

				ServerLevel level = server.getLevel(entry.getValue().dimension());
				if (level == null) {
					continue;
				}

				Entity entity = EntityType.loadEntityRecursive(entry.getValue().tag().copy(), level, new EntitySpawnRequest(EntitySpawnReason.LOAD, false), loaded -> loaded);
				if (entity != null) {
					level.tryAddFreshEntityWithPassengers(entity);
				}
			}

			for (UUID id : this.spawned) {
				if (!removed.contains(id)) {
					this.doomed.add(id);
				}
			}

			this.spawned.clear();
			this.destroyed.clear();
		} finally {
			this.restoring = false;
		}
	}
}
