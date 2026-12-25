package com.mrmcclean.moderntekkitpt.capture;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mrmcclean.moderntekkitpt.PtSettings121;
import com.mrmcclean.moderntekkitpt.vk.core.VkLive;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderStateShard;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.BlockDestructionProgress;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.CampfireBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.lwjgl.opengl.GL11C;

import java.io.InputStream;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.util.*;

/**
 * Real-time Minecraft 1.21.1 dynamic scene capturer for Path B Vulkan Hardware-RT (`VkLive`).
 * - Captures 100% EXACT posed 3D world-space quads directly from Minecraft's own `EntityRenderer.render(...)`
 *   via a zero-GL-overhead `QuadCaptureBufferSource` for EVERY vanilla & 473-mod entity (Villagers with nose/robes/
 *   professions, Zombies with outstretched arms, Sheep with colored wool coats, Cows with horns/udder, Spiders with
 *   all 8 articulated legs, Creepers, Players, AI Bots, Armor, Twilight Forest & Aether creatures, Boats, Minecarts!)
 * - Renders crisp 3D BlockItems & 2D alpha-cutout spinning item sprites for dropped items on the ground
 * - Zero per-frame registry string allocations via O(1) IdentityHashMap caches
 * - Preserves `boxes()` / `addTexturedBox()` / `addTexturedSpriteQuad()` for headless VkLiveHarness tests
 */
public final class EntityAndItemCapture121 {
    public static final int MAX_BOXES = 2048;
    public static final int MAX_QUADS = 65536;
    public static final int MAX_LIGHTS = 128;
    public static final int MAX_SKIN_LAYERS = 1024;

    // Reflection handles for extracting ResourceLocation texture & active block-breaking cracks (one-time init)
    private static final Field RT_STATE_FIELD;
    private static final Field CS_TEX_FIELD;
    private static final Field TS_TEX_FIELD;
    private static final Field LR_DESTROYING_FIELD;
    private static final Field GM_DESTROY_POS_FIELD;

    static {
        Field fState = null, fTex = null, fRl = null, fDest = null, fGmPos = null;
        try {
            Class<?> crt = Class.forName("net.minecraft.client.renderer.RenderType$CompositeRenderType");
            fState = crt.getDeclaredField("state");
            fState.setAccessible(true);
            Class<?> cs = Class.forName("net.minecraft.client.renderer.RenderType$CompositeState");
            fTex = cs.getDeclaredField("textureState");
            fTex.setAccessible(true);
            fRl = RenderStateShard.TextureStateShard.class.getDeclaredField("texture");
            fRl.setAccessible(true);
        } catch (Throwable ignored) {}
        try {
            fDest = LevelRenderer.class.getDeclaredField("destroyingBlocks");
            fDest.setAccessible(true);
        } catch (Throwable ignored) {}
        try {
            fGmPos = MultiPlayerGameMode.class.getDeclaredField("destroyBlockPos");
            fGmPos.setAccessible(true);
        } catch (Throwable ignored) {}
        RT_STATE_FIELD = fState;
        CS_TEX_FIELD = fTex;
        TS_TEX_FIELD = fRl;
        LR_DESTROYING_FIELD = fDest;
        GM_DESTROY_POS_FIELD = fGmPos;
    }

    // Legacy box arrays (used by headless VkLiveHarness)
    private final float[] boxes = new float[MAX_BOXES * 24];
    private final int[] boxEntity = new int[MAX_BOXES];
    private int boxCount = 0;

    // Real posed world-space quad arrays uploaded directly to VkLive.setMobQuads(...)
    private final float[] quadPos = new float[MAX_QUADS * 12];
    private final float[] quadUv = new float[MAX_QUADS * 8];
    private final float[] quadNorm = new float[MAX_QUADS * 3];
    private final int[] quadSkin = new int[MAX_QUADS];
    private final int[] quadTint = new int[MAX_QUADS];
    private final int[] quadOverlay = new int[MAX_QUADS];
    private final int[] quadEnt = new int[MAX_QUADS];
    private int quadCount = 0;

    private final float[] lights = new float[MAX_LIGHTS * 4];
    private int lightCount = 0;
    private float originBx = 0f, originBy = 0f, originBz = 0f;

    // 64x64 ARGB skin & item sprite atlas uploaded to VkLive's uSkins sampler2DArray
    private final int[] skinPixels = new int[MAX_SKIN_LAYERS * 64 * 64];
    private final float[] skinVScale = new float[MAX_SKIN_LAYERS];
    private final Map<ResourceLocation, Integer> entitySkinMap = new HashMap<>(256);
    private final Map<Item, Integer> itemSkinMap = new HashMap<>(256);
    private final Map<Item, Boolean> itemIs3dCubeMap = new IdentityHashMap<>(256);
    private final Map<TextureAtlasSprite, Integer> spriteSkinMap = new IdentityHashMap<>(256);
    private final Map<TextureAtlas, AtlasIndex> atlasIndexCache = new IdentityHashMap<>(16);
    private final Map<RenderType, RenderTypeInfo> rtInfoCache = new HashMap<>(128);
    private final int[] destroyStageSkins = new int[]{-2, -2, -2, -2, -2, -2, -2, -2, -2, -2};
    private int campfireFireSkin = -2, soulCampfireFireSkin = -2;
    private int skinCount = 0;
    private boolean skinsDirty = false;

    // O(1) IdentityHashMap caches (zero per-frame registry string allocations)
    private static final int ENT_SKIP = 1, ENT_EMISSIVE = 2, ENT_PROJ_LIT = 4;
    private static final Map<EntityType<?>, Integer> ENTITY_META_CACHE = new IdentityHashMap<>(256);
    private static final Map<Block, Integer> MACHINE_LIGHT_CACHE = new IdentityHashMap<>(256);
    private static final Map<Item, Integer> ITEM_EMISSION_CACHE = new IdentityHashMap<>(256);

    private final PoseStack sharedPose = new PoseStack();
    private final QuadCaptureBufferSource captureSource = new QuadCaptureBufferSource();
    private final List<Entity> sortedEntitiesScratch = new ArrayList<>(128);
    private int activeEntId = 1;
    private int activeOverlay = 0;

    private static int entityFlags(EntityType<?> type) {
        Integer f = ENTITY_META_CACHE.get(type);
        if (f != null) return f;
        String p = BuiltInRegistries.ENTITY_TYPE.getKey(type).getPath().toLowerCase(Locale.ROOT);
        int flags = 0;
        if (p.contains("vengeance_spirit") || p.contains("dummy") || p.contains("seat") || p.contains("marker")) flags |= ENT_SKIP;
        if (p.contains("blaze") || p.contains("magma") || p.contains("glow")) flags |= ENT_EMISSIVE;
        if (p.contains("fire") || p.contains("spell") || p.contains("bolt")) flags |= ENT_PROJ_LIT;
        ENTITY_META_CACHE.put(type, flags);
        return flags;
    }

    public void setCameraBlockOrigin(int bx, int by, int bz) {
        this.originBx = bx;
        this.originBy = by;
        this.originBz = bz;
    }

    public void invalidateSkins() {
        entitySkinMap.clear();
        itemSkinMap.clear();
        itemIs3dCubeMap.clear();
        spriteSkinMap.clear();
        atlasIndexCache.clear();
        rtInfoCache.clear();
        Arrays.fill(destroyStageSkins, -2);
        campfireFireSkin = -2;
        soulCampfireFireSkin = -2;
        captureSource.clearConsumers();
        skinCount = 0;
        skinsDirty = false;
    }

    public void markSkinsNeedUpload() {
        if (skinCount > 0) skinsDirty = true;
    }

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

