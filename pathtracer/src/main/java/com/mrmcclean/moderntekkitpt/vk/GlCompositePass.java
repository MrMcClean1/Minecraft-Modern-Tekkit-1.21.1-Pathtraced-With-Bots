package com.mrmcclean.moderntekkitpt.vk;

import com.mrmcclean.moderntekkitpt.PtSettings121;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL12C;
import org.lwjgl.opengl.GL13C;
import org.lwjgl.opengl.GL14C;
import org.lwjgl.opengl.GL15C;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.opengl.GL42C;
import org.lwjgl.opengl.GL43C;

import java.nio.ByteBuffer;

/**
 * Full BetaPT-grade OpenGL 4.3+ post-processing & denoising pipeline for Vulkan Hardware-RT (`VkLive`):
 *   1. `temporal.comp`: 24-frame temporal reprojection + ReLAX firefly rejection + 5x5 fast-history clamp
 *   2. `atrous.comp`:   5-pass variance-guided normal/plane-aware A-Trous SVGF denoiser (steps 1, 2, 4, 8, 16)
 *   3. `exposure.comp`: 64x36 log-luminance auto-exposure (keeps beaches warm sand instead of bleaching white)
 *   4. `bloom.comp`:    Quarter-res 9-tap Karis anti-firefly bright pass + separable 13-tap Gaussian bloom
 *   5. `tonemap.comp`:  ACES filmic grading + exact `sf.a` sky/fog coverage blend (zero blue shadow washout)
 *   6. `present.frag`:  Depth-aware Distant Horizons seamless blend (keeps DH far LOD terrain while showing
 *                       Vulkan's physical Rayleigh/Mie sky, sun, and volumetric clouds in open sky!)
 *
 * Preserves and restores every modified GL state cleanly so Blaze3D, Sodium, HUD, and menus render crisply.
 */
public final class GlCompositePass {
    private static final int[] ATROUS_STEPS = {1, 2, 4, 8, 16};

    private static final String RESTIR_GI_COMP = """
            #version 430
            layout(local_size_x = 8, local_size_y = 8) in;
            layout(rgba16f, binding = 0) uniform readonly image2D uLight;
            layout(rgba16f, binding = 1) uniform readonly image2D uGeom;
            layout(rgba32f, binding = 2) uniform readonly image2D uPrevReservoir;
            layout(rgba16f, binding = 3) uniform readonly image2D uPrevGeom;
            layout(rgba32f, binding = 4) uniform writeonly image2D outReservoir;
            layout(rgba16f, binding = 5) uniform writeonly image2D outRestirLight;

            uniform ivec2 uResolution;
            uniform vec3  uCamForward, uCamRight, uCamUp;
            uniform float uTanHalfFov;
            uniform vec3  uPrevForward, uPrevRight, uPrevUp;
            uniform float uPrevTanHalfFov;
            uniform vec3  uEyeDelta;
            uniform int   uHistoryValid;
            uniform int   uFrame;

            vec3 octDecode(vec2 e) {
                vec3 n = vec3(e, 1.0 - abs(e.x) - abs(e.y));
                if (n.z < 0.0) n.xy = (1.0 - abs(n.yx)) * vec2(n.x >= 0.0 ? 1.0 : -1.0, n.y >= 0.0 ? 1.0 : -1.0);
                return normalize(n);
            }
            float lum(vec3 c) { return max(dot(c, vec3(0.2126, 0.7152, 0.0722)), 0.0); }
            vec3 rayDir(vec2 pixel, vec3 f, vec3 r, vec3 u, float tanHalf) {
                vec2 ndc = (pixel + 0.5) / vec2(uResolution) * 2.0 - 1.0;
                float aspect = float(uResolution.x) / float(uResolution.y);
                return normalize(f + ndc.x * tanHalf * aspect * r + ndc.y * tanHalf * u);
            }

            void main() {
                ivec2 px = ivec2(gl_GlobalInvocationID.xy);
                if (px.x >= uResolution.x || px.y >= uResolution.y) return;

                vec4 g = imageLoad(uGeom, px);
                vec3 cur = max(imageLoad(uLight, px).rgb, vec3(0.0));
                if (g.w < 0.5) {
                    imageStore(outReservoir, px, vec4(0.0));
                    imageStore(outRestirLight, px, vec4(cur, 1.0));
                    return;
                }

                vec3 n = octDecode(g.xy);
                bool isEnt = g.w >= 1.5;
                bool isPlant = g.w < 0.9;
                vec3 pos = rayDir(vec2(px), uCamForward, uCamRight, uCamUp, uTanHalfFov) * g.z;
                vec3 prevPos = pos + uEyeDelta;

                vec3 resRad = cur;
                float resM = 1.0;
                float maxM = isEnt ? 4.0 : 20.0;
                float z = dot(prevPos, uPrevForward);
                if (uHistoryValid != 0 && z > 0.05) {
                    float aspect = float(uResolution.x) / float(uResolution.y);
                    vec2 ndc = vec2(dot(prevPos, uPrevRight) / (z * uPrevTanHalfFov * aspect),
                                    dot(prevPos, uPrevUp) / (z * uPrevTanHalfFov));
                    ivec2 q = ivec2(floor((ndc * 0.5 + 0.5) * vec2(uResolution)));
                    if (q.x >= 0 && q.y >= 0 && q.x < uResolution.x && q.y < uResolution.y) {
                        vec4 pg = imageLoad(uPrevGeom, q);
                        if (pg.w > 0.5 && (pg.w >= 1.5) == isEnt && (pg.w < 0.9) == isPlant && dot(octDecode(pg.xy), n) >= 0.92) {
                            vec3 qPos = rayDir(vec2(q), uPrevForward, uPrevRight, uPrevUp, uPrevTanHalfFov) * pg.z;
                            float tol = 0.06 + 0.02 * g.z;
                            if (abs(dot(qPos - prevPos, n)) <= tol) {
                                vec4 prevR = imageLoad(uPrevReservoir, q);
                                float pm = min(prevR.a, maxM - 1.0);
                                if (pm > 0.0 && all(greaterThanEqual(prevR.rgb, vec3(0.0)))) {
                                    float totM = pm + 1.0;
                                    resRad = (prevR.rgb * pm + cur) / totM;
                                    resM = min(totM, maxM);
                                }
                            }
                        }
                    }
                }

                vec3 spSum = resRad * resM;
                float spW = resM;
                if (!isEnt) {
                    float baseAng = fract(sin(dot(vec2(px) + float(uFrame & 63), vec2(12.9898, 78.233))) * 43758.5453) * 6.2831853;
                    for (int i = 0; i < 5; i++) {
                        float rad = sqrt((float(i) + 0.5) / 5.0) * 8.0;
                        float ang = baseAng + float(i) * 2.3999632;
                        ivec2 q = clamp(px + ivec2(round(vec2(cos(ang), sin(ang)) * rad)), ivec2(0), uResolution - 1);
                        vec4 qg = imageLoad(uGeom, q);
                        if (qg.w < 0.5 || (qg.w >= 1.5) || (qg.w < 0.9) != isPlant) continue;
                        if (dot(octDecode(qg.xy), n) < 0.93) continue;
                        if (abs(qg.z - g.z) > 0.15 + 0.03 * g.z) continue;
                        vec3 qL = max(imageLoad(uLight, q).rgb, vec3(0.0));
                        float ratio = lum(qL) / max(lum(resRad) + 0.15, 0.15);
                        float mis = 1.0 / (1.0 + 0.35 * max(ratio - 2.0, 0.0));
                        spSum += qL * mis;
                        spW += mis;
                    }
                }
                vec3 outRad = max(spSum / max(spW, 1.0), vec3(0.0));
                imageStore(outReservoir, px, vec4(resRad, resM));
                imageStore(outRestirLight, px, vec4(outRad, 1.0));
            }
            """;

