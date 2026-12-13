package com.mrmcclean.moderntekkitpt.capture;

import net.minecraft.client.Camera;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;

/**
 * Unified real-time 1.21.1 dynamic scene capturer for Path B Vulkan Hardware-RT (`VkLive.setMobs` + `lights[]`):
 *  - Articulated Mobs, Players, & AI Companion Bots (limbs with walk swing, head yaw/pitch, hurt flash)
 *  - Dropped Items (`ItemEntity`) & Projectiles (spinning, bobbing 3D boxes + emissive item light)
 *  - First-Person Held Item + Dynamic Held Light (torches/glowstone/lanterns/lava/modded emissives)
 *  - Modded Machines & BlockEntities (Create spinning gears, Mekanism/Powah/AE2 active cores, chests, furnaces)
 *
 * Uses zero-allocation reusable scratch buffers (safe for 60-240 FPS without GC pressure).
 */
public final class EntityAndItemCapture121 {
    public static final int MAX_BOXES = 2048;
    public static final int MAX_LIGHTS = 128;

    private final float[] boxes = new float[MAX_BOXES * 24];
    private final int[] boxEntity = new int[MAX_BOXES];
    private final float[] lights = new float[MAX_LIGHTS * 4];
    private int boxCount = 0;
    private int lightCount = 0;
    private float originBx = 0f, originBy = 0f, originBz = 0f;

    /** Sets the camera block origin (uCamBlock) so all added boxes are stored camera-block-relative as VkLive requires. */
    public void setCameraBlockOrigin(int bx, int by, int bz) {
        this.originBx = bx;
        this.originBy = by;
        this.originBz = bz;
    }

