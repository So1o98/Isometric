package com.iso.map.zone;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Which blocks a zone covers, worked out from its outline.
 *
 * A zone is saved as just its outline: the corners of the loop you drew, in block positions
 * (x0, z0, x1, z1, ...). That keeps the files and network messages small. This class turns the
 * outline into every block inside it (and on it), stored as one on/off flag per block, grouped by chunk.
 * Used on both the game and the server (no game-only classes).
 */
public final class ZoneShape {

    /** Biggest zone, in blocks along each side. Keeps memory and files sensible. */
    public static final int MAX_SIZE = 4096;
    /** Most outline corners a zone may have. */
    public static final int MAX_POINTS = 20000;

    /** Per chunk: 256 flags (4 longs), bit (z * 16 + x) set = that block is in the zone. */
    private final Map<Long, long[]> chunks = new HashMap<>();
    private final int minX, minZ, maxX, maxZ;
    private final int blockCount;

    private ZoneShape(int minX, int minZ, int maxX, int maxZ, int blockCount) {
        this.minX = minX;
        this.minZ = minZ;
        this.maxX = maxX;
        this.maxZ = maxZ;
        this.blockCount = blockCount;
    }

    public int minX() { return minX; }
    public int minZ() { return minZ; }
    public int maxX() { return maxX; }
    public int maxZ() { return maxZ; }

    /** How many blocks the zone covers. */
    public int blockCount() {
        return blockCount;
    }

    /** True if this block is in the zone. */
    public boolean contains(int x, int z) {
        if (x < minX || x > maxX || z < minZ || z > maxZ) return false;
        long[] bits = chunks.get(key(x >> 4, z >> 4));
        if (bits == null) return false;
        int i = (z & 15) * 16 + (x & 15);
        return (bits[i >> 6] & (1L << (i & 63))) != 0;
    }

    /** True if any block of this chunk is in the zone. */
    public boolean touchesChunk(int chunkX, int chunkZ) {
        return chunks.containsKey(key(chunkX, chunkZ));
    }

    private static long key(int chunkX, int chunkZ) {
        return ((long) chunkX << 32) | (chunkZ & 0xFFFFFFFFL);
    }

    private void set(int x, int z) {
        long[] bits = chunks.computeIfAbsent(key(x >> 4, z >> 4), k -> new long[4]);
        int i = (z & 15) * 16 + (x & 15);
        bits[i >> 6] |= 1L << (i & 63);
    }

    // ---------------------------------------------------------------- building

    /**
     * The blocks inside an outline (corner points x0, z0, x1, z1, ...; the last joins back to the first).
     * Returns null if the outline is unusable (too few points, or too big).
     */
    public static ZoneShape fromOutline(int[] points) {
        if (!isValidOutline(points)) return null;
        int n = points.length / 2;
        int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        for (int k = 0; k < n; k++) {
            minX = Math.min(minX, points[2 * k]);
            maxX = Math.max(maxX, points[2 * k]);
            minZ = Math.min(minZ, points[2 * k + 1]);
            maxZ = Math.max(maxZ, points[2 * k + 1]);
        }

        // 1. Fill: for each row of blocks, find where the outline crosses the row's middle line,
        //    and fill between each pair of crossings (the usual "inside a shape" rule).
        //    The outline runs through the middle of each corner block.
        boolean[][] in = new boolean[maxZ - minZ + 1][maxX - minX + 1];
        double[] crossings = new double[n];
        for (int z = minZ; z <= maxZ; z++) {
            double row = z + 0.5;
            int count = 0;
            for (int k = 0; k < n; k++) {
                double ax = points[2 * k] + 0.5, az = points[2 * k + 1] + 0.5;
                int m = (k + 1) % n;
                double bx = points[2 * m] + 0.5, bz = points[2 * m + 1] + 0.5;
                // Counts an edge only when the row is between its ends (top end included, bottom not),
                // so a corner exactly on the row is never counted twice.
                if ((az <= row && bz > row) || (bz <= row && az > row)) {
                    crossings[count++] = ax + (row - az) / (bz - az) * (bx - ax);
                }
            }
            Arrays.sort(crossings, 0, count);
            for (int c = 0; c + 1 < count; c += 2) {
                // Blocks whose middle is between the two crossings.
                int from = (int) Math.ceil(crossings[c] - 0.5);
                int to = (int) Math.floor(crossings[c + 1] - 0.5);
                for (int x = Math.max(from, minX); x <= Math.min(to, maxX); x++) in[z - minZ][x - minX] = true;
            }
        }

        // 2. The outline itself is always part of the zone (so thin strips and edges aren't lost).
        for (int k = 0; k < n; k++) {
            int m = (k + 1) % n;
            for (int[] b : line(points[2 * k], points[2 * k + 1], points[2 * m], points[2 * m + 1])) {
                in[b[1] - minZ][b[0] - minX] = true;
            }
        }

        // 3. Store it chunk by chunk.
        int count = 0;
        ZoneShape shape = new ZoneShape(minX, minZ, maxX, maxZ, 0);
        for (int z = minZ; z <= maxZ; z++) {
            boolean[] r = in[z - minZ];
            for (int x = minX; x <= maxX; x++) {
                if (r[x - minX]) {
                    shape.set(x, z);
                    count++;
                }
            }
        }
        ZoneShape out = new ZoneShape(minX, minZ, maxX, maxZ, count);
        out.chunks.putAll(shape.chunks);
        return out;
    }

