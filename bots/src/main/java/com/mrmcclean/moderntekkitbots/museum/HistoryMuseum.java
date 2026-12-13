package com.mrmcclean.moderntekkitbots.museum;

import com.mrmcclean.moderntekkitbots.packoptions.PackGoals;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.StandingSignBlock;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.entity.SignText;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;

/**
 * 6-Era Minecraft History Museum builder (`/museum build`) ported directly from `tekkitsmp-pt/tools/museum/museum.py`.
 * Stamps the exact 24x19 History Museum plot (house, red wool stepped roof, brick chimney, workbench/furnace/chest,
 * sand-rimmed pond, fenced flower garden & saplings, gravel path) PLUS 6 era pedestals with signs:
 *  1. Classic 0.30 (Gold Block)
 *  2. Indev 20100223 (Diamond Block)
 *  3. Alpha 1.1.2 (Jukebox)
 *  4. Beta 1.7.3 (Lapis Block)
 *  5. Tekkit 1.12.2 (AE2 Fluix Block or Iron Block)
 *  6. Modern Tekkit 1.21.1 (Create Brass / Mekanism Osmium / Netherite Block)
 */
public final class HistoryMuseum {
    private static final int W = 24;
    private static final int L = 19;

    private HistoryMuseum() {}

    public static String buildNear(ServerPlayer player) {
        ServerLevel level = player.serverLevel();
        BlockPos bestOrigin = findFlattestPlot(level, player.blockPosition());
        stampMuseum(level, bestOrigin);
        PackGoals.markDone(player, "museum_visit");
        return "Built the 6-Era History Museum at " + bestOrigin.toShortString()
                + " (Classic 0.30 -> Indev -> Alpha 1.1.2 -> Beta 1.7.3 -> Tekkit 1.12.2 -> ATM10 1.21.1)!";
    }

    private static BlockPos findFlattestPlot(ServerLevel level, BlockPos center) {
        int bestScore = Integer.MAX_VALUE;
        BlockPos best = center.offset(4, 0, 4);
        int bestY = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, best.getX(), best.getZ()) - 1;

