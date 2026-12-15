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
    public static final int ID_GLOWSTONE = 89;
    public static final int GRASS_SIDE_OVERLAY_TILE = 38;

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
    private final Map<Block, Map<BlockState, Integer>> blockStateToMeta = new HashMap<>(512);
    private final Map<ResourceLocation, Integer> spriteTileCache = new HashMap<>(1024);

    private final int[] blockInfo = new int[(MAX_PALETTE_IDS + 1) * 16 * 9];
    private final int[] blockLum = new int[MAX_PALETTE_IDS + 1];
    private static final int MAX_BOX_SLOTS = 4096;
    private final float[] blockBoxes = new float[MAX_BOX_SLOTS * 20];
    private int nextBoxSlot = 1;
    private final int[] atlas = new int[ATLAS_W * ATLAS_H];
    private final List<Integer> pendingTiles = new ArrayList<>(256);

    private int nextPaletteId = 100;
    private int nextTile = 100;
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
        registerFixed(Blocks.WATER, ID_WATER, 9, 9, 9, SHAPE_LIQUID, FLAG_TRANSLUCENT, TINT_NONE, 0, 0xAA2F6EE5, 0xAA2458BF, 0);
        registerFixed(Blocks.LAVA, ID_LAVA, 11, 11, 11, SHAPE_LIQUID, 0, TINT_NONE, 0, 0xFFFF5E14, 0xFFE63900, 15);
        registerFixed(Blocks.OAK_LEAVES, ID_LEAVES, 18, 18, 18, SHAPE_CUBE, FLAG_CUTOUT, TINT_FOLIAGE, 0x3F, 0xFF3E8E2E, 0xFF2E6B20, 0);
        paintTileFallback(19, 0xFF3E8E2E, 0xFF2E6B20, false);
        registerFixed(Blocks.GLASS, ID_GLASS, 20, 20, 20, SHAPE_CUBE, FLAG_CUTOUT, TINT_NONE, 0, 0x66D8F3FF, 0x22FFFFFF, 0);
        registerFixed(Blocks.TORCH, ID_TORCH, 50, 50, 50, SHAPE_BOX, FLAG_CUTOUT | FLAG_BOX_UV, TINT_NONE, 0, 0xFFFFD866, 0xFF8C6239, 14);
        registerFixed(Blocks.GLOWSTONE, ID_GLOWSTONE, 89, 89, 89, SHAPE_CUBE, 0, TINT_NONE, 0, 0xFFFFE57F, 0xFFFFC145, 15);

        int liquidBoxBase = allocBox(0f, 0f, 0f, 1f, 0.875f, 1f, 0);
        for (int m = 0; m < 16; m++) {
            setBoxRef(ID_WATER, m, liquidBoxBase, 1);
            setBoxRef(ID_LAVA, m, liquidBoxBase, 1);
        }

        // Shared reusable box templates (tileOverride = 0 so every block uses its OWN real face tiles!)
        allocBox(0f, 0f, 0f, 1f, 0.5f, 1f, 0);                           // box 2: bottom slab
        allocBox(0f, 0.5f, 0f, 1f, 1f, 1f, 0);                           // box 3: top slab
        int torchBox = allocBox(0.4375f, 0f, 0.4375f, 0.5625f, 0.625f, 0.5625f, 0); // box 4: standing torch
        for (int m = 0; m < 16; m++) setBoxRef(ID_TORCH, m, torchBox, 1);
        allocBox(0.3125f, 0f, 0.3125f, 0.6875f, 1f, 0.6875f, 0);         // box 5: post/pipe fallback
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
        refreshRealSprite(Blocks.OAK_LEAVES.defaultBlockState(), Direction.UP, 18, 0xFFFFFF, false);
        refreshRealSpriteOpaque(Blocks.OAK_LEAVES.defaultBlockState(), Direction.UP, 19);
        refreshNamedBlockSprite("minecraft:block/grass_block_side_overlay", GRASS_SIDE_OVERLAY_TILE);
        refreshRealSprite(Blocks.GLASS.defaultBlockState(), Direction.NORTH, 20, 0xFFFFFF, false);
        refreshNamedBlockSprite("minecraft:block/torch", 50);
        refreshRealSprite(Blocks.GLOWSTONE.defaultBlockState(), Direction.NORTH, 89, 0xFFFFFF, false);
        refreshRealSprite(Blocks.LAVA.defaultBlockState(), Direction.UP, 11, 0xFFFFFF, false);
        tableDirty = true;
    }

    public synchronized void invalidateForReload() {
        Arrays.fill(stateCache, -1);
        blockToPalette.clear();
        blockStateToMeta.clear();
        spriteTileCache.clear();
        pendingTiles.clear();
        nextPaletteId = 100;
        nextTile = 100;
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
        int emission = st.getLightEmission() & 0x0F;
        int mat = classifyMaterialFlags(st);
        int meta4 = 0;

        Integer existing = blockToPalette.get(block);
        int id;
        if (existing != null) {
            id = existing;
            if (emission > blockLum[id]) {
                blockLum[id] = emission;
                tableDirty = true;
            }
            if (isMultiStateShapeBlock(st, block)) {
                meta4 = allocateStateMeta(id, st, block, emission, mat);
            }
        } else {
            id = allocateBlock(st, block, emission, mat);
            if (isMultiStateShapeBlock(st, block)) {
                Map<BlockState, Integer> m = blockStateToMeta.computeIfAbsent(block, k -> new HashMap<>(8));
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
                || block instanceof HopperBlock || block instanceof BedBlock) {
            return true;
        }
        if (st.hasProperty(BlockStateProperties.HORIZONTAL_FACING)
                || st.hasProperty(BlockStateProperties.FACING)
                || st.hasProperty(BlockStateProperties.AXIS)
                || st.hasProperty(BlockStateProperties.OPEN)
                || st.hasProperty(BlockStateProperties.LIT)) {
            return true;
        }
        String p = BuiltInRegistries.BLOCK.getKey(block).getPath();
        if (p.contains("pipe") || p.contains("cable") || p.contains("tube")
                || p.contains("conduit") || p.contains("transporter") || p.contains("duct")) {
            return true;
        }
        return st.getFluidState().is(FluidTags.WATER);
    }

    private int allocateStateMeta(int id, BlockState st, Block block, int emission, int mat) {
        Map<BlockState, Integer> map = blockStateToMeta.computeIfAbsent(block, k -> new HashMap<>(8));
        Integer existingMeta = map.get(st);
        if (existingMeta != null) return existingMeta;
        if (map.size() >= 16) return 0;
        int m = map.size();
        map.put(st, m);
        populateStateSlot(id, m, false, st, block, emission, mat);
        return m;
    }

    private int allocateBlock(BlockState st, Block block, int emission, int mat) {
        if (nextPaletteId >= MAX_PALETTE_IDS || nextTile + 8 >= GRID_COLS * GRID_COLS) return ID_STONE;
        int id = nextPaletteId++;
        blockToPalette.put(block, id);
        blockLum[id] = emission;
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
        } else if (block instanceof TorchBlock || path.contains("lantern") || path.contains("candle")) {
            shape = SHAPE_BOX;
            flags = FLAG_CUTOUT | FLAG_BOX_UV;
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

        // Extract REAL 16x16 textures for ALL 6 faces (with dedicated chest/ender-chest/shulker extraction!)
        int[] faceTiles = extractSixFaceTiles(st, block, ns, path, emission, mat, shape, flags);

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
            int[] exact = allocVoxelShapeBoxes(st);
            int fallback = (block instanceof TorchBlock || path.contains("lantern") || path.contains("candle")) ? 4 : 5;
            int slot = exact != null ? exact[0] : fallback;
            int cnt = exact != null ? exact[1] : 1;
            if (fillAllMeta) {
                for (int m = 0; m < 16; m++) setBoxRef(id, m, slot, cnt);
            } else {
                setBoxRef(id, meta, slot, cnt);
            }
        }
        tableDirty = true;
    }

    /** Extracts exact 6-face tiles (DOWN, UP, NORTH, SOUTH, WEST, EAST), including Chest/EnderChest/Shulker entity sheets! */
    private int[] extractSixFaceTiles(BlockState st, Block block, String ns, String path, int emission, int mat, int shape, int flags) {
        if (block instanceof ChestBlock || block instanceof EnderChestBlock || block instanceof ShulkerBoxBlock) {
            int[] special = extractEntityBlockTiles(st, block, path);
            if (special != null) return special;
        }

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
            paintTileFallback(fallbackTile, cA, darkenArgb(cA, 0.84f), (flags & FLAG_CUTOUT) != 0 && shape == SHAPE_CUBE);
            pendingTiles.add(fallbackTile);
        }
        for (int f = 0; f < 6; f++) {
            if (out[f] < 0) out[f] = fallbackTile;
        }
        return out;
    }

    /**
     * Extracts real Chest / Trapped Chest / Ender Chest / Shulker Box face tiles directly from Minecraft's
     * 64x64 entity texture sheets so chests show their wood frame, dark lid seam, and front metallic latch!
     */
    private int[] extractEntityBlockTiles(BlockState st, Block block, String path) {
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.getResourceManager() == null) return null;
            String texPath;
            boolean isShulker = block instanceof ShulkerBoxBlock;
            if (block instanceof EnderChestBlock) texPath = "textures/entity/chest/ender.png";
            else if (path.contains("trapped")) texPath = "textures/entity/chest/trapped.png";
            else if (isShulker) texPath = "textures/entity/shulker/shulker.png";
            else texPath = "textures/entity/chest/normal.png";

            ResourceLocation rl = ResourceLocation.withDefaultNamespace(texPath);
            var opt = mc.getResourceManager().getResource(rl);
            if (opt.isEmpty()) return null;

            int topTile, sideTile, frontTile;
            try (InputStream in = opt.get().open(); NativeImage img = NativeImage.read(in)) {
                int w = img.getWidth(), h = img.getHeight();
                if (w < 64 || h < 64) return null;
                topTile = nextTile++;
                sideTile = nextTile++;
                frontTile = nextTile++;
                if (isShulker) {
                    blitSubRectToTile(img, 16, 0, 16, 16, topTile);
                    blitSubRectToTile(img, 0, 16, 16, 16, sideTile);
                    blitSubRectToTile(img, 16, 16, 16, 16, frontTile);
                } else {
                    // Vanilla 64x64 chest sheet: top lid (14,0,14x14), side lid (0,14,14x5)+base (0,33,14x10), front lid (42,14,14x5)+base (42,33,14x10)+latch (1,1,2x4)
                    blitSubRectToTile(img, 14, 0, 14, 14, topTile);
                    blitChestSideToTile(img, 0, sideTile, false);
                    blitChestSideToTile(img, 42, frontTile, true);
                }
            }

            Direction facing = st.hasProperty(BlockStateProperties.HORIZONTAL_FACING)
                    ? st.getValue(BlockStateProperties.HORIZONTAL_FACING)
                    : (st.hasProperty(BlockStateProperties.FACING) ? st.getValue(BlockStateProperties.FACING) : Direction.NORTH);
            int[] out = {topTile, topTile, sideTile, sideTile, sideTile, sideTile};
            int faceIdx = switch (facing) {
                case DOWN -> 0;
                case UP -> 1;
                case NORTH -> 2;
                case SOUTH -> 3;
                case WEST -> 4;
                case EAST -> 5;
            };
            out[faceIdx] = frontTile;
            return out;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private void blitSubRectToTile(NativeImage img, int sx0, int sy0, int sw, int sh, int tile) {
        int tx = (tile & (GRID_COLS - 1)) * TILE_PX;
        int ty = (tile >> GRID_SHIFT) * TILE_PX;
        for (int y = 0; y < TILE_PX; y++) {
            int sy = Math.min(img.getHeight() - 1, sy0 + (y * sh) / TILE_PX);
            for (int x = 0; x < TILE_PX; x++) {
                int sx = Math.min(img.getWidth() - 1, sx0 + (x * sw) / TILE_PX);
                int abgr = img.getPixelRGBA(sx, sy);
                atlas[(ty + y) * ATLAS_W + (tx + x)] = 0xFF000000 | ((abgr & 0xFF) << 16) | (abgr & 0xFF00) | ((abgr >>> 16) & 0xFF);
            }
        }
        pendingTiles.add(tile);
    }

    private void blitChestSideToTile(NativeImage img, int sx0, int tile, boolean drawLatch) {
        int tx = (tile & (GRID_COLS - 1)) * TILE_PX;
        int ty = (tile >> GRID_SHIFT) * TILE_PX;
        for (int y = 0; y < TILE_PX; y++) {
            // Top 5 rows = lid (y 14..19), bottom 11 rows = base (y 33..43)
            int sy = y < 5 ? (14 + y) : (33 + Math.min(9, ((y - 5) * 10) / 11));
            for (int x = 0; x < TILE_PX; x++) {
                int sx = Math.min(img.getWidth() - 1, sx0 + (x * 14) / TILE_PX);
                int abgr = img.getPixelRGBA(sx, sy);
                int argb = 0xFF000000 | ((abgr & 0xFF) << 16) | (abgr & 0xFF00) | ((abgr >>> 16) & 0xFF);
                if (y == 5) argb = darkenArgb(argb, 0.45f); // crisp dark lid seam
                atlas[(ty + y) * ATLAS_W + (tx + x)] = argb;
            }
        }
        if (drawLatch) {
            // Metallic latch centered on front face (x=7..8, y=4..7) sampled from chest sheet (1,1)
            int abgr = img.getPixelRGBA(1, 1);
            int latch = 0xFF000000 | ((abgr & 0xFF) << 16) | (abgr & 0xFF00) | ((abgr >>> 16) & 0xFF);
            int latchDark = darkenArgb(latch, 0.72f);
            for (int y = 4; y <= 7; y++) {
                for (int x = 7; x <= 8; x++) {
                    atlas[(ty + y) * ATLAS_W + (tx + x)] = (y == 7) ? latchDark : latch;
                }
            }
        }
        pendingTiles.add(tile);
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

    private void refreshNamedBlockSprite(String spriteLoc, int tile) {
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc == null) return;
            var atlasTex = mc.getTextureAtlas(net.minecraft.world.inventory.InventoryMenu.BLOCK_ATLAS);
            TextureAtlasSprite sp = atlasTex.apply(ResourceLocation.parse(spriteLoc));
            if (sp != null && sp.contents() != null && !"missingno".equals(sp.contents().name().getPath())) {
                writeSpriteToTile(sp, tile, 0xFFFFFF, false);
            }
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
            int sw = Math.max(1, sc.width());
            int sh = Math.max(1, sc.height());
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

    public boolean consumeDirty() { boolean d = tableDirty; tableDirty = false; return d; }
    public int[] blockInfo() { return blockInfo; }
    public float[] blockBoxes() { return blockBoxes; }
    public int[] blockLum() { return blockLum; }
    public int[] atlas() { return atlas; }
    public int paletteSize() { return nextPaletteId; }
}