    public void captureAll(ClientLevel level, Camera camera, Player localPlayer, int yOrigin, float partialTick) {
        boxCount = 0;
        lightCount = 0;
        if (level == null || camera == null) return;

        Vec3 camPos = camera.getPosition();
        setCameraBlockOrigin((int) Math.floor(camPos.x), (int) Math.floor(camPos.y - yOrigin), (int) Math.floor(camPos.z));
        double timeSec = (level.getGameTime() + partialTick) / 20.0;

        // 1. Entities: Mobs, Players, AI Companions, Dropped Items, Projectiles
        int entIndex = 1;
        for (Entity e : level.entitiesForRendering()) {
            if (e == localPlayer && !camera.isDetached()) continue;
            if (e.distanceToSqr(camPos) > 96.0 * 96.0) continue;

            double ex = e.xo + (e.getX() - e.xo) * partialTick;
            double ey = (e.yo + (e.getY() - e.yo) * partialTick) - yOrigin;
            double ez = e.zo + (e.getZ() - e.zo) * partialTick;

            if (e instanceof LivingEntity living) {
                captureLiving(living, ex, ey, ez, partialTick, entIndex++);
            } else if (e instanceof ItemEntity itemEnt) {
                captureDroppedItem(itemEnt, ex, ey, ez, timeSec, entIndex++);
            } else if (e instanceof Projectile) {
                float r = 1.0f, g = 0.78f, b = 0.35f;
                addBox((float) ex, (float) ey + 0.15f, (float) ez, 0.12f, 0.12f, 0.12f,
                        (float) timeSec * 4f, r, g, b, -1f, entIndex++);
                if (e.isOnFire() || BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()).getPath().contains("fire")
                        || BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()).getPath().contains("spell")) {
                    addLight((float) ex, (float) ey + 0.2f, (float) ez, 13.0f);
                }
            } else {
                // Minecarts, boats, modded vehicles/contraptions
                AABB bb = e.getBoundingBox();
                float hx = (float) Math.max(0.15, (bb.maxX - bb.minX) * 0.5);
                float hy = (float) Math.max(0.15, (bb.maxY - bb.minY) * 0.5);
                float hz = (float) Math.max(0.15, (bb.maxZ - bb.minZ) * 0.5);
                addBox((float) ex, (float) ey + hy, (float) ez, hx, hy, hz,
                        (float) Math.toRadians(e.getYRot()), 0.58f, 0.45f, 0.34f, -1f, entIndex++);
            }
        }

        // 2. First-person Held Item + Dynamic Held Light
        if (localPlayer != null) {
            ItemStack main = localPlayer.getMainHandItem();
            ItemStack off = localPlayer.getOffhandItem();
            int heldLum = Math.max(itemEmission(main), itemEmission(off));
            if (heldLum > 0) {
                addLight((float) camPos.x, (float) (camPos.y - yOrigin), (float) camPos.z, heldLum);
            }
            if (!camera.isDetached() && !main.isEmpty()) {
                Vector3f look = camera.getLookVector();
                Vector3f left = camera.getLeftVector();
                Vector3f up = camera.getUpVector();
                float hx = (float) camPos.x + look.x * 0.58f - left.x * 0.28f - up.x * 0.22f;
                float hy = (float) (camPos.y - yOrigin) + look.y * 0.58f - left.y * 0.28f - up.y * 0.22f;
                float hz = (float) camPos.z + look.z * 0.58f - left.z * 0.28f - up.z * 0.22f;
                int rgb = itemColorRgb(main);
                addBox(hx, hy, hz, 0.08f, 0.14f, 0.08f, (float) Math.toRadians(camera.getYRot()),
                        ((rgb >> 16) & 255) / 255f, ((rgb >> 8) & 255) / 255f, (rgb & 255) / 255f, -1f, 0);
            }
        }

        // 3. Modded Machines & Active BlockEntities around camera (Create, Mekanism, AE2, Powah, Furnaces, Chests)
        captureMachines(level, camPos, yOrigin, timeSec);
    }

    private void captureLiving(LivingEntity mob, double x, double y, double z, float partialTick, int entId) {
        float scale = mob.isBaby() ? 0.55f : 1.0f;
        float bodyYaw = (float) Math.toRadians(mob.yBodyRotO + (mob.yBodyRot - mob.yBodyRotO) * partialTick);
        float swing = (float) Math.sin(mob.walkAnimation.position(partialTick) * 0.6662f) * mob.walkAnimation.speed(partialTick) * 0.45f;

        String path = BuiltInRegistries.ENTITY_TYPE.getKey(mob.getType()).getPath();
        boolean humanoid = mob instanceof Player || path.contains("zombie") || path.contains("skeleton")
                || path.contains("villager") || path.contains("piglin") || path.contains("pillager")
                || path.contains("enderman") || path.contains("witch") || path.contains("bot");

        float r, g, b;
        if (mob instanceof Player) { r = 0.25f; g = 0.55f; b = 0.88f; }
        else if (path.contains("creeper")) { r = 0.24f; g = 0.72f; b = 0.24f; }
        else if (path.contains("zombie")) { r = 0.28f; g = 0.52f; b = 0.26f; }
        else if (path.contains("skeleton")) { r = 0.82f; g = 0.82f; b = 0.78f; }
        else if (path.contains("pig")) { r = 0.94f; g = 0.64f; b = 0.68f; }
        else if (path.contains("cow")) { r = 0.42f; g = 0.30f; b = 0.22f; }
        else if (path.contains("sheep")) { r = 0.93f; g = 0.93f; b = 0.90f; }
        else if (mob instanceof Enemy) { r = 0.68f; g = 0.20f; b = 0.22f; }
        else { r = 0.72f; g = 0.62f; b = 0.48f; }

        if (humanoid) {
            // Legs
            addBox((float) x - 0.12f * scale, (float) y + 0.37f * scale, (float) z + swing * 0.2f,
                    0.11f * scale, 0.37f * scale, 0.11f * scale, bodyYaw, r * 0.65f, g * 0.65f, b * 0.85f, -1f, entId);
            addBox((float) x + 0.12f * scale, (float) y + 0.37f * scale, (float) z - swing * 0.2f,
                    0.11f * scale, 0.37f * scale, 0.11f * scale, bodyYaw, r * 0.65f, g * 0.65f, b * 0.85f, -1f, entId);
            // Torso
            addBox((float) x, (float) y + 1.08f * scale, (float) z,
                    0.24f * scale, 0.36f * scale, 0.13f * scale, bodyYaw, r, g, b, -1f, entId);
            // Arms
            addBox((float) x - 0.34f * scale, (float) y + 1.06f * scale, (float) z - swing * 0.22f,
                    0.10f * scale, 0.34f * scale, 0.10f * scale, bodyYaw, r * 0.9f, g * 0.9f, b * 0.9f, -1f, entId);
            addBox((float) x + 0.34f * scale, (float) y + 1.06f * scale, (float) z + swing * 0.22f,
                    0.10f * scale, 0.34f * scale, 0.10f * scale, bodyYaw, r * 0.9f, g * 0.9f, b * 0.9f, -1f, entId);
            // Head
            float headR = mob instanceof Player ? 0.88f : r * 1.08f;
            float headG = mob instanceof Player ? 0.72f : g * 1.08f;
            float headB = mob instanceof Player ? 0.58f : b * 1.08f;
            addBox((float) x, (float) y + 1.66f * scale, (float) z,
                    0.23f * scale, 0.23f * scale, 0.23f * scale,
                    (float) Math.toRadians(mob.yHeadRot), headR, headG, headB, -1f, entId);
        } else {
            // Quadruped / modded creature articulated body + head
            AABB bb = mob.getBoundingBox();
            float hx = (float) Math.max(0.18, (bb.maxX - bb.minX) * 0.44);
            float hy = (float) Math.max(0.18, (bb.maxY - bb.minY) * 0.42);
            float hz = (float) Math.max(0.18, (bb.maxZ - bb.minZ) * 0.48);
            addBox((float) x, (float) y + hy * 1.15f, (float) z, hx, hy * 0.75f, hz, bodyYaw, r, g, b, -1f, entId);
            float fwdX = (float) -Math.sin(bodyYaw) * (hz * 0.85f);
            float fwdZ = (float) Math.cos(bodyYaw) * (hz * 0.85f);
            addBox((float) x + fwdX, (float) y + hy * 1.55f, (float) z + fwdZ,
                    hx * 0.65f, hy * 0.55f, hx * 0.65f, bodyYaw, r * 1.08f, g * 1.08f, b * 1.08f, -1f, entId);
        }

        // Hurt red flash overlay (MobMesher layer = -2)
        if (mob.hurtTime > 0) {
            addBox((float) x, (float) y + 1.08f * scale, (float) z,
                    0.24f * scale, 0.36f * scale, 0.13f * scale, bodyYaw, 1.0f, 0.15f, 0.15f, -2f, entId);
        }

        // Emissive mobs (Blazes, Magma Cubes, Glow Squids, On-Fire mobs, Players holding torches)
        if (mob.isOnFire() || path.contains("blaze") || path.contains("magma") || path.contains("glow")) {
            addLight((float) x, (float) y + 1.0f, (float) z, 14.0f);
        } else if (mob instanceof Player p) {
            int lum = Math.max(itemEmission(p.getMainHandItem()), itemEmission(p.getOffhandItem()));
            if (lum > 0) addLight((float) x, (float) y + 1.2f, (float) z, lum);
        }
    }

    private void captureDroppedItem(ItemEntity itemEnt, double x, double y, double z, double timeSec, int entId) {
        ItemStack stack = itemEnt.getItem();
        int rgb = itemColorRgb(stack);
        float bob = (float) Math.sin(timeSec * 3.0 + itemEnt.getId()) * 0.08f;
        float spin = (float) (timeSec * 1.8 + itemEnt.getId());
        addBox((float) x, (float) y + 0.25f + bob, (float) z, 0.14f, 0.14f, 0.14f, spin,
                ((rgb >> 16) & 255) / 255f, ((rgb >> 8) & 255) / 255f, (rgb & 255) / 255f, -1f, entId);
        int lum = itemEmission(stack);
        if (lum > 0) {
            addLight((float) x, (float) y + 0.25f + bob, (float) z, lum);
        }
    }

    private void captureMachines(ClientLevel level, Vec3 camPos, int yOrigin, double timeSec) {
        int ccx = ((int) Math.floor(camPos.x)) >> 4;
        int ccz = ((int) Math.floor(camPos.z)) >> 4;
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                LevelChunk chunk = (LevelChunk) level.getChunk(ccx + dx, ccz + dz, ChunkStatus.FULL, false);
                if (chunk == null) continue;
                for (BlockEntity be : chunk.getBlockEntities().values()) {
                    BlockPos bp = be.getBlockPos();
                    if (bp.distToCenterSqr(camPos.x, camPos.y, camPos.z) > 48.0 * 48.0) continue;
                    BlockState st = be.getBlockState();
                    String id = BuiltInRegistries.BLOCK.getKey(st.getBlock()).toString();
                    float mx = bp.getX() + 0.5f;
                    float my = (bp.getY() - yOrigin) + 0.5f;
                    float mz = bp.getZ() + 0.5f;

                    int lum = st.getLightEmission();
                    if (lum > 0) {
                        addLight(mx, my, mz, lum);
                    }

                    // Animated / glowing machine cores so Create, Mekanism, AE2, Powah, & chests read vividly in RT
                    if (id.startsWith("create:") && (id.contains("cog") || id.contains("wheel") || id.contains("shaft") || id.contains("mixer") || id.contains("press"))) {
                        addBox(mx, my, mz, 0.42f, 0.16f, 0.42f, (float) (timeSec * 2.4), 0.85f, 0.66f, 0.31f, -1f, 0);
                    } else if (id.startsWith("mekanism") || id.startsWith("powah:") || id.startsWith("ae2:") || id.startsWith("modern_industrialization:") || id.startsWith("industrialforegoing:")) {
                        float r = id.startsWith("powah:") ? 0.95f : (id.startsWith("ae2:") ? 0.52f : 0.28f);
                        float g = id.startsWith("powah:") ? 0.42f : (id.startsWith("ae2:") ? 0.38f : 0.88f);
                        float b = id.startsWith("powah:") ? 0.18f : (id.startsWith("ae2:") ? 1.0f : 0.82f);
                        addBox(mx, my, mz, 0.34f, 0.34f, 0.34f, 0f, r, g, b, -1f, 0);
                        if (lum == 0) addLight(mx, my + 0.35f, mz, 8.0f);
                    } else if (id.contains("chest") || id.contains("barrel")) {
                        addBox(mx, my - 0.04f, mz, 0.44f, 0.44f, 0.44f, 0f, 0.68f, 0.48f, 0.24f, -1f, 0);
                    } else if (id.contains("beacon")) {
                        addBox(mx, my, mz, 0.36f, 0.36f, 0.36f, (float) timeSec, 0.50f, 0.95f, 1.0f, -1f, 0);
                        addLight(mx, my + 0.5f, mz, 15.0f);
                    }
                }
            }
        }
    }

    /** Public helper also used by `VkLiveHarness` to build clean articulated mob/machine/item boxes (auto-shifted relative to uCamBlock). */
    public void addBox(float cx, float cy, float cz, float hx, float hy, float hz,
                       float yawRad, float r, float g, float b, float layer, int entId) {
        if (boxCount >= MAX_BOXES) return;
        int o = boxCount * 24;
        float cos = (float) Math.cos(yawRad);
        float sin = (float) Math.sin(yawRad);
        boxes[o] = cx - originBx; boxes[o + 1] = cy - originBy; boxes[o + 2] = cz - originBz; boxes[o + 3] = hx;
        // Inverse rotation rows around Y
        boxes[o + 4] = cos;  boxes[o + 5] = 0f;  boxes[o + 6] = sin;  boxes[o + 7] = hy;
        boxes[o + 8] = 0f;   boxes[o + 9] = 1f;  boxes[o + 10] = 0f;  boxes[o + 11] = hz;
        boxes[o + 12] = -sin; boxes[o + 13] = 0f; boxes[o + 14] = cos; boxes[o + 15] = 0.55f;
        boxes[o + 16] = r;   boxes[o + 17] = g;  boxes[o + 18] = b;   boxes[o + 19] = layer;
        boxes[o + 20] = 0f;  boxes[o + 21] = 0f; boxes[o + 22] = 1f;  boxes[o + 23] = (8) | (8 << 8) | (8 << 16);
        boxEntity[boxCount] = entId;
        boxCount++;
    }

    /** Adds a dynamic point light into `lights[]`. Note: `pt_light.glsl` indexes `blockLum[uint(L.w)]`, so pass a glowing block ID (e.g. 89=glowstone, 11=lava). */
    public void addLight(float x, float y, float z, float blockIdOrStrength) {
        if (lightCount >= MAX_LIGHTS) return;
        int o = lightCount * 4;
        lights[o] = x;
        lights[o + 1] = y;
        lights[o + 2] = z;
        // Map legacy 1..15 light strengths to canonical glowstone ID 89 so pt_light.glsl emits full radiance
        lights[o + 3] = (blockIdOrStrength > 0f && blockIdOrStrength <= 15.5f) ? BlockAtlas121.ID_GLOWSTONE : blockIdOrStrength;
        lightCount++;
    }

    public static int itemEmission(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return 0;
        if (stack.getItem() instanceof BlockItem bi) {
            int lum = bi.getBlock().defaultBlockState().getLightEmission();
            if (lum > 0) return lum;
        }
        if (stack.is(Items.LAVA_BUCKET) || stack.is(Items.BLAZE_ROD) || stack.is(Items.GLOWSTONE_DUST)) return 14;
        String p = BuiltInRegistries.ITEM.getKey(stack.getItem()).getPath();
        if (p.contains("torch") || p.contains("lantern") || p.contains("glow") || p.contains("nitro") || p.contains("blaze")) return 13;
        return 0;
    }

    private static int itemColorRgb(ItemStack stack) {
        if (stack.isEmpty()) return 0xCCCCCC;
        if (stack.getItem() instanceof BlockItem bi) {
            int col = bi.getBlock().defaultMapColor().col;
            if (col != 0) return col;
        }
        String p = BuiltInRegistries.ITEM.getKey(stack.getItem()).getPath();
        if (p.contains("diamond")) return 0x4EE6E6;
        if (p.contains("gold") || p.contains("brass") || p.contains("torch")) return 0xFFD24C;
        if (p.contains("emerald") || p.contains("uranium")) return 0x4CE66A;
        if (p.contains("redstone") || p.contains("nitro")) return 0xE63946;
        if (p.contains("iron") || p.contains("steel")) return 0xC8D0D8;
        if (p.contains("copper")) return 0xD97848;
        return 0xC0A880;
    }

    public float[] boxes() { return boxes; }
    public int[] boxEntity() { return boxEntity; }
    public int boxCount() { return boxCount; }
    public float[] lights() { return lights; }
    public int lightCount() { return lightCount; }
}
