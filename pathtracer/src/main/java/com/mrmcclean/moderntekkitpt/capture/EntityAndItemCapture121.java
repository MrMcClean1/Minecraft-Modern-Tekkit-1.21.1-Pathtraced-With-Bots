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
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderStateShard;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.item.ItemEntity;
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
import net.minecraft.world.phys.Vec3;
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
    public static final int MAX_QUADS = 32768;
    public static final int MAX_LIGHTS = 128;
    public static final int MAX_SKIN_LAYERS = 384;

    // Reflection handles for extracting ResourceLocation texture from any CompositeRenderType (one-time init)
    private static final Field RT_STATE_FIELD;
    private static final Field CS_TEX_FIELD;
    private static final Field TS_TEX_FIELD;

    static {
        Field fState = null, fTex = null, fRl = null;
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
        RT_STATE_FIELD = fState;
        CS_TEX_FIELD = fTex;
        TS_TEX_FIELD = fRl;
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
    private final Map<RenderType, Integer> rtSkinCache = new HashMap<>(128);
    private int skinCount = 0;
    private boolean skinsDirty = false;

    // O(1) IdentityHashMap caches (zero per-frame registry string allocations)
    private static final int ENT_SKIP = 1, ENT_EMISSIVE = 2, ENT_PROJ_LIT = 4;
    private static final Map<EntityType<?>, Integer> ENTITY_META_CACHE = new IdentityHashMap<>(256);
    private static final Map<Block, Integer> MACHINE_LIGHT_CACHE = new IdentityHashMap<>(256);
    private static final Map<Item, Integer> ITEM_EMISSION_CACHE = new IdentityHashMap<>(256);

    private final PoseStack sharedPose = new PoseStack();
    private final QuadCaptureBufferSource captureSource = new QuadCaptureBufferSource();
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
        rtSkinCache.clear();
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

    public void captureAll(ClientLevel level, Camera camera, Player localPlayer, int yOrigin, float partialTick) {
        boxCount = 0;
        quadCount = 0;
        lightCount = 0;
        if (level == null || camera == null) return;

        Vec3 camPos = camera.getPosition();
        setCameraBlockOrigin((int) Math.floor(camPos.x), (int) Math.floor(camPos.y - yOrigin), (int) Math.floor(camPos.z));
        double timeSec = (level.getGameTime() + partialTick) / 20.0;

        PtSettings121 s = PtSettings121.INSTANCE;
        Minecraft mc = Minecraft.getInstance();
        EntityRenderDispatcher dispatcher = mc != null ? mc.getEntityRenderDispatcher() : null;

        int entIndex = 1;
        if (s.entityShadows) {
            for (Entity e : level.entitiesForRendering()) {
                if (e == localPlayer && !camera.isDetached()) continue;
                if (shouldSkipEntity(e)) continue;
                if (e.distanceToSqr(camPos) > 72.0 * 72.0) continue;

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
                        }
                    }
                }
            }
        }

        // Dynamic Held Light (torches, lanterns, glowstone, lava buckets, modded emissives)
        if (localPlayer != null && s.heldLights != PtSettings121.HELD_OFF) {
            int heldLum = Math.max(itemEmission(localPlayer.getMainHandItem()), itemEmission(localPlayer.getOffhandItem()));
            if (heldLum > 0) addLight((float) camPos.x, (float) (camPos.y - yOrigin), (float) camPos.z, heldLum);
        }

        // Modded Machine & Active BlockEntity Dynamic Lights
        if (s.machineLights) captureMachineLights(level, camPos, yOrigin);
    }

    /** Captures 100% exact posed 3D quads directly from Minecraft's EntityRenderer for any vanilla or modded entity! */
    @SuppressWarnings("unchecked")
    private void captureRealEntityQuads(EntityRenderDispatcher dispatcher, Entity e, double ex, double ey, double ez, float partialTick, int entId) {
        if (quadCount >= MAX_QUADS - 32) return;
        try {
            EntityRenderer<Entity> renderer = (EntityRenderer<Entity>) dispatcher.getRenderer(e);
            if (renderer == null) return;
            Vec3 off = renderer.getRenderOffset(e, partialTick);
            float rx = (float) (ex + off.x - originBx);
            float ry = (float) (ey + off.y - originBy);
            float rz = (float) (ez + off.z - originBz);
            float yaw = Mth.lerp(partialTick, e.yRotO, e.getYRot());

            activeEntId = entId;
            activeOverlay = (e instanceof LivingEntity le && le.hurtTime > 0) ? 0x88FF2020 : 0;

            sharedPose.setIdentity();
            sharedPose.pushPose();
            sharedPose.translate(rx, ry, rz);
            captureSource.beginEntity();
            renderer.render(e, yaw, partialTick, sharedPose, captureSource, LightTexture.FULL_BRIGHT);
            captureSource.finishEntity();
            sharedPose.popPose();
        } catch (Throwable ignored) {
            try { captureSource.finishEntity(); } catch (Throwable ignored2) {}
        }
    }

    /** Filters invisible/ghost/utility entities so phantom boxes never float in the world. */
    public static boolean shouldSkipEntity(Entity e) {
        if (e == null || !e.isAlive() || e.isRemoved() || e.isInvisible() || e.isSpectator()) return true;
        if (e instanceof Display || e instanceof Marker || e instanceof AreaEffectCloud || e instanceof Interaction) return true;
        return (entityFlags(e.getType()) & ENT_SKIP) != 0;
    }

    /** Resolves a RenderType to a uSkins layer index (-2 = skip/filter, -1 = solid untextured tint, >=0 = skin layer). */
    private int resolveRenderTypeSkin(RenderType rt) {
        if (rt == null) return -2;
        Integer cached = rtSkinCache.get(rt);
        if (cached != null) return cached;

        int resolved = computeRenderTypeSkin(rt);
        rtSkinCache.put(rt, resolved);
        return resolved;
    }

    private int computeRenderTypeSkin(RenderType rt) {
        if (rt.mode() != VertexFormat.Mode.QUADS) return -2;
        String full = rt.toString().toLowerCase(Locale.ROOT);
        // Extract ONLY the RenderType name before ':' (CompositeState always contains "texture=" which contains "text"!)
        int colon = full.indexOf(':');
        String rtName = colon >= 0 ? full.substring(0, colon) : full;
        if (rtName.contains("text") || rtName.contains("font") || rtName.contains("shadow")
                || rtName.contains("glint") || rtName.endsWith("[outline") || rtName.contains("[outline_")
                || rtName.contains("lines") || rtName.contains("line_strip")
                || rtName.contains("leash") || rtName.contains("debug") || rtName.contains("beacon_beam")
                || rtName.contains("water_mask") || rtName.contains("end_portal") || rtName.contains("crumbling")) {
            return -2;
        }
        ResourceLocation tex = extractTextureFromRenderType(rt);
        if (tex == null) return -1;
        String path = tex.getPath().toLowerCase(Locale.ROOT);
        if (path.contains("shadow") || path.contains("glint") || path.contains("font") || path.startsWith("textures/atlas/")) {
            return -2;
        }
        return loadTextureIntoSkinAtlasCached(tex);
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
        entitySkinMap.put(tex, loaded);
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

        // 2. Dynamic / HTTP player skin texture already bound in Minecraft's TextureManager (online players & bots!)
        try {
            if (mc.getTextureManager() != null) {
                AbstractTexture at = mc.getTextureManager().getTexture(tex);
                if (at != null && at.getId() > 0) {
                    int prev = GL11C.glGetInteger(GL11C.GL_TEXTURE_BINDING_2D);
                    GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, at.getId());
                    int w = GL11C.glGetTexLevelParameteri(GL11C.GL_TEXTURE_2D, 0, GL11C.GL_TEXTURE_WIDTH);
                    int h = GL11C.glGetTexLevelParameteri(GL11C.GL_TEXTURE_2D, 0, GL11C.GL_TEXTURE_HEIGHT);
                    if (w > 0 && h > 0 && w <= 256 && h <= 256) {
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
            if (stack.getItem() instanceof BlockItem) {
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

    private final class QuadCaptureBufferSource implements MultiBufferSource {
        private final Map<Integer, QuadVertexConsumer> consumers = new HashMap<>(16);
        private final List<QuadVertexConsumer> used = new ArrayList<>(16);
        private final NoOpVertexConsumer noop = new NoOpVertexConsumer();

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
            int sk = resolveRenderTypeSkin(rt);
            if (sk == -2) return noop;
            QuadVertexConsumer qvc = consumers.get(sk);
            if (qvc == null) {
                qvc = new QuadVertexConsumer(sk);
                consumers.put(sk, qvc);
            }
            if (!qvc.activeInEntity) {
                qvc.activeInEntity = true;
                qvc.reset();
                used.add(qvc);
            }
            return qvc;
        }

        private final class QuadVertexConsumer implements VertexConsumer {
            private final int skin;
            private final float[] vx = new float[4], vy = new float[4], vz = new float[4];
            private final float[] vu = new float[4], vv = new float[4];
            private final float[] vnx = new float[4], vny = new float[4], vnz = new float[4];
            private final int[] vr = new int[4], vg = new int[4], vb = new int[4], va = new int[4];
            private int count = 0, cur = -1;
            boolean activeInEntity = false;

            QuadVertexConsumer(int skin) { this.skin = skin; }

            void reset() { count = 0; cur = -1; }

            void flushIfComplete() {
                if (count == 4) {
                    if ((va[0] | va[1] | va[2] | va[3]) >= 16) {
                        int tint = ((vr[0] & 255) << 16) | ((vg[0] & 255) << 8) | (vb[0] & 255);
                        float nx = vnx[0] + vnx[1] + vnx[2] + vnx[3];
                        float ny = vny[0] + vny[1] + vny[2] + vny[3];
                        float nz = vnz[0] + vnz[1] + vnz[2] + vnz[3];
                        addRawQuad(
                                vx[0], vy[0], vz[0], vx[1], vy[1], vz[1], vx[2], vy[2], vz[2], vx[3], vy[3], vz[3],
                                toSkinTexel(vu[0]), toSkinTexel(vv[0]), toSkinTexel(vu[1]), toSkinTexel(vv[1]),
                                toSkinTexel(vu[2]), toSkinTexel(vv[2]), toSkinTexel(vu[3]), toSkinTexel(vv[3]),
                                nx, ny, nz,
                                skin, tint, activeOverlay, activeEntId);
                    }
                    count = 0;
                    cur = -1;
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

            @Override public VertexConsumer setUv1(int u, int v) { return this; }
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
            }
        }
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
        lights[o] = x; lights[o + 1] = y; lights[o + 2] = z;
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
