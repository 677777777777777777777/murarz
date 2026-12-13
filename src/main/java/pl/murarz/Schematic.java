package pl.murarz;

import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.block.BlockState;
import net.minecraft.command.argument.BlockArgumentParser;
import net.minecraft.nbt.*;
import net.minecraft.registry.Registries;
import net.minecraft.util.math.BlockPos;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.Stream;

public class Schematic {
    public final Map<BlockPos, BlockState> blocks = new LinkedHashMap<>();
    public int sx, sy, sz;

    public static Path dir() { return FabricLoader.getInstance().getGameDir().resolve("schematics"); }

    public static List<String> files() {
        try {
            Files.createDirectories(dir());
            try (Stream<Path> s = Files.walk(dir())) {
                return s.filter(Files::isRegularFile).map(p -> dir().relativize(p).toString())
                        .filter(n -> n.endsWith(".litematic") || n.endsWith(".schem")).sorted().toList();
            }
        } catch (IOException e) { return List.of(); }
    }

    public static Schematic load(String name) throws Exception {
        NbtCompound root = NbtIo.readCompressed(dir().resolve(name), NbtSizeTracker.ofUnlimitedBytes());
        Map<BlockPos, BlockState> raw = new HashMap<>();
        if (name.endsWith(".litematic")) litematic(root, raw);
        else sponge(root, raw);
        if (raw.isEmpty()) throw new IOException("pusty schematic");

        int minX = Integer.MAX_VALUE, minY = minX, minZ = minX;
        for (BlockPos p : raw.keySet()) {
            minX = Math.min(minX, p.getX());
            minY = Math.min(minY, p.getY());
            minZ = Math.min(minZ, p.getZ());
        }
        Schematic s = new Schematic();
        final int x0 = minX, y0 = minY, z0 = minZ;
        raw.entrySet().stream()
                .sorted(Comparator.<Map.Entry<BlockPos, BlockState>>comparingInt(e -> e.getKey().getY()))
                .forEach(e -> {
                    BlockPos p = e.getKey().add(-x0, -y0, -z0);
                    s.blocks.put(p, e.getValue());
                    s.sx = Math.max(s.sx, p.getX() + 1);
                    s.sy = Math.max(s.sy, p.getY() + 1);
                    s.sz = Math.max(s.sz, p.getZ() + 1);
                });
        return s;
    }

    private static void litematic(NbtCompound root, Map<BlockPos, BlockState> out) {
        NbtCompound regions = root.getCompound("Regions");
        for (String key : regions.getKeys()) {
            NbtCompound r = regions.getCompound(key);
            NbtCompound pos = r.getCompound("Position"), size = r.getCompound("Size");
            int w = size.getInt("x"), h = size.getInt("y"), l = size.getInt("z");
            int x0 = pos.getInt("x") + (w < 0 ? w + 1 : 0);
            int y0 = pos.getInt("y") + (h < 0 ? h + 1 : 0);
            int z0 = pos.getInt("z") + (l < 0 ? l + 1 : 0);
            w = Math.abs(w); h = Math.abs(h); l = Math.abs(l);

            NbtList pal = r.getList("BlockStatePalette", NbtElement.COMPOUND_TYPE);
            BlockState[] states = new BlockState[pal.size()];
            for (int i = 0; i < states.length; i++)
                states[i] = NbtHelper.toBlockState(Registries.BLOCK, pal.getCompound(i));

            long[] data = r.getLongArray("BlockStates");
            int bits = Math.max(2, 32 - Integer.numberOfLeadingZeros(states.length - 1));
            long mask = (1L << bits) - 1;
            for (int i = 0; i < w * h * l; i++) {
                long bit = (long) i * bits;
                int a = (int) (bit >>> 6), off = (int) (bit & 63);
                long v = data[a] >>> off;
                if (off + bits > 64) v |= data[a + 1] << (64 - off);
                BlockState st = states[(int) (v & mask)];
                if (!st.isAir()) out.put(new BlockPos(x0 + i % w, y0 + i / (w * l), z0 + (i / w) % l), st);
            }
        }
    }

    private static void sponge(NbtCompound root, Map<BlockPos, BlockState> out) throws Exception {
        if (root.contains("Schematic")) root = root.getCompound("Schematic");
        int w = root.getShort("Width"), l = root.getShort("Length");
        NbtCompound blocks = root.contains("Blocks") ? root.getCompound("Blocks") : root;
        NbtCompound pal = blocks.getCompound("Palette");
        byte[] data = blocks.getByteArray(blocks.contains("Data") ? "Data" : "BlockData");
        Map<Integer, BlockState> states = new HashMap<>();
        for (String key : pal.getKeys()) {
            try {
                states.put(pal.getInt(key), BlockArgumentParser.block(Registries.BLOCK, key, false).blockState());
            } catch (Exception ignored) { } // nieznany blok
        }
        int i = 0;
        for (int p = 0; p < data.length; i++) {
            int v = 0, shift = 0;
            byte b;
            do {
                b = data[p++];
                v |= (b & 127) << shift;
                shift += 7;
            } while (b < 0);
            BlockState st = states.get(v);
            if (st != null && !st.isAir()) out.put(new BlockPos(i % w, i / (w * l), (i / w) % l), st);
        }
    }
}