    private static final String TEMPORAL_COMP = """
            #version 430
            layout(local_size_x = 8, local_size_y = 8) in;
            layout(rgba16f, binding = 0) uniform readonly image2D uLight;
            layout(rgba16f, binding = 1) uniform readonly image2D uGeom;
            layout(rgba16f, binding = 2) uniform readonly image2D uPrevAccum;
            layout(rgba16f, binding = 3) uniform readonly image2D uPrevMoments;
            layout(rgba16f, binding = 4) uniform readonly image2D uPrevGeom;
            layout(rgba16f, binding = 5) uniform writeonly image2D outAccum;
            layout(rgba16f, binding = 6) uniform writeonly image2D outMoments;
            layout(rgba16f, binding = 7) uniform writeonly image2D outFilter;

            uniform ivec2 uResolution;
            uniform vec3  uCamForward, uCamRight, uCamUp;
            uniform float uTanHalfFov;
            uniform vec3  uPrevForward, uPrevRight, uPrevUp;
            uniform float uPrevTanHalfFov;
            uniform vec3  uEyeDelta;
            uniform int   uHistoryValid;
            uniform float uMaxHistory;

            vec3 octDecode(vec2 e) {
                vec3 n = vec3(e, 1.0 - abs(e.x) - abs(e.y));
                if (n.z < 0.0) n.xy = (1.0 - abs(n.yx)) * vec2(n.x >= 0.0 ? 1.0 : -1.0, n.y >= 0.0 ? 1.0 : -1.0);
                return normalize(n);
            }
            float luminance(vec3 c) { return dot(c, vec3(0.2126, 0.7152, 0.0722)); }
            vec3 rayDir(vec2 pixel, vec3 f, vec3 r, vec3 u, float tanHalf) {
                vec2 ndc = (pixel + 0.5) / vec2(uResolution) * 2.0 - 1.0;
                float aspect = float(uResolution.x) / float(uResolution.y);
                return normalize(f + ndc.x * tanHalf * aspect * r + ndc.y * tanHalf * u);
            }

            void main() {
                ivec2 px = ivec2(gl_GlobalInvocationID.xy);
                if (px.x >= uResolution.x || px.y >= uResolution.y) return;

                vec4 g = imageLoad(uGeom, px);
                vec3 cur = max(imageLoad(uLight, px).rgb, vec3(0.0));
                if (g.w < 0.5) {
                    imageStore(outAccum, px, vec4(0.0));
                    imageStore(outMoments, px, vec4(0.0));
                    imageStore(outFilter, px, vec4(0.0));
                    return;
                }
                vec3 n = octDecode(g.xy);
                bool isPlant = g.w < 0.9;
                bool isEnt = g.w >= 1.5;
                vec3 pos = rayDir(vec2(px), uCamForward, uCamRight, uCamUp, uTanHalfFov) * g.z;
                vec3 prevPos = pos + uEyeDelta;

                // ReLAX firefly cut before accumulation
                float ns = 0.0, nw = 0.0;
                for (int dy = -1; dy <= 1; dy++) for (int dx = -1; dx <= 1; dx++) {
                    if (dx == 0 && dy == 0) continue;
                    ivec2 q = clamp(px + ivec2(dx, dy), ivec2(0), uResolution - 1);
                    ns += luminance(max(imageLoad(uLight, q).rgb, vec3(0.0)));
                    nw += 1.0;
                }
                float cap = 6.0 * ns / max(nw, 1.0) + 0.3;
                float lc = luminance(cur);
                if (lc > cap) cur *= cap / lc;

                vec3 prevSum = vec3(0.0);
                vec2 momSum = vec2(0.0), fastSum = vec2(0.0);
                float lenSum = 0.0, wSum = 0.0;
                float z = dot(prevPos, uPrevForward);
                if (uHistoryValid != 0 && z > 0.05) {
                    float aspect = float(uResolution.x) / float(uResolution.y);
                    vec2 ndc = vec2(dot(prevPos, uPrevRight) / (z * uPrevTanHalfFov * aspect),
                                    dot(prevPos, uPrevUp) / (z * uPrevTanHalfFov));
                    vec2 p = (ndc * 0.5 + 0.5) * vec2(uResolution) - 0.5;
                    ivec2 base = ivec2(floor(p));
                    vec2 f = p - vec2(base);
                    float tol = 0.05 + 0.015 * g.z;
                    for (int i = 0; i < 4; i++) {
                        ivec2 q = base + ivec2(i & 1, i >> 1);
                        if (q.x < 0 || q.y < 0 || q.x >= uResolution.x || q.y >= uResolution.y) continue;
                        vec4 pg = imageLoad(uPrevGeom, q);
                        if (pg.w < 0.5) continue;
                        bool prevPlant = pg.w < 0.9;
                        bool prevEnt = pg.w >= 1.5;
                        if (isPlant != prevPlant || isEnt != prevEnt) continue;
                        if (dot(octDecode(pg.xy), n) < 0.9) continue;
                        if (isPlant) {
                            if (abs(pg.z - g.z) > tol * 3.0) continue;
                        } else {
                            vec3 qPos = rayDir(vec2(q), uPrevForward, uPrevRight, uPrevUp, uPrevTanHalfFov) * pg.z;
                            if (abs(dot(qPos - prevPos, n)) > tol) continue;
                        }
                        float w = ((i & 1) == 1 ? f.x : 1.0 - f.x) * ((i >> 1) == 1 ? f.y : 1.0 - f.y);
                        vec4 acc = imageLoad(uPrevAccum, q);
                        prevSum += acc.rgb * w;
                        lenSum += acc.a * w;
                        vec4 pm = imageLoad(uPrevMoments, q);
                        momSum += pm.xy * w;
                        fastSum += pm.zw * w;
                        wSum += w;
                    }
                }

                float l = luminance(cur);
                vec3 accum;
                vec2 mom, fast;
                float len;
                if (wSum > 0.01) {
                    prevSum /= wSum; momSum /= wSum; lenSum /= wSum; fastSum /= wSum;
                    len = min(lenSum + 1.0, isEnt ? min(uMaxHistory, 4.0) : uMaxHistory);
                    float a = 1.0 / len;
                    accum = mix(prevSum, cur, a);
                    mom = mix(momSum, vec2(l, l * l), max(a, 0.2));
                    fast = mix(fastSum, vec2(l, l * l), max(a, 0.25));
                    if (len > 4.0) {
                        vec2 nm = vec2(0.0);
                        float nnw = 0.0;
                        for (int dy = -2; dy <= 2; dy++) for (int dx = -2; dx <= 2; dx++) {
                            ivec2 q = clamp(px + ivec2(dx, dy), ivec2(0), uResolution - 1);
                            vec4 qg = imageLoad(uGeom, q);
                            if (qg.w < 0.5 || (qg.w < 0.9) != isPlant || dot(octDecode(qg.xy), n) < 0.9) continue;
                            float ql = luminance(max(imageLoad(uLight, q).rgb, vec3(0.0)));
                            nm += vec2(ql, ql * ql);
                            nnw += 1.0;
                        }
                        nm /= max(nnw, 1.0);
                        float centre = 0.5 * (fast.x + nm.x);
                        float sigma = max(sqrt(max(fast.y - fast.x * fast.x, 0.0)), sqrt(max(nm.y - nm.x * nm.x, 0.0)));
                        float la = luminance(accum);
                        float lo = max(centre - 3.0 * sigma - 0.02, 0.0), hi = centre + 3.0 * sigma + 0.02;
                        float lt = clamp(la, lo, hi);
                        if (la > 1e-5 && lt != la) {
                            accum *= lt / la;
                            float r = max(lt, la) / max(min(lt, la), 1e-4);
                            if (r > 1.5) len = min(len, 4.0);
                        }
                    }
                } else {
                    len = 1.0;
                    accum = cur;
                    mom = vec2(l, l * l);
                    fast = mom;
                }

                float variance = max(mom.y - mom.x * mom.x, 0.0);
                if (len < 4.0) {
                    vec2 m = vec2(0.0);
                    float ws = 0.0;
                    for (int dy = -2; dy <= 2; dy++) for (int dx = -2; dx <= 2; dx++) {
                        ivec2 q = clamp(px + ivec2(dx, dy), ivec2(0), uResolution - 1);
                        vec4 qg = imageLoad(uGeom, q);
                        if (qg.w < 0.5 || (qg.w < 0.9) != isPlant || dot(octDecode(qg.xy), n) < 0.9) continue;
                        float ql = luminance(max(imageLoad(uLight, q).rgb, vec3(0.0)));
                        m += vec2(ql, ql * ql);
                        ws += 1.0;
                    }
                    m /= max(ws, 1.0);
                    variance = max(m.y - m.x * m.x, 0.0) * (4.0 / len);
                }

                imageStore(outAccum, px, vec4(accum, len));
                imageStore(outMoments, px, vec4(mom, fast));
                imageStore(outFilter, px, vec4(accum, variance));
            }
            """;

