package io.github.ruleking.looplegion.loop;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.entity.EntityTypeTest;
import org.jspecify.annotations.Nullable;

/**
 * Remembers what every changed block looked like before its first change in the current loop,
 * so the world can be put back when the next loop starts.
 */
public final class WorldTracker {
	private record Saved(BlockState state, @Nullable CompoundTag blockEntity) {
	}

	/** Send to clients, and skip neighbour updates, drops, block entity side effects and onPlace. */
	private static final int RESTORE_FLAGS = Block.UPDATE_CLIENTS | Block.UPDATE_SKIP_ALL_SIDEEFFECTS;

	private final Map<ResourceKey<Level>, Map<BlockPos, Saved>> changes = new HashMap<>();
	private boolean restoring;

	/** Called by the chunk mixin right before a block changes. */
	public void beforeChange(final ServerLevel level, final LevelChunk chunk, final BlockPos pos) {
		if (this.restoring || !level.getServer().isSameThread()) {
			return;
		}

		Map<BlockPos, Saved> inLevel = this.changes.computeIfAbsent(level.dimension(), key -> new HashMap<>());
		if (inLevel.containsKey(pos)) {
			return;
		}

		BlockState state = chunk.getBlockState(pos);
		CompoundTag tag = null;
		if (state.hasBlockEntity()) {
			BlockEntity blockEntity = chunk.getBlockEntity(pos, LevelChunk.EntityCreationType.CHECK);
			if (blockEntity != null) {
				tag = blockEntity.saveWithFullMetadata(level.registryAccess());
			}
		}

		inLevel.put(pos.immutable(), new Saved(state, tag));
	}

	/** Forgets all changes so far: the world as it is now becomes the state to go back to. */
	public void forget() {
		this.changes.clear();
	}

	/** Puts every changed block back and removes loose items and experience orbs. */
	public void restore(final MinecraftServer server) {
		this.restoring = true;
		try {
			for (Map.Entry<ResourceKey<Level>, Map<BlockPos, Saved>> entry : this.changes.entrySet()) {
				ServerLevel level = server.getLevel(entry.getKey());
				if (level == null) {
					continue;
				}

				for (Map.Entry<BlockPos, Saved> change : entry.getValue().entrySet()) {
					BlockPos pos = change.getKey();
					Saved saved = change.getValue();
					level.setBlock(pos, saved.state(), RESTORE_FLAGS);
					if (saved.blockEntity() != null) {
						BlockEntity blockEntity = BlockEntity.loadStatic(pos, saved.state(), saved.blockEntity(), level.registryAccess());
						if (blockEntity != null) {
							level.setBlockEntity(blockEntity);
						}
					}
				}
			}

			this.changes.clear();
		} finally {
			this.restoring = false;
		}

		for (ServerLevel level : server.getAllLevels()) {
			List<? extends Entity> items = level.getEntities(EntityTypeTest.forClass(ItemEntity.class), entity -> true);
			List<? extends Entity> orbs = level.getEntities(EntityTypeTest.forClass(ExperienceOrb.class), entity -> true);
			items.forEach(Entity::discard);
			orbs.forEach(Entity::discard);
		}
	}
}