    /** True if an outline can be turned into a zone: at least 3 corners, and not too big. */
    public static boolean isValidOutline(int[] points) {
        if (points == null || points.length < 6 || points.length % 2 != 0) return false;
        if (points.length / 2 > MAX_POINTS) return false;
        int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        for (int k = 0; k < points.length; k += 2) {
            minX = Math.min(minX, points[k]);
            maxX = Math.max(maxX, points[k]);
            minZ = Math.min(minZ, points[k + 1]);
            maxZ = Math.max(maxZ, points[k + 1]);
        }
        return (long) maxX - minX < MAX_SIZE && (long) maxZ - minZ < MAX_SIZE;
    }

    /**
     * Every block on a straight line between two blocks, with no gaps (each step moves to a block
     * sharing a side or a corner with the last).
     */
    public static List<int[]> line(int x0, int z0, int x1, int z1) {
        List<int[]> out = new ArrayList<>();
        int dx = Math.abs(x1 - x0), dz = Math.abs(z1 - z0);
        int sx = x0 < x1 ? 1 : -1, sz = z0 < z1 ? 1 : -1;
        int err = dx - dz;
        int x = x0, z = z0;
        while (true) {
            out.add(new int[]{x, z});
            if (x == x1 && z == z1) break;
            int e2 = 2 * err;
            if (e2 > -dz) {
                err -= dz;
                x += sx;
            }
            if (e2 < dx) {
                err += dx;
                z += sz;
            }
        }
        return out;
    }

    /**
     * Tidies a drawn path into a compact outline: drops repeated blocks and the blocks in the middle
     * of straight runs, keeping only the corners. The shape stays exactly the same.
     */
    public static int[] simplify(List<int[]> path) {
        List<int[]> pts = new ArrayList<>();
        for (int[] p : path) {
            if (!pts.isEmpty()) {
                int[] last = pts.get(pts.size() - 1);
                if (last[0] == p[0] && last[1] == p[1]) continue;
            }
            pts.add(p);
        }
        // The loop joins back to the start: drop an end that's the same block as the start.
        while (pts.size() > 1 && pts.get(0)[0] == pts.get(pts.size() - 1)[0]
                && pts.get(0)[1] == pts.get(pts.size() - 1)[1]) {
            pts.remove(pts.size() - 1);
        }
        if (pts.size() < 3) return new int[0];

        List<int[]> corners = new ArrayList<>();
        int n = pts.size();
        for (int k = 0; k < n; k++) {
            int[] a = pts.get((k - 1 + n) % n), b = pts.get(k), c = pts.get((k + 1) % n);
            long cross = (long) (b[0] - a[0]) * (c[1] - b[1]) - (long) (b[1] - a[1]) * (c[0] - b[0]);
            long dot = (long) (b[0] - a[0]) * (c[0] - b[0]) + (long) (b[1] - a[1]) * (c[1] - b[1]);
            if (cross == 0 && dot > 0) continue; // in the middle of a straight run
            corners.add(b);
        }
        if (corners.size() < 3) return new int[0];
        int[] out = new int[corners.size() * 2];
        for (int k = 0; k < corners.size(); k++) {
            out[2 * k] = corners.get(k)[0];
            out[2 * k + 1] = corners.get(k)[1];
        }
        return out;
    }
}