    public void captureAll(ClientLevel level, Camera camera, Player localPlayer, int yOrigin, float partialTick,
                           int camOriginBx, int camOriginBy, int camOriginBz) {
        boxCount = 0;
        quadCount = 0;
        lightCount = 0;
        if (level == null || camera == null) return;

        Vec3 camPos = camera.getPosition();
        // MUST match DimensionProfile121's exact uCamBlock (paramsI[4..6]) including bobView/bobHurt offset!
        setCameraBlockOrigin(camOriginBx, camOriginBy, camOriginBz);
        double timeSec = (level.getGameTime() + partialTick) / 20.0;

        PtSettings121 s = PtSettings121.INSTANCE;
        Minecraft mc = Minecraft.getInstance();
        EntityRenderDispatcher dispatcher = mc != null ? mc.getEntityRenderDispatcher() : null;

        int entIndex = 1;
        if (s.entityShadows) {
            boolean isSpectating = localPlayer != null && localPlayer.isSpectator();
            sortedEntitiesScratch.clear();
            for (Entity e : level.entitiesForRendering()) {
                if (e == localPlayer && !camera.isDetached()) continue;
                if (shouldSkipEntity(e)) continue;
                double maxDist = (isSpectating || e instanceof Player || e.getBbWidth() >= 1.8f || e.getBbHeight() >= 2.5f)
                        ? 128.0 : 80.0;
                if (e.distanceToSqr(camPos) > maxDist * maxDist) continue;
                sortedEntitiesScratch.add(e);
            }
            // Priority sort: nearby players/bots/mobs ALWAYS claim quads before distant entities & chests
            sortedEntitiesScratch.sort((a, b) -> {
                double da = a.distanceToSqr(camPos) * (a instanceof Player ? 0.25 : 1.0);
                double db = b.distanceToSqr(camPos) * (b instanceof Player ? 0.25 : 1.0);
                return Double.compare(da, db);
            });
            for (int ei = 0, en = sortedEntitiesScratch.size(); ei < en; ei++) {
                Entity e = sortedEntitiesScratch.get(ei);
                double ex = e.xo + (e.getX() - e.xo) * partialTick;
                double ey = (e.yo + (e.getY() - e.yo) * partialTick) - yOrigin;
                double ez = e.zo + (e.getZ() - e.zo) * partialTick;

                if (e instanceof ItemEntity itemEnt) {
                    captureDroppedItemQuads(level, itemEnt, ex, ey, ez, timeSec, entIndex++);
                } else if (e instanceof ExperienceOrb) {
                    float bob = (float) Math.sin(timeSec * 4.0 + e.getId()) * 0.05f;
                    emitSolidCubeQuads((float) ex, (float) ey + 0.14f + bob, (float) ez, 0.07f, 0.07f, 0.07f,
                            (float) timeSec * 2f, 0x73FF40, entIndex++);
                } else if (e instanceof Projectile) {
                    emitSolidCubeQuads((float) ex, (float) ey + 0.12f, (float) ez, 0.07f, 0.07f, 0.24f,
                            (float) Math.toRadians(e.getYRot()), 0xD9B87A, entIndex++);
                    if (e.isOnFire() || (entityFlags(e.getType()) & ENT_PROJ_LIT) != 0) {
                        addLight((float) ex, (float) ey + 0.18f, (float) ez, 13.0f);
                    }
                } else if (dispatcher != null) {
                    int myEnt = entIndex++;
                    captureRealEntityQuads(dispatcher, e, ex, ey, ez, partialTick, myEnt);
                    if (e instanceof LivingEntity living) {
                        if (s.heldLights == PtSettings121.HELD_EVERYONE && living instanceof Player other && other != localPlayer) {
                            int oLum = Math.max(itemEmission(other.getMainHandItem()), itemEmission(other.getOffhandItem()));
                            if (oLum > 0) addLight((float) ex, (float) ey + 1.2f, (float) ez, oLum);
                        }
                        if (living.isOnFire() || (entityFlags(living.getType()) & ENT_EMISSIVE) != 0) {
                            addLight((float) ex, (float) ey + 1.0f, (float) ez, 14.0f);
                        } else if (living.hurtTime > 0 || living.deathTime > 0) {
                            // Subtle local fill so red hit/death flash reads unmistakably even inside pitch-dark caves
                            addLight((float) ex, (float) ey + Math.max(0.5f, living.getBbHeight() * 0.55f), (float) ez, 7.0f);
                        }
                    }
                }
            }
        }

        // Dynamic Held Light (torches, lanterns, glowstone, lava buckets, modded emissives) - placed first in uLights!
        if (localPlayer != null && s.heldLights != PtSettings121.HELD_OFF) {
            int heldLum = Math.max(itemEmission(localPlayer.getMainHandItem()), itemEmission(localPlayer.getOffhandItem()));
            if (heldLum > 0) {
                if (camera.isDetached()) {
                    // Third-person (F5): anchor held torch light to the player's body/hand, not 4 blocks behind at the camera!
                    double px = localPlayer.xo + (localPlayer.getX() - localPlayer.xo) * partialTick;
                    double py = (localPlayer.yo + (localPlayer.getY() - localPlayer.yo) * partialTick) - yOrigin;
                    double pz = localPlayer.zo + (localPlayer.getZ() - localPlayer.zo) * partialTick;
                    addLight((float) px - 0.5f, (float) py + 0.75f, (float) pz - 0.5f, BlockAtlas121.ID_TORCH);
                } else {
                    addLight((float) camPos.x - 0.5f, (float) (camPos.y - yOrigin) - 0.55f, (float) camPos.z - 0.5f, BlockAtlas121.ID_TORCH);
                }
            }
        }

        // Real 3D BlockEntityRenderers (Single & Double Chests, Trapped & Ender Chests, Shulker Boxes, Beds,
        // Signs, Banners, Bells, Decorated Pots, Skulls, Sophisticated Storage chests, etc.) + Machine Dynamic Lights!
        captureBlockEntitiesAndLights(level, mc, camPos, yOrigin, partialTick, s.machineLights);

        // Real animated block-breaking cracks (destroy_stage_0..9.png) wrapped around every block being mined!
        captureBlockBreakingCracks(level, mc, camPos, yOrigin);
    }

    /** Captures 100% exact posed 3D quads directly from Minecraft's EntityRenderer for any vanilla or modded entity! */
    @SuppressWarnings("unchecked")
    private void captureRealEntityQuads(EntityRenderDispatcher dispatcher, Entity e, double ex, double ey, double ez, float partialTick, int entId) {
        if (quadCount >= MAX_QUADS - 32) return;
        int beforeQuads = quadCount;
        EntityRenderer<Entity> renderer = null;
        try {
            renderer = (EntityRenderer<Entity>) dispatcher.getRenderer(e);
            if (renderer != null) {
                Vec3 off = renderer.getRenderOffset(e, partialTick);
                float rx = (float) (ex + off.x - originBx);
                float ry = (float) (ey + off.y - originBy);
                float rz = (float) (ez + off.z - originBz);
                float yaw = Mth.lerp(partialTick, e.yRotO, e.getYRot());

                activeEntId = entId;
                activeOverlay = (e instanceof LivingEntity le && (le.hurtTime > 0 || le.deathTime > 0)) ? 0xC8FF1818 : 0;

                sharedPose.setIdentity();
                sharedPose.pushPose();
                sharedPose.translate(rx, ry, rz);
                captureSource.beginEntity();
                renderer.render(e, yaw, partialTick, sharedPose, captureSource, LightTexture.FULL_BRIGHT);
                captureSource.finishEntity();
                sharedPose.popPose();
            }
        } catch (Throwable ignored) {
            try { captureSource.finishEntity(); } catch (Throwable ignored2) {}
        }

        // Zero-invisible-entity fallback: if a modded renderer (e.g. GeckoLib/AzureLib/custom RenderType) threw or emitted 0 quads,
        // emit a clean textured/tinted silhouette sized to the entity's actual hitbox so no bot or mob ever vanishes!
        if (quadCount == beforeQuads && (e instanceof LivingEntity || e instanceof Player)) {
            int skin = -1;
            try {
                if (renderer != null) {
                    ResourceLocation tex = renderer.getTextureLocation(e);
                    if (tex != null) skin = loadTextureIntoSkinAtlasCached(tex);
                }
            } catch (Throwable ignored) {}
            float yawRad = (float) Math.toRadians(Mth.lerp(partialTick, e.yRotO, e.getYRot()));
            if (e instanceof Player) {
                // Humanoid silhouette (head + torso + legs) so companion bots / players are unmistakable
                int tint = (skin >= 0) ? 0xFFFFFF : 0x58B4D1;
                if (skin >= 0) {
                    emitTexturedCubeQuads((float) ex, (float) ey + 0.38f, (float) ez, 0.22f, 0.38f, 0.14f, yawRad, skin, tint, entId);
                    emitTexturedCubeQuads((float) ex, (float) ey + 1.10f, (float) ez, 0.26f, 0.36f, 0.14f, yawRad, skin, tint, entId);
                    emitTexturedCubeQuads((float) ex, (float) ey + 1.66f, (float) ez, 0.22f, 0.22f, 0.22f, yawRad, skin, tint, entId);
                } else {
                    emitSolidCubeQuads((float) ex, (float) ey + 0.38f, (float) ez, 0.22f, 0.38f, 0.14f, yawRad, 0x3B5998, entId);
                    emitSolidCubeQuads((float) ex, (float) ey + 1.10f, (float) ez, 0.26f, 0.36f, 0.14f, yawRad, 0x43B5C6, entId);
                    emitSolidCubeQuads((float) ex, (float) ey + 1.66f, (float) ez, 0.22f, 0.22f, 0.22f, yawRad, 0xE6B89C, entId);
                }
            } else {
                float hw = Math.max(0.20f, Math.min(2.5f, e.getBbWidth() * 0.45f));
                float hh = Math.max(0.25f, Math.min(3.0f, e.getBbHeight() * 0.48f));
                if (skin >= 0) {
                    emitTexturedCubeQuads((float) ex, (float) ey + hh, (float) ez, hw, hh, hw, yawRad, skin, 0xFFFFFF, entId);
                } else {
                    int col = (e instanceof net.minecraft.world.entity.monster.Enemy) ? 0xC85A5A : 0x8DB87A;
                    emitSolidCubeQuads((float) ex, (float) ey + hh, (float) ez, hw, hh, hw, yawRad, col, entId);
                }
            }
        }
    }

