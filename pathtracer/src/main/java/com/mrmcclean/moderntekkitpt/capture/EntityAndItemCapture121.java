package com.mrmcclean.moderntekkitpt.capture;

import com.mojang.blaze3d.platform.NativeImage;
import com.mrmcclean.moderntekkitpt.PtSettings121;
import com.mrmcclean.moderntekkitpt.vk.core.VkLive;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.AreaEffectCloud;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.Interaction;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Marker;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.monster.Spider;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.io.InputStream;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Real-time 1.21.1 dynamic scene capturer for Path B Vulkan Hardware-RT (`VkLive.setSkins` + `setMobs` + `lights[]`):
 *  - Real 64x64 RGBA Entity Skin Atlas extracted live from Minecraft & modded EntityRenderers (uSkins)
 *  - Real 64x64 RGBA Item Sprite Atlas extracted live from BakedModel sprites for spinning dropped items
 *  - Articulated UV-mapped Humanoids, Creepers, Quadrupeds, Spiders, & Modded Creatures
 *  - Strict filtering of invisible/marker/display/ghost entities (zero phantom white boxes!)
 *  - Dynamic Held Lights & Modded Machine Emissive Lights (without opaque proxy cubes covering real machine geometry)
 */
public final class EntityAndItemCapture121 {
    public static final int MAX_BOXES = 2048;
    public static final int MAX_LIGHTS = 128;
    public static final int MAX_SKIN_LAYERS = 192;

    private final float[] boxes = new float[MAX_BOXES * 24];
    private final int[] boxEntity = new int[MAX_BOXES];
    private final float[] lights = new float[MAX_LIGHTS * 4];
    private int boxCount = 0;
    private int lightCount = 0;
    private float originBx = 0f, originBy = 0f, originBz = 0f;

    // 64x64 ARGB skin & item sprite atlas uploaded to VkLive's uSkins sampler2DArray
    private final int[] skinPixels = new int[MAX_SKIN_LAYERS * 64 * 64];
    private final float[] skinVScale = new float[MAX_SKIN_LAYERS];
    private final Map<ResourceLocation, Integer> entitySkinMap = new HashMap<>(128);
    private final Map<Item, Integer> itemSkinMap = new HashMap<>(128);
    private static final int ENT_SKIP = 1, ENT_HUMANOID = 2, ENT_CREEPER = 4, ENT_SPIDER = 8,
            ENT_QUADRUPED = 16, ENT_SHEEP = 32, ENT_COW = 64, ENT_EMISSIVE = 128, ENT_PROJ_LIT = 256, ENT_VILLAGER = 512;
    private record EntityMeta(int flags, float r, float g, float b) {}
    private static final Map<EntityType<?>, EntityMeta> ENTITY_META_CACHE = new IdentityHashMap<>(256);
    private static final Map<Block, Integer> MACHINE_LIGHT_CACHE = new IdentityHashMap<>(256);
    private static final Map<Item, Integer> ITEM_EMISSION_CACHE = new IdentityHashMap<>(256);

    private static EntityMeta metaFor(EntityType<?> type) {
        EntityMeta m = ENTITY_META_CACHE.get(type);
        if (m != null) return m;
        String p = BuiltInRegistries.ENTITY_TYPE.getKey(type).getPath().toLowerCase(Locale.ROOT);
        int f = 0;
        if (p.contains("vengeance_spirit") || p.contains("dummy") || p.contains("seat") || p.contains("marker")) f |= ENT_SKIP;
        if (p.contains("player") || p.contains("zombie") || p.contains("skeleton") || p.contains("villager")
                || p.contains("piglin") || p.contains("pillager") || p.contains("enderman") || p.contains("witch")
                || p.contains("drowned") || p.contains("husk") || p.contains("stray") || p.contains("bot")) f |= ENT_HUMANOID;
        if (p.contains("villager") || p.contains("pillager") || p.contains("witch") || p.contains("evoker") || p.contains("vindicator")) f |= ENT_VILLAGER;
        if (p.contains("creeper")) f |= ENT_CREEPER;
        if (p.contains("spider")) f |= ENT_SPIDER;
        if (p.contains("sheep")) f |= ENT_QUADRUPED | ENT_SHEEP;
        else if (p.contains("cow")) f |= ENT_QUADRUPED | ENT_COW;
        else if (p.contains("pig") || p.contains("wolf") || p.contains("fox") || p.contains("horse") || p.contains("goat") || p.contains("deer")) f |= ENT_QUADRUPED;
        if (p.contains("blaze") || p.contains("magma") || p.contains("glow")) f |= ENT_EMISSIVE;
        if (p.contains("fire") || p.contains("spell") || p.contains("bolt")) f |= ENT_PROJ_LIT;
        float r = 0.72f, g = 0.62f, b = 0.48f;
        if (p.contains("creeper")) { r = 0.24f; g = 0.72f; b = 0.24f; }
        else if (p.contains("zombie")) { r = 0.28f; g = 0.52f; b = 0.26f; }
        else if (p.contains("skeleton")) { r = 0.82f; g = 0.82f; b = 0.78f; }
        else if (p.contains("pig")) { r = 0.94f; g = 0.64f; b = 0.68f; }
        else if (p.contains("cow")) { r = 0.42f; g = 0.30f; b = 0.22f; }
        else if (p.contains("sheep")) { r = 0.93f; g = 0.93f; b = 0.90f; }
        m = new EntityMeta(f, r, g, b);
        ENTITY_META_CACHE.put(type, m);
        return m;
    }

