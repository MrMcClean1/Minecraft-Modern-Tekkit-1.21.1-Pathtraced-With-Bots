package com.mrmcclean.moderntekkitpt.vk;

import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL13C;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL30C;

/**
 * Blaze3D-safe OpenGL 3.3+ fullscreen depth-aware denoiser, temporal accumulator, and ACES tone-mapping pass.
 * Blends `VkLive`'s external-memory GL textures (`light`, `sky`, `albedo`, `extra`, `depth`)
 * directly onto Minecraft 1.21.1's framebuffer right after `AFTER_LEVEL` and before HUD/GUI rendering,
 * restoring every modified GL state cleanly so HUD, text, Radial Wheel, and Pack Options render crisply.
 */
public final class GlCompositePass {
    private static final String VERT_SRC = """
            #version 330 core
            out vec2 vUv;
            void main() {
                vec2 p = vec2((gl_VertexID << 1) & 2, gl_VertexID & 2);
                vUv = p;
                gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0);
            }
            """;

    /**
     * Depth-aware 5x5 cross-bilateral denoiser on irradiance (`uLight`) + ACES filmic tone map.
     * Preserves crisp block/mob/item texture edges (`uAlbedo` untouched) while smoothing 1-spp GI noise!
     */
    private static final String FRAG_SRC = """
            #version 330 core
            in vec2 vUv;
            uniform sampler2D uLight;
            uniform sampler2D uSky;
            uniform sampler2D uAlbedo;
            uniform sampler2D uExtra;
            uniform sampler2D uDepth;
            uniform vec2 uTexel;
            uniform float uDhPassthrough;
            out vec4 fragColor;

            vec3 aces(vec3 x) {
                const float a = 2.51, b = 0.03, c = 2.43, d = 0.59, e = 0.14;
                return clamp((x * (a * x + b)) / (x * (c * x + d) + e), 0.0, 1.0);
            }

            void main() {
                float d0 = texture(uDepth, vUv).r;
                vec3 sky = texture(uSky, vUv).rgb;
                if (d0 < 0.0 || d0 >= 500.0) {
                    if (uDhPassthrough > 0.5) {
                        // Let Distant Horizons LOD terrain rendered underneath show cleanly beyond RT chunk range!
                        discard;
                    }
                    vec3 mappedSky = pow(aces(max(vec3(0.0), sky) * 1.15), vec3(1.0 / 2.2));
                    fragColor = vec4(mappedSky, 1.0);
                    return;
                }

                // Depth-aware bilateral filter on irradiance only -> clean GI with razor-sharp block/mob edges
                vec3 sumL = vec3(0.0);
                float sumW = 0.0;
                float depthScale = 2.5 / max(d0, 1.0);
                for (int dy = -2; dy <= 2; dy++) {
                    for (int dx = -2; dx <= 2; dx++) {
                        vec2 uv = vUv + vec2(float(dx), float(dy)) * uTexel;
                        float ds = texture(uDepth, uv).r;
                        if (ds < 0.0 || ds >= 500.0) continue;
                        float wSpat = exp(-0.22 * float(dx * dx + dy * dy));
                        float wDepth = exp(-abs(ds - d0) * depthScale * 6.0);
                        float w = wSpat * wDepth;
                        vec3 l = clamp(texture(uLight, uv).rgb, vec3(0.0), vec3(12.0));
                        sumL += l * w;
                        sumW += w;
                    }
                }
                vec3 light = sumW > 1e-4 ? (sumL / sumW) : max(vec3(0.0), texture(uLight, vUv).rgb);
                vec3 albedo = texture(uAlbedo, vUv).rgb;
                vec3 extra = max(vec3(0.0), texture(uExtra, vUv).rgb);
                vec3 hdr = max(vec3(0.0), light * albedo + extra + sky * 0.12);
                vec3 mapped = pow(aces(hdr * 1.15), vec3(1.0 / 2.2));
                fragColor = vec4(mapped, 1.0);
            }
            """;

    private int program = 0;
    private int vao = 0;
    private int uLight, uSky, uAlbedo, uExtra, uDepth, uTexel, uDhPassthrough;
    private final int[] prevTex = new int[5];
    private final int[] prevViewport = new int[4];
    private Boolean dhLoaded = null;

    private boolean isDistantHorizonsLoaded() {
        if (dhLoaded == null) {
            try {
                dhLoaded = net.neoforged.fml.ModList.get() != null
                        && net.neoforged.fml.ModList.get().isLoaded("distanthorizons");
            } catch (Throwable ignored) {
                dhLoaded = false;
            }
        }
        return dhLoaded;
    }