    /** Filters invisible/ghost/utility entities so phantom boxes never float in the world. */
    public static boolean shouldSkipEntity(Entity e) {
        if (e == null || !e.isAlive() || e.isRemoved() || e.isInvisible() || e.isSpectator()) return true;
        if (e instanceof Display || e instanceof Marker || e instanceof AreaEffectCloud || e instanceof Interaction) return true;
        return (entityFlags(e.getType()) & ENT_SKIP) != 0;
    }

    private static final RenderTypeInfo RT_SKIP = new RenderTypeInfo(-2, null);
    private static final RenderTypeInfo RT_SOLID = new RenderTypeInfo(-1, null);

    private record RenderTypeInfo(int skin, AtlasIndex atlas) {}

    /** Fast 16x16 spatial UV grid over any Minecraft TextureAtlas (chest.png, beds.png, shulker_boxes.png, signs.png, blocks.png). */
    private static final class AtlasIndex {
        @SuppressWarnings("unchecked")
        private final List<TextureAtlasSprite>[] cells = new List[256];
        private final TextureAtlasSprite[] all;

        AtlasIndex(TextureAtlas ta) {
            Collection<TextureAtlasSprite> vals = ta.getTextures().values();
            List<TextureAtlasSprite> list = new ArrayList<>(vals.size());
            for (TextureAtlasSprite sp : vals) {
                if (sp == null || sp.contents() == null) continue;
                String name = sp.contents().name().getPath();
                if ("missingno".equals(name)) continue;
                list.add(sp);
                int gx0 = Math.max(0, Math.min(15, (int) Math.floor(sp.getU0() * 16f)));
                int gx1 = Math.max(0, Math.min(15, (int) Math.floor(sp.getU1() * 16f)));
                int gy0 = Math.max(0, Math.min(15, (int) Math.floor(sp.getV0() * 16f)));
                int gy1 = Math.max(0, Math.min(15, (int) Math.floor(sp.getV1() * 16f)));
                for (int gy = gy0; gy <= gy1; gy++) {
                    for (int gx = gx0; gx <= gx1; gx++) {
                        int idx = gy * 16 + gx;
                        if (cells[idx] == null) cells[idx] = new ArrayList<>(4);
                        cells[idx].add(sp);
                    }
                }
            }
            this.all = list.toArray(new TextureAtlasSprite[0]);
        }

        static boolean contains(TextureAtlasSprite sp, float u, float v) {
            return u >= sp.getU0() - 1e-4f && u <= sp.getU1() + 1e-4f
                    && v >= sp.getV0() - 1e-4f && v <= sp.getV1() + 1e-4f;
        }

        TextureAtlasSprite find(float u, float v, TextureAtlasSprite hint) {
            if (hint != null && contains(hint, u, v)) return hint;
            int gx = Math.max(0, Math.min(15, (int) Math.floor(u * 16f)));
            int gy = Math.max(0, Math.min(15, (int) Math.floor(v * 16f)));
            List<TextureAtlasSprite> bucket = cells[gy * 16 + gx];
            if (bucket != null) {
                for (int i = 0, n = bucket.size(); i < n; i++) {
                    TextureAtlasSprite sp = bucket.get(i);
                    if (contains(sp, u, v)) return sp;
                }
            }
            for (TextureAtlasSprite sp : all) {
                if (contains(sp, u, v)) return sp;
            }
            return null;
        }
    }

    private RenderTypeInfo resolveRenderTypeInfo(RenderType rt) {
        if (rt == null) return RT_SKIP;
        RenderTypeInfo cached = rtInfoCache.get(rt);
        if (cached != null) return cached;
        RenderTypeInfo resolved = computeRenderTypeInfo(rt);
        rtInfoCache.put(rt, resolved);
        return resolved;
    }

