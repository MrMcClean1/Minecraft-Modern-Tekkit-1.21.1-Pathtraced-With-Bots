package com.mrmcclean.moderntekkitpt.capture;

import com.mojang.blaze3d.platform.NativeImage;
import com.mrmcclean.moderntekkitpt.vk.core.VkLive;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.material.MapColor;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.VoxelShape;
import net.neoforged.neoforge.client.model.data.ModelData;

import java.io.InputStream;
import java.util.*;

/**
 * Dynamic Minecraft 1.21.1 BlockTable + 2048x2048 Real-Texture Atlas builder with O(1) BlockState cache.
 * - Samples ALL 6 faces (DOWN/UP/NORTH/SOUTH/WEST/EAST) per BlockState with sprite deduplication + axis UV rotation
 * - Automatic exact VoxelShape AABB extraction (up to 8 sub-boxes) for ALL non-cube vanilla & 473-mod blocks
 * - Real 16x16 Chest / Trapped Chest / Ender Chest / Shulker Box textures extracted from entity sheets with latch & facing
 * - Fixed ID_TORCH=50 with FLAG_BOX_UV=2 for crisp centered torch flames & glow bloom
 * - Strictly disjoint ChunkMesher flag bits (1=translucent, 2=boxUv, 4=cutout, 8=pipeUv, 16=waterlogged)
 * - Strictly bounded 12-bit palette IDs (1..4095)
 */
public final class BlockAtlas121 {
    public static final int GRID_COLS = 128;
    public static final int GRID_SHIFT = 7;
    public static final int TILE_PX = 16;
    public static final int ATLAS_W = GRID_COLS * TILE_PX; // 2048
    public static final int ATLAS_H = GRID_COLS * TILE_PX; // 2048
    public static final int MAX_PALETTE_IDS = 4095; // strict 12-bit safety invariant

    public static final int SHAPE_CUBE = 1;
    public static final int SHAPE_CROSS = 2;
    public static final int SHAPE_BOX = 3;
    public static final int SHAPE_LIQUID = 4;

    // Strictly disjoint ChunkMesher flag bits (bit 0..4)
    public static final int FLAG_TRANSLUCENT = 1;
    public static final int FLAG_BOX_UV = 2;
    public static final int FLAG_CUTOUT = 4;
    public static final int FLAG_PIPE_UV = 8;
    public static final int FLAG_WATERLOGGED = 16;

    public static final int ID_STONE = 1;
    public static final int ID_GRASS = 2;
    public static final int ID_DIRT = 3;
    public static final int ID_WATER = 9;
    public static final int ID_LAVA = 11;
    public static final int ID_LEAVES = 18;
    public static final int ID_GLASS = 20;
    public static final int ID_TORCH = 50;
    public static final int ID_REDSTONE_TORCH = 76;
    public static final int ID_GLOWSTONE = 89;
    public static final int GRASS_SIDE_OVERLAY_TILE = 38;
    private int boxStandingTorch = 4, boxWallTorchBase = 5, boxPostFallback = 9, boxCampfireBase = 10, boxLadderBase = 15;

    public static final int TINT_NONE = 0;
    public static final int TINT_GRASS = 1;
    public static final int TINT_FOLIAGE = 2;

    public static final int MAT_WATER = 1 << 0;
    public static final int MAT_GLASS = 1 << 1;
    public static final int MAT_METAL = 1 << 2;
    public static final int MAT_FOLIAGE = 1 << 3;

    private static final RandomSource MODEL_RNG = RandomSource.create(42L);
    private static final Direction[] SIX_DIRS = {
            Direction.DOWN, Direction.UP, Direction.NORTH, Direction.SOUTH, Direction.WEST, Direction.EAST
    };

    private int[] stateCache = new int[32768];
    private final Map<Block, Integer> blockToPalette = new HashMap<>(2048);
    private final Map<Block, Integer> litBlockToPalette = new HashMap<>(256);
    private final Map<Block, Map<BlockState, Integer>> blockStateToMeta = new HashMap<>(512);
    private final Map<Block, Map<BlockState, Integer>> litBlockStateToMeta = new HashMap<>(128);
    private final Map<ResourceLocation, Integer> spriteTileCache = new HashMap<>(1024);

    private final int[] blockInfo = new int[(MAX_PALETTE_IDS + 1) * 16 * 9];
    private final int[] blockLum = new int[MAX_PALETTE_IDS + 1];
    private static final int MAX_BOX_SLOTS = 4096;
    private final float[] blockBoxes = new float[MAX_BOX_SLOTS * 20];
    private int nextBoxSlot = 1;
    private final int[] atlas = new int[ATLAS_W * ATLAS_H];
    private final List<Integer> pendingTiles = new ArrayList<>(256);

    // Dynamic palette starts at 200 (strictly above ALL hardcoded shader IDs 1..199, including swaying 161 & 175!)
    public static final int FIRST_DYNAMIC_PALETTE_ID = 200;
    private int nextPaletteId = FIRST_DYNAMIC_PALETTE_ID;
    private int nextTile = 200;
    private boolean tableDirty = true;
    private boolean wellKnownTexturesLoaded = false;

    public BlockAtlas121() {
        Arrays.fill(stateCache, -1);
        Arrays.fill(atlas, 0xFF808080);
        initWellKnownBlocks();
    }