    private int skinCount = 0;
    private boolean skinsDirty = false;

    public void setCameraBlockOrigin(int bx, int by, int bz) {
        this.originBx = bx;
        this.originBy = by;
        this.originBz = bz;
    }

    public void invalidateSkins() {
        entitySkinMap.clear();
        itemSkinMap.clear();
        skinCount = 0;
        skinsDirty = false;
    }

    public void markSkinsNeedUpload() {
        if (skinCount > 0) skinsDirty = true;
    }

    /** Registers a custom 64x64 ARGB skin layer (also used by headless VkLiveHarness tests). */
    public int registerCustomSkin(int[] argb64x64, float vScale) {
        if (skinCount >= MAX_SKIN_LAYERS || argb64x64 == null || argb64x64.length < 4096) return -1;
        int layer = skinCount++;
        System.arraycopy(argb64x64, 0, skinPixels, layer * 4096, 4096);
        skinVScale[layer] = vScale;
        skinsDirty = true;
        return layer;
    }

    public void flushSkins(VkLive vk) {
        if (vk != null && skinsDirty && skinCount > 0) {
            vk.setSkins(skinPixels, skinCount);
            skinsDirty = false;
        }
    }

    public int skinLayerCount() { return skinCount; }

    public void captureAll(ClientLevel level, Camera camera, Player localPlayer, int yOrigin, float partialTick) {
        boxCount = 0;
        lightCount = 0;
        if (level == null || camera == null) return;

        Vec3 camPos = camera.getPosition();
        setCameraBlockOrigin((int) Math.floor(camPos.x), (int) Math.floor(camPos.y - yOrigin), (int) Math.floor(camPos.z));
        double timeSec = (level.getGameTime() + partialTick) / 20.0;

        PtSettings121 s = PtSettings121.INSTANCE;
        // 1. Entities: Mobs, Players, AI Companions, Textured Dropped Items, Projectiles
        int entIndex = 1;
        if (s.entityShadows) {
            for (Entity e : level.entitiesForRendering()) {
                if (e == localPlayer && !camera.isDetached()) continue;
                if (shouldSkipEntity(e)) continue;
                if (e.distanceToSqr(camPos) > 96.0 * 96.0) continue;

                double ex = e.xo + (e.getX() - e.xo) * partialTick;
                double ey = (e.yo + (e.getY() - e.yo) * partialTick) - yOrigin;
                double ez = e.zo + (e.getZ() - e.zo) * partialTick;

                if (e instanceof LivingEntity living) {
                    captureLiving(living, ex, ey, ez, partialTick, entIndex++);
                    if (s.heldLights == PtSettings121.HELD_EVERYONE && living instanceof Player other && other != localPlayer) {
                        int oLum = Math.max(itemEmission(other.getMainHandItem()), itemEmission(other.getOffhandItem()));
                        if (oLum > 0) addLight((float) ex, (float) ey + 1.2f, (float) ez, oLum);
                    }
                } else if (e instanceof ItemEntity itemEnt) {
                    captureDroppedItem(level, itemEnt, ex, ey, ez, timeSec, entIndex++);
                } else if (e instanceof ExperienceOrb) {
                    float bob = (float) Math.sin(timeSec * 4.0 + e.getId()) * 0.05f;
                    addBox((float) ex, (float) ey + 0.14f + bob, (float) ez, 0.07f, 0.07f, 0.07f,
                            (float) timeSec * 2f, 0.45f, 1.0f, 0.25f, -1f, entIndex++);
                } else if (e instanceof Projectile) {
                    float r = 0.85f, g = 0.72f, b = 0.48f;
                    addBox((float) ex, (float) ey + 0.12f, (float) ez, 0.08f, 0.08f, 0.24f,
                            (float) Math.toRadians(e.getYRot()), r, g, b, -1f, entIndex++);
                    if (e.isOnFire() || (metaFor(e.getType()).flags & ENT_PROJ_LIT) != 0) {
                        addLight((float) ex, (float) ey + 0.18f, (float) ez, 13.0f);
                    }
                } else {
                    AABB bb = e.getBoundingBox();
                    double bw = bb.maxX - bb.minX, bh = bb.maxY - bb.minY, bd = bb.maxZ - bb.minZ;
                    if (bw < 0.08 || bh < 0.08 || bd < 0.08 || bw > 8.0 || bh > 8.0) continue;
                    int skin = resolveEntitySkin(e);
                    float hx = (float) (bw * 0.46), hy = (float) (bh * 0.46), hz = (float) (bd * 0.46);
                    if (skin >= 0) {
                        addTexturedBox((float) ex, (float) ey + hy, (float) ez, hx, hy, hz,
                                (float) Math.toRadians(e.getYRot()), 1f, 1f, 1f, skin, 0f, 0f, skinVScale[skin], 16, 16, 16, entIndex++);
                    } else {
                        addBox((float) ex, (float) ey + hy, (float) ez, hx, hy, hz,
                                (float) Math.toRadians(e.getYRot()), 0.58f, 0.45f, 0.34f, -1f, entIndex++);
                    }
                }
            }
        }

        // 2. Dynamic Held Light (torches, lanterns, glowstone, lava buckets, modded emissives)
        if (localPlayer != null && s.heldLights != PtSettings121.HELD_OFF) {
            ItemStack main = localPlayer.getMainHandItem();
            ItemStack off = localPlayer.getOffhandItem();
            int heldLum = Math.max(itemEmission(main), itemEmission(off));
            if (heldLum > 0) {
                addLight((float) camPos.x, (float) (camPos.y - yOrigin), (float) camPos.z, heldLum);
            }
        }

        // 3. Modded Machine & Active BlockEntity Dynamic Lights (real block shapes come from BlockAtlas121, zero opaque proxy boxes!)
        if (s.machineLights) {
            captureMachineLights(level, camPos, yOrigin);
        }
    }

