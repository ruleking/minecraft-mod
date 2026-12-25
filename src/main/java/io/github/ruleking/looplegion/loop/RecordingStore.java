package io.github.ruleking.looplegion.loop;

import com.mojang.serialization.DynamicOps;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Keeps the recordings of finished loops in the world's save folder, one file per loop, so the
 * clones are still there after leaving and rejoining the world.
 */
public final class RecordingStore {
	private static final Logger LOGGER = LoggerFactory.getLogger("looplegion");
	private static final String FOLDER = "looplegion";
	private static final String EXTENSION = ".loop";
	private static final int FORMAT = 2;

	private static final int BREAK = 0;
	private static final int HIT = 1;
	private static final int USE = 2;
	private static final int DROP = 3;
	private static final int USE_ITEM = 4;

	private RecordingStore() {
	}

	private static Path folder(final MinecraftServer server, final UUID player) {
		return server.getWorldPath(LevelResource.ROOT).resolve(FOLDER).resolve(player.toString());
	}

	/** The recordings of the player's earlier loops, oldest first. */
	public static List<Recording> load(final MinecraftServer server, final UUID player) {
		Path folder = folder(server, player);
		List<Recording> recordings = new ArrayList<>();
		if (!Files.isDirectory(folder)) {
			return recordings;
		}

		List<Path> files;
		try (Stream<Path> listed = Files.list(folder)) {
			files = listed.filter(file -> file.getFileName().toString().endsWith(EXTENSION)).sorted(Comparator.comparing(Path::getFileName)).toList();
		} catch (IOException e) {
			LOGGER.error("Could not list saved loops in {}", folder, e);
			return recordings;
		}

		for (Path file : files) {
			try {
				recordings.add(read(server, file));
			} catch (IOException | RuntimeException e) {
				LOGGER.error("Could not read saved loop {}, its clone is skipped", file, e);
			}
		}

		return recordings;
	}

	/** Saves the recording of the loop with the given number (0 for the first loop). */
	public static void save(final MinecraftServer server, final UUID player, final int index, final Recording recording) {
		Path folder = folder(server, player);
		Path file = folder.resolve(String.format("%06d%s", index, EXTENSION));
		try {
			Files.createDirectories(folder);
			write(server, file, recording);
		} catch (IOException | RuntimeException e) {
			LOGGER.error("Could not save loop {}, its clone will be gone after leaving the world", file, e);
		}
	}

	/** Deletes the saved loops of all players, also of those who are not in the world now. */
	public static void clearAll(final MinecraftServer server) {
		Path root = server.getWorldPath(LevelResource.ROOT).resolve(FOLDER);
		if (!Files.isDirectory(root)) {
			return;
		}

		List<Path> folders;
		try (Stream<Path> listed = Files.list(root)) {
			folders = listed.filter(Files::isDirectory).toList();
		} catch (IOException e) {
			LOGGER.error("Could not list saved loops in {}", root, e);
			return;
		}

		for (Path folder : folders) {
			try {
				clear(server, UUID.fromString(folder.getFileName().toString()));
			} catch (IllegalArgumentException e) {
				// Not a player folder of ours.
			}
		}
	}

	/** Deletes all saved loops of the player. */
	public static void clear(final MinecraftServer server, final UUID player) {
		Path folder = folder(server, player);
		if (!Files.isDirectory(folder)) {
			return;
		}

		try (Stream<Path> listed = Files.list(folder)) {
			for (Path file : listed.filter(file -> file.getFileName().toString().endsWith(EXTENSION)).toList()) {
				Files.deleteIfExists(file);
			}
		} catch (IOException e) {
			LOGGER.error("Could not delete saved loops in {}", folder, e);
		}
	}