    private static final String ATROUS_COMP = """
            #version 430
            layout(local_size_x = 8, local_size_y = 8) in;
            layout(rgba16f, binding = 0) uniform readonly image2D uIn;
            layout(rgba16f, binding = 1) uniform readonly image2D uGeom;
            layout(rgba16f, binding = 2) uniform writeonly image2D outLight;
            layout(rgba16f, binding = 3) uniform readonly image2D uAlbedo;
            layout(rgba16f, binding = 4) uniform readonly image2D uExtra;
            layout(rgba16f, binding = 5) uniform writeonly image2D outHdr;

            uniform ivec2 uResolution;
            uniform vec3  uCamForward, uCamRight, uCamUp;
            uniform float uTanHalfFov;
            uniform int   uStep;
            uniform int   uFinal;

            vec3 octDecode(vec2 e) {
                vec3 n = vec3(e, 1.0 - abs(e.x) - abs(e.y));
                if (n.z < 0.0) n.xy = (1.0 - abs(n.yx)) * vec2(n.x >= 0.0 ? 1.0 : -1.0, n.y >= 0.0 ? 1.0 : -1.0);
                return normalize(n);
            }
            float luminance(vec3 c) { return dot(c, vec3(0.2126, 0.7152, 0.0722)); }
            vec3 rayDir(ivec2 pixel) {
                vec2 ndc = (vec2(pixel) + 0.5) / vec2(uResolution) * 2.0 - 1.0;
                float aspect = float(uResolution.x) / float(uResolution.y);
                return normalize(uCamForward + ndc.x * uTanHalfFov * aspect * uCamRight + ndc.y * uTanHalfFov * uCamUp);
            }

            void main() {
                ivec2 px = ivec2(gl_GlobalInvocationID.xy);
                if (px.x >= uResolution.x || px.y >= uResolution.y) return;

                vec4 c = imageLoad(uIn, px);
                vec4 g = imageLoad(uGeom, px);
                vec4 result = c;

                if (uStep > 0 && g.w > 0.5) {
                    vec3 n = octDecode(g.xy);
                    vec3 pos = rayDir(px) * g.z;
                    float l = luminance(c.rgb);

                    float var = 0.0;
                    for (int dy = -1; dy <= 1; dy++) for (int dx = -1; dx <= 1; dx++) {
                        ivec2 q = clamp(px + ivec2(dx, dy), ivec2(0), uResolution - 1);
                        float w = (dx == 0 ? 0.5 : 0.25) * (dy == 0 ? 0.5 : 0.25);
                        var += imageLoad(uIn, q).a * w;
                    }
                    float lumScale = 4.0 * sqrt(max(var, 0.0)) + 1e-3;
                    float planeTol = (0.03 + 0.004 * g.z) * float(uStep);

                    bool isPlant = g.w < 0.9;
                    vec3 sum = c.rgb;
                    float vsum = c.a;
                    float wsum = 1.0;
                    for (int dy = -1; dy <= 1; dy++) for (int dx = -1; dx <= 1; dx++) {
                        if (dx == 0 && dy == 0) continue;
                        ivec2 q = px + ivec2(dx, dy) * uStep;
                        if (q.x < 0 || q.y < 0 || q.x >= uResolution.x || q.y >= uResolution.y) continue;
                        vec4 qg = imageLoad(uGeom, q);
                        if (qg.w < 0.5) continue;
                        bool qPlant = qg.w < 0.9;
                        if (isPlant != qPlant) continue;
                        vec4 qc = imageLoad(uIn, q);
                        float wn = pow(max(dot(octDecode(qg.xy), n), 0.0), 64.0);
                        // Cross-plants are vertical quads with synthetic (0,1,0) normal: use depth weight instead of horizontal plane distance!
                        float wz = isPlant
                                ? exp(-abs(qg.z - g.z) / (planeTol * 3.5))
                                : exp(-abs(dot(rayDir(q) * qg.z - pos, n)) / planeTol);
                        float wl = exp(-abs(luminance(qc.rgb) - l) / lumScale);
                        float h = (dx == 0 ? 1.0 : 0.5) * (dy == 0 ? 1.0 : 0.5);
                        float w = h * wn * wz * wl;
                        sum += qc.rgb * w;
                        vsum += qc.a * w * w;
                        wsum += w;
                    }
                    result = vec4(sum / wsum, vsum / (wsum * wsum));
                }

                if (uFinal == 1) {
                    vec3 albedo = imageLoad(uAlbedo, px).rgb;
                    vec3 extra = max(imageLoad(uExtra, px).rgb, vec3(0.0));
                    imageStore(outHdr, px, vec4(max(albedo * result.rgb + extra, vec3(0.0)), 1.0));
                } else {
                    imageStore(outLight, px, result);
                }
            }
            """;

    private static final String EXPOSURE_COMP = """
            #version 430
            layout(local_size_x = 256) in;
            layout(binding = 1) uniform sampler2D uHdr;
            layout(std430, binding = 6) buffer Exposure { float exposure; float avgLum; };
            uniform float uDeltaTime;
            uniform float uKey;
            uniform float uAdapt;
            uniform float uMinExposure, uMaxExposure;

            shared float partial[256];

            void main() {
                uint i = gl_LocalInvocationID.x;
                float sum = 0.0;
                for (uint k = i; k < 64u * 36u; k += 256u) {
                    vec2 uv = (vec2(float(k % 64u), float(k / 64u)) + 0.5) / vec2(64.0, 36.0);
                    vec3 c = textureLod(uHdr, uv, 0.0).rgb;
                    float l = dot(c, vec3(0.2126, 0.7152, 0.0722));
                    sum += log(max(l, 1e-4));
                }
                partial[i] = sum;
                barrier();
                for (uint s = 128u; s > 0u; s >>= 1u) {
                    if (i < s) partial[i] += partial[i + s];
                    barrier();
                }
                if (i == 0u) {
                    float avg = exp(partial[0] / (64.0 * 36.0));
                    float target = clamp(uKey * pow(max(avg, 1e-4), -uAdapt), uMinExposure, uMaxExposure);
                    float current = exposure > 0.0 ? exposure : target;
                    float rate = target < current ? 3.0 : 1.2;
                    exposure = current + (target - current) * (1.0 - exp(-uDeltaTime * rate));
                    avgLum = avg;
                }
            }
            """;

