package gamebench;

import java.util.SplittableRandom;

/**
 * Long-lived level data, like the terrain chunks of an open-world game. A large set of chunks
 * stays loaded (it ends up in the old generation) and a few are replaced every second as the
 * player "moves". This is the old-generation churn that forces full/mixed collections,
 * and it is the same in both allocation styles: pooling bullets does not remove it.
 */
final class ChunkStreamer {
    static final int TILE_INTS = 16 * 1024;     // 64 KiB of tiles: below G1's humongous threshold
    static final int PROPS_PER_CHUNK = 64;      // small objects, so the GC has pointers to trace

    static final class Prop { float x, y; int type; Prop link; }

    static final class Chunk {
        final int[] tiles = new int[TILE_INTS];
        final Prop[] props = new Prop[PROPS_PER_CHUNK];
    }

    private final Chunk[] loaded;
    private final double chunksPerSecond;
    private final SplittableRandom rng;
    private double pending;
    private long checksum;

    ChunkStreamer(int worldMb, double chunksPerSecond, long seed) {
        this.rng = new SplittableRandom(seed ^ 0x5DEECE66DL);
        this.chunksPerSecond = chunksPerSecond;
        int count = Math.max(1, (int) ((long) worldMb * 1024 * 1024 / (TILE_INTS * 4L)));
        loaded = new Chunk[count];
        for (int i = 0; i < count; i++) loaded[i] = newChunk();
    }

    void update(float dt) {
        pending += chunksPerSecond * dt;
        while (pending >= 1) {
            pending -= 1;
            int slot = rng.nextInt(loaded.length);
            checksum += loaded[slot].tiles[slot % TILE_INTS];   // "read" the old chunk before unloading it
            loaded[slot] = newChunk();
        }
    }

    private Chunk newChunk() {
        Chunk c = new Chunk();
        int seed = rng.nextInt();
        for (int i = 0; i < TILE_INTS; i++) c.tiles[i] = seed ^ (i * 0x9E3779B9);
        Prop previous = null;
        for (int i = 0; i < PROPS_PER_CHUNK; i++) {
            Prop p = new Prop();
            p.x = (float) rng.nextDouble(256);
            p.y = (float) rng.nextDouble(256);
            p.type = i & 7;
            p.link = previous;
            c.props[i] = previous = p;
        }
        return c;
    }

    int chunkCount() { return loaded.length; }

    long checksum() { return checksum; }
}