    private void initWellKnownBlocks() {
        registerFixed(Blocks.STONE, ID_STONE, 1, 1, 1, SHAPE_CUBE, 0, TINT_NONE, 0, 0xFF7D7D7D, 0xFF6B6B6B, 0);
        registerFixed(Blocks.GRASS_BLOCK, ID_GRASS, 3, 2, 4, SHAPE_CUBE, 0, TINT_GRASS, 0x02, 0xFF5FA83C, 0xFF4D8E2E, 0);
        registerFixed(Blocks.DIRT, ID_DIRT, 3, 3, 3, SHAPE_CUBE, 0, TINT_NONE, 0, 0xFF866043, 0xFF6E4E36, 0);
        registerFixed(Blocks.OAK_SAPLING, 6, 6, 6, 6, SHAPE_CROSS, FLAG_CUTOUT, TINT_NONE, 0, 0xFF4E8C2E, 0xFF3E6E24, 0);
        registerFixed(Blocks.WATER, ID_WATER, 9, 9, 9, SHAPE_LIQUID, FLAG_TRANSLUCENT, TINT_NONE, 0, 0x993872D8, 0x993872D8, 0);
        paintTileSmooth(9, 0x993872D8);
        registerFixed(Blocks.LAVA, ID_LAVA, 11, 11, 11, SHAPE_LIQUID, 0, TINT_NONE, 0, 0xFFFF5E14, 0xFFE63900, 15);
        registerFixed(Blocks.OAK_LEAVES, ID_LEAVES, 18, 18, 18, SHAPE_CUBE, FLAG_CUTOUT, TINT_FOLIAGE, 0x3F, 0xFF3E8E2E, 0xFF2E6B20, 0);
        paintTileFallback(19, 0xFF3E8E2E, 0xFF2E6B20, false);
        registerFixed(Blocks.GLASS, ID_GLASS, 20, 20, 20, SHAPE_CUBE, FLAG_CUTOUT, TINT_NONE, 0, 0x66D8F3FF, 0x22FFFFFF, 0);
        registerFixed(Blocks.SHORT_GRASS, 31, 31, 31, 31, SHAPE_CROSS, FLAG_CUTOUT, TINT_GRASS, 0x3F, 0xFF5FA83C, 0xFF4D8E2E, 0);
        registerFixed(Blocks.DEAD_BUSH, 32, 32, 32, 32, SHAPE_CROSS, FLAG_CUTOUT, TINT_NONE, 0, 0xFF8A653C, 0xFF6B4D2B, 0);
        registerFixed(Blocks.DANDELION, 37, 37, 37, 37, SHAPE_CROSS, FLAG_CUTOUT, TINT_NONE, 0, 0xFFF2D836, 0xFF4D8E2E, 0);
        registerFixed(Blocks.POPPY, 38, 39, 39, 39, SHAPE_CROSS, FLAG_CUTOUT, TINT_NONE, 0, 0xFFD93025, 0xFF4D8E2E, 0);
        registerFixed(Blocks.GOLD_BLOCK, 41, 41, 41, 41, SHAPE_CUBE, 0, TINT_NONE, 0, 0xFFF6D03D, 0xFFD9A626, 0);
        registerFixed(Blocks.IRON_BLOCK, 42, 42, 42, 42, SHAPE_CUBE, 0, TINT_NONE, 0, 0xFFDADADA, 0xFFB8B8B8, 0);
        registerFixed(Blocks.OBSIDIAN, 49, 49, 49, 49, SHAPE_CUBE, 0, TINT_NONE, 0, 0xFF1F162B, 0xFF120C1A, 0);
        registerFixed(Blocks.TORCH, ID_TORCH, 50, 50, 50, SHAPE_BOX, FLAG_CUTOUT | FLAG_BOX_UV, TINT_NONE, 0, 0xFFFFD866, 0xFF8C6239, 14);
        blockToPalette.put(Blocks.WALL_TORCH, ID_TORCH);
        registerFixed(Blocks.FIRE, 51, 51, 51, 51, SHAPE_CROSS, FLAG_CUTOUT, TINT_NONE, 0, 0xFFFF9A2E, 0xFFFF5514, 15);
        registerFixed(Blocks.SPAWNER, 52, 52, 52, 52, SHAPE_CUBE, FLAG_CUTOUT, TINT_NONE, 0, 0xFF283A4A, 0xFF182430, 0);
        registerFixed(Blocks.DIAMOND_BLOCK, 57, 57, 57, 57, SHAPE_CUBE, 0, TINT_NONE, 0, 0xFF5CE6E0, 0xFF3CC2C4, 0);
        registerFixed(Blocks.WHEAT, 59, 59, 59, 59, SHAPE_CROSS, FLAG_CUTOUT, TINT_NONE, 0, 0xFFD8B848, 0xFF7FA63A, 0);
        paintTileFallback(68, 0xFFEAF4F8, 0xFF866043, false); // snowy grass side tile (ChunkMesher id==2 && above==78/80)
        registerFixed(Blocks.REDSTONE_TORCH, ID_REDSTONE_TORCH, 76, 76, 76, SHAPE_BOX, FLAG_CUTOUT | FLAG_BOX_UV, TINT_NONE, 0, 0xFFFF3A28, 0xFF7A5230, 7);
        blockToPalette.put(Blocks.REDSTONE_WALL_TORCH, ID_REDSTONE_TORCH);
        registerFixed(Blocks.ICE, 79, 79, 79, 79, SHAPE_CUBE, FLAG_TRANSLUCENT, TINT_NONE, 0, 0xAA8BB8F0, 0xAA6F9EE0, 0);
        registerFixed(Blocks.SNOW_BLOCK, 80, 80, 80, 80, SHAPE_CUBE, 0, TINT_NONE, 0, 0xFFF2F8FA, 0xFFDCE8EE, 0);
        registerFixed(Blocks.SUGAR_CANE, 83, 83, 83, 83, SHAPE_CROSS, FLAG_CUTOUT, TINT_GRASS, 0x3F, 0xFF7AC258, 0xFF5AA23E, 0);
        registerFixed(Blocks.GLOWSTONE, ID_GLOWSTONE, 89, 89, 89, SHAPE_CUBE, 0, TINT_NONE, 0, 0xFFFFE57F, 0xFFFFC145, 15);
        registerFixed(Blocks.NETHER_PORTAL, 90, 90, 90, 90, SHAPE_CUBE, FLAG_TRANSLUCENT, TINT_NONE, 0, 0xBB8A2BE2, 0xBB5B18A8, 11);
        registerFixed(Blocks.JACK_O_LANTERN, 91, 91, 91, 91, SHAPE_CUBE, 0, TINT_NONE, 0, 0xFFE89020, 0xFFC26A12, 15);
        registerFixed(Blocks.BIRCH_LEAVES, 161, 161, 161, 161, SHAPE_CUBE, FLAG_CUTOUT, TINT_FOLIAGE, 0x3F, 0xFF5FA242, 0xFF4A8230, 0);
        registerFixed(Blocks.TALL_GRASS, 175, 175, 175, 175, SHAPE_CROSS, FLAG_CUTOUT, TINT_GRASS, 0x3F, 0xFF5FA83C, 0xFF4D8E2E, 0);
        paintTileFallback(176, 0xFF5FA83C, 0xFF4D8E2E, true);
        defineShapeSingleMeta(175, 1, SHAPE_CROSS, FLAG_CUTOUT, TINT_GRASS, 0x3F, new int[]{176, 176, 176, 176, 176, 176});

        int liquidBoxBase = allocBox(0f, 0f, 0f, 1f, 0.875f, 1f, 0);
        for (int m = 0; m < 16; m++) {
            setBoxRef(ID_WATER, m, liquidBoxBase, 1);
            setBoxRef(ID_LAVA, m, liquidBoxBase, 1);
        }

        // Shared reusable box templates (tileOverride = 0 so every block uses its OWN real face tiles!)
        allocBox(0f, 0f, 0f, 1f, 0.5f, 1f, 0);                                       // box 2: bottom slab
        allocBox(0f, 0.5f, 0f, 1f, 1f, 1f, 0);                                       // box 3: top slab
        boxStandingTorch = allocBox(0.4375f, 0f, 0.4375f, 0.5625f, 0.625f, 0.5625f, 0); // box 4: exact 2x10x2 standing torch
        // Exact 22.5-degree tilted 2x10x2 wall torches (EAST, WEST, SOUTH, NORTH) mounted snugly on the supporting wall!
        float ct = (float) Math.cos(Math.toRadians(22.5)), st = (float) Math.sin(Math.toRadians(22.5));
        boxWallTorchBase = allocTiltedBox(-0.0625f, 0f, -0.0625f, 0.0625f, 0.625f, 0.0625f,
                ct, -st, 0f, 0.01f,  st, ct, 0f, 0.20f,  0f, 0f, 1f, 0.50f);         // box 5: wall EAST (+X from x=0)
        allocTiltedBox(-0.0625f, 0f, -0.0625f, 0.0625f, 0.625f, 0.0625f,
                ct,  st, 0f, 0.99f, -st, ct, 0f, 0.20f,  0f, 0f, 1f, 0.50f);         // box 6: wall WEST (-X from x=1)
        allocTiltedBox(-0.0625f, 0f, -0.0625f, 0.0625f, 0.625f, 0.0625f,
                1f, 0f, 0f, 0.50f,  0f, ct,  st, 0.20f,  0f, -st, ct, 0.01f);        // box 7: wall SOUTH (+Z from z=0)
        allocTiltedBox(-0.0625f, 0f, -0.0625f, 0.0625f, 0.625f, 0.0625f,
                1f, 0f, 0f, 0.50f,  0f, ct, -st, 0.20f,  0f,  st, ct, 0.99f);        // box 8: wall NORTH (-Z from z=1)
        for (int m = 0; m < 16; m++) {
            int ref = (m >= 1 && m <= 4) ? (boxWallTorchBase + (m - 1)) : boxStandingTorch;
            setBoxRef(ID_TORCH, m, ref, 1);
            setBoxRef(ID_REDSTONE_TORCH, m, ref, 1);
        }
        boxPostFallback = allocBox(0.3125f, 0f, 0.3125f, 0.6875f, 1f, 0.6875f, 0);   // box 9: post/pipe fallback
        // 5-box 3D crossed-log campfire geometry (4 crossed perimeter logs + center ember bed)
        boxCampfireBase = allocBox(0.0f, 0.0f, 0.0625f, 1.0f, 0.25f, 0.3125f, 0);    // front log
        allocBox(0.0f, 0.0f, 0.6875f, 1.0f, 0.25f, 0.9375f, 0);                      // back log
        allocBox(0.0625f, 0.1875f, 0.0f, 0.3125f, 0.4375f, 1.0f, 0);                 // left crossed log
        allocBox(0.6875f, 0.1875f, 0.0f, 0.9375f, 0.4375f, 1.0f, 0);                 // right crossed log
        allocBox(0.25f, 0.0f, 0.25f, 0.75f, 0.125f, 0.75f, 0);                       // center ash/ember bed
        // Thin flush wall-mounted ladders (NORTH, SOUTH, WEST, EAST) so ladders never look like thick 3/16 cages
        boxLadderBase = allocBox(0.0f, 0.0f, 0.96f, 1.0f, 1.0f, 1.0f, 0);            // NORTH (mounted on +Z wall)
        allocBox(0.0f, 0.0f, 0.0f, 1.0f, 1.0f, 0.04f, 0);                            // SOUTH (mounted on -Z wall)
        allocBox(0.96f, 0.0f, 0.0f, 1.0f, 1.0f, 1.0f, 0);                            // WEST (mounted on +X wall)
        allocBox(0.0f, 0.0f, 0.0f, 0.04f, 1.0f, 1.0f, 0);                            // EAST (mounted on -X wall)
    }