    private static final String BLOOM_COMP = """
            #version 430
            layout(local_size_x = 8, local_size_y = 8) in;
            layout(binding = 1) uniform sampler2D uSrc;
            layout(binding = 2) uniform sampler2D uSkyFog;
            layout(rgba16f, binding = 0) uniform writeonly image2D outBloom;
            layout(std430, binding = 6) readonly buffer Exposure { float exposure; float avgLum; };

            uniform ivec2 uDstSize;
            uniform int uMode;
            uniform float uBrightness;

            vec3 softThreshold(vec3 c) {
                float br = max(c.r, max(c.g, c.b));
                const float thresh = 1.15;
                const float knee = 0.55;
                float soft = clamp(br - thresh + knee, 0.0, 2.0 * knee);
                soft = (soft * soft) / (4.0 * knee + 1e-4);
                float contrib = max(soft, br - thresh) / max(br, 1e-4);
                return min(c * contrib, vec3(5.0));
            }

            vec3 sampleHdr(vec2 uv, float skyScale) {
                vec3 c = max(textureLod(uSrc, uv, 0.0).rgb, vec3(0.0)) * exposure * uBrightness;
                vec4 sf = textureLod(uSkyFog, uv, 0.0);
                if (sf.a > 0.0) c = mix(c, max(sf.rgb, vec3(0.0)) * skyScale, sf.a);
                return min(c, vec3(12.0));
            }

            void main() {
                ivec2 px = ivec2(gl_GlobalInvocationID.xy);
                if (px.x >= uDstSize.x || px.y >= uDstSize.y) return;
                vec2 inv = 1.0 / vec2(uDstSize);
                vec2 uv = (vec2(px) + 0.5) * inv;

                if (uMode == 0) {
                    vec2 o = inv * 0.5;
                    float skyScale = mix(1.0, clamp(exposure, 0.45, 2.2), 0.35) * uBrightness;
                    vec3 acc = vec3(0.0);
                    float wSum = 0.0;
                    for (int dy = -1; dy <= 1; dy++) {
                        for (int dx = -1; dx <= 1; dx++) {
                            float tw = (dx == 0 ? 2.0 : 1.0) * (dy == 0 ? 2.0 : 1.0);
                            vec3 s = softThreshold(sampleHdr(uv + vec2(float(dx), float(dy)) * o, skyScale));
                            float kw = tw / (1.0 + max(s.r, max(s.g, s.b)));
                            acc += s * kw;
                            wSum += kw;
                        }
                    }
                    imageStore(outBloom, px, vec4(acc / max(wSum, 1e-4), 1.0));
                    return;
                }

                vec2 dir = uMode == 1 ? vec2(inv.x, 0.0) : vec2(0.0, inv.y);
                const float w[7] = float[](0.19648255, 0.17571363, 0.12170275, 0.06598397, 0.02800156, 0.00930004, 0.00241732);
                vec3 sum = textureLod(uSrc, uv, 0.0).rgb * w[0];
                for (int i = 1; i < 7; i++) {
                    vec2 off = dir * float(i) * 1.5;
                    sum += (textureLod(uSrc, uv + off, 0.0).rgb + textureLod(uSrc, uv - off, 0.0).rgb) * w[i];
                }
                imageStore(outBloom, px, vec4(sum, 1.0));
            }
            """;

    private static final String TONEMAP_COMP = """
            #version 430
            layout(local_size_x = 8, local_size_y = 8) in;
            layout(binding = 1) uniform sampler2D uHdr;
            layout(rgba8, binding = 0) uniform writeonly image2D outImage;
            layout(std430, binding = 6) readonly buffer Exposure { float exposure; float avgLum; };
            layout(binding = 2) uniform sampler2D uSkyFog;
            layout(binding = 3) uniform sampler2D uBloom;
            uniform ivec2 uResolution;
            uniform float uBrightness;
            uniform float uBloomStrength;
            uniform float uRealism;

            vec3 acesFilmic(vec3 x) {
                x *= mix(0.96, 0.86, uRealism);
                vec3 y = (x * (2.51 * x + 0.03)) / (x * (2.43 * x + 0.59) + 0.14);
                y = clamp(y, 0.0, 1.0);
                float l = dot(y, vec3(0.2126, 0.7152, 0.0722));
                return clamp(mix(vec3(l), y, mix(1.0, 1.12, uRealism)), 0.0, 1.0);
            }

            void main() {
                ivec2 px = ivec2(gl_GlobalInvocationID.xy);
                if (px.x >= uResolution.x || px.y >= uResolution.y) return;
                vec2 uv = (vec2(px) + 0.5) / vec2(uResolution);
                vec3 c = max(texelFetch(uHdr, px, 0).rgb, vec3(0.0)) * exposure * uBrightness;
                vec4 sf = textureLod(uSkyFog, uv, 0.0);
                if (sf.a > 0.0) {
                    float skyScale = mix(1.0, clamp(exposure, 0.45, 2.0), 0.35) * uBrightness;
                    c = mix(c, max(sf.rgb, vec3(0.0)) * skyScale, sf.a);
                }
                if (uBloomStrength > 0.001) {
                    c += max(textureLod(uBloom, uv, 0.0).rgb, vec3(0.0)) * uBloomStrength;
                }
                c = acesFilmic(c);
                c = pow(clamp(c, 0.0, 1.0), vec3(1.0 / 2.2));
                imageStore(outImage, px, vec4(c, 1.0));
            }
            """;

    private static final String PRESENT_VERT = """
            #version 330 core
            out vec2 vUv;
            void main() {
                vec2 p = vec2((gl_VertexID << 1) & 2, gl_VertexID & 2);
                vUv = p;
                gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0);
            }
            """;

    private static final String PRESENT_FRAG = """
            #version 330 core
            in vec2 vUv;
            uniform sampler2D uFinal;
            uniform sampler2D uDepth;
            uniform sampler2D uMcDepth;
            uniform sampler2D uDhDepth;
            uniform float uDhPassthrough;
            uniform float uHasMcDepth;
            uniform float uHasDhDepth;
            uniform float uDhReversed;
            uniform float uRtFadeStart;
            uniform float uRtFadeEnd;
            uniform float uSharpen;
            uniform vec2 uTexelSize;
            out vec4 fragColor;

            void main() {
                float d0 = texture(uDepth, vUv).r;
                vec3 rgb = texture(uFinal, vUv).rgb;
                if (uSharpen > 0.01) {
                    vec3 n = texture(uFinal, vUv + vec2(0.0, uTexelSize.y)).rgb;
                    vec3 s = texture(uFinal, vUv - vec2(0.0, uTexelSize.y)).rgb;
                    vec3 e = texture(uFinal, vUv + vec2(uTexelSize.x, 0.0)).rgb;
                    vec3 w = texture(uFinal, vUv - vec2(uTexelSize.x, 0.0)).rgb;
                    vec3 avg = 0.25 * (n + s + e + w);
                    rgb = clamp(rgb + (rgb - avg) * (uSharpen * 0.65), 0.0, 1.0);
                }
                if (uDhPassthrough > 0.5 && (uHasMcDepth > 0.5 || uHasDhDepth > 0.5)) {
                    float dhD = (uHasDhDepth > 0.5) ? texture(uDhDepth, vUv).r : (uDhReversed > 0.5 ? 0.0 : 1.0);
                    bool hasDhLod = (uHasDhDepth > 0.5) && (uDhReversed > 0.5 ? (dhD > 0.00005) : (dhD < 0.99995));
                    // Prefer DH's dedicated terrain depth buffer when present (never includes vanilla clouds!)
                    bool hasFarTerrain = (uHasDhDepth > 0.5) ? hasDhLod : ((uHasMcDepth > 0.5) && (texture(uMcDepth, vUv).r < 0.99995));
                    if (d0 < 0.0 || d0 >= 500.0) {
                        // Far Distant Horizons LOD terrain underneath -> reveal it cleanly; open sky -> show Vulkan physical sky + volumetric clouds!
                        if (hasFarTerrain) discard;
                        fragColor = vec4(rgb, 1.0);
                        return;
                    }
                    if (hasFarTerrain && uRtFadeEnd > uRtFadeStart && d0 > uRtFadeStart) {
                        float alpha = 1.0 - smoothstep(uRtFadeStart, uRtFadeEnd, d0);
                        if (alpha < 0.01) discard;
                        fragColor = vec4(rgb, alpha);
                        return;
                    }
                } else if (uDhPassthrough > 0.5 && (d0 < 0.0 || d0 >= 500.0)) {
                    discard;
                }
                fragColor = vec4(rgb, 1.0);
            }
            """;

    private int restirProg, temporalProg, atrousProg, exposureProg, bloomProg, tonemapProg, presentProg;
    private int vao = 0;
    private int exposureSsbo = 0;
    private int rtW = 0, rtH = 0, bloomW = 0, bloomH = 0;
    private final int[] reservoirTex = new int[2];
    private int restirLightTex = 0;
    private int restirFrame = 0;
    private final int[] accumTex = new int[2];
    private final int[] momentsTex = new int[2];
    private final int[] filtTex = new int[2];
    private int hdrTex = 0, bloomA = 0, bloomB = 0, finalLdrTex = 0;
    private int depthCopyTex = 0, depthCopyW = 0, depthCopyH = 0;

