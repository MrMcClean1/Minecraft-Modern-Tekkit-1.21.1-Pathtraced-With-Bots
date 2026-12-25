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
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Applies wall-collision-safe Alpha 1.0.16 Over-the-Shoulder Right / Left F5 offset at the TAIL of Camera.setup(),
 * after Minecraft finishes vanilla third-person zoom-back, so Vanilla F5, Distant Horizons, Entity capture, and
 * Vulkan Path Tracing all share the exact same shoulder-shifted camera position with zero clipping or jitter.
 */
@Mixin(Camera.class)
public abstract class ShoulderCameraMixin {
    @Shadow private Vec3 position;
    @Shadow @Final private Vector3f left;
    @Shadow private Entity entity;
    @Shadow private boolean detached;
    @Shadow protected abstract void setPosition(Vec3 pos);

    @Inject(method = "setup", at = @At("TAIL"))
    private void moderntekkitpt$applyShoulderOffset(BlockGetter level, Entity renderView, boolean thirdPerson, boolean mirrored, float partialTick, CallbackInfo ci) {
        if (!thirdPerson || mirrored || !this.detached || level == null) return;
        PtSettings121 s = PtSettings121.INSTANCE;
        if (s.thirdPersonStyle == PtSettings121.F5_BEHIND) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.options == null || mc.options.getCameraType() != CameraType.THIRD_PERSON_BACK) return;
        float sideSign = (s.thirdPersonStyle == PtSettings121.F5_SHOULDER_RIGHT) ? 1.0f : -1.0f;
        float wantOffset = Math.max(0.3f, Math.min(1.5f, s.shoulderOffset));
        // Camera.left points to viewer's left; negate for right shoulder
        Vec3 base = this.position;
        Vec3 rightDir = new Vec3(-this.left.x, -this.left.y, -this.left.z);
        Vec3 target = base.add(rightDir.scale(sideSign * wantOffset));
        BlockHitResult hit = level.clip(new ClipContext(
                base, target, ClipContext.Block.VISUAL, ClipContext.Fluid.NONE, this.entity != null ? this.entity : renderView));
        Vec3 finalPos = target;
        if (hit.getType() != HitResult.Type.MISS) {
            double safeDist = Math.max(0.0, hit.getLocation().distanceTo(base) - 0.18);
            finalPos = base.add(rightDir.scale(sideSign * safeDist));
        }
        this.setPosition(finalPos);
    }
}
