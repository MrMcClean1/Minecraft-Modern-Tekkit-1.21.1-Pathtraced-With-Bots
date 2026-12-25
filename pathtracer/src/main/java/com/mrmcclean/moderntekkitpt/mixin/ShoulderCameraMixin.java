package com.mrmcclean.moderntekkitpt.mixin;

import com.mrmcclean.moderntekkitpt.PtSettings121;
import net.minecraft.client.Camera;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Config-driven, wall-collision-safe, 2-axis aim-converged Over-the-Shoulder Right / Left F5 camera
 * applied at the TAIL of Camera.setup(). Moves Minecraft's authoritative Camera so Vanilla F5,
 * Distant Horizons, Entity capture, and Vulkan Path Tracing stay 100% pixel-aligned.
 * All parameters are read from PtSettings121 (moderntekkitpt-settings.properties).
 */
@Mixin(Camera.class)
public abstract class ShoulderCameraMixin {
    @Shadow private Vec3 position;
    @Shadow @Final private Vector3f left;
    @Shadow @Final private Vector3f up;
    @Shadow private Entity entity;
    @Shadow private boolean detached;
    @Shadow private float yRot;
    @Shadow private float xRot;
    @Shadow protected abstract void setPosition(Vec3 pos);
    @Shadow protected abstract void setRotation(float yRot, float xRot);

    @Unique private static double moderntekkitpt$smoothReach = -1.0;

    @Inject(method = "setup", at = @At("TAIL"))
    private void moderntekkitpt$applyShoulderOffset(BlockGetter level, Entity renderView, boolean thirdPerson, boolean mirrored, float partialTick, CallbackInfo ci) {
        if (!thirdPerson || mirrored || !this.detached || level == null) return;
        PtSettings121 s = PtSettings121.INSTANCE;
        if (s.thirdPersonStyle == PtSettings121.F5_BEHIND) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.options == null || mc.options.getCameraType() != CameraType.THIRD_PERSON_BACK) return;
        if (moderntekkitpt$smoothReach < 0.0) moderntekkitpt$smoothReach = s.defaultAimDistance;

        float sideSign = (s.thirdPersonStyle == PtSettings121.F5_SHOULDER_RIGHT) ? 1.0f : -1.0f;
        double wantSide = Math.max(0.15, Math.min(1.5, s.shoulderOffset));
        double wantLift = s.shoulderLiftY;
        double pad = Math.max(0.05, Math.min(0.5, s.wallClipPadding));

        // Camera.left points viewer-left; negate for viewer-right. Camera.up points viewer-up.
        Vec3 base = this.position;
        Vec3 rightDir = new Vec3(-this.left.x, -this.left.y, -this.left.z);
        Vec3 upDir = new Vec3(this.up.x, this.up.y, this.up.z);
        Vec3 offsetVec = rightDir.scale(sideSign * wantSide).add(upDir.scale(wantLift));
        Vec3 target = base.add(offsetVec);
        BlockHitResult hit = level.clip(new ClipContext(
                base, target, ClipContext.Block.VISUAL, ClipContext.Fluid.NONE, this.entity != null ? this.entity : renderView));

        double actualSide = wantSide;
        double actualLift = wantLift;
        Vec3 finalPos = target;
        if (hit.getType() != HitResult.Type.MISS) {
            double fullLen = offsetVec.length();
            double sd = hit.getLocation().distanceTo(base);
            double frac = fullLen > 1e-4 ? Math.max(0.0, (sd - pad) / fullLen) : 0.0;
            actualSide = wantSide * frac;
            actualLift = wantLift * frac;
            finalPos = base.add(offsetVec.scale(frac));
        }
        this.setPosition(finalPos);

        // Dynamic 2-axis aim-convergence (yaw + pitch) onto live crosshair target
        if (s.aimConvergenceEnabled && (actualSide > 0.01 || Math.abs(actualLift) > 0.01) && renderView != null) {
            Vec3 eyePos = renderView.getEyePosition(partialTick);
            double camDist = base.distanceTo(eyePos);
            double targetDist = s.defaultAimDistance;
            HitResult aim = mc.hitResult;
            if (aim != null && aim.getType() != HitResult.Type.MISS) {
                targetDist = Math.max(s.minAimDistance, Math.min(s.maxAimDistance, eyePos.distanceTo(aim.getLocation())));
            }
            moderntekkitpt$smoothReach += (targetDist - moderntekkitpt$smoothReach) * s.aimConvergeSmoothing;
            double depth = camDist + moderntekkitpt$smoothReach;
            float convergeYaw = (float) Math.toDegrees(Math.atan2(actualSide, depth));
            float convergePitch = (float) Math.toDegrees(Math.atan2(actualLift, Math.hypot(actualSide, depth)));
            this.setRotation(this.yRot - sideSign * convergeYaw, this.xRot + convergePitch);
        }
    }
}