    private int histIdx = 0;
    private boolean historyValid = false;
    private double prevCamX, prevCamY, prevCamZ;
    private float prevFx, prevFy, prevFz = 1f;
    private float prevRx = 1f, prevRy, prevRz;
    private float prevUx, prevUy = 1f, prevUz;
    private float prevTanHalf = 0.7f;
    private long lastNanos = 0L;

    private final int[] prevTex = new int[5];
    private final int[] prevViewport = new int[4];
    private Boolean dhLoaded = null;
    private boolean dhApiResolved = false;
    private java.lang.reflect.Field dhRenderProxyField = null;
    private java.lang.reflect.Method dhGetDepthGlIdMethod = null;
    private java.lang.reflect.Method dhGetDepthDirMethod = null;
    private java.lang.reflect.Field dhResSuccessField = null;
    private java.lang.reflect.Field dhResPayloadField = null;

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

    /** Queries Distant Horizons 3.4.1's official renderProxy.getDhDepthTextureGlId() via reflection (zero hard dependency). */
    private int[] queryDhDepthInfo() {
        int[] out = {0, 0}; // [glTexId, isReversed]
        if (!isDistantHorizonsLoaded()) return out;
        try {
            if (!dhApiResolved) {
                dhApiResolved = true;
                Class<?> delayedCls = Class.forName("com.seibel.distanthorizons.api.DhApi$Delayed");
                dhRenderProxyField = delayedCls.getField("renderProxy");
                Class<?> proxyCls = Class.forName("com.seibel.distanthorizons.api.interfaces.render.IDhApiRenderProxy");
                dhGetDepthGlIdMethod = proxyCls.getMethod("getDhDepthTextureGlId");
                dhGetDepthDirMethod = proxyCls.getMethod("getDepthDirection");
                Class<?> resCls = Class.forName("com.seibel.distanthorizons.api.objects.DhApiResult");
                dhResSuccessField = resCls.getField("success");
                dhResPayloadField = resCls.getField("payload");
            }
            if (dhRenderProxyField == null) return out;
            Object proxy = dhRenderProxyField.get(null);
            if (proxy == null) return out;
            Object res = dhGetDepthGlIdMethod.invoke(proxy);
            if (res != null && Boolean.TRUE.equals(dhResSuccessField.get(res))) {
                Object payload = dhResPayloadField.get(res);
                if (payload instanceof Integer id && id > 0) {
                    out[0] = id;
                    Object dir = dhGetDepthDirMethod.invoke(proxy);
                    if (dir != null && dir.toString().toUpperCase(java.util.Locale.ROOT).contains("REVERSE")) {
                        out[1] = 1;
                    }
                }
            }
        } catch (Throwable ignored) {}
        return out;
    }

    public boolean init() {
        if (presentProg != 0) return true;
        restirProg = compileCompute(RESTIR_GI_COMP);
        temporalProg = compileCompute(TEMPORAL_COMP);
        atrousProg = compileCompute(ATROUS_COMP);
        exposureProg = compileCompute(EXPOSURE_COMP);
        bloomProg = compileCompute(BLOOM_COMP);
        tonemapProg = compileCompute(TONEMAP_COMP);
        presentProg = linkGraphics(PRESENT_VERT, PRESENT_FRAG);
        if (temporalProg == 0 || atrousProg == 0 || exposureProg == 0 || bloomProg == 0 || tonemapProg == 0 || presentProg == 0) {
            close();
            return false;
        }
        vao = GL30C.glGenVertexArrays();
        exposureSsbo = GL15C.glGenBuffers();
        GL15C.glBindBuffer(GL43C.GL_SHADER_STORAGE_BUFFER, exposureSsbo);
        GL15C.glBufferData(GL43C.GL_SHADER_STORAGE_BUFFER, new float[]{0.55f, 0.5f}, GL15C.GL_DYNAMIC_DRAW);
        GL15C.glBindBuffer(GL43C.GL_SHADER_STORAGE_BUFFER, 0);
        return true;
    }

    private void ensureTextures(int w, int h) {
        if (w == rtW && h == rtH && finalLdrTex != 0) return;
        deleteTextures();
        rtW = w;
        rtH = h;
        bloomW = Math.max(16, w / 4);
        bloomH = Math.max(16, h / 4);
        reservoirTex[0] = makeTex(w, h, GL30C.GL_RGBA32F, GL11C.GL_NEAREST);
        reservoirTex[1] = makeTex(w, h, GL30C.GL_RGBA32F, GL11C.GL_NEAREST);
        restirLightTex = makeTex(w, h, GL30C.GL_RGBA16F, GL11C.GL_NEAREST);
        accumTex[0] = makeTex(w, h, GL30C.GL_RGBA16F, GL11C.GL_NEAREST);
        accumTex[1] = makeTex(w, h, GL30C.GL_RGBA16F, GL11C.GL_NEAREST);
        momentsTex[0] = makeTex(w, h, GL30C.GL_RGBA16F, GL11C.GL_NEAREST);
        momentsTex[1] = makeTex(w, h, GL30C.GL_RGBA16F, GL11C.GL_NEAREST);
        filtTex[0] = makeTex(w, h, GL30C.GL_RGBA16F, GL11C.GL_NEAREST);
        filtTex[1] = makeTex(w, h, GL30C.GL_RGBA16F, GL11C.GL_NEAREST);
        hdrTex = makeTex(w, h, GL30C.GL_RGBA16F, GL11C.GL_LINEAR);
        bloomA = makeTex(bloomW, bloomH, GL30C.GL_RGBA16F, GL11C.GL_LINEAR);
        bloomB = makeTex(bloomW, bloomH, GL30C.GL_RGBA16F, GL11C.GL_LINEAR);
        finalLdrTex = makeTex(w, h, GL11C.GL_RGBA8, GL11C.GL_LINEAR);
        historyValid = false;
    }

    public void invalidateHistory() {
        historyValid = false;
    }

    /** Backwards-compatible entry point (used by VkLiveHarness live GPU test). */
    public void render(int[] glTex, int viewportW, int viewportH) {
        render(glTex, viewportW, viewportH, viewportW, viewportH, 0,
                0, 0, 0, 0, 0, 1, 1, 0, 0, 0, 1, 0, 0.7f, 0, 0f, 0f);
    }