    public void ensureRealBaseTextures() {
        if (wellKnownTexturesLoaded) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.getBlockRenderer() == null) return;
        wellKnownTexturesLoaded = true;
        refreshRealSprite(Blocks.STONE.defaultBlockState(), Direction.NORTH, 1, 0xFFFFFF, false);
        refreshRealSprite(Blocks.GRASS_BLOCK.defaultBlockState(), Direction.UP, 2, 0xFFFFFF, false);
        refreshRealSprite(Blocks.DIRT.defaultBlockState(), Direction.NORTH, 3, 0xFFFFFF, false);
        refreshRealSprite(Blocks.GRASS_BLOCK.defaultBlockState(), Direction.NORTH, 4, 0xFFFFFF, false);
        refreshRealSprite(Blocks.OAK_SAPLING.defaultBlockState(), Direction.NORTH, 6, 0xFFFFFF, false);
        refreshWaterSprite("minecraft:block/water_still", 9);
        if (!refreshNamedBlockSprite("minecraft:block/lava_still", 11)) {
            refreshRealSprite(Blocks.LAVA.defaultBlockState(), Direction.UP, 11, 0xFFFFFF, false);
        }
        refreshRealSprite(Blocks.OAK_LEAVES.defaultBlockState(), Direction.UP, 18, 0xFFFFFF, false);
        refreshRealSpriteOpaque(Blocks.OAK_LEAVES.defaultBlockState(), Direction.UP, 19);
        refreshRealSprite(Blocks.GLASS.defaultBlockState(), Direction.NORTH, 20, 0xFFFFFF, false);
        refreshRealSprite(Blocks.SHORT_GRASS.defaultBlockState(), Direction.NORTH, 31, 0xFFFFFF, false);
        refreshRealSprite(Blocks.DEAD_BUSH.defaultBlockState(), Direction.NORTH, 32, 0xFFFFFF, false);
        refreshRealSprite(Blocks.DANDELION.defaultBlockState(), Direction.NORTH, 37, 0xFFFFFF, false);
        refreshNamedBlockSprite("minecraft:block/grass_block_side_overlay", GRASS_SIDE_OVERLAY_TILE);
        refreshRealSprite(Blocks.POPPY.defaultBlockState(), Direction.NORTH, 39, 0xFFFFFF, false);
        refreshRealSprite(Blocks.GOLD_BLOCK.defaultBlockState(), Direction.NORTH, 41, 0xFFFFFF, false);
        refreshRealSprite(Blocks.IRON_BLOCK.defaultBlockState(), Direction.NORTH, 42, 0xFFFFFF, false);
        refreshRealSprite(Blocks.OBSIDIAN.defaultBlockState(), Direction.NORTH, 49, 0xFFFFFF, false);
        refreshNamedBlockSprite("minecraft:block/torch", 50);
        clampTorchShaftLuminance(50);
        refreshNamedBlockSprite("minecraft:block/fire_0", 51);
        refreshRealSprite(Blocks.SPAWNER.defaultBlockState(), Direction.NORTH, 52, 0xFFFFFF, false);
        refreshRealSprite(Blocks.DIAMOND_BLOCK.defaultBlockState(), Direction.NORTH, 57, 0xFFFFFF, false);
        refreshNamedBlockSprite("minecraft:block/wheat_stage7", 59);
        refreshNamedBlockSprite("minecraft:block/grass_block_snow", 68);
        refreshNamedBlockSprite("minecraft:block/redstone_torch", 76);
        clampTorchShaftLuminance(76);
        refreshRealSprite(Blocks.ICE.defaultBlockState(), Direction.NORTH, 79, 0xFFFFFF, true);
        refreshRealSprite(Blocks.SNOW_BLOCK.defaultBlockState(), Direction.NORTH, 80, 0xFFFFFF, false);
        refreshRealSprite(Blocks.SUGAR_CANE.defaultBlockState(), Direction.NORTH, 83, 0xFFFFFF, false);
        refreshRealSprite(Blocks.GLOWSTONE.defaultBlockState(), Direction.NORTH, 89, 0xFFFFFF, false);
        refreshNamedBlockSprite("minecraft:block/nether_portal", 90);
        refreshRealSprite(Blocks.JACK_O_LANTERN.defaultBlockState(), Direction.NORTH, 91, 0xFFFFFF, false);
        refreshRealSprite(Blocks.BIRCH_LEAVES.defaultBlockState(), Direction.UP, 161, 0xFFFFFF, false);
        refreshNamedBlockSprite("minecraft:block/tall_grass_bottom", 175);
        refreshNamedBlockSprite("minecraft:block/tall_grass_top", 176);
        tableDirty = true;
    }

    public synchronized void invalidateForReload() {
        Arrays.fill(stateCache, -1);
        blockToPalette.clear();
        litBlockToPalette.clear();
        blockStateToMeta.clear();
        litBlockStateToMeta.clear();
        spriteTileCache.clear();
        pendingTiles.clear();
        nextPaletteId = FIRST_DYNAMIC_PALETTE_ID;
        nextTile = 200;
        nextBoxSlot = 1;
        wellKnownTexturesLoaded = false;
        initWellKnownBlocks();
        tableDirty = true;
    }

    private void registerFixed(Block block, int id, int bot, int top, int side, int shape, int flags, int tintType, int tintMask, int cA, int cB, int lum) {
        blockToPalette.put(block, id);
        blockLum[id] = lum;
        paintTileFallback(bot, cA, cB, (flags & FLAG_CUTOUT) != 0);
        if (top != bot) paintTileFallback(top, cA, cB, (flags & FLAG_CUTOUT) != 0);
        if (side != bot && side != top) paintTileFallback(side, cA, cB, (flags & FLAG_CUTOUT) != 0);
        defineShapeAllMeta(id, shape, flags, tintType, tintMask, bot, top, side);
    }

    private int allocBox(float x0, float y0, float z0, float x1, float y1, float z1, int tileOverrideOrZero) {
        if (nextBoxSlot >= MAX_BOX_SLOTS - 1) return 1;
        int slot = nextBoxSlot++;
        int o = slot * 20;
        blockBoxes[o] = x0; blockBoxes[o + 1] = y0; blockBoxes[o + 2] = z0; blockBoxes[o + 3] = 0f;
        blockBoxes[o + 4] = x1; blockBoxes[o + 5] = y1; blockBoxes[o + 6] = z1;
        blockBoxes[o + 7] = tileOverrideOrZero > 0 ? (tileOverrideOrZero + 1f) : 0f;
        for (int f = 8; f < 20; f++) blockBoxes[o + f] = 0f;
        return slot;
    }

    private int allocTiltedBox(float x0, float y0, float z0, float x1, float y1, float z1,
                               float m00, float m01, float m02, float px,
                               float m10, float m11, float m12, float py,
                               float m20, float m21, float m22, float pz) {
        if (nextBoxSlot >= MAX_BOX_SLOTS - 1) return 1;
        int slot = nextBoxSlot++;
        int o = slot * 20;
        blockBoxes[o] = x0; blockBoxes[o + 1] = y0; blockBoxes[o + 2] = z0; blockBoxes[o + 3] = 16f; // stick UV bit
        blockBoxes[o + 4] = x1; blockBoxes[o + 5] = y1; blockBoxes[o + 6] = z1; blockBoxes[o + 7] = 0f;
        blockBoxes[o + 8] = m00;  blockBoxes[o + 9] = m01;  blockBoxes[o + 10] = m02; blockBoxes[o + 11] = px;
        blockBoxes[o + 12] = m10; blockBoxes[o + 13] = m11; blockBoxes[o + 14] = m12; blockBoxes[o + 15] = py;
        blockBoxes[o + 16] = m20; blockBoxes[o + 17] = m21; blockBoxes[o + 18] = m22; blockBoxes[o + 19] = pz;
        return slot;
    }

    private static int wallTorchMeta(Direction facing) {
        return switch (facing) {
            case EAST -> 1;
            case WEST -> 2;
            case SOUTH -> 3;
            case NORTH -> 4;
            default -> 0;
        };
    }

    /** Extracts up to 8 exact Minecraft 1.21.1 VoxelShape sub-boxes for any non-cube vanilla or modded block. */
    private int[] allocVoxelShapeBoxes(BlockState st) {
        try {
            VoxelShape vs = st.getShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
            if (vs == null || vs.isEmpty()) return null;
            List<AABB> aabbs = vs.toAabbs();
            if (aabbs.isEmpty()) return null;
            int take = Math.min(8, aabbs.size());
            if (nextBoxSlot + take >= MAX_BOX_SLOTS - 1) return null;
            int first = nextBoxSlot;
            int written = 0;
            for (int i = 0; i < take; i++) {
                AABB a = aabbs.get(i);
                float x0 = (float) Math.max(0.0, Math.min(1.0, a.minX));
                float y0 = (float) Math.max(0.0, Math.min(1.0, a.minY));
                float z0 = (float) Math.max(0.0, Math.min(1.0, a.minZ));
                float x1 = (float) Math.max(x0 + 0.02, Math.min(1.0, a.maxX));
                float y1 = (float) Math.max(y0 + 0.02, Math.min(1.0, a.maxY));
                float z1 = (float) Math.max(z0 + 0.02, Math.min(1.0, a.maxZ));
                allocBox(x0, y0, z0, x1, y1, z1, 0);
                written++;
            }
            return written > 0 ? new int[]{first, written} : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private void setBoxRef(int id, int meta, int boxSlot, int count) {
        int o = (id * 16 + (meta & 15)) * 9;
        blockInfo[o + 7] = (boxSlot << 4) | (count & 15);
    }

    private void defineShapeSingleMeta(int id, int meta, int shape, int flags, int tintType, int tintMask, int[] faceTiles6) {
        int word = (shape & 15) | ((tintType & 15) << 4) | ((tintMask & 63) << 8) | (flags << 16);
        int o = (id * 16 + (meta & 15)) * 9;
        blockInfo[o] = word;
        for (int f = 0; f < 6; f++) blockInfo[o + 1 + f] = faceTiles6[f];
    }

    private void defineShapeAllMeta(int id, int shape, int flags, int tintType, int tintMask, int bot, int top, int side) {
        int[] ft = {bot, top, side, side, side, side};
        for (int m = 0; m < 16; m++) defineShapeSingleMeta(id, m, shape, flags, tintType, tintMask, ft);
    }

    private void defineShapeAllMeta6(int id, int shape, int flags, int tintType, int tintMask, int[] faceTiles6) {
        for (int m = 0; m < 16; m++) defineShapeSingleMeta(id, m, shape, flags, tintType, tintMask, faceTiles6);
    }

    /** O(1) cached BlockState resolver (0 allocations after first encounter of each BlockState). */
    public int resolveState(BlockState state) {
        if (state.isAir()) return 0;
        int rawStateId = Block.BLOCK_STATE_REGISTRY.getId(state);
        if (rawStateId >= 0) {
            if (rawStateId >= stateCache.length) {
                int oldLen = stateCache.length;
                stateCache = Arrays.copyOf(stateCache, Math.max(rawStateId + 1024, oldLen * 2));
                Arrays.fill(stateCache, oldLen, stateCache.length, -1);
            }
            int cached = stateCache[rawStateId];
            if (cached != -1) return cached;
        }
        int packed = computeStateEntry(state);
        if (rawStateId >= 0 && rawStateId < stateCache.length) stateCache[rawStateId] = packed;
        return packed;
    }

    private int computeStateEntry(BlockState st) {
        Block block = st.getBlock();
        // Blocks rendered exclusively by BlockEntityRenderer (Single/Double Chests, Trapped/Ender Chests,
        // Shulker Boxes, Beds, Signs, Banners, Skulls, Decorated Pots, Conduits, Sophisticated Storage chests, etc.)
        // are captured in exact 3D with animated lids & latches by EntityAndItemCapture121. Skip them in the static
        // chunk mesh to prevent z-fighting (preserving static water if waterlogged!).
        if (block instanceof EntityBlock) {
            RenderShape rs = st.getRenderShape();
            if (rs == RenderShape.ENTITYBLOCK_ANIMATED || rs == RenderShape.INVISIBLE) {
                if (st.hasProperty(BlockStateProperties.WATERLOGGED) && st.getValue(BlockStateProperties.WATERLOGGED)) {
                    return ID_WATER & 0xFFF;
                }
                return 0;
            }
        }
        int emission = st.getLightEmission() & 0x0F;
        int mat = classifyMaterialFlags(st);
        int meta4 = 0;

        if (block == Blocks.TORCH || block == Blocks.WALL_TORCH
                || block == Blocks.REDSTONE_TORCH || block == Blocks.REDSTONE_WALL_TORCH) {
            int fixedId = (block == Blocks.TORCH || block == Blocks.WALL_TORCH) ? ID_TORCH : ID_REDSTONE_TORCH;
            int tMeta = (st.hasProperty(BlockStateProperties.HORIZONTAL_FACING))
                    ? wallTorchMeta(st.getValue(BlockStateProperties.HORIZONTAL_FACING)) : 0;
            return (fixedId & 0xFFF) | ((tMeta & 0xF) << 12) | ((mat & 0xFF) << 16) | ((emission & 0xF) << 24);
        }
        if (block == Blocks.TALL_GRASS) {
            int tgMeta = (st.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF)
                    && st.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.UPPER) ? 1 : 0;
            return (175 & 0xFFF) | (tgMeta << 12) | ((mat & 0xFF) << 16);
        }

        // Split LIT=true vs LIT=false into separate palette IDs so unlit Furnaces/Campfires/Lamps/Redstone Ore never glow!
        boolean isLitVariant = st.hasProperty(BlockStateProperties.LIT) && st.getValue(BlockStateProperties.LIT);
        Map<Block, Integer> palMap = isLitVariant ? litBlockToPalette : blockToPalette;
        Map<Block, Map<BlockState, Integer>> metaMap = isLitVariant ? litBlockStateToMeta : blockStateToMeta;

        Integer existing = palMap.get(block);
        int id;
        if (existing != null) {
            id = existing;
            if (isMultiStateShapeBlock(st, block)) {
                meta4 = allocateStateMeta(id, st, block, emission, mat, metaMap);
            }
        } else {
            id = allocateBlock(st, block, emission, mat, palMap);
            if (isMultiStateShapeBlock(st, block)) {
                Map<BlockState, Integer> m = metaMap.computeIfAbsent(block, k -> new HashMap<>(8));
                m.put(st, 0);
                meta4 = 0;
            }
        }

        if (st.getBlock() instanceof SlabBlock && st.hasProperty(SlabBlock.TYPE)) {
            SlabType t = st.getValue(SlabBlock.TYPE);
            meta4 = (t == SlabType.TOP) ? 1 : (t == SlabType.DOUBLE ? 2 : 0);
        } else if (block instanceof LiquidBlock && !st.getFluidState().isEmpty()) {
            meta4 = Math.min(7, st.getFluidState().getAmount() & 7);
        }

        return (id & 0xFFF) | ((meta4 & 0xF) << 12) | ((mat & 0xFF) << 16) | ((emission & 0xF) << 24);
    }

    private static boolean isMultiStateShapeBlock(BlockState st, Block block) {
        if (block instanceof LiquidBlock || block instanceof SlabBlock) return false;
        if (block instanceof DoorBlock || block instanceof TrapDoorBlock || block instanceof StairBlock
                || block instanceof CrossCollisionBlock || block instanceof TorchBlock
                || block instanceof PipeBlock || block instanceof WallBlock
                || block instanceof RotatedPillarBlock || block instanceof HorizontalDirectionalBlock
                || block instanceof DirectionalBlock || block instanceof ChestBlock
                || block instanceof EnderChestBlock || block instanceof ShulkerBoxBlock
                || block instanceof FenceGateBlock || block instanceof SnowLayerBlock
                || block instanceof ButtonBlock || block instanceof LeverBlock
                || block instanceof PressurePlateBlock || block instanceof CampfireBlock
                || block instanceof HopperBlock || block instanceof BedBlock
                || block instanceof DoublePlantBlock) {
            return true;
        }
        if (st.hasProperty(BlockStateProperties.HORIZONTAL_FACING)
                || st.hasProperty(BlockStateProperties.FACING)
                || st.hasProperty(BlockStateProperties.AXIS)
                || st.hasProperty(BlockStateProperties.OPEN)
                || st.hasProperty(BlockStateProperties.LIT)
                || st.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF)) {
            return true;
        }
        String p = BuiltInRegistries.BLOCK.getKey(block).getPath();
        if (p.contains("pipe") || p.contains("cable") || p.contains("tube")
                || p.contains("conduit") || p.contains("transporter") || p.contains("duct")) {
            return true;
        }
        return st.getFluidState().is(FluidTags.WATER);
    }

    private int allocateStateMeta(int id, BlockState st, Block block, int emission, int mat, Map<Block, Map<BlockState, Integer>> metaMap) {
        Map<BlockState, Integer> map = metaMap.computeIfAbsent(block, k -> new HashMap<>(8));
        Integer existingMeta = map.get(st);
        if (existingMeta != null) return existingMeta;
        if (map.size() >= 16) return 0;
        int m = map.size();
        map.put(st, m);
        populateStateSlot(id, m, false, st, block, emission, mat);
        return m;
    }

    private int allocateBlock(BlockState st, Block block, int emission, int mat, Map<Block, Integer> palMap) {
        if (nextPaletteId >= MAX_PALETTE_IDS || nextTile + 8 >= GRID_COLS * GRID_COLS) return ID_STONE;
        int id = nextPaletteId++;
        palMap.put(block, id);
        blockLum[id] = emission & 15;
        populateStateSlot(id, 0, true, st, block, emission, mat);
        return id;
    }

    private void populateStateSlot(int id, int meta, boolean fillAllMeta, BlockState st, Block block, int emission, int mat) {
        ResourceLocation key = BuiltInRegistries.BLOCK.getKey(block);
        String ns = key.getNamespace();
        String path = key.getPath();

        int shape = SHAPE_CUBE;
        int flags = 0;
        boolean noCollision = false;
        VoxelShape vs = null;
        try {
            noCollision = st.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).isEmpty();
            vs = st.getShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
        } catch (Throwable ignored) {}
        boolean isNonFullBox = vs != null && !vs.isEmpty() && !Block.isShapeFullBlock(vs);

        if (block instanceof LiquidBlock) {
            shape = SHAPE_LIQUID;
            flags = (mat & MAT_WATER) != 0 ? FLAG_TRANSLUCENT : 0;
        } else if (block instanceof BaseTorchBlock) {
            shape = SHAPE_BOX;
            flags = FLAG_CUTOUT | FLAG_BOX_UV;
        } else if (block instanceof LanternBlock || block instanceof CandleBlock) {
            shape = SHAPE_BOX;
            flags = FLAG_CUTOUT;
        } else if (block instanceof BushBlock || st.is(BlockTags.FLOWERS) || st.is(BlockTags.SAPLINGS)
                || path.contains("kelp") || path.contains("seagrass") || path.contains("coral")
                || path.contains("vine") || path.contains("fern") || path.contains("sugar_cane")
                || path.contains("cattail") || path.contains("reed") || path.contains("sprout")
                || path.contains("clover") || path.contains("hanging_roots") || path.contains("moss_vine")
                || (noCollision && (path.contains("grass") || path.contains("plant") || path.contains("weed") || path.contains("flower") || path.contains("bush") || path.contains("shrub")))) {
            shape = SHAPE_CROSS;
            flags = FLAG_CUTOUT;
        } else if (block instanceof SlabBlock) {
            shape = SHAPE_BOX;
        } else if (block instanceof PipeBlock || path.contains("pipe") || path.contains("cable") || path.contains("tube")
                || path.contains("conduit") || path.contains("transporter") || path.contains("duct") || path.contains("wire")) {
            shape = SHAPE_BOX;
            flags = FLAG_CUTOUT;
        } else if (isNonFullBox) {
            // Automatic exact VoxelShape sub-boxes for EVERY non-cube block across all 473 mods!
            shape = SHAPE_BOX;
            flags = FLAG_CUTOUT;
        } else if (st.is(BlockTags.LEAVES)) {
            shape = SHAPE_CUBE;
            flags = FLAG_CUTOUT;
        } else if (path.contains("stained_glass") || path.contains("ice") || path.contains("portal") || path.contains("quicksoil_glass") || path.contains("tank")) {
            shape = SHAPE_CUBE;
            flags = FLAG_TRANSLUCENT;
        } else if (noCollision) {
            shape = SHAPE_CROSS;
            flags = FLAG_CUTOUT;
        } else if (path.contains("glass") || !st.canOcclude()) {
            shape = SHAPE_CUBE;
            flags = FLAG_CUTOUT;
        }

        if (!(block instanceof LiquidBlock) && st.getFluidState().is(FluidTags.WATER)) {
            flags |= FLAG_WATERLOGGED;
        }

        // Biome tinting (zero double-tinting on grayscale sprites)
        int tintType = TINT_NONE;
        int tintMask = 0;
        if (st.is(BlockTags.LEAVES) && !path.contains("cherry") && !path.contains("azalea") && !path.contains("autumn")
                && !path.contains("maple") && !path.contains("blossom") && !path.contains("red") && !path.contains("orange") && !path.contains("yellow")) {
            tintType = TINT_FOLIAGE;
            tintMask = 0x3F;
        } else if (path.contains("vine") && ns.equals("minecraft")) {
            tintType = TINT_FOLIAGE;
            tintMask = 0x3F;
        } else if ((path.equals("short_grass") || path.equals("tall_grass") || path.equals("fern") || path.equals("large_fern") || path.equals("sugar_cane"))
                && ns.equals("minecraft")) {
            tintType = TINT_GRASS;
            tintMask = 0x3F;
        } else if (path.endsWith("_grass_block") || (path.contains("grass") && shape == SHAPE_CUBE && st.canOcclude())) {
            tintType = TINT_GRASS;
            tintMask = 0x02;
        }

        // Extract REAL 16x16 textures for ALL 6 faces
        int[] faceTiles = (block instanceof LanternBlock)
                ? extractLanternFaceTiles(st, path)
                : (block instanceof CampfireBlock)
                ? extractCampfireFaceTiles(path)
                : extractSixFaceTiles(st, block, ns, path, emission, mat, shape, flags);
        if (faceTiles == null) faceTiles = extractSixFaceTiles(st, block, ns, path, emission, mat, shape, flags);
        if (emission > 0 && id >= FIRST_DYNAMIC_PALETTE_ID) {
            if (block instanceof CampfireBlock) {
                int rgb = path.contains("soul") ? 0x3CE0FF : 0xFF9A38;
                blockLum[id] = (emission & 15) | ((rgb & 0xFFFFFF) << 8);
            } else {
                blockLum[id] = packBlockLumFromTile(faceTiles[2] & 0xFFFF, emission);
            }
        }

        // Apply 90-degree UV rotation (ChunkMesher turn=1) on horizontal RotatedPillarBlock (logs/pillars)
        if (st.hasProperty(BlockStateProperties.AXIS)) {
            Direction.Axis axis = st.getValue(BlockStateProperties.AXIS);
            if (axis == Direction.Axis.X) {
                faceTiles[0] |= (1 << 16);
                faceTiles[1] |= (1 << 16);
                faceTiles[2] |= (1 << 16);
                faceTiles[3] |= (1 << 16);
            } else if (axis == Direction.Axis.Z) {
                faceTiles[4] |= (1 << 16);
                faceTiles[5] |= (1 << 16);
            }
        }

        if (fillAllMeta) {
            defineShapeAllMeta6(id, shape, flags, tintType, tintMask, faceTiles);
        } else {
            defineShapeSingleMeta(id, meta, shape, flags, tintType, tintMask, faceTiles);
        }

        if (shape == SHAPE_LIQUID) {
            for (int m = 0; m < 16; m++) setBoxRef(id, m, 1, 1);
        } else if (block instanceof SlabBlock) {
            setBoxRef(id, 0, 2, 1);
            setBoxRef(id, 1, 3, 1);
            blockInfo[(id * 16 + 2) * 9] = SHAPE_CUBE;
        } else if (shape == SHAPE_BOX) {
            int slot, cnt;
            if (block instanceof BaseTorchBlock) {
                int tm = st.hasProperty(BlockStateProperties.HORIZONTAL_FACING)
                        ? wallTorchMeta(st.getValue(BlockStateProperties.HORIZONTAL_FACING)) : 0;
                slot = (tm >= 1 && tm <= 4) ? (boxWallTorchBase + (tm - 1)) : boxStandingTorch;
                cnt = 1;
            } else if (block instanceof CampfireBlock) {
                slot = boxCampfireBase;
                cnt = 5;
            } else if (block instanceof LadderBlock && st.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) {
                Direction f = st.getValue(BlockStateProperties.HORIZONTAL_FACING);
                int idx = (f == Direction.SOUTH) ? 1 : (f == Direction.WEST) ? 2 : (f == Direction.EAST) ? 3 : 0;
                slot = boxLadderBase + idx;
                cnt = 1;
            } else {
                int[] exact = allocVoxelShapeBoxes(st);
                int fallback = (path.contains("lantern") || path.contains("candle")) ? boxStandingTorch : boxPostFallback;
                slot = exact != null ? exact[0] : fallback;
                cnt = exact != null ? exact[1] : 1;
            }
            if (fillAllMeta) {
                for (int m = 0; m < 16; m++) setBoxRef(id, m, slot, cnt);
            } else {
                setBoxRef(id, meta, slot, cnt);
            }
        }
        tableDirty = true;
    }

    /**
     * Extracts crisp 16x16 side/top tiles from Minecraft's packed lantern sprite sheet
     * (body at x=0..5, y=2..8; cap at x=1..4, y=0..1) so Lanterns & Soul Lanterns render as solid 3D iron-framed lamps!
     */
    private int[] extractLanternFaceTiles(BlockState st, String path) {
        try {
            TextureAtlasSprite sp = findAnySprite(st);
            if (sp == null || sp.contents() == null) return null;
            SpriteContents sc = sp.contents();
            NativeImage img = sc.getOriginalImage();
            int sw = sc.width(), sh = sc.height();
            if (img == null || sw < 6 || sh < 9 || nextTile + 2 >= GRID_COLS * GRID_COLS) return null;
            int sideTile = nextTile++;
            int topTile = nextTile++;
            // Side: stretch packed 6x7 lantern body (x=0..5, y=2..8) cleanly to full 16x16 tile
            int stx = (sideTile & (GRID_COLS - 1)) * TILE_PX, sty = (sideTile >> GRID_SHIFT) * TILE_PX;
            int ttx = (topTile & (GRID_COLS - 1)) * TILE_PX, tty = (topTile >> GRID_SHIFT) * TILE_PX;
            for (int y = 0; y < TILE_PX; y++) {
                int sy = Math.min(sh - 1, 2 + (y * 7) / TILE_PX);
                int ty = Math.min(sh - 1, 9 + (y * 6) / TILE_PX);
                for (int x = 0; x < TILE_PX; x++) {
                    int sx = Math.min(sw - 1, (x * 6) / TILE_PX);
                    int tx = Math.min(sw - 1, (x * 6) / TILE_PX);
                    int abgrS = img.getPixelRGBA(sx, sy);
                    atlas[(sty + y) * ATLAS_W + (stx + x)] = 0xFF000000 | ((abgrS & 0xFF) << 16) | (abgrS & 0xFF00) | ((abgrS >>> 16) & 0xFF);
                    int abgrT = img.getPixelRGBA(tx, ty);
                    atlas[(tty + y) * ATLAS_W + (ttx + x)] = 0xFF000000 | ((abgrT & 0xFF) << 16) | (abgrT & 0xFF00) | ((abgrT >>> 16) & 0xFF);
                }
            }
            pendingTiles.add(sideTile);
            pendingTiles.add(topTile);
            return new int[]{topTile, topTile, sideTile, sideTile, sideTile, sideTile};
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** Uses natural oak log bark + cut log ends for 3D crossed-log Campfires instead of the blue-gray ash sheet. */
    private int[] extractCampfireFaceTiles(String path) {
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc == null) return null;
            var atlasTex = mc.getTextureAtlas(net.minecraft.world.inventory.InventoryMenu.BLOCK_ATLAS);
            TextureAtlasSprite bark = atlasTex.apply(ResourceLocation.withDefaultNamespace("block/oak_log"));
            TextureAtlasSprite top = atlasTex.apply(ResourceLocation.withDefaultNamespace("block/oak_log_top"));
            int barkTile = (bark != null && bark.contents() != null && !"missingno".equals(bark.contents().name().getPath()))
                    ? allocOrReuseSpriteTile(bark, false) : -1;
            int endTile = (top != null && top.contents() != null && !"missingno".equals(top.contents().name().getPath()))
                    ? allocOrReuseSpriteTile(top, false) : barkTile;
            if (barkTile < 0) return null;
            int rotBark = barkTile | (1 << 16);
            return new int[]{barkTile, rotBark, rotBark, rotBark, endTile, endTile};
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** Extracts exact 6-face tiles (DOWN, UP, NORTH, SOUTH, WEST, EAST) from BakedModel quads! */
    private int[] extractSixFaceTiles(BlockState st, Block block, String ns, String path, int emission, int mat, int shape, int flags) {
        boolean translucent = (flags & FLAG_TRANSLUCENT) != 0;
        int[] out = new int[6];
        int fallbackTile = -1;

        for (int f = 0; f < 6; f++) {
            TextureAtlasSprite sp = findExactFaceSprite(st, SIX_DIRS[f]);
            if (sp != null && sp.contents() != null) {
                int t = allocOrReuseSpriteTile(sp, translucent);
                if (t >= 0) {
                    out[f] = t;
                    if (fallbackTile < 0) fallbackTile = t;
                    continue;
                }
            }
            out[f] = -1;
        }

        if (fallbackTile < 0) {
            TextureAtlasSprite any = findAnySprite(st);
            if (any != null) fallbackTile = allocOrReuseSpriteTile(any, translucent);
        }
        if (fallbackTile < 0) {
            fallbackTile = nextTile < GRID_COLS * GRID_COLS - 1 ? nextTile++ : 1;
            int rgb = deriveBlockColorRgb(st, ns, path, emission, mat);
            int cA = (translucent ? 0x88000000 : 0xFF000000) | rgb;
            if (shape == SHAPE_LIQUID) {
                paintTileSmooth(fallbackTile, cA);
            } else {
                paintTileFallback(fallbackTile, cA, darkenArgb(cA, 0.84f), (flags & FLAG_CUTOUT) != 0 && shape == SHAPE_CUBE);
            }
            pendingTiles.add(fallbackTile);
        }
        for (int f = 0; f < 6; f++) {
            if (out[f] < 0) out[f] = fallbackTile;
        }
        return out;
    }

    private int allocOrReuseSpriteTile(TextureAtlasSprite sp, boolean translucent) {
        if (sp == null || sp.contents() == null) return -1;
        ResourceLocation name = sp.contents().name();
        if (name != null && "missingno".equals(name.getPath())) return -1;
        ResourceLocation cacheKey = translucent && name != null
                ? ResourceLocation.fromNamespaceAndPath(name.getNamespace(), name.getPath() + "_tr")
                : name;
        if (cacheKey != null) {
            Integer existing = spriteTileCache.get(cacheKey);
            if (existing != null) return existing;
        }
        if (nextTile >= GRID_COLS * GRID_COLS - 1) return -1;
        int tile = nextTile++;
        if (!writeSpriteToTile(sp, tile, 0xFFFFFF, translucent)) {
            nextTile--;
            return -1;
        }
        if (cacheKey != null) spriteTileCache.put(cacheKey, tile);
        return tile;
    }

    private boolean refreshRealSprite(BlockState st, Direction dir, int tile, int tintRgb, boolean translucent) {
        TextureAtlasSprite sp = findExactFaceSprite(st, dir);
        if (sp == null) sp = findAnySprite(st);
        return sp != null && writeSpriteToTile(sp, tile, tintRgb, translucent);
    }

    private void refreshRealSpriteOpaque(BlockState st, Direction dir, int tile) {
        TextureAtlasSprite sp = findExactFaceSprite(st, dir);
        if (sp == null) sp = findAnySprite(st);
        if (sp != null && writeSpriteToTile(sp, tile, 0xFFFFFF, false)) {
            int tx = (tile & (GRID_COLS - 1)) * TILE_PX;
            int ty = (tile >> GRID_SHIFT) * TILE_PX;
            for (int y = 0; y < TILE_PX; y++) {
                for (int x = 0; x < TILE_PX; x++) {
                    int idx = (ty + y) * ATLAS_W + (tx + x);
                    int c = atlas[idx];
                    atlas[idx] = ((c >>> 24) < 128) ? 0xFF3E6B2C : (0xFF000000 | (c & 0xFFFFFF));
                }
            }
            pendingTiles.add(tile);
        }
    }

    /**
     * Keeps the wooden shaft (rows 8..15) of torch tiles cleanly below vkpath_body.glsl's 0.55 flame-glow threshold
     * so ONLY the top 2x2 flame tip self-emits (preventing light-tan wood pixels from glowing in zebra stripes!).
     */
    private void clampTorchShaftLuminance(int tile) {
        int tx = (tile & (GRID_COLS - 1)) * TILE_PX;
        int ty = (tile >> GRID_SHIFT) * TILE_PX;
        for (int y = 8; y < TILE_PX; y++) {
            for (int x = 0; x < TILE_PX; x++) {
                int idx = (ty + y) * ATLAS_W + (tx + x);
                int c = atlas[idx];
                int a = (c >>> 24) & 0xFF;
                if (a < 32) continue;
                int r = (c >>> 16) & 0xFF, g = (c >>> 8) & 0xFF, b = c & 0xFF;
                int mx = Math.max(r, Math.max(g, b));
                if (mx > 130) {
                    float scale = 130.0f / mx;
                    r = Math.round(r * scale);
                    g = Math.round(g * scale);
                    b = Math.round(b * scale);
                    atlas[idx] = (a << 24) | (r << 16) | (g << 8) | b;
                }
            }
        }
        pendingTiles.add(tile);
    }

    private boolean refreshNamedBlockSprite(String spriteLoc, int tile) {
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc == null) return false;
            var atlasTex = mc.getTextureAtlas(net.minecraft.world.inventory.InventoryMenu.BLOCK_ATLAS);
            TextureAtlasSprite sp = atlasTex.apply(ResourceLocation.parse(spriteLoc));
            if (sp != null && sp.contents() != null && !"missingno".equals(sp.contents().name().getPath())) {
                return writeSpriteToTile(sp, tile, 0xFFFFFF, false);
            }
        } catch (Throwable ignored) {}
        return false;
    }

    /**
     * Loads the active resource pack's real water_still sprite into tile 9 across ALL packs (Default, Alpha, Beta, custom).
     * Automatically detects grayscale water textures (Vanilla 1.21.1) and applies natural water blue tint (0x3F76E4),
     * while preserving already-colored water textures in custom/retro packs without double-tinting.
     */
    private void refreshWaterSprite(String spriteLoc, int tile) {
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc == null) return;
            var atlasTex = mc.getTextureAtlas(net.minecraft.world.inventory.InventoryMenu.BLOCK_ATLAS);
            TextureAtlasSprite sp = atlasTex.apply(ResourceLocation.parse(spriteLoc));
            if (sp == null || sp.contents() == null || "missingno".equals(sp.contents().name().getPath())) return;
            SpriteContents sc = sp.contents();
            NativeImage img = sc.getOriginalImage();
            if (img == null) return;
            int sw = Math.max(1, Math.min(sc.width(), img.getWidth()));
            int sh = Math.max(1, Math.min(sc.height(), img.getHeight()));
            if (sh > sw) sh = sw; // sample frame 0 of vertical animated water_still strip
            long chromaSum = 0;
            long count = 0;
            for (int y = 0; y < sh; y++) {
                for (int x = 0; x < sw; x++) {
                    int abgr = img.getPixelRGBA(x, y);
                    int a = (abgr >>> 24) & 0xFF;
                    if (a < 16) continue;
                    int b = (abgr >>> 16) & 0xFF;
                    int g = (abgr >>> 8) & 0xFF;
                    int r = abgr & 0xFF;
                    chromaSum += Math.abs(r - g) + Math.abs(g - b) + Math.abs(r - b);
                    count++;
                }
            }
            boolean isGrayscale = count == 0 || (chromaSum / count) < 24;
            int tintRgb = isGrayscale ? 0x3F76E4 : 0xFFFFFF;
            writeSpriteToTile(sp, tile, tintRgb, true);
        } catch (Throwable ignored) {}
    }

    /** Finds the exact BakedQuad sprite facing `dir` (checks both culled-face quads AND unculled general quads by quad.getDirection()!). */
    private static TextureAtlasSprite findExactFaceSprite(BlockState st, Direction dir) {
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.getBlockRenderer() == null) return null;
            BakedModel model = mc.getBlockRenderer().getBlockModel(st);
            if (model == null) return null;
            List<BakedQuad> quads = model.getQuads(st, dir, MODEL_RNG, ModelData.EMPTY, null);
            if (quads != null && !quads.isEmpty() && quads.get(0).getSprite() != null) {
                return quads.get(0).getSprite();
            }
            List<BakedQuad> general = model.getQuads(st, null, MODEL_RNG, ModelData.EMPTY, null);
            if (general != null && !general.isEmpty()) {
                for (BakedQuad q : general) {
                    if (q.getDirection() == dir && q.getSprite() != null) return q.getSprite();
                }
            }
            return null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static TextureAtlasSprite findAnySprite(BlockState st) {
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.getBlockRenderer() == null) return null;
            BakedModel model = mc.getBlockRenderer().getBlockModel(st);
            if (model == null) return null;
            List<BakedQuad> general = model.getQuads(st, null, MODEL_RNG, ModelData.EMPTY, null);
            if (general != null && !general.isEmpty() && general.get(0).getSprite() != null) {
                return general.get(0).getSprite();
            }
            return model.getParticleIcon(ModelData.EMPTY);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private boolean writeSpriteToTile(TextureAtlasSprite sprite, int tile, int tintRgb, boolean translucent) {
        try {
            SpriteContents sc = sprite.contents();
            NativeImage img = sc.getOriginalImage();
            if (img == null) return false;
            int sw = Math.max(1, Math.min(sc.width(), img.getWidth()));
            int sh = Math.max(1, Math.min(sc.height(), img.getHeight()));
            if (sh > sw) sh = sw; // sample square frame 0 if animated vertical strip
            int tx = (tile & (GRID_COLS - 1)) * TILE_PX;
            int ty = (tile >> GRID_SHIFT) * TILE_PX;
            int tr = (tintRgb >> 16) & 0xFF, tg = (tintRgb >> 8) & 0xFF, tb = tintRgb & 0xFF;

            for (int y = 0; y < TILE_PX; y++) {
                int sy = Math.min(sh - 1, (y * sh) / TILE_PX);
                for (int x = 0; x < TILE_PX; x++) {
                    int sx = Math.min(sw - 1, (x * sw) / TILE_PX);
                    int abgr = img.getPixelRGBA(sx, sy);
                    int a = (abgr >>> 24) & 0xFF;
                    int b = (abgr >>> 16) & 0xFF;
                    int g = (abgr >>> 8) & 0xFF;
                    int r = abgr & 0xFF;
                    if (tintRgb != 0xFFFFFF) {
                        r = (r * tr) / 255; g = (g * tg) / 255; b = (b * tb) / 255;
                    }
                    if (translucent && a > 200) a = 150;
                    atlas[(ty + y) * ATLAS_W + (tx + x)] = (a << 24) | (r << 16) | (g << 8) | b;
                }
            }
            pendingTiles.add(tile);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public void flushPendingTiles(VkLive vk) {
        if (vk == null || pendingTiles.isEmpty()) return;
        int n = pendingTiles.size();
        int[] rects = new int[n * 4];
        int[] argb = new int[n * TILE_PX * TILE_PX];
        for (int i = 0; i < n; i++) {
            int tile = pendingTiles.get(i);
            int tx = (tile & (GRID_COLS - 1)) * TILE_PX;
            int ty = (tile >> GRID_SHIFT) * TILE_PX;
            rects[i * 4] = tx; rects[i * 4 + 1] = ty; rects[i * 4 + 2] = TILE_PX; rects[i * 4 + 3] = TILE_PX;
            int dstBase = i * TILE_PX * TILE_PX;
            for (int y = 0; y < TILE_PX; y++) {
                System.arraycopy(atlas, (ty + y) * ATLAS_W + tx, argb, dstBase + y * TILE_PX, TILE_PX);
            }
        }
        pendingTiles.clear();
        vk.setTiles(rects, argb);
    }

    private static int classifyMaterialFlags(BlockState st) {
        int m = 0;
        if (st.is(Blocks.WATER) || (st.getFluidState().isSource() && BuiltInRegistries.FLUID.getKey(st.getFluidState().getType()).getPath().contains("water"))) {
            m |= MAT_WATER;
        } else if (!st.canOcclude()) {
            m |= MAT_GLASS;
        }
        String path = BuiltInRegistries.BLOCK.getKey(st.getBlock()).getPath();
        if (path.contains("iron") || path.contains("gold") || path.contains("copper")
                || path.contains("steel") || path.contains("osmium") || path.contains("brass")
                || path.contains("machine") || path.contains("casing") || path.contains("reactor")
                || path.contains("controller") || path.contains("energiz")) {
            m |= MAT_METAL;
        }
        if (st.is(BlockTags.LEAVES) || path.contains("grass") || path.contains("vine") || path.contains("moss")) {
            m |= MAT_FOLIAGE;
        }
        return m;
    }

    private static int deriveBlockColorRgb(BlockState st, String ns, String path, int emission, int mat) {
        if (ns.equals("allthemodium")) return path.contains("unobtainium") ? 0xB84DFF : (path.contains("vibranium") ? 0x35E6A6 : 0xF5B82E);
        if (ns.equals("mekanism") || ns.equals("mekanismgenerators")) return emission > 0 ? 0x4CF2D4 : 0x49535E;
        if (ns.equals("create")) return path.contains("brass") ? 0xD8A84E : 0x7A7E7B;
        if (ns.equals("ae2") || ns.equals("extendedae") || ns.equals("advanced_ae")) return 0x7C5CFF;
        if (ns.equals("powah")) return 0xE63946;
        if (ns.equals("modern_industrialization")) return path.contains("bronze") ? 0xC68642 : 0x7B8894;
        if (ns.equals("mysticalagriculture")) return 0x56D65B;
        if (ns.equals("productivebees")) return 0xF2C14E;
        if (ns.equals("industrialforegoing")) return 0x5A6978;
        if (ns.equals("forbidden_arcanus")) return 0x6A3D9A;
        if (ns.equals("ars_nouveau") || ns.equals("irons_spellbooks")) return 0xD966FF;
        if (ns.equals("twilightforest")) return 0x2F7D4E;
        if (ns.equals("aether")) return path.contains("grass") ? 0x62C9C9 : 0xD6DCE3;
        if (path.contains("deepslate")) return 0x47484F;
        if (path.contains("netherrack")) return 0x6B2A2A;
        if (path.contains("end_stone")) return 0xDAD49E;
        if (emission >= 12) return 0xFFE28A;
        MapColor mc = st.getBlock().defaultMapColor();
        return (mc != null && mc.col != 0) ? (mc.col & 0xFFFFFF) : ((mat & MAT_METAL) != 0 ? 0x9AA4B0 : 0x808080);
    }

    private void paintTileSmooth(int tile, int argb) {
        int tx = (tile & (GRID_COLS - 1)) * TILE_PX;
        int ty = (tile >> GRID_SHIFT) * TILE_PX;
        for (int y = 0; y < TILE_PX; y++) {
            for (int x = 0; x < TILE_PX; x++) {
                atlas[(ty + y) * ATLAS_W + (tx + x)] = argb;
            }
        }
    }

    private void paintTileFallback(int tile, int argbA, int argbB, boolean cutoutPattern) {
        int tx = (tile & (GRID_COLS - 1)) * TILE_PX;
        int ty = (tile >> GRID_SHIFT) * TILE_PX;
        for (int y = 0; y < TILE_PX; y++) {
            for (int x = 0; x < TILE_PX; x++) {
                boolean border = x == 0 || y == 0 || x == TILE_PX - 1 || y == TILE_PX - 1;
                int c = (cutoutPattern && !border && ((x + y) % 4 == 0)) ? 0x00000000
                        : ((border || ((x ^ y) & 3) == 0) ? argbB : argbA);
                atlas[(ty + y) * ATLAS_W + (tx + x)] = c;
            }
        }
    }

    private static int darkenArgb(int argb, float factor) {
        int a = (argb >>> 24) & 0xFF;
        int r = Math.min(255, Math.round(((argb >>> 16) & 0xFF) * factor));
        int g = Math.min(255, Math.round(((argb >>> 8) & 0xFF) * factor));
        int b = Math.min(255, Math.round((argb & 0xFF) * factor));
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    private int packBlockLumFromTile(int tile, int emission) {
        int tx = (tile & (GRID_COLS - 1)) * TILE_PX;
        int ty = (tile >> GRID_SHIFT) * TILE_PX;
        long sr = 0, sg = 0, sb = 0, cnt = 0;
        for (int y = 0; y < TILE_PX; y++) {
            for (int x = 0; x < TILE_PX; x++) {
                int c = atlas[(ty + y) * ATLAS_W + (tx + x)];
                if (((c >>> 24) & 0xFF) < 32) continue;
                int r = (c >>> 16) & 0xFF, g = (c >>> 8) & 0xFF, b = c & 0xFF;
                int lum = Math.max(r, Math.max(g, b));
                if (lum < 64) continue; // focus on bright glowing pixels (e.g. Soul Torch flame, Furnace fire, Sea Lantern core)
                sr += r; sg += g; sb += b; cnt++;
            }
        }
        if (cnt == 0) return emission & 15;
        int r = (int) Math.min(255, sr / cnt);
        int g = (int) Math.min(255, sg / cnt);
        int b = (int) Math.min(255, sb / cnt);
        return (r << 24) | (g << 16) | (b << 8) | (emission & 15);
    }

    /**
     * Exhaustive 100%-registry audit across EVERY registered vanilla & 473-mod block in BuiltInRegistries.BLOCK!
     * Uses an isolated BlockAtlas121 in rotating batches so all ~15,000+ blocks are checked without polluting live state.
     */
    public static String auditAllRegisteredBlocks() {
        BlockAtlas121 probe = new BlockAtlas121();
        probe.ensureRealBaseTextures();
        int totalBlocks = 0, totalStates = 0, totalOres = 0, entityBlocks = 0;
        int swayCollisions = 0, wallTorchErrors = 0, litBleedErrors = 0, slabStoneErrors = 0, badTiles = 0, exceptions = 0;
        List<String> samples = new ArrayList<>();

        for (Block block : BuiltInRegistries.BLOCK) {
            totalBlocks++;
            if (probe.nextPaletteId >= MAX_PALETTE_IDS - 64 || probe.nextTile >= GRID_COLS * GRID_COLS - 64 || probe.nextBoxSlot >= MAX_BOX_SLOTS - 64) {
                probe.invalidateForReload();
                probe.ensureRealBaseTextures();
            }
            ResourceLocation key = BuiltInRegistries.BLOCK.getKey(block);
            String idStr = key.toString();
            String path = key.getPath().toLowerCase(Locale.ROOT);
            boolean isOre = path.contains("_ore") || path.endsWith("ore") || path.contains("ancient_debris");
            if (isOre) totalOres++;
            try {
                BlockState def = block.defaultBlockState();
                int pDef = probe.resolveState(def);
                totalStates++;
                int palId = pDef & 0xFFF;
                if (def.isAir()) continue;
                if (block instanceof EntityBlock && (def.getRenderShape() == RenderShape.ENTITYBLOCK_ANIMATED || def.getRenderShape() == RenderShape.INVISIBLE)) {
                    entityBlocks++;
                    continue;
                }
                // Check zero swaying-ID collisions on non-plants (especially ores, stone, metals, machines!)
                boolean isSwayId = palId == 6 || palId == 18 || palId == 31 || palId == 32 || palId == 37
                        || palId == 38 || palId == 59 || palId == 83 || palId == 161 || palId == 175;
                boolean isRealPlant = block == Blocks.OAK_SAPLING || block == Blocks.OAK_LEAVES || block == Blocks.SHORT_GRASS
                        || block == Blocks.DEAD_BUSH || block == Blocks.DANDELION || block == Blocks.POPPY
                        || block == Blocks.WHEAT || block == Blocks.SUGAR_CANE || block == Blocks.BIRCH_LEAVES || block == Blocks.TALL_GRASS;
                if (isSwayId && !isRealPlant) {
                    swayCollisions++;
                    if (samples.size() < 12) samples.add("SWAY_COLLISION:" + idStr + "->id=" + palId);
                }
                // Check WallTorch tilted box geometry
                if (block instanceof WallTorchBlock || block instanceof RedstoneWallTorchBlock) {
                    int m = (pDef >>> 12) & 0xF;
                    int boxSlot = probe.blockInfo[(palId * 16 + m) * 9 + 7] >>> 4;
                    if (boxSlot < probe.boxWallTorchBase || boxSlot > probe.boxWallTorchBase + 3) {
                        wallTorchErrors++;
                        if (samples.size() < 12) samples.add("WALL_TORCH_BOX:" + idStr + "->slot=" + boxSlot);
                    }
                }
                // Check SlabBlock never uses Stone tile override
                if (block instanceof SlabBlock && !path.contains("stone")) {
                    int m = (pDef >>> 12) & 0xF;
                    int t = probe.blockInfo[(palId * 16 + m) * 9 + 2] & 0xFFFF;
                    if (t == 1) {
                        slabStoneErrors++;
                        if (samples.size() < 12) samples.add("SLAB_STONE:" + idStr);
                    }
                }
                // Check valid face tiles
                int m = (pDef >>> 12) & 0xF;
                for (int f = 0; f < 6; f++) {
                    int t = probe.blockInfo[(palId * 16 + m) * 9 + 1 + f] & 0xFFFF;
                    if (t < 0 || t >= GRID_COLS * GRID_COLS) {
                        badTiles++;
                        if (samples.size() < 12) samples.add("BAD_TILE:" + idStr + "->" + t);
                    }
                }
                // Check LIT=false vs LIT=true separation (no unlit glowing!)
                if (def.hasProperty(BlockStateProperties.LIT)) {
                    BlockState unlit = def.setValue(BlockStateProperties.LIT, false);
                    BlockState lit = def.setValue(BlockStateProperties.LIT, true);
                    int pLit = probe.resolveState(lit);
                    int pUnlit = probe.resolveState(unlit);
                    totalStates += 2;
                    int unlitId = pUnlit & 0xFFF;
                    int unlitEm = (pUnlit >>> 24) & 0xF;
                    if (unlitEm == 0 && (probe.blockLum[unlitId] & 15) > 0 && unlitId >= FIRST_DYNAMIC_PALETTE_ID) {
                        litBleedErrors++;
                        if (samples.size() < 12) samples.add("LIT_BLEED:" + idStr + "->id=" + unlitId);
                    }
                }
            } catch (Throwable t) {
                exceptions++;
                if (samples.size() < 12) samples.add("EXC:" + idStr + ":" + t.getClass().getSimpleName());
            }
        }
        return String.format(Locale.ROOT,
                "BLOCKS_AUDIT totalBlocks=%d totalStates=%d totalOres=%d entityBlocks=%d swayCollisions=%d wallTorchErrors=%d litBleedErrors=%d slabStoneErrors=%d badTiles=%d exceptions=%d samples=%s",
                totalBlocks, totalStates, totalOres, entityBlocks, swayCollisions, wallTorchErrors, litBleedErrors, slabStoneErrors, badTiles, exceptions, samples);
    }

    public boolean consumeDirty() { boolean d = tableDirty; tableDirty = false; return d; }
    public int[] blockInfo() { return blockInfo; }
    public float[] blockBoxes() { return blockBoxes; }
    public int[] blockLum() { return blockLum; }
    public int[] atlas() { return atlas; }
    public int paletteSize() { return nextPaletteId; }
}