    /** Filters invisible/ghost/utility entities so phantom white/gray boxes never float in the world. */
    public static boolean shouldSkipEntity(Entity e) {
        if (e == null || !e.isAlive() || e.isRemoved() || e.isInvisible() || e.isSpectator()) return true;
        if (e instanceof Display || e instanceof Marker || e instanceof AreaEffectCloud || e instanceof Interaction) return true;
        return (metaFor(e.getType()).flags & ENT_SKIP) != 0;
    }

    private int resolveEntitySkin(Entity e) {
        try {
            ResourceLocation tex = null;
            if (e instanceof AbstractClientPlayer acp) {
                tex = acp.getSkin().texture();
            } else {
                Minecraft mc = Minecraft.getInstance();
                if (mc != null && mc.getEntityRenderDispatcher() != null) {
                    @SuppressWarnings("unchecked")
                    EntityRenderer<Entity> renderer = (EntityRenderer<Entity>) mc.getEntityRenderDispatcher().getRenderer(e);
                    if (renderer != null) {
                        tex = renderer.getTextureLocation(e);
                    }
                }
            }
            if (tex == null) return -1;
            Integer cached = entitySkinMap.get(tex);
            if (cached != null) return cached;
            if (skinCount >= MAX_SKIN_LAYERS) return -1;

            int loaded = loadTextureIntoSkinAtlas(tex);
            entitySkinMap.put(tex, loaded);
            return loaded;
        } catch (Throwable ignored) {
            return -1;
        }
    }

    private int loadTextureIntoSkinAtlasCached(ResourceLocation tex) {
        Integer cached = entitySkinMap.get(tex);
        if (cached != null) return cached;
        if (skinCount >= MAX_SKIN_LAYERS) return -1;
        int loaded = loadTextureIntoSkinAtlas(tex);
        entitySkinMap.put(tex, loaded);
        return loaded;
    }