    public void render(
            int[] glTex,
            int traceW, int traceH,
            int viewportW, int viewportH,
            int geomParity,
            double camX, double camY, double camZ,
            float fx, float fy, float fz,
            float rx, float ry, float rz,
            float ux, float uy, float uz,
            float tanHalfFov,
            int mcDepthTex,
            float rtFadeStart, float rtFadeEnd
    ) {
        if (presentProg == 0 && !init()) return;
        if (glTex == null || glTex.length < 7) return;

        int prevProg = GL11C.glGetInteger(GL20C.GL_CURRENT_PROGRAM);
        int prevVao = GL11C.glGetInteger(GL30C.GL_VERTEX_ARRAY_BINDING);
        int prevActive = GL11C.glGetInteger(GL13C.GL_ACTIVE_TEXTURE);
        boolean depthWas = GL11C.glIsEnabled(GL11C.GL_DEPTH_TEST);
        boolean blendWas = GL11C.glIsEnabled(GL11C.GL_BLEND);
        boolean cullWas = GL11C.glIsEnabled(GL11C.GL_CULL_FACE);
        boolean scissorWas = GL11C.glIsEnabled(GL11C.GL_SCISSOR_TEST);
        boolean depthMaskWas = GL11C.glGetBoolean(GL11C.GL_DEPTH_WRITEMASK);
        int prevSrcRgb = GL11C.glGetInteger(GL14C.GL_BLEND_SRC_RGB);
        int prevDstRgb = GL11C.glGetInteger(GL14C.GL_BLEND_DST_RGB);
        int prevSrcA = GL11C.glGetInteger(GL14C.GL_BLEND_SRC_ALPHA);
        int prevDstA = GL11C.glGetInteger(GL14C.GL_BLEND_DST_ALPHA);
        GL11C.glGetIntegerv(GL11C.GL_VIEWPORT, prevViewport);

        for (int i = 0; i < 5; i++) {
            GL13C.glActiveTexture(GL13C.GL_TEXTURE0 + i);
            prevTex[i] = GL11C.glGetInteger(GL11C.GL_TEXTURE_BINDING_2D);
        }

        ensureTextures(traceW, traceH);

        long now = System.nanoTime();
        float dt = lastNanos == 0L ? 0.033f : Math.max(0.001f, Math.min(0.25f, (now - lastNanos) * 1e-9f));
        lastNanos = now;

        double dx = camX - prevCamX, dy = camY - prevCamY, dz = camZ - prevCamZ;
        if (dx * dx + dy * dy + dz * dz > 64.0) historyValid = false;

        int curGeom = (geomParity & 1) == 0 ? glTex[4] : glTex[6];
        int prvGeom = (geomParity & 1) == 0 ? glTex[6] : glTex[4];
        int curHist = histIdx;
        int prvHist = 1 - histIdx;
        int gx = (traceW + 7) / 8, gy = (traceH + 7) / 8;

        PtSettings121 s = PtSettings121.INSTANCE;
        float maxHist = !s.denoise ? 1.0f : (s.denoiserMode == PtSettings121.DENOISER_ADVANCED ? 24.0f : 8.0f);

        // 0. Spatiotemporal ReSTIR GI/DI Reservoir Reuse (optional, default ON when denoising)
        int lightInputTex = glTex[0];
        if (s.restirGi && s.denoise && restirProg != 0 && restirLightTex != 0) {
            GL20C.glUseProgram(restirProg);
            GL20C.glUniform2i(GL20C.glGetUniformLocation(restirProg, "uResolution"), traceW, traceH);
            GL20C.glUniform3f(GL20C.glGetUniformLocation(restirProg, "uCamForward"), fx, fy, fz);
            GL20C.glUniform3f(GL20C.glGetUniformLocation(restirProg, "uCamRight"), rx, ry, rz);
            GL20C.glUniform3f(GL20C.glGetUniformLocation(restirProg, "uCamUp"), ux, uy, uz);
            GL20C.glUniform1f(GL20C.glGetUniformLocation(restirProg, "uTanHalfFov"), tanHalfFov);
            GL20C.glUniform3f(GL20C.glGetUniformLocation(restirProg, "uPrevForward"), prevFx, prevFy, prevFz);
            GL20C.glUniform3f(GL20C.glGetUniformLocation(restirProg, "uPrevRight"), prevRx, prevRy, prevRz);
            GL20C.glUniform3f(GL20C.glGetUniformLocation(restirProg, "uPrevUp"), prevUx, prevUy, prevUz);
            GL20C.glUniform1f(GL20C.glGetUniformLocation(restirProg, "uPrevTanHalfFov"), prevTanHalf);
            GL20C.glUniform3f(GL20C.glGetUniformLocation(restirProg, "uEyeDelta"), (float) dx, (float) dy, (float) dz);
            GL20C.glUniform1i(GL20C.glGetUniformLocation(restirProg, "uHistoryValid"), historyValid ? 1 : 0);
            GL20C.glUniform1i(GL20C.glGetUniformLocation(restirProg, "uFrame"), restirFrame++);

            bindImg16f(0, glTex[0], GL15C.GL_READ_ONLY);
            bindImg16f(1, curGeom, GL15C.GL_READ_ONLY);
            GL42C.glBindImageTexture(2, reservoirTex[prvHist], 0, false, 0, GL15C.GL_READ_ONLY, GL30C.GL_RGBA32F);
            bindImg16f(3, prvGeom, GL15C.GL_READ_ONLY);
            GL42C.glBindImageTexture(4, reservoirTex[curHist], 0, false, 0, GL15C.GL_WRITE_ONLY, GL30C.GL_RGBA32F);
            bindImg16f(5, restirLightTex, GL15C.GL_WRITE_ONLY);
            GL43C.glDispatchCompute(gx, gy, 1);
            GL42C.glMemoryBarrier(GL42C.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT);
            lightInputTex = restirLightTex;
        }

        // 1. Temporal reprojection + accumulation + ReLAX firefly cut
        GL20C.glUseProgram(temporalProg);
        GL20C.glUniform2i(GL20C.glGetUniformLocation(temporalProg, "uResolution"), traceW, traceH);
        GL20C.glUniform3f(GL20C.glGetUniformLocation(temporalProg, "uCamForward"), fx, fy, fz);
        GL20C.glUniform3f(GL20C.glGetUniformLocation(temporalProg, "uCamRight"), rx, ry, rz);
        GL20C.glUniform3f(GL20C.glGetUniformLocation(temporalProg, "uCamUp"), ux, uy, uz);
        GL20C.glUniform1f(GL20C.glGetUniformLocation(temporalProg, "uTanHalfFov"), tanHalfFov);
        GL20C.glUniform3f(GL20C.glGetUniformLocation(temporalProg, "uPrevForward"), prevFx, prevFy, prevFz);
        GL20C.glUniform3f(GL20C.glGetUniformLocation(temporalProg, "uPrevRight"), prevRx, prevRy, prevRz);
        GL20C.glUniform3f(GL20C.glGetUniformLocation(temporalProg, "uPrevUp"), prevUx, prevUy, prevUz);
        GL20C.glUniform1f(GL20C.glGetUniformLocation(temporalProg, "uPrevTanHalfFov"), prevTanHalf);
        GL20C.glUniform3f(GL20C.glGetUniformLocation(temporalProg, "uEyeDelta"), (float) dx, (float) dy, (float) dz);
        GL20C.glUniform1i(GL20C.glGetUniformLocation(temporalProg, "uHistoryValid"), (historyValid && s.denoise) ? 1 : 0);
        GL20C.glUniform1f(GL20C.glGetUniformLocation(temporalProg, "uMaxHistory"), maxHist);

        bindImg16f(0, lightInputTex, GL15C.GL_READ_ONLY);
        bindImg16f(1, curGeom, GL15C.GL_READ_ONLY);
        bindImg16f(2, accumTex[prvHist], GL15C.GL_READ_ONLY);
        bindImg16f(3, momentsTex[prvHist], GL15C.GL_READ_ONLY);
        bindImg16f(4, prvGeom, GL15C.GL_READ_ONLY);
        bindImg16f(5, accumTex[curHist], GL15C.GL_WRITE_ONLY);
        bindImg16f(6, momentsTex[curHist], GL15C.GL_WRITE_ONLY);
        bindImg16f(7, filtTex[0], GL15C.GL_WRITE_ONLY);
        GL43C.glDispatchCompute(gx, gy, 1);
        GL42C.glMemoryBarrier(GL42C.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT);

        // 2. 5-pass A-Trous SVGF spatial denoiser (steps 1, 2, 4, 8, 16) -> hdrTex
        GL20C.glUseProgram(atrousProg);
        GL20C.glUniform2i(GL20C.glGetUniformLocation(atrousProg, "uResolution"), traceW, traceH);
        GL20C.glUniform3f(GL20C.glGetUniformLocation(atrousProg, "uCamForward"), fx, fy, fz);
        GL20C.glUniform3f(GL20C.glGetUniformLocation(atrousProg, "uCamRight"), rx, ry, rz);
        GL20C.glUniform3f(GL20C.glGetUniformLocation(atrousProg, "uCamUp"), ux, uy, uz);
        GL20C.glUniform1f(GL20C.glGetUniformLocation(atrousProg, "uTanHalfFov"), tanHalfFov);
        int locStep = GL20C.glGetUniformLocation(atrousProg, "uStep");
        int locFinal = GL20C.glGetUniformLocation(atrousProg, "uFinal");
        bindImg16f(1, curGeom, GL15C.GL_READ_ONLY);
        bindImg16f(3, glTex[2], GL15C.GL_READ_ONLY);
        bindImg16f(4, glTex[3], GL15C.GL_READ_ONLY);
        bindImg16f(5, hdrTex, GL15C.GL_WRITE_ONLY);
        int inTex = filtTex[0];
        if (!s.denoise) {
            GL20C.glUniform1i(locStep, 0);
            GL20C.glUniform1i(locFinal, 1);
            bindImg16f(0, inTex, GL15C.GL_READ_ONLY);
            bindImg16f(2, filtTex[1], GL15C.GL_WRITE_ONLY);
            GL43C.glDispatchCompute(gx, gy, 1);
            GL42C.glMemoryBarrier(GL42C.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT | GL42C.GL_TEXTURE_FETCH_BARRIER_BIT);
        } else {
            int passCount = (s.denoiserMode == PtSettings121.DENOISER_ADVANCED) ? ATROUS_STEPS.length : 3;
            for (int p = 0; p < passCount; p++) {
                int outTex = (inTex == filtTex[0]) ? filtTex[1] : filtTex[0];
                GL20C.glUniform1i(locStep, ATROUS_STEPS[p]);
                GL20C.glUniform1i(locFinal, (p == passCount - 1) ? 1 : 0);
                bindImg16f(0, inTex, GL15C.GL_READ_ONLY);
                bindImg16f(2, outTex, GL15C.GL_WRITE_ONLY);
                GL43C.glDispatchCompute(gx, gy, 1);
                GL42C.glMemoryBarrier(GL42C.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT | GL42C.GL_TEXTURE_FETCH_BARRIER_BIT);
                inTex = outTex;
            }
        }

        // 3. Auto-exposure (prevents sand/snow blowout while keeping caves & nights readable)
        GL20C.glUseProgram(exposureProg);
        GL20C.glUniform1f(GL20C.glGetUniformLocation(exposureProg, "uDeltaTime"), dt);
        GL20C.glUniform1f(GL20C.glGetUniformLocation(exposureProg, "uKey"), 0.48f);
        GL20C.glUniform1f(GL20C.glGetUniformLocation(exposureProg, "uAdapt"), s.autoExposure ? 0.45f : 0.0f);
        GL20C.glUniform1f(GL20C.glGetUniformLocation(exposureProg, "uMinExposure"), s.autoExposure ? 0.14f : 0.58f);
        GL20C.glUniform1f(GL20C.glGetUniformLocation(exposureProg, "uMaxExposure"), s.autoExposure ? 0.85f : 0.58f);
        bindTex(1, hdrTex, GL20C.glGetUniformLocation(exposureProg, "uHdr"), GL11C.GL_LINEAR);
        GL30C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 6, exposureSsbo);
        GL43C.glDispatchCompute(1, 1, 1);
        GL42C.glMemoryBarrier(GL43C.GL_SHADER_STORAGE_BARRIER_BIT);

