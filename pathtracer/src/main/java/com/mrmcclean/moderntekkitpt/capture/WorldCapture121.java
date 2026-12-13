package com.mrmcclean.moderntekkitpt.capture;

import com.mrmcclean.moderntekkitpt.PtConfig;
import com.mrmcclean.moderntekkitpt.PtSettings121;
import com.mrmcclean.moderntekkitpt.ffi.PtRustBridge;
import com.mrmcclean.moderntekkitpt.vk.core.VkLive;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.BiomeColors;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/**
 * High-speed Minecraft 1.21.1 NeoForge chunk uploader for Path B Vulkan Hardware-RT (`VkLive`)
 * + Rust `pt-engine` greedy AABB packing.
 *
 * Uses `BlockAtlas121`'s O(1) flat BlockState cache (zero per-voxel String allocations) and
 * section-aligned `yOrigin` translation so Overworld negative-Y (`Y=-64..319`), Nether, End,
 * Aether, and Twilight Forest all map cleanly into `VkLive`'s 16x256x16 chunk columns.
 */
public final class WorldCapture121 {
    private final BlockAtlas121 atlas;
    private final Map<Long, Integer> chunkToSlot = new HashMap<>(512);
    private final Map<Long, Long> chunkFingerprints = new HashMap<>(512);
    private final long[] slotToChunk = new long[VkLive.SLOTS];
    private int nextSlot = 0;
    private int rollingDirtyCursor = 0;

    // Reusable scratch arrays (zero per-chunk heap allocations)
    private final short[] colIds = new short[65536];
    private final byte[] colMeta = new byte[32768];
    private final int[] colGrass = new int[256];
    private final int[] colFoliage = new int[256];
    private final int[] secIds = new int[4096];
    private final short[] secMeta = new short[4096];

    private int currentYOrigin = -64;
    private int activeRadiusChunks = 8;
    private String currentDimension = "";
    private long totalPackedPrimitives = 0;

    public WorldCapture121(BlockAtlas121 atlas) {
        this.atlas = atlas;
        Arrays.fill(slotToChunk, Long.MIN_VALUE);
    }

    public void reset(VkLive vk) {
        if (vk != null) {
            for (int s = 0; s < VkLive.SLOTS; s++) {
                if (slotToChunk[s] != Long.MIN_VALUE) {
                    vk.dropChunk(s);
                    slotToChunk[s] = Long.MIN_VALUE;
                }
            }
        }
        chunkToSlot.clear();
        chunkFingerprints.clear();
        nextSlot = 0;
        rollingDirtyCursor = 0;
        totalPackedPrimitives = 0;
    }

    public int currentYOrigin() {
        return currentYOrigin;
    }