    private int loadTextureIntoSkinAtlas(ResourceLocation tex) {
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.getResourceManager() == null) return -1;
            var opt = mc.getResourceManager().getResource(tex);
            if (opt.isEmpty()) return -1;
            try (InputStream in = opt.get().open(); NativeImage img = NativeImage.read(in)) {
                int w = img.getWidth();
                int h = img.getHeight();
                if (w <= 0 || h <= 0) return -1;
                int layer = skinCount++;
                int base = layer * 4096;
                float vScale = (h * 2 == w) ? 2.0f : 1.0f;
                skinVScale[layer] = vScale;
                for (int y = 0; y < 64; y++) {
                    int sy = Math.min(h - 1, (y * h) / 64);
                    for (int x = 0; x < 64; x++) {
                        int sx = Math.min(w - 1, (x * w) / 64);
                        int abgr = img.getPixelRGBA(sx, sy);
                        int a = (abgr >>> 24) & 0xFF;
                        int b = (abgr >>> 16) & 0xFF;
                        int g = (abgr >>> 8) & 0xFF;
                        int r = abgr & 0xFF;
                        skinPixels[base + y * 64 + x] = (a << 24) | (r << 16) | (g << 8) | b;
                    }
                }
                skinsDirty = true;
                return layer;
            }
        } catch (Throwable ignored) {
            return -1;
        }
    }

    private int resolveItemSkin(ClientLevel level, ItemStack stack) {
        if (stack == null || stack.isEmpty()) return -1;
        Item item = stack.getItem();
        Integer cached = itemSkinMap.get(item);
        if (cached != null) return cached;
        if (skinCount >= MAX_SKIN_LAYERS) return -1;
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.getItemRenderer() == null) return -1;
            var model = mc.getItemRenderer().getModel(stack, level, null, 0);
            if (model == null) { itemSkinMap.put(item, -1); return -1; }
            TextureAtlasSprite sp = model.getParticleIcon();
            if (sp == null || sp.contents() == null) { itemSkinMap.put(item, -1); return -1; }
            SpriteContents sc = sp.contents();
            NativeImage img = sc.getOriginalImage();
            int sw = sc.width(), sh = sc.height();
            if (img == null || sw <= 0 || sh <= 0) { itemSkinMap.put(item, -1); return -1; }

            int layer = skinCount++;
            int base = layer * 4096;
            skinVScale[layer] = 1.0f;
            for (int y = 0; y < 64; y++) {
                int sy = Math.min(sh - 1, (y * sh) / 64);
                for (int x = 0; x < 64; x++) {
                    int sx = Math.min(sw - 1, (x * sw) / 64);
                    int abgr = img.getPixelRGBA(sx, sy);
                    int a = (abgr >>> 24) & 0xFF;
                    int b = (abgr >>> 16) & 0xFF;
                    int g = (abgr >>> 8) & 0xFF;
                    int r = abgr & 0xFF;
                    skinPixels[base + y * 64 + x] = (a << 24) | (r << 16) | (g << 8) | b;
                }
            }
            skinsDirty = true;
            itemSkinMap.put(item, layer);
            return layer;
        } catch (Throwable ignored) {
            itemSkinMap.put(item, -1);
            return -1;
        }
    }

    private void captureLiving(LivingEntity mob, double x, double y, double z, float partialTick, int entId) {
        float scale = mob.isBaby() ? 0.55f : 1.0f;
        float bodyYaw = (float) Math.toRadians(mob.yBodyRotO + (mob.yBodyRot - mob.yBodyRotO) * partialTick);
        float headYaw = (float) Math.toRadians(mob.yHeadRotO + (mob.yHeadRot - mob.yHeadRotO) * partialTick);
        float swing = (float) Math.sin(mob.walkAnimation.position(partialTick) * 0.6662f) * mob.walkAnimation.speed(partialTick) * 0.35f;

        EntityMeta meta = metaFor(mob.getType());
        int flags = meta.flags;
        int skin = resolveEntitySkin(mob);
        float vScale = skin >= 0 ? skinVScale[skin] : 1.0f;

        float r = 1f, g = 1f, b = 1f;
        if (skin < 0) {
            if (mob instanceof Player) { r = 0.25f; g = 0.55f; b = 0.88f; }
            else if (mob instanceof Enemy && (flags & (ENT_CREEPER | ENT_HUMANOID)) == 0) { r = 0.68f; g = 0.20f; b = 0.22f; }
            else { r = meta.r; g = meta.g; b = meta.b; }
        }

        boolean isHumanoid = mob instanceof Player || (flags & ENT_HUMANOID) != 0;

        float cosY = (float) Math.cos(bodyYaw);
        float sinY = (float) Math.sin(bodyYaw);

        if (isHumanoid) {
            boolean modern64 = (vScale < 1.5f);
            boolean isVillager = (flags & ENT_VILLAGER) != 0;
            if (isVillager) {
                // Villager 64x64 UV sheet: legs (0,22), robe torso (16,20, 8x12x6), folded arms (44,22), tall head (0,0, 8x10x8)
                addLocalBox(x, y, z, -0.12f * scale, 0.37f * scale, swing * 0.20f, cosY, sinY,
                        0.12f * scale, 0.37f * scale, 0.12f * scale, bodyYaw, r, g, b, skin, 0f, 22f, vScale, 4, 12, 4, entId);
                addLocalBox(x, y, z, 0.12f * scale, 0.37f * scale, -swing * 0.20f, cosY, sinY,
                        0.12f * scale, 0.37f * scale, 0.12f * scale, bodyYaw, r, g, b, skin, 0f, 22f, vScale, 4, 12, 4, entId);
                addLocalBox(x, y, z, 0f, 1.06f * scale, 0f, cosY, sinY,
                        0.26f * scale, 0.42f * scale, 0.18f * scale, bodyYaw, r, g, b, skin, 16f, 20f, vScale, 8, 12, 6, entId);
                addLocalBox(x, y, z, -0.35f * scale, 1.10f * scale, 0.08f * scale, cosY, sinY,
                        0.11f * scale, 0.30f * scale, 0.12f * scale, bodyYaw, r, g, b, skin, 44f, 22f, vScale, 4, 8, 4, entId);
                addLocalBox(x, y, z, 0.35f * scale, 1.10f * scale, 0.08f * scale, cosY, sinY,
                        0.11f * scale, 0.30f * scale, 0.12f * scale, bodyYaw, r, g, b, skin, 44f, 22f, vScale, 4, 8, 4, entId);
                addTexturedBox((float) x, (float) y + 1.76f * scale, (float) z,
                        0.25f * scale, 0.31f * scale, 0.25f * scale, headYaw, r, g, b, skin, 0f, 0f, vScale, 8, 10, 8, entId);
            } else {
                // Legs
                addLocalBox(x, y, z, -0.12f * scale, 0.37f * scale, swing * 0.22f, cosY, sinY,
                        0.12f * scale, 0.37f * scale, 0.12f * scale, bodyYaw, r, g, b, skin,
                        0f, 16f, vScale, 4, 12, 4, entId);
                addLocalBox(x, y, z, 0.12f * scale, 0.37f * scale, -swing * 0.22f, cosY, sinY,
                        0.12f * scale, 0.37f * scale, 0.12f * scale, bodyYaw, r, g, b, skin,
                        modern64 ? 16f : 0f, modern64 ? 48f : 16f, modern64 ? vScale : -vScale, 4, 12, 4, entId);
                // Torso
                addLocalBox(x, y, z, 0f, 1.12f * scale, 0f, cosY, sinY,
                        0.25f * scale, 0.37f * scale, 0.125f * scale, bodyYaw, r, g, b, skin,
                        16f, 16f, vScale, 8, 12, 4, entId);
                // Arms
                addLocalBox(x, y, z, -0.37f * scale, 1.12f * scale, -swing * 0.24f, cosY, sinY,
                        0.12f * scale, 0.37f * scale, 0.12f * scale, bodyYaw, r, g, b, skin,
                        40f, 16f, vScale, 4, 12, 4, entId);
                addLocalBox(x, y, z, 0.37f * scale, 1.12f * scale, swing * 0.24f, cosY, sinY,
                        0.12f * scale, 0.37f * scale, 0.12f * scale, bodyYaw, r, g, b, skin,
                        modern64 ? 32f : 40f, modern64 ? 48f : 16f, modern64 ? vScale : -vScale, 4, 12, 4, entId);
                // Head
                addTexturedBox((float) x, (float) y + 1.74f * scale, (float) z,
                        0.25f * scale, 0.25f * scale, 0.25f * scale, headYaw, r, g, b, skin,
                        0f, 0f, vScale, 8, 8, 8, entId);
            }
        } else if (mob instanceof Creeper || (flags & ENT_CREEPER) != 0) {
            // 4 short legs + tall torso + head
            addLocalBox(x, y, z, -0.12f, 0.19f, 0.22f + swing * 0.15f, cosY, sinY, 0.12f, 0.19f, 0.12f, bodyYaw, r, g, b, skin, 0f, 16f, vScale, 4, 6, 4, entId);
            addLocalBox(x, y, z, 0.12f, 0.19f, 0.22f - swing * 0.15f, cosY, sinY, 0.12f, 0.19f, 0.12f, bodyYaw, r, g, b, skin, 0f, 16f, vScale, 4, 6, 4, entId);
            addLocalBox(x, y, z, -0.12f, 0.19f, -0.22f - swing * 0.15f, cosY, sinY, 0.12f, 0.19f, 0.12f, bodyYaw, r, g, b, skin, 0f, 16f, vScale, 4, 6, 4, entId);
            addLocalBox(x, y, z, 0.12f, 0.19f, -0.22f + swing * 0.15f, cosY, sinY, 0.12f, 0.19f, 0.12f, bodyYaw, r, g, b, skin, 0f, 16f, vScale, 4, 6, 4, entId);
            addTexturedBox((float) x, (float) y + 0.75f, (float) z, 0.25f, 0.37f, 0.125f, bodyYaw, r, g, b, skin, 16f, 16f, vScale, 8, 12, 4, entId);
            addTexturedBox((float) x, (float) y + 1.37f, (float) z, 0.25f, 0.25f, 0.25f, headYaw, r, g, b, skin, 0f, 0f, vScale, 8, 8, 8, entId);
        } else if (mob instanceof Spider || (flags & ENT_SPIDER) != 0) {
            addLocalBox(x, y, z, 0f, 0.42f, 0.56f, cosY, sinY, 0.25f, 0.25f, 0.25f, bodyYaw, r, g, b, skin, 32f, 4f, vScale, 8, 8, 8, entId);
            addLocalBox(x, y, z, 0f, 0.42f, 0f, cosY, sinY, 0.19f, 0.19f, 0.19f, bodyYaw, r, g, b, skin, 0f, 0f, vScale, 6, 6, 6, entId);
            addLocalBox(x, y, z, 0f, 0.44f, -0.56f, cosY, sinY, 0.32f, 0.25f, 0.38f, bodyYaw, r, g, b, skin, 0f, 12f, vScale, 10, 8, 12, entId);
        } else if ((flags & ENT_QUADRUPED) != 0) {
            AABB bb = mob.getBoundingBox();
            float bw = (float) Math.max(0.45, Math.min(1.6, bb.maxX - bb.minX));
            float bh = (float) Math.max(0.55, Math.min(2.0, bb.maxY - bb.minY));
            float legH = bh * 0.42f;
            float bodyHalfY = bh * 0.24f;
            // Overlap legs slightly into belly (no floating gap between legs and torso!)
            float bodyY = legH + bodyHalfY - 0.04f;
            boolean isSheep = (flags & ENT_SHEEP) != 0;
            int bodySkin = skin;
            if (isSheep) {
                int fur = loadTextureIntoSkinAtlasCached(ResourceLocation.withDefaultNamespace("textures/entity/sheep/sheep_fur.png"));
                if (fur >= 0) bodySkin = fur;
            }
            float bodyVScale = bodySkin >= 0 ? skinVScale[bodySkin] : vScale;
            // 4 walking legs
            addLocalBox(x, y, z, -bw * 0.26f, legH * 0.5f, bw * 0.34f + swing * 0.18f, cosY, sinY, bw * 0.13f, legH * 0.52f, bw * 0.13f, bodyYaw, r, g, b, skin, 0f, 16f, vScale, 4, 12, 4, entId);
            addLocalBox(x, y, z, bw * 0.26f, legH * 0.5f, bw * 0.34f - swing * 0.18f, cosY, sinY, bw * 0.13f, legH * 0.52f, bw * 0.13f, bodyYaw, r, g, b, skin, 0f, 16f, vScale, 4, 12, 4, entId);
            addLocalBox(x, y, z, -bw * 0.26f, legH * 0.5f, -bw * 0.34f - swing * 0.18f, cosY, sinY, bw * 0.13f, legH * 0.52f, bw * 0.13f, bodyYaw, r, g, b, skin, 0f, 16f, vScale, 4, 12, 4, entId);
            addLocalBox(x, y, z, bw * 0.26f, legH * 0.5f, -bw * 0.34f + swing * 0.18f, cosY, sinY, bw * 0.13f, legH * 0.52f, bw * 0.13f, bodyYaw, r, g, b, skin, 0f, 16f, vScale, 4, 12, 4, entId);
            // Body + Head (contiguous, UVs kept strictly inside 64x32 skin bounds so fur/hide never wraps or clips transparent pixels)
            if (isSheep) {
                addLocalBox(x, y, z, 0f, bodyY, 0f, cosY, sinY, bw * 0.40f, bodyHalfY * 1.08f, bw * 0.52f, bodyYaw, r, g, b, bodySkin, 28f, 12f, bodyVScale, 8, 8, 6, entId);
            } else if ((flags & ENT_COW) != 0) {
                addLocalBox(x, y, z, 0f, bodyY, 0f, cosY, sinY, bw * 0.38f, bodyHalfY, bw * 0.50f, bodyYaw, r, g, b, bodySkin, 24f, 10f, bodyVScale, 10, 10, 8, entId);
            } else {
                addLocalBox(x, y, z, 0f, bodyY, 0f, cosY, sinY, bw * 0.38f, bodyHalfY, bw * 0.50f, bodyYaw, r, g, b, bodySkin, 28f, 8f, bodyVScale, 8, 10, 8, entId);
            }
            addLocalBox(x, y, z, 0f, bodyY + bodyHalfY * 0.55f, bw * 0.54f, cosY, sinY, bw * 0.24f, bw * 0.24f, bw * 0.24f, headYaw, r, g, b, skin, 0f, 0f, vScale, 8, 8, 8, entId);
        } else {
            // Fish, squids, slimes, birds, and custom modded creatures using real AABB + real skin texture
            AABB bb = mob.getBoundingBox();
            float hx = (float) Math.max(0.12, Math.min(2.0, (bb.maxX - bb.minX) * 0.42));
            float hy = (float) Math.max(0.12, Math.min(2.0, (bb.maxY - bb.minY) * 0.42));
            float hz = (float) Math.max(0.12, Math.min(2.0, (bb.maxZ - bb.minZ) * 0.46));
            addTexturedBox((float) x, (float) y + hy, (float) z, hx, hy, hz, bodyYaw, r, g, b, skin,
                    0f, 0f, vScale, 12, 12, 12, entId);
        }

        // Hurt red flash overlay (MobMesher layer = -2)
        if (mob.hurtTime > 0 && boxCount > 0) {
            int prev = (boxCount - 1) * 24;
            addBox(boxes[prev] + originBx, boxes[prev + 1] + originBy, boxes[prev + 2] + originBz,
                    boxes[prev + 3], boxes[prev + 7], boxes[prev + 11], bodyYaw, 1.0f, 0.15f, 0.15f, -2f, entId);
        }

        // Emissive mobs
        if (mob.isOnFire() || (flags & ENT_EMISSIVE) != 0) {
            addLight((float) x, (float) y + 1.0f, (float) z, 14.0f);
        }
    }

    private void captureDroppedItem(ClientLevel level, ItemEntity itemEnt, double x, double y, double z, double timeSec, int entId) {
        ItemStack stack = itemEnt.getItem();
        if (stack.isEmpty()) return;
        float bob = (float) Math.sin(timeSec * 3.0 + itemEnt.getId()) * 0.06f;
        float spin = (float) (timeSec * 1.8 + itemEnt.getId());
        int skin = resolveItemSkin(level, stack);

        if (skin >= 0) {
            if (stack.getItem() instanceof BlockItem) {
                addTexturedBox((float) x, (float) y + 0.22f + bob, (float) z,
                        0.125f, 0.125f, 0.125f, spin, 1f, 1f, 1f, skin, 0f, 0f, 1f, 64, 64, 0, entId);
            } else {
                // Crisp spinning textured 2D item sprite with alpha cutout (MobMesher skin quad mode!)
                addTexturedSpriteQuad((float) x, (float) y + 0.24f + bob, (float) z,
                        0.18f, 0.18f, spin, skin, entId);
            }
        } else {
            int rgb = itemColorRgb(stack);
            addBox((float) x, (float) y + 0.22f + bob, (float) z, 0.12f, 0.12f, 0.12f, spin,
                    ((rgb >> 16) & 255) / 255f, ((rgb >> 8) & 255) / 255f, (rgb & 255) / 255f, -1f, entId);
        }

        int lum = itemEmission(stack);
        if (lum > 0) {
            addLight((float) x, (float) y + 0.25f + bob, (float) z, lum);
        }
    }

    private void captureMachineLights(ClientLevel level, Vec3 camPos, int yOrigin) {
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
                    int lum = st.getLightEmission();
                    float mx = bp.getX() + 0.5f;
                    float my = (bp.getY() - yOrigin) + 0.5f;
                    float mz = bp.getZ() + 0.5f;
                    if (lum > 0) {
                        addLight(mx, my, mz, lum);
                    } else {
                        int bonus = MACHINE_LIGHT_CACHE.computeIfAbsent(st.getBlock(), blk -> {
                            String id = BuiltInRegistries.BLOCK.getKey(blk).toString();
                            if (id.contains("beacon")) return 15;
                            if (id.startsWith("powah:") || id.startsWith("mekanismgenerators:") || id.contains("reactor")) return 10;
                            return 0;
                        });
                        if (bonus > 0) addLight(mx, my + (bonus == 15 ? 0.5f : 0.35f), mz, bonus);
                    }
                }
            }
        }
    }

    private void addLocalBox(double bx, double by, double bz, float lx, float ly, float lz,
                             float cosY, float sinY, float hx, float hy, float hz, float yawRad,
                             float r, float g, float b, int skinLayer,
                             float u0, float v0, float vScale, int dx, int dy, int dz, int entId) {
        float wx = (float) (bx + lx * cosY - lz * sinY);
        float wy = (float) (by + ly);
        float wz = (float) (bz + lx * sinY + lz * cosY);
        addTexturedBox(wx, wy, wz, hx, hy, hz, yawRad, r, g, b, skinLayer, u0, v0, vScale, dx, dy, dz, entId);
    }

    /** Public helper for UV-mapped skinned boxes (used live and by headless VkLiveHarness tests). */
    public void addTexturedBox(float cx, float cy, float cz, float hx, float hy, float hz,
                               float yawRad, float r, float g, float b, int skinLayer,
                               float u0, float v0, float vScale, int dx, int dy, int dz, int entId) {
        if (boxCount >= MAX_BOXES) return;
        int o = boxCount * 24;
        float cos = (float) Math.cos(yawRad);
        float sin = (float) Math.sin(yawRad);
        boxes[o] = cx - originBx; boxes[o + 1] = cy - originBy; boxes[o + 2] = cz - originBz; boxes[o + 3] = hx;
        boxes[o + 4] = cos;  boxes[o + 5] = 0f;  boxes[o + 6] = sin;  boxes[o + 7] = hy;
        boxes[o + 8] = 0f;   boxes[o + 9] = 1f;  boxes[o + 10] = 0f;  boxes[o + 11] = hz;
        boxes[o + 12] = -sin; boxes[o + 13] = 0f; boxes[o + 14] = cos; boxes[o + 15] = 0.55f;
        boxes[o + 16] = r;   boxes[o + 17] = g;  boxes[o + 18] = b;   boxes[o + 19] = skinLayer >= 0 ? (float) skinLayer : -1f;
        boxes[o + 20] = u0;  boxes[o + 21] = v0; boxes[o + 22] = vScale;
        boxes[o + 23] = (dx & 255) | ((dy & 255) << 8) | ((dz & 255) << 16);
        boxEntity[boxCount] = entId;
        boxCount++;
    }

    /** Emits a crisp alpha-cutout 2D textured quad sampled directly from `uSkins` layer (for dropped items!). */
    public void addTexturedSpriteQuad(float cx, float cy, float cz, float hx, float hy,
                                      float yawRad, int skinLayer, int entId) {
        if (boxCount >= MAX_BOXES || skinLayer < 0) return;
        int o = boxCount * 24;
        float cos = (float) Math.cos(yawRad);
        float sin = (float) Math.sin(yawRad);
        boxes[o] = cx - originBx; boxes[o + 1] = cy - originBy; boxes[o + 2] = cz - originBz; boxes[o + 3] = hx;
        boxes[o + 4] = cos;  boxes[o + 5] = 0f;  boxes[o + 6] = sin;  boxes[o + 7] = hy;
        boxes[o + 8] = 0f;   boxes[o + 9] = 1f;  boxes[o + 10] = 0f;  boxes[o + 11] = 0.015f;
        boxes[o + 12] = -sin; boxes[o + 13] = 0f; boxes[o + 14] = cos; boxes[o + 15] = 1.0f;
        boxes[o + 16] = 1f;  boxes[o + 17] = 1f; boxes[o + 18] = 1f;  boxes[o + 19] = -(70000f + skinLayer);
        // Packed quad corner UVs in [0..1024]: bottom-left(0,1024), bottom-right(1024,1024), top-right(1024,0), top-left(0,0)
        boxes[o + 20] = (0) | (1024 << 11);
        boxes[o + 21] = (1024) | (1024 << 11);
        boxes[o + 22] = (1024) | (0 << 11);
        boxes[o + 23] = (0) | (0 << 11);
        boxEntity[boxCount] = entId;
        boxCount++;
    }

    /** Legacy solid-color / flash-overlay box helper (used by overlays & headless tests). */
    public void addBox(float cx, float cy, float cz, float hx, float hy, float hz,
                       float yawRad, float r, float g, float b, float layer, int entId) {
        if (boxCount >= MAX_BOXES) return;
        int o = boxCount * 24;
        float cos = (float) Math.cos(yawRad);
        float sin = (float) Math.sin(yawRad);
        boxes[o] = cx - originBx; boxes[o + 1] = cy - originBy; boxes[o + 2] = cz - originBz; boxes[o + 3] = hx;
        boxes[o + 4] = cos;  boxes[o + 5] = 0f;  boxes[o + 6] = sin;  boxes[o + 7] = hy;
        boxes[o + 8] = 0f;   boxes[o + 9] = 1f;  boxes[o + 10] = 0f;  boxes[o + 11] = hz;
        boxes[o + 12] = -sin; boxes[o + 13] = 0f; boxes[o + 14] = cos; boxes[o + 15] = 0.55f;
        boxes[o + 16] = r;   boxes[o + 17] = g;  boxes[o + 18] = b;   boxes[o + 19] = layer;
        boxes[o + 20] = 0f;  boxes[o + 21] = 0f; boxes[o + 22] = 1f;  boxes[o + 23] = (8) | (8 << 8) | (8 << 16);
        boxEntity[boxCount] = entId;
        boxCount++;
    }

    public void addLight(float x, float y, float z, float blockIdOrStrength) {
        if (lightCount >= MAX_LIGHTS) return;
        int o = lightCount * 4;
        lights[o] = x;
        lights[o + 1] = y;
        lights[o + 2] = z;
        lights[o + 3] = (blockIdOrStrength > 0f && blockIdOrStrength <= 15.5f) ? BlockAtlas121.ID_GLOWSTONE : blockIdOrStrength;
        lightCount++;
    }

    public static int itemEmission(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return 0;
        Item item = stack.getItem();
        Integer cached = ITEM_EMISSION_CACHE.get(item);
        if (cached != null) return cached;
        int lum = 0;
        if (item instanceof BlockItem bi) lum = bi.getBlock().defaultBlockState().getLightEmission();
        if (lum == 0 && (stack.is(Items.LAVA_BUCKET) || stack.is(Items.BLAZE_ROD) || stack.is(Items.GLOWSTONE_DUST))) lum = 14;
        if (lum == 0) {
            String p = BuiltInRegistries.ITEM.getKey(item).getPath();
            if (p.contains("torch") || p.contains("lantern") || p.contains("glow") || p.contains("nitro") || p.contains("blaze")) lum = 13;
        }
        ITEM_EMISSION_CACHE.put(item, lum);
        return lum;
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
        return 0xC8A878;
    }

    public float[] boxes() { return boxes; }
    public int[] boxEntity() { return boxEntity; }
    public int boxCount() { return boxCount; }
    public float[] lights() { return lights; }
    public int lightCount() { return lightCount; }
}