        // 4. Quarter-res Karis anti-firefly HDR bloom (downsample + H blur + V blur)
        float bloomStr = s.bloom ? (s.fxCinematic ? (0.14f + 0.12f * s.realism) : 0.12f) : 0.0f;
        if (bloomStr > 0.001f) {
            GL20C.glUseProgram(bloomProg);
            int bx = (bloomW + 7) / 8, by = (bloomH + 7) / 8;
            GL20C.glUniform2i(GL20C.glGetUniformLocation(bloomProg, "uDstSize"), bloomW, bloomH);
            GL20C.glUniform1f(GL20C.glGetUniformLocation(bloomProg, "uBrightness"), s.brightness);
            int locBloomMode = GL20C.glGetUniformLocation(bloomProg, "uMode");
            int locBloomSrc = GL20C.glGetUniformLocation(bloomProg, "uSrc");
            bindTex(2, glTex[1], GL20C.glGetUniformLocation(bloomProg, "uSkyFog"), GL11C.GL_LINEAR);

            GL20C.glUniform1i(locBloomMode, 0);
            bindTex(1, hdrTex, locBloomSrc, GL11C.GL_LINEAR);
            bindImg16f(0, bloomA, GL15C.GL_WRITE_ONLY);
            GL43C.glDispatchCompute(bx, by, 1);
            GL42C.glMemoryBarrier(GL42C.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT | GL42C.GL_TEXTURE_FETCH_BARRIER_BIT);

            GL20C.glUniform1i(locBloomMode, 1);
            bindTex(1, bloomA, locBloomSrc, GL11C.GL_LINEAR);
            bindImg16f(0, bloomB, GL15C.GL_WRITE_ONLY);
            GL43C.glDispatchCompute(bx, by, 1);
            GL42C.glMemoryBarrier(GL42C.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT | GL42C.GL_TEXTURE_FETCH_BARRIER_BIT);

            GL20C.glUniform1i(locBloomMode, 2);
            bindTex(1, bloomB, locBloomSrc, GL11C.GL_LINEAR);
            bindImg16f(0, bloomA, GL15C.GL_WRITE_ONLY);
            GL43C.glDispatchCompute(bx, by, 1);
            GL42C.glMemoryBarrier(GL42C.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT | GL42C.GL_TEXTURE_FETCH_BARRIER_BIT);
        }

        // 5. ACES filmic tonemap + exact sky/fog coverage blend -> finalLdrTex
        GL20C.glUseProgram(tonemapProg);
        GL20C.glUniform2i(GL20C.glGetUniformLocation(tonemapProg, "uResolution"), traceW, traceH);
        GL20C.glUniform1f(GL20C.glGetUniformLocation(tonemapProg, "uBrightness"), s.brightness);
        GL20C.glUniform1f(GL20C.glGetUniformLocation(tonemapProg, "uBloomStrength"), bloomStr);
        GL20C.glUniform1f(GL20C.glGetUniformLocation(tonemapProg, "uRealism"), s.realism);
        bindTex(1, hdrTex, GL20C.glGetUniformLocation(tonemapProg, "uHdr"), GL11C.GL_LINEAR);
        bindTex(2, glTex[1], GL20C.glGetUniformLocation(tonemapProg, "uSkyFog"), GL11C.GL_LINEAR);
        bindTex(3, bloomA, GL20C.glGetUniformLocation(tonemapProg, "uBloom"), GL11C.GL_LINEAR);
        GL42C.glBindImageTexture(0, finalLdrTex, 0, false, 0, GL15C.GL_WRITE_ONLY, GL11C.GL_RGBA8);
        GL43C.glDispatchCompute(gx, gy, 1);
        GL42C.glMemoryBarrier(GL42C.GL_TEXTURE_FETCH_BARRIER_BIT | GL42C.GL_FRAMEBUFFER_BARRIER_BIT);