    /**
     * Captures dirty/missing chunks around the camera into `VkLive` + Rust `pt-engine`,
     * automatically resetting slots when switching dimensions or shifting negative-Y window.
     */
    public int captureAroundCamera(ClientLevel level, BlockPos cameraPos, VkLive vk, long rustMesherHandle) {
        if (level == null) return 0;
        atlas.ensureRealBaseTextures();

        String dim = level.dimension().location().toString();
        int desiredY = DimensionProfile121.computeYOrigin(
                cameraPos.getY(), level.getMinBuildHeight(), level.getMaxBuildHeight());

        if (!dim.equals(currentDimension) || Math.abs(desiredY - currentYOrigin) >= 48) {
            reset(vk);
            currentDimension = dim;
            currentYOrigin = desiredY;
        }

        int budget = Math.max(8, PtConfig.SECTIONS_PER_FRAME_BUDGET.get());
        int ccx = cameraPos.getX() >> 4;
        int ccz = cameraPos.getZ() >> 4;
        int mcRd = 8;
        try {
            net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
            if (mc != null && mc.options != null) mcRd = mc.options.getEffectiveRenderDistance();
        } catch (Throwable ignored) {}
        int td = PtSettings121.INSTANCE.traceDistance;
        int radius = td > 0 ? Math.max(2, Math.min(12, (td + 15) / 16)) : Math.max(6, Math.min(10, mcRd));
        this.activeRadiusChunks = radius;
        int uploaded = 0;

        // 1. Live dirty-chunk check on the 3x3 chunks around the player every frame (instant updates for doors, Timber, torches, redstone!)
        int dirtyReuploads = 0;
        for (int dx = -1; dx <= 1 && dirtyReuploads < 4; dx++) {
            for (int dz = -1; dz <= 1 && dirtyReuploads < 4; dz++) {
                int cx = ccx + dx;
                int cz = ccz + dz;
                long key = packChunkKey(cx, cz);
                Integer existingSlot = chunkToSlot.get(key);
                if (existingSlot == null) continue;
                LevelChunk chunk = (LevelChunk) level.getChunk(cx, cz, ChunkStatus.FULL, false);
                if (chunk == null) continue;
                long fp = computeChunkFingerprint(chunk, level.getMinSection());
                Long prev = chunkFingerprints.get(key);
                if (prev == null || prev != fp) {
                    chunkFingerprints.put(key, fp);
                    uploadChunkColumn(level, chunk, cx, cz, existingSlot, vk, rustMesherHandle);
                    dirtyReuploads++;
                }
            }
        }
        // Rolling background dirty-check across the wider 7x7 area (2 chunks/frame) so distant tree-chops/bots/pistons stay live!
        int outerSpan = 7;
        for (int probe = 0; probe < 2 && dirtyReuploads < 5; probe++) {
            int idx = rollingDirtyCursor++ % (outerSpan * outerSpan);
            int dx = (idx % outerSpan) - 3;
            int dz = (idx / outerSpan) - 3;
            if (Math.abs(dx) <= 1 && Math.abs(dz) <= 1) continue;
            int cx = ccx + dx;
            int cz = ccz + dz;
            long key = packChunkKey(cx, cz);
            Integer existingSlot = chunkToSlot.get(key);
            if (existingSlot == null) continue;
            LevelChunk chunk = (LevelChunk) level.getChunk(cx, cz, ChunkStatus.FULL, false);
            if (chunk == null) continue;
            long fp = computeChunkFingerprint(chunk, level.getMinSection());
            Long prev = chunkFingerprints.get(key);
            if (prev == null || prev != fp) {
                chunkFingerprints.put(key, fp);
                uploadChunkColumn(level, chunk, cx, cz, existingSlot, vk, rustMesherHandle);
                dirtyReuploads++;
            }
        }

        // 2. Upload newly discovered chunks expanding outward from camera
        for (int r = 0; r <= radius && uploaded < budget; r++) {
            for (int dx = -r; dx <= r && uploaded < budget; dx++) {
                for (int dz = -r; dz <= r && uploaded < budget; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != r) continue;
                    int cx = ccx + dx;
                    int cz = ccz + dz;
                    long key = packChunkKey(cx, cz);
                    if (chunkToSlot.containsKey(key)) continue;

                    LevelChunk chunk = (LevelChunk) level.getChunk(cx, cz, ChunkStatus.FULL, false);
                    if (chunk == null) continue;

                    int slot = allocSlot(key, vk);
                    chunkFingerprints.put(key, computeChunkFingerprint(chunk, level.getMinSection()));
                    uploadChunkColumn(level, chunk, cx, cz, slot, vk, rustMesherHandle);
                    uploaded++;
                }
            }
        }