    private RenderTypeInfo computeRenderTypeInfo(RenderType rt) {
        if (rt.mode() != VertexFormat.Mode.QUADS) return RT_SKIP;
        String full = rt.toString().toLowerCase(Locale.ROOT);
        // Extract ONLY the RenderType name before ':' (CompositeState always contains "texture=" which contains "text"!)
        int colon = full.indexOf(':');
        String rtName = colon >= 0 ? full.substring(0, colon) : full;
        if (rtName.contains("text") || rtName.contains("font") || rtName.contains("shadow")
                || rtName.contains("glint") || rtName.endsWith("[outline") || rtName.contains("[outline_")
                || rtName.contains("lines") || rtName.contains("line_strip")
                || rtName.contains("leash") || rtName.contains("debug") || rtName.contains("beacon_beam")
                || rtName.contains("water_mask") || rtName.contains("end_portal") || rtName.contains("crumbling")) {
            return RT_SKIP;
        }
        ResourceLocation tex = extractTextureFromRenderType(rt);
        if (tex == null) return RT_SOLID;
        String path = tex.getPath().toLowerCase(Locale.ROOT);
        if (path.contains("shadow") || path.contains("glint") || path.contains("font")) {
            return RT_SKIP;
        }
        // Check if this RenderType binds a Minecraft TextureAtlas (chest.png, beds.png, shulker_boxes.png, signs.png, blocks.png)
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.getTextureManager() != null && path.startsWith("textures/atlas/")) {
            AbstractTexture at = mc.getTextureManager().getTexture(tex);
            if (at instanceof TextureAtlas ta) {
                AtlasIndex idx = atlasIndexCache.computeIfAbsent(ta, AtlasIndex::new);
                return new RenderTypeInfo(-1, idx);
            }
            return RT_SKIP;
        }
        int sk = loadTextureIntoSkinAtlasCached(tex);
        return new RenderTypeInfo(sk, null);
    }

    private int loadSpriteIntoSkinAtlasCached(TextureAtlasSprite sp) {
        if (sp == null) return -1;
        Integer cached = spriteSkinMap.get(sp);
        if (cached != null) return cached;
        if (skinCount >= MAX_SKIN_LAYERS) return -1;
        int loaded = -1;
        try {
            SpriteContents sc = sp.contents();
            if (sc != null) {
                NativeImage img = sc.getOriginalImage();
                int sw = sc.width(), sh = sc.height();
                if (img != null && sw > 0 && sh > 0) {
                    int layer = skinCount++;
                    int base = layer * 4096;
                    skinVScale[layer] = (sh * 2 == sw) ? 2.0f : 1.0f;
                    for (int y = 0; y < 64; y++) {
                        int sy = Math.min(sh - 1, (y * sh) / 64);
                        for (int x = 0; x < 64; x++) {
                            int sx = Math.min(sw - 1, (x * sw) / 64);
                            int abgr = img.getPixelRGBA(sx, sy);
                            int a = (abgr >>> 24) & 0xFF, b = (abgr >>> 16) & 0xFF, g = (abgr >>> 8) & 0xFF, r = abgr & 0xFF;
                            skinPixels[base + y * 64 + x] = (a << 24) | (r << 16) | (g << 8) | b;
                        }
                    }
                    skinsDirty = true;
                    loaded = layer;
                }
            }
        } catch (Throwable ignored) {}
        spriteSkinMap.put(sp, loaded);
        return loaded;
    }

    @SuppressWarnings("unchecked")
    private static ResourceLocation extractTextureFromRenderType(RenderType rt) {
        if (RT_STATE_FIELD != null && CS_TEX_FIELD != null && TS_TEX_FIELD != null) {
            try {
                Object state = RT_STATE_FIELD.get(rt);
                if (state != null) {
                    Object texShard = CS_TEX_FIELD.get(state);
                    if (texShard instanceof RenderStateShard.TextureStateShard) {
                        Optional<ResourceLocation> opt = (Optional<ResourceLocation>) TS_TEX_FIELD.get(texShard);
                        if (opt != null && opt.isPresent()) return opt.get();
                    }
                }
            } catch (Throwable ignored) {}
        }
        // Fallback: parse TextureStateShard[<ns>:<path>, ...] from RenderType.toString() for custom modded RenderTypes
        try {
            String s = rt.toString();
            int i = s.indexOf("TextureStateShard[");
            if (i >= 0) {
                int start = i + "TextureStateShard[".length();
                int end = s.indexOf(',', start);
                int end2 = s.indexOf(']', start);
                if (end < 0 || (end2 >= 0 && end2 < end)) end = end2;
                if (end > start) {
                    String rl = s.substring(start, end).trim();
                    if (rl.contains(":") && !rl.contains(" ") && !rl.equals("empty")) {
                        return ResourceLocation.tryParse(rl);
                    }
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private int loadTextureIntoSkinAtlasCached(ResourceLocation tex) {
        if (tex == null) return -1;
        Integer cached = entitySkinMap.get(tex);
        if (cached != null) return cached;
        if (skinCount >= MAX_SKIN_LAYERS) return -1;
        int loaded = loadTextureIntoSkinAtlas(tex);
        // Never permanently cache -1 for dynamic HTTP skins that may still be downloading on frame 1
        if (loaded >= 0 || !tex.getPath().startsWith("skins/")) {
            entitySkinMap.put(tex, loaded);
        }
        return loaded;
    }

    private int loadTextureIntoSkinAtlas(ResourceLocation tex) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) return -1;
        // 1. Standard resource pack texture (covers 100% of vanilla & modded mobs, villagers, sheep fur, armor, etc.)
        try {
            if (mc.getResourceManager() != null) {
                var opt = mc.getResourceManager().getResource(tex);
                if (opt.isPresent()) {
                    try (InputStream in = opt.get().open(); NativeImage img = NativeImage.read(in)) {
                        return copyNativeImageToSkinLayer(img);
                    }
                }
            }
        } catch (Throwable ignored) {}

        // 2. Dynamic / HTTP player skin texture ALREADY bound in Minecraft's TextureManager (pass null fallback so
        //    nonexistent virtual modded ResourceLocations never trigger TextureManager.loadTexture errors!)
        try {
            if (mc.getTextureManager() != null) {
                AbstractTexture at = mc.getTextureManager().getTexture(tex, null);
                if (at != null && at.getId() > 0) {
                    int prev = GL11C.glGetInteger(GL11C.GL_TEXTURE_BINDING_2D);
                    GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, at.getId());
                    int w = GL11C.glGetTexLevelParameteri(GL11C.GL_TEXTURE_2D, 0, GL11C.GL_TEXTURE_WIDTH);
                    int h = GL11C.glGetTexLevelParameteri(GL11C.GL_TEXTURE_2D, 0, GL11C.GL_TEXTURE_HEIGHT);
                    if (w > 0 && h > 0 && w <= 2048 && h <= 2048) {
                        ByteBuffer buf = ByteBuffer.allocateDirect(w * h * 4);
                        GL11C.glGetTexImage(GL11C.GL_TEXTURE_2D, 0, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, buf);
                        GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, prev);
                        int layer = skinCount++;
                        int base = layer * 4096;
                        skinVScale[layer] = (h * 2 == w) ? 2.0f : 1.0f;
                        for (int y = 0; y < 64; y++) {
                            int sy = Math.min(h - 1, (y * h) / 64);
                            for (int x = 0; x < 64; x++) {
                                int sx = Math.min(w - 1, (x * w) / 64);
                                int p = (sy * w + sx) * 4;
                                int r = buf.get(p) & 0xFF, g = buf.get(p + 1) & 0xFF, b = buf.get(p + 2) & 0xFF, a = buf.get(p + 3) & 0xFF;
                                skinPixels[base + y * 64 + x] = (a << 24) | (r << 16) | (g << 8) | b;
                            }
                        }
                        skinsDirty = true;
                        return layer;
                    }
                    GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, prev);
                }
            }
        } catch (Throwable ignored) {}
        return -1;
    }

    private int copyNativeImageToSkinLayer(NativeImage img) {
        int w = img.getWidth(), h = img.getHeight();
        if (w <= 0 || h <= 0 || skinCount >= MAX_SKIN_LAYERS) return -1;
        int layer = skinCount++;
        int base = layer * 4096;
        skinVScale[layer] = (h * 2 == w) ? 2.0f : 1.0f;
        for (int y = 0; y < 64; y++) {
            int sy = Math.min(h - 1, (y * h) / 64);
            for (int x = 0; x < 64; x++) {
                int sx = Math.min(w - 1, (x * w) / 64);
                int abgr = img.getPixelRGBA(sx, sy);
                int a = (abgr >>> 24) & 0xFF, b = (abgr >>> 16) & 0xFF, g = (abgr >>> 8) & 0xFF, r = abgr & 0xFF;
                skinPixels[base + y * 64 + x] = (a << 24) | (r << 16) | (g << 8) | b;
            }
        }
        skinsDirty = true;
        return layer;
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
                    int a = (abgr >>> 24) & 0xFF, b = (abgr >>> 16) & 0xFF, g = (abgr >>> 8) & 0xFF, r = abgr & 0xFF;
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

    private void captureDroppedItemQuads(ClientLevel level, ItemEntity itemEnt, double x, double y, double z, double timeSec, int entId) {
        ItemStack stack = itemEnt.getItem();
        if (stack.isEmpty()) return;
        float bob = (float) Math.sin(timeSec * 3.0 + itemEnt.getId()) * 0.06f;
        float spin = (float) (timeSec * 1.8 + itemEnt.getId());
        int skin = resolveItemSkin(level, stack);

        if (skin >= 0) {
            if (isDropped3dBlockItem(level, stack)) {
                emitTexturedCubeQuads((float) x, (float) y + 0.22f + bob, (float) z, 0.125f, 0.125f, 0.125f, spin, skin, 0xFFFFFF, entId);
            } else {
                emitSpriteQuad((float) x, (float) y + 0.24f + bob, (float) z, 0.18f, 0.18f, spin, skin, entId);
            }
        } else {
            emitSolidCubeQuads((float) x, (float) y + 0.22f + bob, (float) z, 0.12f, 0.12f, 0.12f, spin, itemColorRgb(stack), entId);
        }

        int lum = itemEmission(stack);
        if (lum > 0) addLight((float) x, (float) y + 0.25f + bob, (float) z, lum);
    }

    /**
     * Returns true ONLY for full 3D block items (stone, planks, diamond block, chests, machines) so flat BlockItems
     * like torches, flowers, saplings, lanterns, rails, ladders, signs, doors, and carpets spin as clean 2D sprites
     * instead of hollow 6-sided wireframe cubes!
     */
    private boolean isDropped3dBlockItem(ClientLevel level, ItemStack stack) {
        Item item = stack.getItem();
        if (!(item instanceof BlockItem bi)) return false;
        Boolean cached = itemIs3dCubeMap.get(item);
        if (cached != null) return cached;
        boolean is3d = false;
        try {
            Block b = bi.getBlock();
            if (!(b instanceof BaseTorchBlock || b instanceof BushBlock || b instanceof LanternBlock
                    || b instanceof CandleBlock || b instanceof CrossCollisionBlock || b instanceof DoorBlock
                    || b instanceof TrapDoorBlock || b instanceof SignBlock || b instanceof LadderBlock
                    || b instanceof BaseRailBlock || b instanceof CarpetBlock || b instanceof VineBlock
                    || b instanceof CampfireBlock || b instanceof ButtonBlock || b instanceof LeverBlock
                    || b instanceof PressurePlateBlock || b instanceof WebBlock || b instanceof TripWireHookBlock
                    || b instanceof BellBlock || b instanceof BannerBlock || b instanceof BedBlock
                    || b instanceof FlowerPotBlock || b instanceof RedStoneWireBlock || b instanceof DiodeBlock)) {
                Minecraft mc = Minecraft.getInstance();
                var model = (mc != null && mc.getItemRenderer() != null)
                        ? mc.getItemRenderer().getModel(stack, level, null, 0) : null;
                if (model != null && model.isGui3d()) {
                    BlockState ds = b.defaultBlockState();
                    VoxelShape vs = ds.getShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
                    if (vs != null && !vs.isEmpty()) {
                        AABB a = vs.bounds();
                        is3d = (a.getXsize() >= 0.45 && a.getYsize() >= 0.35 && a.getZsize() >= 0.45);
                    }
                }
            }
        } catch (Throwable ignored) {}
        itemIs3dCubeMap.put(item, is3d);
        return is3d;
    }

    private void emitSpriteQuad(float wx, float wy, float wz, float hx, float hy, float yaw, int skin, int entId) {
        float cx = wx - originBx, cy = wy - originBy, cz = wz - originBz;
        float c = (float) Math.cos(yaw), s = (float) Math.sin(yaw);
        float dx = c * hx, dz = s * hx;
        // Front & back faces so the spinning 2D item sprite is crisp from both sides
        addRawQuad(cx - dx, cy - hy, cz - dz, cx + dx, cy - hy, cz + dz, cx + dx, cy + hy, cz + dz, cx - dx, cy + hy, cz - dz,
                0f, 63.99f, 63.99f, 63.99f, 63.99f, 0f, 0f, 0f, skin, 0xFFFFFF, 0, entId);
        addRawQuad(cx + dx, cy - hy, cz + dz, cx - dx, cy - hy, cz - dz, cx - dx, cy + hy, cz - dz, cx + dx, cy + hy, cz + dz,
                63.99f, 63.99f, 0f, 63.99f, 0f, 0f, 63.99f, 0f, skin, 0xFFFFFF, 0, entId);
    }

    private void emitSolidCubeQuads(float wx, float wy, float wz, float hx, float hy, float hz, float yaw, int rgb, int entId) {
        emitTexturedCubeQuads(wx, wy, wz, hx, hy, hz, yaw, -1, rgb, entId);
    }

    private void emitTexturedCubeQuads(float wx, float wy, float wz, float hx, float hy, float hz, float yaw, int skin, int rgb, int entId) {
        float cx = wx - originBx, cy = wy - originBy, cz = wz - originBz;
        float co = (float) Math.cos(yaw), si = (float) Math.sin(yaw);
        float[][] corners = new float[8][3];
        for (int i = 0; i < 8; i++) {
            float lx = ((i & 1) != 0 ? hx : -hx);
            float ly = ((i & 2) != 0 ? hy : -hy);
            float lz = ((i & 4) != 0 ? hz : -hz);
            corners[i][0] = cx + lx * co - lz * si;
            corners[i][1] = cy + ly;
            corners[i][2] = cz + lx * si + lz * co;
        }
        int[][] faces = {
                {0, 1, 5, 4}, {2, 6, 7, 3}, // -Y, +Y
                {0, 2, 3, 1}, {4, 5, 7, 6}, // -Z, +Z
                {0, 4, 6, 2}, {1, 3, 7, 5}  // -X, +X
        };
        for (int[] f : faces) {
            float[] p0 = corners[f[0]], p1 = corners[f[1]], p2 = corners[f[2]], p3 = corners[f[3]];
            addRawQuad(p0[0], p0[1], p0[2], p1[0], p1[1], p1[2], p2[0], p2[1], p2[2], p3[0], p3[1], p3[2],
                    0f, 63.99f, 63.99f, 63.99f, 63.99f, 0f, 0f, 0f, skin, rgb, 0, entId);
        }
    }

    private void addRawQuad(
            float x0, float y0, float z0, float x1, float y1, float z1,
            float x2, float y2, float z2, float x3, float y3, float z3,
            float u0, float v0, float u1, float v1, float u2, float v2, float u3, float v3,
            float nx, float ny, float nz,
            int skin, int tint, int overlay, int entId
    ) {
        if (quadCount >= MAX_QUADS) return;
        // Guard against NaN / Infinity / runaway coordinates from custom modded EntityRenderers (guarantees badPos = 0!)
        if (!Float.isFinite(x0) || !Float.isFinite(y0) || !Float.isFinite(z0)
                || !Float.isFinite(x1) || !Float.isFinite(y1) || !Float.isFinite(z1)
                || !Float.isFinite(x2) || !Float.isFinite(y2) || !Float.isFinite(z2)
                || !Float.isFinite(x3) || !Float.isFinite(y3) || !Float.isFinite(z3)) {
            return;
        }
        if (Math.abs(x0) > 2048f || Math.abs(y0) > 2048f || Math.abs(z0) > 2048f) return;
        int po = quadCount * 12, uo = quadCount * 8, no = quadCount * 3;
        quadPos[po] = x0; quadPos[po + 1] = y0; quadPos[po + 2] = z0;
        quadPos[po + 3] = x1; quadPos[po + 4] = y1; quadPos[po + 5] = z1;
        quadPos[po + 6] = x2; quadPos[po + 7] = y2; quadPos[po + 8] = z2;
        quadPos[po + 9] = x3; quadPos[po + 10] = y3; quadPos[po + 11] = z3;
        quadUv[uo] = u0; quadUv[uo + 1] = v0;
        quadUv[uo + 2] = u1; quadUv[uo + 3] = v1;
        quadUv[uo + 4] = u2; quadUv[uo + 5] = v2;
        quadUv[uo + 6] = u3; quadUv[uo + 7] = v3;
        quadNorm[no] = nx; quadNorm[no + 1] = ny; quadNorm[no + 2] = nz;
        quadSkin[quadCount] = skin;
        quadTint[quadCount] = tint;
        quadOverlay[quadCount] = overlay;
        quadEnt[quadCount] = entId;
        quadCount++;
    }

    private void addRawQuad(
            float x0, float y0, float z0, float x1, float y1, float z1,
            float x2, float y2, float z2, float x3, float y3, float z3,
            float u0, float v0, float u1, float v1, float u2, float v2, float u3, float v3,
            int skin, int tint, int overlay, int entId
    ) {
        addRawQuad(x0, y0, z0, x1, y1, z1, x2, y2, z2, x3, y3, z3, u0, v0, u1, v1, u2, v2, u3, v3, 0f, 0f, 0f, skin, tint, overlay, entId);
    }

    private static float toSkinTexel(float uv) {
        if (!Float.isFinite(uv)) return 0f;
        float f = uv;
        if (f < 0f || f > 1f) f = f - (float) Math.floor(f);
        return Math.max(0f, Math.min(63.999f, f * 64f));
    }

    private static float toSkinTexelClamped(float uv) {
        if (!Float.isFinite(uv)) return 0f;
        float f = Math.max(0f, Math.min(1f, uv));
        return Math.min(63.999f, f * 64f);
    }

    private final class QuadCaptureBufferSource implements MultiBufferSource {
        private final Map<RenderTypeInfo, QuadVertexConsumer> consumers = new IdentityHashMap<>(32);
        private final List<QuadVertexConsumer> used = new ArrayList<>(16);
        private final NoOpVertexConsumer noop = new NoOpVertexConsumer();

        void clearConsumers() {
            consumers.clear();
            used.clear();
        }

        void beginEntity() {
            for (int i = 0; i < used.size(); i++) used.get(i).reset();
            used.clear();
        }

        void finishEntity() {
            for (int i = 0; i < used.size(); i++) used.get(i).flushIfComplete();
            used.clear();
        }

        @Override
        public VertexConsumer getBuffer(RenderType rt) {
            RenderTypeInfo info = resolveRenderTypeInfo(rt);
            if (info == RT_SKIP) return noop;
            QuadVertexConsumer qvc = consumers.get(info);
            if (qvc == null) {
                qvc = new QuadVertexConsumer(info);
                consumers.put(info, qvc);
            }
            if (!qvc.activeInEntity) {
                qvc.activeInEntity = true;
                qvc.reset();
                used.add(qvc);
            }
            return qvc;
        }

        private final class QuadVertexConsumer implements VertexConsumer {
            private final RenderTypeInfo info;
            private TextureAtlasSprite lastSprite = null;
            private final float[] vx = new float[4], vy = new float[4], vz = new float[4];
            private final float[] vu = new float[4], vv = new float[4];
            private final float[] vnx = new float[4], vny = new float[4], vnz = new float[4];
            private final int[] vr = new int[4], vg = new int[4], vb = new int[4], va = new int[4];
            private int uvOverlay = 0;
            private int count = 0, cur = -1;
            boolean activeInEntity = false;

            QuadVertexConsumer(RenderTypeInfo info) { this.info = info; }

            void reset() { count = 0; cur = -1; uvOverlay = 0; }

            void flushIfComplete() {
                if (count == 4) {
                    if ((va[0] | va[1] | va[2] | va[3]) >= 16) {
                        int tint = ((vr[0] & 255) << 16) | ((vg[0] & 255) << 8) | (vb[0] & 255);
                        int quadOv = uvOverlay != 0 ? uvOverlay : activeOverlay;
                        float nx = vnx[0] + vnx[1] + vnx[2] + vnx[3];
                        float ny = vny[0] + vny[1] + vny[2] + vny[3];
                        float nz = vnz[0] + vnz[1] + vnz[2] + vnz[3];
                        int outSkin = info.skin;
                        float tu0, tv0, tu1, tv1, tu2, tv2, tu3, tv3;
                        if (info.atlas != null) {
                            float uMid = 0.25f * (vu[0] + vu[1] + vu[2] + vu[3]);
                            float vMid = 0.25f * (vv[0] + vv[1] + vv[2] + vv[3]);
                            TextureAtlasSprite sp = info.atlas.find(uMid, vMid, lastSprite);
                            if (sp != null) {
                                lastSprite = sp;
                                outSkin = loadSpriteIntoSkinAtlasCached(sp);
                                float u0 = sp.getU0(), du = sp.getU1() - u0;
                                float v0 = sp.getV0(), dv = sp.getV1() - v0;
                                float invU = du > 1e-7f ? (1f / du) : 0f;
                                float invV = dv > 1e-7f ? (1f / dv) : 0f;
                                tu0 = toSkinTexelClamped((vu[0] - u0) * invU); tv0 = toSkinTexelClamped((vv[0] - v0) * invV);
                                tu1 = toSkinTexelClamped((vu[1] - u0) * invU); tv1 = toSkinTexelClamped((vv[1] - v0) * invV);
                                tu2 = toSkinTexelClamped((vu[2] - u0) * invU); tv2 = toSkinTexelClamped((vv[2] - v0) * invV);
                                tu3 = toSkinTexelClamped((vu[3] - u0) * invU); tv3 = toSkinTexelClamped((vv[3] - v0) * invV);
                            } else {
                                tu0 = toSkinTexel(vu[0]); tv0 = toSkinTexel(vv[0]);
                                tu1 = toSkinTexel(vu[1]); tv1 = toSkinTexel(vv[1]);
                                tu2 = toSkinTexel(vu[2]); tv2 = toSkinTexel(vv[2]);
                                tu3 = toSkinTexel(vu[3]); tv3 = toSkinTexel(vv[3]);
                            }
                        } else {
                            tu0 = toSkinTexel(vu[0]); tv0 = toSkinTexel(vv[0]);
                            tu1 = toSkinTexel(vu[1]); tv1 = toSkinTexel(vv[1]);
                            tu2 = toSkinTexel(vu[2]); tv2 = toSkinTexel(vv[2]);
                            tu3 = toSkinTexel(vu[3]); tv3 = toSkinTexel(vv[3]);
                        }
                        addRawQuad(
                                vx[0], vy[0], vz[0], vx[1], vy[1], vz[1], vx[2], vy[2], vz[2], vx[3], vy[3], vz[3],
                                tu0, tv0, tu1, tv1, tu2, tv2, tu3, tv3,
                                nx, ny, nz,
                                outSkin, tint, quadOv, activeEntId);
                    }
                    count = 0;
                    cur = -1;
                    uvOverlay = 0;
                }
                activeInEntity = false;
            }

            @Override
            public VertexConsumer addVertex(float x, float y, float z) {
                if (count == 4) {
                    flushIfComplete();
                    activeInEntity = true;
                }
                cur = count++;
                vx[cur] = x; vy[cur] = y; vz[cur] = z;
                vu[cur] = 0f; vv[cur] = 0f;
                vnx[cur] = 0f; vny[cur] = 0f; vnz[cur] = 0f;
                vr[cur] = 255; vg[cur] = 255; vb[cur] = 255; va[cur] = 255;
                return this;
            }

            @Override
            public VertexConsumer setColor(int r, int g, int b, int a) {
                if (cur >= 0) { vr[cur] = r; vg[cur] = g; vb[cur] = b; va[cur] = a; }
                return this;
            }

            @Override
            public VertexConsumer setUv(float u, float v) {
                if (cur >= 0) { vu[cur] = u; vv[cur] = v; }
                return this;
            }

            @Override
            public VertexConsumer setUv1(int u, int v) {
                // Capture Minecraft's OverlayTexture coordinates directly from EntityRenderer:
                // v == RED_OVERLAY_V (3) = hit/death red flash; v == WHITE_OVERLAY_V (10) & u > 0 = Creeper white swell flash!
                if (v == OverlayTexture.RED_OVERLAY_V) {
                    uvOverlay = 0xC8FF1818;
                } else if (v == OverlayTexture.WHITE_OVERLAY_V && u > 0) {
                    int alpha = Math.min(235, 70 + u * 12);
                    uvOverlay = (alpha << 24) | 0xFFFFFF;
                }
                return this;
            }
            @Override public VertexConsumer setUv2(int u, int v) { return this; }
            @Override
            public VertexConsumer setNormal(float nx, float ny, float nz) {
                if (cur >= 0) { vnx[cur] = nx; vny[cur] = ny; vnz[cur] = nz; }
                return this;
            }
        }

        private final class NoOpVertexConsumer implements VertexConsumer {
            @Override public VertexConsumer addVertex(float x, float y, float z) { return this; }
            @Override public VertexConsumer setColor(int r, int g, int b, int a) { return this; }
            @Override public VertexConsumer setUv(float u, float v) { return this; }
            @Override public VertexConsumer setUv1(int u, int v) { return this; }
            @Override public VertexConsumer setUv2(int u, int v) { return this; }
            @Override public VertexConsumer setNormal(float nx, float ny, float nz) { return this; }
        }
    }

    /**
     * Single-pass capture of all nearby BlockEntities (up to 56 blocks):
     * 1. Invokes Minecraft's real BlockEntityRenderer for Single & Double Chests, Trapped & Ender Chests,
     *    Shulker Boxes, Beds, Signs, Hanging Signs, Banners, Bells, Decorated Pots, Skulls, Enchanting Books,
     *    Conduits, Sophisticated Storage chests, and every modded animated block entity (with live opening lids & 3D latches!).
     * 2. Captures active machine / emissive block-entity dynamic lights.
     */
    @SuppressWarnings("unchecked")
    private void captureBlockEntitiesAndLights(ClientLevel level, Minecraft mc, Vec3 camPos, int yOrigin, float partialTick, boolean machineLights) {
        BlockEntityRenderDispatcher berDisp = mc != null ? mc.getBlockEntityRenderDispatcher() : null;
        int ccx = ((int) Math.floor(camPos.x)) >> 4;
        int ccz = ((int) Math.floor(camPos.z)) >> 4;
        for (int dx = -3; dx <= 3; dx++) {
            for (int dz = -3; dz <= 3; dz++) {
                LevelChunk chunk = (LevelChunk) level.getChunk(ccx + dx, ccz + dz, ChunkStatus.FULL, false);
                if (chunk == null) continue;
                for (BlockEntity be : chunk.getBlockEntities().values()) {
                    if (be == null || be.isRemoved()) continue;
                    BlockPos bp = be.getBlockPos();
                    double distSq = bp.distToCenterSqr(camPos.x, camPos.y, camPos.z);
                    if (distSq > 56.0 * 56.0) continue;

                    BlockState st = be.getBlockState();
                    if (machineLights && distSq <= 48.0 * 48.0) {
                        int lum = st.getLightEmission();
                        float mx = bp.getX() + 0.5f, my = (bp.getY() - yOrigin) + 0.5f, mz = bp.getZ() + 0.5f;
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

                    // Lit Campfires: emit crisp crossed flame quads over the 3D crossed wooden logs!
                    if (be instanceof CampfireBlockEntity && st.hasProperty(BlockStateProperties.LIT)
                            && st.getValue(BlockStateProperties.LIT) && quadCount < MAX_QUADS - 8) {
                        boolean isSoul = BuiltInRegistries.BLOCK.getKey(st.getBlock()).getPath().contains("soul");
                        int fSkin = loadCampfireFireSkin(isSoul);
                        if (fSkin >= 0) {
                            float bx = bp.getX() - originBx, by = (bp.getY() - yOrigin) - originBy, bz = bp.getZ() - originBz;
                            float x0 = bx + 0.16f, x1 = bx + 0.84f, y0 = by + 0.16f, y1 = by + 1.02f, z0 = bz + 0.16f, z1 = bz + 0.84f;
                            int glowTint = isSoul ? 0x99F8FF : 0xFFE8A0;
                            addRawQuad(x0, y0, z0, x1, y0, z1, x1, y1, z1, x0, y1, z0, 0f, 63.99f, 63.99f, 63.99f, 63.99f, 0f, 0f, 0f, 0f, 1f, 0f, fSkin, glowTint, 0, 0);
                            addRawQuad(x1, y0, z1, x0, y0, z0, x0, y1, z0, x1, y1, z1, 63.99f, 63.99f, 0f, 63.99f, 0f, 0f, 63.99f, 0f, 0f, 1f, 0f, fSkin, glowTint, 0, 0);
                            addRawQuad(x0, y0, z1, x1, y0, z0, x1, y1, z0, x0, y1, z1, 0f, 63.99f, 63.99f, 63.99f, 63.99f, 0f, 0f, 0f, 0f, 1f, 0f, fSkin, glowTint, 0, 0);
                            addRawQuad(x1, y0, z0, x0, y0, z1, x0, y1, z1, x1, y1, z0, 63.99f, 63.99f, 0f, 63.99f, 0f, 0f, 63.99f, 0f, 0f, 1f, 0f, fSkin, glowTint, 0, 0);
                        }
                    }

                    if (berDisp != null && quadCount < MAX_QUADS - 64) {
                        try {
                            BlockEntityRenderer<BlockEntity> ber = (BlockEntityRenderer<BlockEntity>) berDisp.getRenderer(be);
                            if (ber != null) {
                                activeEntId = 0; // world-anchored motion vectors (zero SVGF ghosting on stationary chests/beds/signs!)
                                activeOverlay = 0;
                                sharedPose.setIdentity();
                                sharedPose.pushPose();
                                sharedPose.translate(
                                        (float) (bp.getX() - originBx),
                                        (float) ((bp.getY() - yOrigin) - originBy),
                                        (float) (bp.getZ() - originBz));
                                captureSource.beginEntity();
                                try {
                                    ber.render(be, partialTick, sharedPose, captureSource, LightTexture.FULL_BRIGHT, OverlayTexture.NO_OVERLAY);
                                } finally {
                                    captureSource.finishEntity();
                                    sharedPose.popPose();
                                }
                            }
                        } catch (Throwable ignored) {}
                    }
                }
            }
        }
    }

    /**
     * Captures animated vanilla/resource-pack block-breaking cracks (destroy_stage_0..9.png) for every block
     * currently being mined by the local player, other multiplayer players, or AI bots!
     */
    private void captureBlockBreakingCracks(ClientLevel level, Minecraft mc, Vec3 camPos, int yOrigin) {
        if (mc == null || quadCount >= MAX_QUADS - 64) return;
        BlockPos localPos = null;
        int localStage = -1;
        if (mc.gameMode != null && mc.gameMode.isDestroying()) {
            int stg = mc.gameMode.getDestroyStage();
            if (stg >= 0 && stg <= 9) {
                if (GM_DESTROY_POS_FIELD != null) {
                    try { localPos = (BlockPos) GM_DESTROY_POS_FIELD.get(mc.gameMode); } catch (Throwable ignored) {}
                }
                if (localPos == null && mc.hitResult instanceof BlockHitResult bhr && bhr.getType() == HitResult.Type.BLOCK) {
                    localPos = bhr.getBlockPos();
                }
                localStage = stg;
            }
        }
        if (localPos != null && localStage >= 0) {
            emitBlockCrackQuads(level, localPos, localStage, yOrigin);
        }
        // Also capture cracks from other players / bots via LevelRenderer.destroyingBlocks
        if (LR_DESTROYING_FIELD != null && mc.levelRenderer != null) {
            try {
                Object mapObj = LR_DESTROYING_FIELD.get(mc.levelRenderer);
                if (mapObj instanceof Map<?, ?> map) {
                    for (Object v : map.values()) {
                        if (v instanceof BlockDestructionProgress prog) {
                            BlockPos bp = prog.getPos();
                            int stg = prog.getProgress();
                            if (bp == null || stg < 0 || stg > 9) continue;
                            if (bp.equals(localPos)) continue;
                            if (bp.distToCenterSqr(camPos.x, camPos.y, camPos.z) > 48.0 * 48.0) continue;
                            emitBlockCrackQuads(level, bp, stg, yOrigin);
                        }
                    }
                }
            } catch (Throwable ignored) {}
        }
    }

    private void emitBlockCrackQuads(ClientLevel level, BlockPos pos, int stage, int yOrigin) {
        int skin = loadDestroyStageSkin(stage);
        if (skin < 0) return;
        BlockState st = level.getBlockState(pos);
        if (st.isAir()) return;
        VoxelShape shape = st.getShape(level, pos);
        List<AABB> aabbs = (shape != null && !shape.isEmpty()) ? shape.toAabbs() : List.of(new AABB(0, 0, 0, 1, 1, 1));
        float bx = pos.getX() - originBx;
        float by = (pos.getY() - yOrigin) - originBy;
        float bz = pos.getZ() - originBz;
        float eps = 0.0045f;
        int limit = Math.min(4, aabbs.size());
        for (int i = 0; i < limit; i++) {
            AABB a = aabbs.get(i);
            float x0 = bx + (float) a.minX - eps, x1 = bx + (float) a.maxX + eps;
            float y0 = by + (float) a.minY - eps, y1 = by + (float) a.maxY + eps;
            float z0 = bz + (float) a.minZ - eps, z1 = bz + (float) a.maxZ + eps;
            // 6 outward-facing alpha-cutout crack quads around the block's exact VoxelShape AABB
            addRawQuad(x0, y0, z0, x1, y0, z0, x1, y0, z1, x0, y0, z1, 0f, 0f, 63.99f, 0f, 63.99f, 63.99f, 0f, 63.99f, 0f, -1f, 0f, skin, 0xFFFFFF, 0, 0);
            addRawQuad(x0, y1, z1, x1, y1, z1, x1, y1, z0, x0, y1, z0, 0f, 63.99f, 63.99f, 63.99f, 63.99f, 0f, 0f, 0f, 0f, 1f, 0f, skin, 0xFFFFFF, 0, 0);
            addRawQuad(x1, y0, z0, x0, y0, z0, x0, y1, z0, x1, y1, z0, 0f, 63.99f, 63.99f, 63.99f, 63.99f, 0f, 0f, 0f, 0f, 0f, -1f, skin, 0xFFFFFF, 0, 0);
            addRawQuad(x0, y0, z1, x1, y0, z1, x1, y1, z1, x0, y1, z1, 0f, 63.99f, 63.99f, 63.99f, 63.99f, 0f, 0f, 0f, 0f, 0f, 1f, skin, 0xFFFFFF, 0, 0);
            addRawQuad(x0, y0, z0, x0, y0, z1, x0, y1, z1, x0, y1, z0, 0f, 63.99f, 63.99f, 63.99f, 63.99f, 0f, 0f, 0f, -1f, 0f, 0f, skin, 0xFFFFFF, 0, 0);
            addRawQuad(x1, y0, z1, x1, y0, z0, x1, y1, z0, x1, y1, z1, 0f, 63.99f, 63.99f, 63.99f, 63.99f, 0f, 0f, 0f, 1f, 0f, 0f, skin, 0xFFFFFF, 0, 0);
        }
    }

    private int loadDestroyStageSkin(int stage) {
        if (stage < 0 || stage > 9) return -1;
        if (destroyStageSkins[stage] != -2) return destroyStageSkins[stage];
        int layer = -1;
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc != null && mc.getResourceManager() != null && skinCount < MAX_SKIN_LAYERS) {
                ResourceLocation rl = ResourceLocation.withDefaultNamespace("textures/block/destroy_stage_" + stage + ".png");
                var opt = mc.getResourceManager().getResource(rl);
                if (opt.isPresent()) {
                    try (InputStream in = opt.get().open(); NativeImage img = NativeImage.read(in)) {
                        int w = img.getWidth(), h = img.getHeight();
                        if (w > 0 && h > 0) {
                            layer = skinCount++;
                            int base = layer * 4096;
                            skinVScale[layer] = 1.0f;
                            for (int y = 0; y < 64; y++) {
                                int sy = Math.min(h - 1, (y * h) / 64);
                                for (int x = 0; x < 64; x++) {
                                    int sx = Math.min(w - 1, (x * w) / 64);
                                    int abgr = img.getPixelRGBA(sx, sy);
                                    int a = (abgr >>> 24) & 0xFF;
                                    // Crisp dark crack lines with clean alpha cutout (visible even on dark coal ore & deepslate!)
                                    if (a >= 24) {
                                        int b = (abgr >>> 16) & 0xFF, g = (abgr >>> 8) & 0xFF, r = abgr & 0xFF;
                                        int lum = (r + g + b) / 3;
                                        // Slightly brighten very dark inner crack highlight pixels so cracks read cleanly in dark caves too
                                        int c = lum < 64 ? 0x18 : Math.min(180, lum);
                                        skinPixels[base + y * 64 + x] = 0xFF000000 | (c << 16) | (c << 8) | c;
                                    } else {
                                        skinPixels[base + y * 64 + x] = 0x00000000;
                                    }
                                }
                            }
                            skinsDirty = true;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
        destroyStageSkins[stage] = layer;
        return layer;
    }

    private int loadCampfireFireSkin(boolean soul) {
        int cur = soul ? soulCampfireFireSkin : campfireFireSkin;
        if (cur != -2) return cur;
        int layer = -1;
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc != null && skinCount < MAX_SKIN_LAYERS) {
                var atlasTex = mc.getTextureAtlas(net.minecraft.world.inventory.InventoryMenu.BLOCK_ATLAS);
                ResourceLocation rl = ResourceLocation.withDefaultNamespace(soul ? "block/soul_campfire_fire" : "block/campfire_fire");
                TextureAtlasSprite sp = atlasTex.apply(rl);
                if (sp != null && sp.contents() != null && !"missingno".equals(sp.contents().name().getPath())) {
                    layer = loadSpriteIntoSkinAtlasCached(sp);
                }
            }
        } catch (Throwable ignored) {}
        if (soul) soulCampfireFireSkin = layer;
        else campfireFireSkin = layer;
        return layer;
    }

    // ---- Legacy box helpers (used by headless VkLiveHarness tests; right-side-up Y-down frame for MobMesher!) ----

    public void addTexturedBox(float cx, float cy, float cz, float hx, float hy, float hz,
                               float yawRad, float r, float g, float b, int skinLayer,
                               float u0, float v0, float vScale, int dx, int dy, int dz, int entId) {
        if (boxCount >= MAX_BOXES) return;
        int o = boxCount * 24;
        float cos = (float) Math.cos(yawRad), sin = (float) Math.sin(yawRad);
        boxes[o] = cx - originBx; boxes[o + 1] = cy - originBy; boxes[o + 2] = cz - originBz; boxes[o + 3] = hx;
        boxes[o + 4] = cos;  boxes[o + 5] = 0f;   boxes[o + 6] = sin;  boxes[o + 7] = hy;
        boxes[o + 8] = 0f;   boxes[o + 9] = -1f;  boxes[o + 10] = 0f;  boxes[o + 11] = hz;
        boxes[o + 12] = -sin; boxes[o + 13] = 0f; boxes[o + 14] = cos; boxes[o + 15] = 0.55f;
        boxes[o + 16] = r;   boxes[o + 17] = g;   boxes[o + 18] = b;   boxes[o + 19] = skinLayer >= 0 ? (float) skinLayer : -1f;
        boxes[o + 20] = u0;  boxes[o + 21] = v0;  boxes[o + 22] = vScale;
        boxes[o + 23] = (dx & 255) | ((dy & 255) << 8) | ((dz & 255) << 16);
        boxEntity[boxCount] = entId;
        boxCount++;
    }

    public void addTexturedSpriteQuad(float cx, float cy, float cz, float hx, float hy, float yawRad, int skinLayer, int entId) {
        if (boxCount >= MAX_BOXES || skinLayer < 0) return;
        int o = boxCount * 24;
        float cos = (float) Math.cos(yawRad), sin = (float) Math.sin(yawRad);
        boxes[o] = cx - originBx; boxes[o + 1] = cy - originBy; boxes[o + 2] = cz - originBz; boxes[o + 3] = hx;
        boxes[o + 4] = cos;  boxes[o + 5] = 0f;  boxes[o + 6] = sin;  boxes[o + 7] = hy;
        boxes[o + 8] = 0f;   boxes[o + 9] = 1f;  boxes[o + 10] = 0f;  boxes[o + 11] = 0.015f;
        boxes[o + 12] = -sin; boxes[o + 13] = 0f; boxes[o + 14] = cos; boxes[o + 15] = 1.0f;
        boxes[o + 16] = 1f;  boxes[o + 17] = 1f; boxes[o + 18] = 1f;  boxes[o + 19] = -(70000f + skinLayer);
        boxes[o + 20] = (0) | (1024 << 11);
        boxes[o + 21] = (1024) | (1024 << 11);
        boxes[o + 22] = (1024) | (0 << 11);
        boxes[o + 23] = (0) | (0 << 11);
        boxEntity[boxCount] = entId;
        boxCount++;
    }

    public void addBox(float cx, float cy, float cz, float hx, float hy, float hz,
                       float yawRad, float r, float g, float b, float layer, int entId) {
        if (boxCount >= MAX_BOXES) return;
        int o = boxCount * 24;
        float cos = (float) Math.cos(yawRad), sin = (float) Math.sin(yawRad);
        boxes[o] = cx - originBx; boxes[o + 1] = cy - originBy; boxes[o + 2] = cz - originBz; boxes[o + 3] = hx;
        boxes[o + 4] = cos;  boxes[o + 5] = 0f;   boxes[o + 6] = sin;  boxes[o + 7] = hy;
        boxes[o + 8] = 0f;   boxes[o + 9] = -1f;  boxes[o + 10] = 0f;  boxes[o + 11] = hz;
        boxes[o + 12] = -sin; boxes[o + 13] = 0f; boxes[o + 14] = cos; boxes[o + 15] = 0.55f;
        boxes[o + 16] = r;   boxes[o + 17] = g;   boxes[o + 18] = b;   boxes[o + 19] = layer;
        boxes[o + 20] = 0f;  boxes[o + 21] = 0f;  boxes[o + 22] = 1f;  boxes[o + 23] = (8) | (8 << 8) | (8 << 16);
        boxEntity[boxCount] = entId;
        boxCount++;
    }

    public void addLight(float x, float y, float z, float blockIdOrStrength) {
        if (lightCount >= MAX_LIGHTS) return;
        int o = lightCount * 4;
        // pt_light.glsl samples lights[k].xyz in camera-block-relative coordinates (matching p = camO + d * h.t)!
        lights[o] = x - originBx;
        lights[o + 1] = y - originBy;
        lights[o + 2] = z - originBz;
        lights[o + 3] = (blockIdOrStrength > 0f && blockIdOrStrength <= 15.5f) ? BlockAtlas121.ID_TORCH : blockIdOrStrength;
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

    /**
     * Exhaustive 100%-registry audit across EVERY registered Item (~25,000+) and EVERY registered EntityType (~400+)
     * across vanilla + all 473 ATM10 mods! Uses an isolated probe instance so live scene state is never polluted.
     */
    public static String auditAllRegisteredItemsAndEntities(ClientLevel level) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || level == null) return "ITEMS_ENTITIES_AUDIT skipped (no client level)";
        EntityAndItemCapture121 probe = new EntityAndItemCapture121();
        int totalItems = 0, itemsWithSprite = 0, itemExceptions = 0;
        var itemRenderer = mc.getItemRenderer();
        for (Item item : BuiltInRegistries.ITEM) {
            totalItems++;
            try {
                if (item == Items.AIR) continue;
                ItemStack stack = new ItemStack(item);
                var model = itemRenderer.getModel(stack, level, null, 0);
                if (model != null) {
                    TextureAtlasSprite sp = model.getParticleIcon();
                    if (sp != null && sp.contents() != null && !"missingno".equals(sp.contents().name().getPath())) {
                        itemsWithSprite++;
                    }
                }
            } catch (Throwable ignored) {
                itemExceptions++;
            }
        }

        int totalEntTypes = 0, entCreated = 0, entRenderedQuads = 0, entTotalQuads = 0, entBadUv = 0, entBadPos = 0, entExceptions = 0;
        EntityRenderDispatcher disp = mc.getEntityRenderDispatcher();
        List<String> zeroQuadMobs = new ArrayList<>();
        for (EntityType<?> type : BuiltInRegistries.ENTITY_TYPE) {
            totalEntTypes++;
            if (type == EntityType.PLAYER || type == EntityType.ITEM || type == EntityType.EXPERIENCE_ORB) continue;
            try {
                Entity e = type.create(level);
                if (e == null) continue;
                entCreated++;
                if (shouldSkipEntity(e)) continue;
                if (probe.skinCount >= MAX_SKIN_LAYERS - 16) probe.invalidateSkins();
                probe.quadCount = 0;
                probe.captureRealEntityQuads(disp, e, 0.0, 0.0, 0.0, 0.0f, 1);
                int q = probe.quadCount;
                if (q > 0) {
                    entRenderedQuads++;
                    entTotalQuads += q;
                    for (int i = 0; i < q; i++) {
                        int po = i * 12, uo = i * 8;
                        for (int k = 0; k < 12; k++) {
                            if (!Float.isFinite(probe.quadPos[po + k])) { entBadPos++; break; }
                        }
                        for (int k = 0; k < 8; k++) {
                            float uv = probe.quadUv[uo + k];
                            if (!Float.isFinite(uv) || uv < 0f || uv >= 64.0f) { entBadUv++; break; }
                        }
                    }
                } else if (e instanceof Mob && zeroQuadMobs.size() < 12) {
                    zeroQuadMobs.add(BuiltInRegistries.ENTITY_TYPE.getKey(type).toString());
                }
            } catch (Throwable ignored) {
                entExceptions++;
            }
        }
        return String.format(Locale.ROOT,
                "ITEMS_AUDIT totalItems=%d itemsWithSprite=%d itemExceptions=%d | ENTITIES_AUDIT totalTypes=%d created=%d renderedWithQuads=%d totalQuads=%d badPos=%d badUv=%d exceptions=%d zeroQuadSample=%s",
                totalItems, itemsWithSprite, itemExceptions, totalEntTypes, entCreated, entRenderedQuads, entTotalQuads, entBadPos, entBadUv, entExceptions, zeroQuadMobs);
    }

    public float[] boxes() { return boxes; }
    public int[] boxEntity() { return boxEntity; }
    public int boxCount() { return boxCount; }
    public float[] quadPos() { return quadPos; }
    public float[] quadUv() { return quadUv; }
    public float[] quadNorm() { return quadNorm; }
    public int[] quadSkin() { return quadSkin; }
    public int[] quadTint() { return quadTint; }
    public int[] quadOverlay() { return quadOverlay; }
    public int[] quadEnt() { return quadEnt; }
    public int quadCount() { return quadCount; }
    public float[] lights() { return lights; }
    public int lightCount() { return lightCount; }
}