        for (int ox = -32; ox <= 32; ox += 8) {
            for (int oz = -32; oz <= 32; oz += 8) {
                int bx = center.getX() + ox;
                int bz = center.getZ() + oz;
                int minY = Integer.MAX_VALUE, maxY = Integer.MIN_VALUE, waterPen = 0;
                for (int dx = 0; dx < W; dx += 4) {
                    for (int dz = 0; dz < L; dz += 4) {
                        int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, bx + dx, bz + dz) - 1;
                        minY = Math.min(minY, y);
                        maxY = Math.max(maxY, y);
                        if (level.getBlockState(new BlockPos(bx + dx, y, bz + dz)).is(Blocks.WATER)) {
                            waterPen += 12;
                        }
                    }
                }
                int score = (maxY - minY) * 10 + waterPen + (Math.abs(ox) + Math.abs(oz)) / 4;
                if (score < bestScore) {
                    bestScore = score;
                    bestY = (minY + maxY) / 2;
                    best = new BlockPos(bx, bestY, bz);
                }
            }
        }
        return new BlockPos(best.getX(), Math.max(level.getMinBuildHeight() + 8, bestY), best.getZ());
    }

    private static void stampMuseum(ServerLevel level, BlockPos origin) {
        // 1. Level ground & clear airspace
        for (int x = 0; x < W; x++) {
            for (int z = 0; z < L; z++) {
                for (int dy = -2; dy <= 0; dy++) {
                    Block blk = dy == 0 ? Blocks.GRASS_BLOCK : Blocks.DIRT;
                    level.setBlock(origin.offset(x, dy, z), blk.defaultBlockState(), 3);
                }
                for (int dy = 1; dy <= 11; dy++) {
                    level.setBlock(origin.offset(x, dy, z), Blocks.AIR.defaultBlockState(), 3);
                }
            }
        }

        // 2. Classic Museum House (x 2..10, z 2..8)
        for (int x = 2; x <= 10; x++) {
            for (int z = 2; z <= 8; z++) {
                put(level, origin, x, 0, z, Blocks.COBBLESTONE);
                boolean edge = x == 2 || x == 10 || z == 2 || z == 8;
                for (int y = 1; y <= 4; y++) {
                    if (!edge) put(level, origin, x, y, z, Blocks.AIR);
                    else if ((x == 2 || x == 10) && (z == 2 || z == 8)) put(level, origin, x, y, z, Blocks.OAK_LOG);
                    else if ((y == 2 || y == 3) && (x == 4 || x == 5 || x == 7 || x == 8 || z == 4 || z == 6)) put(level, origin, x, y, z, Blocks.GLASS);
                    else put(level, origin, x, y, z, Blocks.OAK_PLANKS);
                }
            }
        }
        put(level, origin, 6, 1, 8, Blocks.AIR);
        put(level, origin, 6, 2, 8, Blocks.AIR);
        // Red wool stepped roof
        for (int i = 0; i < 4; i++) {
            for (int x = 1 + i; x <= 11 - i; x++) {
                for (int z = 1 + i; z <= 9 - i; z++) {
                    put(level, origin, x, 5 + i, z, Blocks.RED_WOOL);
                }
            }
        }
        // Brick chimney + interior workbench, furnace, chest, torches
        for (int y = 5; y <= 9; y++) put(level, origin, 9, y, 3, Blocks.BRICKS);
        put(level, origin, 3, 1, 3, Blocks.CRAFTING_TABLE);
        put(level, origin, 4, 1, 3, Blocks.FURNACE);
        put(level, origin, 9, 1, 7, Blocks.CHEST);
        put(level, origin, 3, 1, 7, Blocks.TORCH);
        put(level, origin, 9, 1, 3, Blocks.TORCH);

        // 3. Sand-rimmed pond (x 13..21, z 1..8)
        for (int x = 13; x <= 21; x++) {
            for (int z = 1; z <= 8; z++) {
                boolean rim = x == 13 || x == 21 || z == 1 || z == 8;
                put(level, origin, x, 0, z, rim ? Blocks.SAND : Blocks.WATER);
                if (!rim) {
                    put(level, origin, x, -1, z, Blocks.WATER);
                    put(level, origin, x, -2, z, Blocks.SAND);
                }
            }
        }

        // 4. Fenced flower garden & saplings (x 12..22, z 9..13)
        for (int x = 13; x <= 21; x++) {
            put(level, origin, x, 1, 10, (x % 2 == 1) ? Blocks.DANDELION : Blocks.POPPY);
            put(level, origin, x, 1, 11, (x % 2 == 1) ? Blocks.POPPY : Blocks.DANDELION);
        }
        for (int x : new int[]{13, 16, 19}) put(level, origin, x, 1, 12, Blocks.OAK_SAPLING);
        for (int x = 12; x <= 22; x++) {
            put(level, origin, x, 1, 9, Blocks.OAK_FENCE);
            put(level, origin, x, 1, 13, Blocks.OAK_FENCE);
        }
        for (int z = 9; z <= 13; z++) {
            put(level, origin, 12, 1, z, Blocks.OAK_FENCE);
            put(level, origin, 22, 1, z, Blocks.OAK_FENCE);
        }
        // Gravel entry walkway
        for (int x = 2; x <= 21; x++) put(level, origin, x, 0, 15, Blocks.GRAVEL);
        for (int z = 9; z <= 15; z++) put(level, origin, 6, 0, z, Blocks.GRAVEL);

        // 5. Title sign + 6 Era Pedestals (Classic 0.30 through Modern Tekkit 1.21.1!)
        placeSign(level, origin.offset(6, 1, 17), new String[]{"HISTORY MUSEUM", "one house in", "six versions", "of Minecraft"});

        Block tekkitPedestal = resolveBlockOr("ae2:fluix_block", Blocks.IRON_BLOCK);
        Block modernPedestal = resolveBlockOr("allthemodium:allthemodium_block",
                resolveBlockOr("create:brass_block", resolveBlockOr("mekanism:block_osmium", Blocks.NETHERITE_BLOCK)));

        Object[][] eras = {
                {Blocks.GOLD_BLOCK, new String[]{"CLASSIC 0.30", "2009: 49 blocks", "one finite map", ""}},
                {Blocks.DIAMOND_BLOCK, new String[]{"INDEV 20100223", "2010: torches,", "chests, crafts,", "furnaces, farms"}},
                {Blocks.JUKEBOX, new String[]{"ALPHA 1.1.2", "2010: endless", "worlds, fences,", "redstone"}},
                {Blocks.LAPIS_BLOCK, new String[]{"BETA 1.7.3", "2011: pistons,", "lapis, beds,", "wool colours"}},
                {tekkitPedestal, new String[]{"TEKKIT 1.12.2", "2017 + mods:", "machines, AE2,", "space travel"}},
                {modernPedestal, new String[]{"ATM10 1.21.1", "2026: 500 mods,", "Rust FFM Bots", "+ Vulkan RT"}},
        };

        for (int i = 0; i < eras.length; i++) {
            int px = 3 + i * 3;
            put(level, origin, px, 1, 16, (Block) eras[i][0]);
            placeSign(level, origin.offset(px, 1, 17), (String[]) eras[i][1]);
        }
    }

    private static void put(ServerLevel level, BlockPos origin, int dx, int dy, int dz, Block block) {
        level.setBlock(origin.offset(dx, dy, dz), block.defaultBlockState(), 3);
    }

    private static Block resolveBlockOr(String id, Block fallback) {
        Block b = BuiltInRegistries.BLOCK.get(ResourceLocation.parse(id));
        return (b != Blocks.AIR) ? b : fallback;
    }

    private static void placeSign(ServerLevel level, BlockPos pos, String[] lines) {
        BlockState signState = Blocks.OAK_SIGN.defaultBlockState().setValue(StandingSignBlock.ROTATION, 0);
        level.setBlock(pos, signState, 3);
        if (level.getBlockEntity(pos) instanceof SignBlockEntity sbe) {
            SignText txt = sbe.getFrontText();
            for (int i = 0; i < Math.min(4, lines.length); i++) {
                txt = txt.setMessage(i, Component.literal(lines[i]));
            }
            sbe.setText(txt, true);
            sbe.setChanged();
        }
    }
}