	private static void write(final MinecraftServer server, final Path file, final Recording recording) throws IOException {
		// Frames share one stack object while the hand does not change, so stacks are written once.
		Map<ItemStack, Integer> stackIds = new IdentityHashMap<>();
		List<ItemStack> stacks = new ArrayList<>();
		for (int tick = recording.startTick(); tick < recording.endTick(); tick++) {
			Recording.Frame frame = recording.frame(tick);
			collect(stackIds, stacks, frame.mainHand());
			collect(stackIds, stacks, frame.offHand());
			for (Recording.Action action : frame.actions()) {
				switch (action) {
					case Recording.Use use -> collect(stackIds, stacks, use.stack());
					case Recording.Drop drop -> collect(stackIds, stacks, drop.stack());
					case Recording.UseItem useItem -> collect(stackIds, stacks, useItem.stack());
					case Recording.Break ignored -> {
					}
					case Recording.Hit ignored -> {
					}
				}
			}
		}

		DynamicOps<Tag> ops = server.registryAccess().createSerializationContext(NbtOps.INSTANCE);
		try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new GZIPOutputStream(Files.newOutputStream(file))))) {
			out.writeInt(FORMAT);
			out.writeInt(recording.startTick());
			out.writeInt(stacks.size());
			for (ItemStack stack : stacks) {
				NbtIo.writeAnyTag(ItemStack.OPTIONAL_CODEC.encodeStart(ops, stack).getOrThrow(), out);
			}

			out.writeInt(recording.endTick() - recording.startTick());
			ResourceKey<Level> dimension = null;
			for (int tick = recording.startTick(); tick < recording.endTick(); tick++) {
				Recording.Frame frame = recording.frame(tick);
				boolean newDimension = frame.dimension() != dimension;
				out.writeBoolean(newDimension);
				if (newDimension) {
					dimension = frame.dimension();
					out.writeUTF(dimension.identifier().toString());
				}

				out.writeDouble(frame.x());
				out.writeDouble(frame.y());
				out.writeDouble(frame.z());
				out.writeFloat(frame.yRot());
				out.writeFloat(frame.xRot());
				out.writeFloat(frame.yHeadRot());
				out.writeByte(frame.pose().id());
				out.writeInt(stackIds.get(frame.mainHand()));
				out.writeInt(stackIds.get(frame.offHand()));
				out.writeByte(frame.swing() == null ? -1 : frame.swing().ordinal());
				out.writeShort(frame.actions().size());
				for (Recording.Action action : frame.actions()) {
					writeAction(out, stackIds, action);
				}
			}
		}
	}

	private static void collect(final Map<ItemStack, Integer> ids, final List<ItemStack> stacks, final ItemStack stack) {
		if (!ids.containsKey(stack)) {
			ids.put(stack, stacks.size());
			stacks.add(stack);
		}
	}

	private static void writeAction(final DataOutputStream out, final Map<ItemStack, Integer> stackIds, final Recording.Action action) throws IOException {
		switch (action) {
			case Recording.Break breakBlock -> {
				out.writeByte(BREAK);
				out.writeLong(breakBlock.pos().asLong());
				out.writeUTF(blockId(breakBlock.block()));
			}
			case Recording.Hit hit -> {
				out.writeByte(HIT);
				out.writeUTF(BuiltInRegistries.ENTITY_TYPE.getKey(hit.type()).toString());
				writeVec(out, hit.targetPos());
				out.writeFloat(hit.damage());
			}
			case Recording.Use use -> {
				out.writeByte(USE);
				out.writeLong(use.pos().asLong());
				out.writeUTF(blockId(use.block()));
				out.writeByte(use.side().get3DDataValue());
				writeVec(out, use.location());
				out.writeByte(use.hand().ordinal());
				out.writeInt(stackIds.get(use.stack()));
				out.writeBoolean(use.sneaking());
			}
			case Recording.Drop drop -> {
				out.writeByte(DROP);
				out.writeInt(stackIds.get(drop.stack()));
			}
			case Recording.UseItem useItem -> {
				out.writeByte(USE_ITEM);
				writeVec(out, useItem.eyePos());
				out.writeFloat(useItem.yRot());
				out.writeFloat(useItem.xRot());
				out.writeByte(useItem.hand().ordinal());
				out.writeInt(stackIds.get(useItem.stack()));
			}
		}
	}

	private static Recording read(final MinecraftServer server, final Path file) throws IOException {
		DynamicOps<Tag> ops = server.registryAccess().createSerializationContext(NbtOps.INSTANCE);
		try (DataInputStream in = new DataInputStream(new BufferedInputStream(new GZIPInputStream(Files.newInputStream(file))))) {
			int format = in.readInt();
			if (format != 1 && format != FORMAT) {
				throw new IOException("Unknown format " + format);
			}

			// Format 1 had no start tick: every loop began at tick 0.
			int startTick = format >= 2 ? in.readInt() : 0;

			int stackCount = in.readInt();
			List<ItemStack> stacks = new ArrayList<>(stackCount);
			for (int i = 0; i < stackCount; i++) {
				stacks.add(ItemStack.OPTIONAL_CODEC.parse(ops, NbtIo.readAnyTag(in, NbtAccounter.unlimitedHeap())).getOrThrow());
			}

			Recording recording = new Recording(startTick);
			int frames = in.readInt();
			ResourceKey<Level> dimension = Level.OVERWORLD;
			for (int tick = 0; tick < frames; tick++) {
				if (in.readBoolean()) {
					dimension = ResourceKey.create(Registries.DIMENSION, Identifier.parse(in.readUTF()));
				}

				double x = in.readDouble();
				double y = in.readDouble();
				double z = in.readDouble();
				float yRot = in.readFloat();
				float xRot = in.readFloat();
				float yHeadRot = in.readFloat();
				Pose pose = Pose.BY_ID.apply(in.readByte());
				ItemStack mainHand = stacks.get(in.readInt());
				ItemStack offHand = stacks.get(in.readInt());
				int swing = in.readByte();
				int actionCount = in.readShort();
				List<Recording.Action> actions = new ArrayList<>(actionCount);
				for (int i = 0; i < actionCount; i++) {
					actions.add(readAction(in, stacks));
				}

				recording.add(
					new Recording.Frame(
						dimension, x, y, z, yRot, xRot, yHeadRot, pose, mainHand, offHand, swing < 0 ? null : InteractionHand.values()[swing], List.copyOf(actions)
					)
				);
			}

			return recording;
		}
	}

	private static Recording.Action readAction(final DataInputStream in, final List<ItemStack> stacks) throws IOException {
		int type = in.readByte();
		return switch (type) {
			case BREAK -> new Recording.Break(BlockPos.of(in.readLong()), block(in.readUTF()));
			case HIT -> {
				EntityType<?> entityType = BuiltInRegistries.ENTITY_TYPE.getValue(Identifier.parse(in.readUTF()));
				yield new Recording.Hit(entityType, readVec(in), in.readFloat());
			}
			case USE -> new Recording.Use(
				BlockPos.of(in.readLong()),
				block(in.readUTF()),
				Direction.from3DDataValue(in.readByte()),
				readVec(in),
				InteractionHand.values()[in.readByte()],
				stacks.get(in.readInt()),
				in.readBoolean()
			);
			case DROP -> new Recording.Drop(stacks.get(in.readInt()));
			case USE_ITEM -> new Recording.UseItem(readVec(in), in.readFloat(), in.readFloat(), InteractionHand.values()[in.readByte()], stacks.get(in.readInt()));
			default -> throw new IOException("Unknown action " + type);
		};
	}

	private static String blockId(final Block block) {
		return BuiltInRegistries.BLOCK.getKey(block).toString();
	}

	private static Block block(final String id) {
		return BuiltInRegistries.BLOCK.getValue(Identifier.parse(id));
	}

	private static void writeVec(final DataOutputStream out, final Vec3 vec) throws IOException {
		out.writeDouble(vec.x);
		out.writeDouble(vec.y);
		out.writeDouble(vec.z);
	}

	private static Vec3 readVec(final DataInputStream in) throws IOException {
		return new Vec3(in.readDouble(), in.readDouble(), in.readDouble());
	}
}