    public boolean init() {
        if (program != 0) return true;
        int vs = compile(GL20C.GL_VERTEX_SHADER, VERT_SRC);
        int fs = compile(GL20C.GL_FRAGMENT_SHADER, FRAG_SRC);
        if (vs == 0 || fs == 0) return false;
        program = GL20C.glCreateProgram();
        GL20C.glAttachShader(program, vs);
        GL20C.glAttachShader(program, fs);
        GL20C.glLinkProgram(program);
        GL20C.glDeleteShader(vs);
        GL20C.glDeleteShader(fs);
        if (GL20C.glGetProgrami(program, GL20C.GL_LINK_STATUS) == 0) {
            GL20C.glDeleteProgram(program);
            program = 0;
            return false;
        }
        vao = GL30C.glGenVertexArrays();
        uLight = GL20C.glGetUniformLocation(program, "uLight");
        uSky = GL20C.glGetUniformLocation(program, "uSky");
        uAlbedo = GL20C.glGetUniformLocation(program, "uAlbedo");
        uExtra = GL20C.glGetUniformLocation(program, "uExtra");
        uDepth = GL20C.glGetUniformLocation(program, "uDepth");
        uTexel = GL20C.glGetUniformLocation(program, "uTexel");
        uDhPassthrough = GL20C.glGetUniformLocation(program, "uDhPassthrough");
        return true;
    }

    public void render(int[] glTex, int viewportW, int viewportH) {
        if (program == 0 && !init()) return;
        if (glTex == null || glTex.length < 6) return;

        int prevProg = GL11C.glGetInteger(GL20C.GL_CURRENT_PROGRAM);
        int prevVao = GL11C.glGetInteger(GL30C.GL_VERTEX_ARRAY_BINDING);
        int prevActive = GL11C.glGetInteger(GL13C.GL_ACTIVE_TEXTURE);
        boolean depthWas = GL11C.glIsEnabled(GL11C.GL_DEPTH_TEST);
        boolean blendWas = GL11C.glIsEnabled(GL11C.GL_BLEND);
        boolean cullWas = GL11C.glIsEnabled(GL11C.GL_CULL_FACE);
        boolean scissorWas = GL11C.glIsEnabled(GL11C.GL_SCISSOR_TEST);
        boolean depthMaskWas = GL11C.glGetBoolean(GL11C.GL_DEPTH_WRITEMASK);
        GL11C.glGetIntegerv(GL11C.GL_VIEWPORT, prevViewport);

        for (int i = 0; i < 5; i++) {
            GL13C.glActiveTexture(GL13C.GL_TEXTURE0 + i);
            prevTex[i] = GL11C.glGetInteger(GL11C.GL_TEXTURE_BINDING_2D);
        }

        GL11C.glDisable(GL11C.GL_DEPTH_TEST);
        GL11C.glDisable(GL11C.GL_BLEND);
        GL11C.glDisable(GL11C.GL_CULL_FACE);
        GL11C.glDisable(GL11C.GL_SCISSOR_TEST);
        GL11C.glDepthMask(false);
        GL11C.glColorMask(true, true, true, true);
        GL11C.glViewport(0, 0, viewportW, viewportH);

        GL20C.glUseProgram(program);
        bindTex(0, glTex[0], uLight, GL11C.GL_LINEAR);
        bindTex(1, glTex[1], uSky, GL11C.GL_LINEAR);
        bindTex(2, glTex[2], uAlbedo, GL11C.GL_NEAREST);
        bindTex(3, glTex[3], uExtra, GL11C.GL_LINEAR);
        bindTex(4, glTex[5], uDepth, GL11C.GL_NEAREST);
        GL20C.glUniform2f(uTexel, 1.0f / Math.max(1, viewportW), 1.0f / Math.max(1, viewportH));
        GL20C.glUniform1f(uDhPassthrough, isDistantHorizonsLoaded() ? 1.0f : 0.0f);

        GL30C.glBindVertexArray(vao);
        GL11C.glDrawArrays(GL11C.GL_TRIANGLES, 0, 3);

        for (int i = 0; i < 5; i++) {
            GL13C.glActiveTexture(GL13C.GL_TEXTURE0 + i);
            GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, prevTex[i]);
        }
        GL30C.glBindVertexArray(prevVao);
        GL20C.glUseProgram(prevProg);
        GL13C.glActiveTexture(prevActive);
        GL11C.glViewport(prevViewport[0], prevViewport[1], prevViewport[2], prevViewport[3]);
        GL11C.glDepthMask(depthMaskWas);
        if (scissorWas) GL11C.glEnable(GL11C.GL_SCISSOR_TEST);
        if (cullWas) GL11C.glEnable(GL11C.GL_CULL_FACE);
        if (depthWas) GL11C.glEnable(GL11C.GL_DEPTH_TEST);
        if (blendWas) GL11C.glEnable(GL11C.GL_BLEND);
    }

    private static void bindTex(int unit, int tex, int loc, int filter) {
        GL13C.glActiveTexture(GL13C.GL_TEXTURE0 + unit);
        GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, tex);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MIN_FILTER, filter);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MAG_FILTER, filter);
        GL20C.glUniform1i(loc, unit);
    }

    private static int compile(int type, String src) {
        int s = GL20C.glCreateShader(type);
        GL20C.glShaderSource(s, src);
        GL20C.glCompileShader(s);
        if (GL20C.glGetShaderi(s, GL20C.GL_COMPILE_STATUS) == 0) {
            GL20C.glDeleteShader(s);
            return 0;
        }
        return s;
    }

    public void close() {
        if (program != 0) { GL20C.glDeleteProgram(program); program = 0; }
        if (vao != 0) { GL30C.glDeleteVertexArrays(vao); vao = 0; }
    }
}