        for (int u = 0; u < 8; u++) {
            GL42C.glBindImageTexture(u, 0, 0, false, 0, GL15C.GL_READ_ONLY, GL30C.GL_RGBA16F);
        }
        GL30C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 6, 0);

        // 6. Fullscreen depth-aware composite onto Minecraft's main framebuffer
        GL11C.glDisable(GL11C.GL_DEPTH_TEST);
        GL11C.glDisable(GL11C.GL_CULL_FACE);
        GL11C.glDisable(GL11C.GL_SCISSOR_TEST);
        GL11C.glDepthMask(false);
        GL11C.glColorMask(true, true, true, true);
        GL11C.glEnable(GL11C.GL_BLEND);
        GL11C.glBlendFunc(GL11C.GL_SRC_ALPHA, GL11C.GL_ONE_MINUS_SRC_ALPHA);
        GL11C.glViewport(0, 0, viewportW, viewportH);

        GL20C.glUseProgram(presentProg);
        bindTex(0, finalLdrTex, GL20C.glGetUniformLocation(presentProg, "uFinal"), GL11C.GL_LINEAR);
        bindTex(1, glTex[5], GL20C.glGetUniformLocation(presentProg, "uDepth"), GL11C.GL_NEAREST);
        boolean useDh = s.dhBlend && isDistantHorizonsLoaded();
        boolean hasMcD = mcDepthTex > 0 && useDh;
        if (hasMcD) {
            ensureDepthCopy(viewportW, viewportH);
            GL13C.glActiveTexture(GL13C.GL_TEXTURE2);
            GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, depthCopyTex);
            GL11C.glCopyTexSubImage2D(GL11C.GL_TEXTURE_2D, 0, 0, 0, 0, 0, viewportW, viewportH);
            int locMcD = GL20C.glGetUniformLocation(presentProg, "uMcDepth");
            if (locMcD >= 0) GL20C.glUniform1i(locMcD, 2);
        }
        int[] dhInfo = useDh ? queryDhDepthInfo() : new int[]{0, 0};
        boolean hasDhD = dhInfo[0] > 0;
        if (hasDhD) {
            bindTex(3, dhInfo[0], GL20C.glGetUniformLocation(presentProg, "uDhDepth"), GL11C.GL_NEAREST);
        }
        GL20C.glUniform1f(GL20C.glGetUniformLocation(presentProg, "uDhPassthrough"), useDh ? 1.0f : 0.0f);
        GL20C.glUniform1f(GL20C.glGetUniformLocation(presentProg, "uHasMcDepth"), hasMcD ? 1.0f : 0.0f);
        GL20C.glUniform1f(GL20C.glGetUniformLocation(presentProg, "uHasDhDepth"), hasDhD ? 1.0f : 0.0f);
        GL20C.glUniform1f(GL20C.glGetUniformLocation(presentProg, "uDhReversed"), dhInfo[1] != 0 ? 1.0f : 0.0f);
        GL20C.glUniform1f(GL20C.glGetUniformLocation(presentProg, "uRtFadeStart"), rtFadeStart);
        GL20C.glUniform1f(GL20C.glGetUniformLocation(presentProg, "uRtFadeEnd"), rtFadeEnd);
        GL20C.glUniform1f(GL20C.glGetUniformLocation(presentProg, "uSharpen"), s.sharpen);
        GL20C.glUniform2f(GL20C.glGetUniformLocation(presentProg, "uTexelSize"), 1.0f / traceW, 1.0f / traceH);

        GL30C.glBindVertexArray(vao);
        GL11C.glDrawArrays(GL11C.GL_TRIANGLES, 0, 3);

        // Update temporal history camera state
        prevCamX = camX; prevCamY = camY; prevCamZ = camZ;
        prevFx = fx; prevFy = fy; prevFz = fz;
        prevRx = rx; prevRy = ry; prevRz = rz;
        prevUx = ux; prevUy = uy; prevUz = uz;
        prevTanHalf = tanHalfFov;
        histIdx = 1 - histIdx;
        historyValid = true;

        // Restore all GL state cleanly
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
        GL14C.glBlendFuncSeparate(prevSrcRgb, prevDstRgb, prevSrcA, prevDstA);
        if (!blendWas) GL11C.glDisable(GL11C.GL_BLEND);
    }

    private void ensureDepthCopy(int w, int h) {
        if (depthCopyTex != 0 && w == depthCopyW && h == depthCopyH) return;
        if (depthCopyTex != 0) GL11C.glDeleteTextures(depthCopyTex);
        depthCopyTex = GL11C.glGenTextures();
        GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, depthCopyTex);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MIN_FILTER, GL11C.GL_NEAREST);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MAG_FILTER, GL11C.GL_NEAREST);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_S, GL12C.GL_CLAMP_TO_EDGE);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_T, GL12C.GL_CLAMP_TO_EDGE);
        GL11C.glTexImage2D(GL11C.GL_TEXTURE_2D, 0, GL14C.GL_DEPTH_COMPONENT24, w, h, 0, GL11C.GL_DEPTH_COMPONENT, GL11C.GL_UNSIGNED_INT, (ByteBuffer) null);
        depthCopyW = w;
        depthCopyH = h;
    }

    private static void bindImg16f(int unit, int tex, int access) {
        GL42C.glBindImageTexture(unit, tex, 0, false, 0, access, GL30C.GL_RGBA16F);
    }

    private static void bindTex(int unit, int tex, int loc, int filter) {
        GL13C.glActiveTexture(GL13C.GL_TEXTURE0 + unit);
        GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, tex);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MIN_FILTER, filter);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MAG_FILTER, filter);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_S, GL12C.GL_CLAMP_TO_EDGE);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_T, GL12C.GL_CLAMP_TO_EDGE);
        if (loc >= 0) GL20C.glUniform1i(loc, unit);
    }

    private static int makeTex(int w, int h, int internalFmt, int filter) {
        int t = GL11C.glGenTextures();
        GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, t);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MIN_FILTER, filter);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MAG_FILTER, filter);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_S, GL12C.GL_CLAMP_TO_EDGE);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_T, GL12C.GL_CLAMP_TO_EDGE);
        int type = (internalFmt == GL11C.GL_RGBA8) ? GL11C.GL_UNSIGNED_BYTE
                : (internalFmt == GL30C.GL_RGBA32F ? GL11C.GL_FLOAT : GL30C.GL_HALF_FLOAT);
        GL11C.glTexImage2D(GL11C.GL_TEXTURE_2D, 0, internalFmt, w, h, 0, GL11C.GL_RGBA, type, (ByteBuffer) null);
        return t;
    }

    private static int compileCompute(String src) {
        int s = compile(GL43C.GL_COMPUTE_SHADER, src);
        if (s == 0) return 0;
        int p = GL20C.glCreateProgram();
        GL20C.glAttachShader(p, s);
        GL20C.glLinkProgram(p);
        GL20C.glDeleteShader(s);
        if (GL20C.glGetProgrami(p, GL20C.GL_LINK_STATUS) == 0) {
            GL20C.glDeleteProgram(p);
            return 0;
        }
        return p;
    }

    private static int linkGraphics(String vsSrc, String fsSrc) {
        int vs = compile(GL20C.GL_VERTEX_SHADER, vsSrc);
        int fs = compile(GL20C.GL_FRAGMENT_SHADER, fsSrc);
        if (vs == 0 || fs == 0) return 0;
        int p = GL20C.glCreateProgram();
        GL20C.glAttachShader(p, vs);
        GL20C.glAttachShader(p, fs);
        GL20C.glLinkProgram(p);
        GL20C.glDeleteShader(vs);
        GL20C.glDeleteShader(fs);
        if (GL20C.glGetProgrami(p, GL20C.GL_LINK_STATUS) == 0) {
            GL20C.glDeleteProgram(p);
            return 0;
        }
        return p;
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

    private void deleteTextures() {
        for (int i = 0; i < 2; i++) {
            if (reservoirTex[i] != 0) { GL11C.glDeleteTextures(reservoirTex[i]); reservoirTex[i] = 0; }
            if (accumTex[i] != 0) { GL11C.glDeleteTextures(accumTex[i]); accumTex[i] = 0; }
            if (momentsTex[i] != 0) { GL11C.glDeleteTextures(momentsTex[i]); momentsTex[i] = 0; }
            if (filtTex[i] != 0) { GL11C.glDeleteTextures(filtTex[i]); filtTex[i] = 0; }
        }
        if (restirLightTex != 0) { GL11C.glDeleteTextures(restirLightTex); restirLightTex = 0; }
        if (hdrTex != 0) { GL11C.glDeleteTextures(hdrTex); hdrTex = 0; }
        if (bloomA != 0) { GL11C.glDeleteTextures(bloomA); bloomA = 0; }
        if (bloomB != 0) { GL11C.glDeleteTextures(bloomB); bloomB = 0; }
        if (finalLdrTex != 0) { GL11C.glDeleteTextures(finalLdrTex); finalLdrTex = 0; }
        if (depthCopyTex != 0) { GL11C.glDeleteTextures(depthCopyTex); depthCopyTex = 0; depthCopyW = depthCopyH = 0; }
        rtW = rtH = bloomW = bloomH = 0;
    }

    public void close() {
        deleteTextures();
        if (restirProg != 0) { GL20C.glDeleteProgram(restirProg); restirProg = 0; }
        if (temporalProg != 0) { GL20C.glDeleteProgram(temporalProg); temporalProg = 0; }
        if (atrousProg != 0) { GL20C.glDeleteProgram(atrousProg); atrousProg = 0; }
        if (exposureProg != 0) { GL20C.glDeleteProgram(exposureProg); exposureProg = 0; }
        if (bloomProg != 0) { GL20C.glDeleteProgram(bloomProg); bloomProg = 0; }
        if (tonemapProg != 0) { GL20C.glDeleteProgram(tonemapProg); tonemapProg = 0; }
        if (presentProg != 0) { GL20C.glDeleteProgram(presentProg); presentProg = 0; }
        if (vao != 0) { GL30C.glDeleteVertexArrays(vao); vao = 0; }
        if (exposureSsbo != 0) { GL15C.glDeleteBuffers(exposureSsbo); exposureSsbo = 0; }
    }
}