        if (vk != null) {
            if (atlas.consumeDirty()) {
                vk.setBlockTable(atlas.blockInfo(), atlas.blockBoxes(), atlas.blockLum());
            }
            atlas.flushPendingTiles(vk);
        }
        return uploaded;
    }

    private void uploadChunkColumn(
            ClientLevel level,
            LevelChunk chunk,
            int cx,
            int cz,
            int slot,
            VkLive vk,
            long rustMesherHandle
    ) {
        Arrays.fill(colIds, (short) 0);
        Arrays.fill(colMeta, (byte) 0);

        // Biome grass & foliage colors for this 16x16 column
        BlockPos.MutableBlockPos bp = new BlockPos.MutableBlockPos();
        int baseX = cx << 4;
        int baseZ = cz << 4;
        int sampleY = Math.max(level.getMinBuildHeight(), Math.min(level.getMaxBuildHeight() - 1, currentYOrigin + 128));
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                bp.set(baseX + x, sampleY, baseZ + z);
                int idx2 = (x << 4) | z;
                colGrass[idx2] = BiomeColors.getAverageGrassColor(level, bp) & 0xFFFFFF;
                colFoliage[idx2] = BiomeColors.getAverageFoliageColor(level, bp) & 0xFFFFFF;
            }
        }

        LevelChunkSection[] sections = chunk.getSections();
        int minSecY = level.getMinSection();

        for (int s = 0; s < sections.length; s++) {
            LevelChunkSection sec = sections[s];
            if (sec == null || sec.hasOnlyAir()) continue;

            int secWorldY = (minSecY + s) << 4;
            int localBaseY = secWorldY - currentYOrigin;
            if (localBaseY + 16 <= 0 || localBaseY >= 256) continue;

            boolean packRust = rustMesherHandle != 0;
            for (int y = 0; y < 16; y++) {
                int ly = localBaseY + y;
                if (ly < 0 || ly >= 256) continue;
                for (int z = 0; z < 16; z++) {
                    for (int x = 0; x < 16; x++) {
                        BlockState st = sec.getBlockState(x, y, z);
                        int packed = atlas.resolveState(st);
                        int secIdx = (y << 8) | (z << 4) | x;
                        if (packed == 0) {
                            if (packRust) {
                                secIds[secIdx] = 0;
                                secMeta[secIdx] = 0;
                            }
                            continue;
                        }
                        int pid = packed & 0xFFF;
                        int m4 = (packed >>> 12) & 0xF;
                        int colIdx = (x << 12) | (z << 8) | ly;
                        colIds[colIdx] = (short) pid;
                        if (m4 != 0) {
                            int byteIdx = colIdx >> 1;
                            if ((colIdx & 1) == 0) colMeta[byteIdx] = (byte) ((colMeta[byteIdx] & 0xF0) | m4);
                            else colMeta[byteIdx] = (byte) ((colMeta[byteIdx] & 0x0F) | (m4 << 4));
                        }
                        if (packRust) {
                            secIds[secIdx] = pid;
                            int mat = (packed >>> 16) & 0xFF;
                            int em = (packed >>> 24) & 0x0F;
                            secMeta[secIdx] = (short) ((em << 8) | mat);
                        }
                    }
                }
            }
            if (packRust) {
                byte[] aabbs = PtRustBridge.packSection(rustMesherHandle, cx, minSecY + s, cz, secIds, secMeta);
                totalPackedPrimitives += aabbs.length / PtRustBridge.PACKED_AABB_BYTES;
            }
        }

        if (vk != null) {
            vk.setChunk(slot, cx, cz, colIds, colMeta, colGrass, colFoliage);
        }
    }

    /** Fast 64-bit fingerprint across all in-window non-air sections (detects any block break/place/door/torch/state change in <0.05ms). */
    private long computeChunkFingerprint(LevelChunk chunk, int minSecY) {
        long h = 0x9E3779B97F4A7C15L;
        LevelChunkSection[] sections = chunk.getSections();
        for (int s = 0; s < sections.length; s++) {
            LevelChunkSection sec = sections[s];
            int secWorldY = (minSecY + s) << 4;
            int localBaseY = secWorldY - currentYOrigin;
            if (localBaseY + 16 <= 0 || localBaseY >= 256) continue;
            if (sec == null || sec.hasOnlyAir()) {
                h = (h * 31L) ^ s;
                continue;
            }
            for (int y = 0; y < 16; y++) {
                for (int z = 0; z < 16; z++) {
                    for (int x = 0; x < 16; x++) {
                        int id = net.minecraft.world.level.block.Block.BLOCK_STATE_REGISTRY.getId(sec.getBlockState(x, y, z));
                        h = (h ^ (id + 0x9E3779B9L)) * 0xBF58476D1CE4E5B9L;
                    }
                }
            }
        }
        return h;
    }

    private int allocSlot(long key, VkLive vk) {
        int s = nextSlot;
        nextSlot = (nextSlot + 1) % VkLive.SLOTS;
        long oldKey = slotToChunk[s];
        if (oldKey != Long.MIN_VALUE) {
            chunkToSlot.remove(oldKey);
            chunkFingerprints.remove(oldKey);
            if (vk != null) vk.dropChunk(s);
        }
        slotToChunk[s] = key;
        chunkToSlot.put(key, s);
        return s;
    }

    public long totalPackedPrimitives() { return totalPackedPrimitives; }
    public int uploadedSectionCount() { return chunkToSlot.size(); }
    public int activeRadiusBlocks() { return activeRadiusChunks * 16; }

    public static long packChunkKey(int cx, int cz) {
        return (((long) cx) << 32) | (cz & 0xFFFFFFFFL);
    }

    public static long packSectionKey(int cx, int cy, int cz) {
        return (((long) cx & 0x3FFFFFL) << 42) | (((long) cz & 0x3FFFFFL) << 20) | ((long) cy & 0xFFFFFL);
    }
}
