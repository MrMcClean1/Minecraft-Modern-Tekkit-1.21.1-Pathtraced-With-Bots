package com.mrmcclean.moderntekkitbots;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.decoration.HangingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.event.entity.EntityTeleportEvent;
import net.neoforged.neoforge.event.entity.EntityTravelToDimensionEvent;
import net.neoforged.neoforge.event.entity.living.LivingChangeTargetEvent;
import net.neoforged.neoforge.event.entity.living.LivingFallEvent;
import net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent;
import net.neoforged.neoforge.event.entity.player.PlayerXpEvent;
import net.neoforged.neoforge.event.level.ExplosionEvent;
import net.neoforged.neoforge.event.tick.EntityTickEvent;

/**
 * Clean-room backports of confirmed Vanilla Minecraft 1.21.1 bugs fixed in 1.21.2-1.21.4.
 * Implemented strictly via NeoForge EventBus listeners (100% Dedicated Server & Multiplayer safe,
 * zero client-only imports, zero mixin conflicts with ATM10's 498 mods, toggleable via config).
 */
public final class VanillaFixes121 {
    private static final int MAX_SAFE_XP_LEVEL = 1_000_000;
    private static final double LONG_TELEPORT_DIST_SQ = 64.0 * 64.0;

    private VanillaFixes121() {}

    private static boolean enabled() {
        try {
            return BotConfig.VANILLA_FIXES_ENABLED.get();
        } catch (Throwable ignored) {
            return true;
        }
    }

    /** 121-01 (MC-54532): Prevent full fall damage when sneaking while landing on a Slime Block. */
    public static void onLivingFall(LivingFallEvent ev) {
        if (!enabled()) return;
        LivingEntity entity = ev.getEntity();
        Level level = entity.level();
        if (level == null || !entity.isSuppressingBounce()) return;
        BlockPos feet = entity.blockPosition();
        if (level.getBlockState(feet.below()).is(Blocks.SLIME_BLOCK)
                || level.getBlockState(feet).is(Blocks.SLIME_BLOCK)) {
            ev.setDamageMultiplier(0.0F);
        }
    }

    /** 121-02 (MC-276605/276624/276716): Clamp Ender Pearl portal exit onto clear standing headroom + portal cooldown. */
    public static void onEnderPearlTeleport(EntityTeleportEvent.EnderPearl ev) {
        if (!enabled()) return;
        ServerPlayer sp = ev.getPlayer();
        if (sp == null) return;
        Level level = sp.level();
        if (level == null) return;
        BlockPos dst = BlockPos.containing(ev.getTargetX(), ev.getTargetY(), ev.getTargetZ());
        boolean nearPortal = isPortalBlock(level.getBlockState(dst))
                || isPortalBlock(level.getBlockState(dst.below()))
                || isPortalBlock(level.getBlockState(dst.above()));
        if (nearPortal) {
            if (level.getBlockState(dst).isSuffocating(level, dst)
                    && !level.getBlockState(dst.above()).isSuffocating(level, dst.above())) {
                ev.setTargetY(dst.getY() + 1.01);
            }
            sp.setPortalCooldown();
        }
    }

    private static boolean isPortalBlock(BlockState st) {
        return st.is(Blocks.NETHER_PORTAL) || st.is(Blocks.END_PORTAL) || st.is(Blocks.END_GATEWAY);
    }

    /** 121-03 (MC-1673): Honor mobGriefing=false for paintings, item frames, leads, and armor stands in mob explosions. */
    public static void onExplosionDetonate(ExplosionEvent.Detonate ev) {
        if (!enabled()) return;
        Level level = ev.getLevel();
        if (level == null || level.isClientSide()) return;
        if (level.getGameRules().getBoolean(GameRules.RULE_MOBGRIEFING)) return;
        Entity source = ev.getExplosion().getIndirectSourceEntity();
        if (source instanceof Mob && !(source instanceof Player)) {
            ev.getAffectedEntities().removeIf(e -> e instanceof HangingEntity || e instanceof ArmorStand);
        }
    }

    /** 121-03 (MC-1673): Honor mobGriefing=false for armor stands damaged by non-player mobs. */
    public static void onLivingIncomingDamage(LivingIncomingDamageEvent ev) {
        if (!enabled()) return;
        LivingEntity target = ev.getEntity();
        Level level = target.level();
        if (level == null || level.isClientSide()) return;
        if (target instanceof ArmorStand && !level.getGameRules().getBoolean(GameRules.RULE_MOBGRIEFING)) {
            Entity attacker = ev.getSource().getEntity();
            if (attacker instanceof Mob && !(attacker instanceof Player)) {
                ev.setCanceled(true);
            }
        }
    }

    /** 121-04 (MC-110386): Reject mobs setting themselves as their own attack target. */
    public static void onLivingChangeTarget(LivingChangeTargetEvent ev) {
        if (!enabled()) return;
        if (ev.getNewAboutToBeSetTarget() != null && ev.getNewAboutToBeSetTarget() == ev.getEntity()) {
            ev.setCanceled(true);
        }
    }

    /** 121-05 (MC-3266): Clamp XP level changes to prevent Integer.MAX_VALUE overflow into negative levels. */
    public static void onPlayerXpLevelChange(PlayerXpEvent.LevelChange ev) {
        if (!enabled()) return;
        int current = ev.getEntity().experienceLevel;
        int delta = ev.getLevels();
        long sum = (long) current + (long) delta;
        if (sum > MAX_SAFE_XP_LEVEL) {
            ev.setLevels(Math.max(0, MAX_SAFE_XP_LEVEL - current));
        } else if (sum < 0L) {
            ev.setLevels(-current);
        }
    }

    /** 121-06 (MC-276963): Prevent 20Hz water+lava overlapping fire-state oscillation spam. */
    public static void onEntityTickPost(EntityTickEvent.Post ev) {
        if (!enabled()) return;
        Entity e = ev.getEntity();
        if (e.level() == null || e.level().isClientSide()) return;
        if (e.isInWater() && e.isInLava() && e.getRemainingFireTicks() > 0 && e.getRemainingFireTicks() < 20) {
            e.setRemainingFireTicks(20);
        }
    }

    /** 121-07 (MC-277977): Cleanly cancel Elytra fallFlying on long-distance (>64m) teleports. */
    public static void onEntityTeleport(EntityTeleportEvent ev) {
        if (!enabled()) return;
        if (ev.getEntity() instanceof ServerPlayer sp && sp.isFallFlying()) {
            double dx = ev.getTargetX() - sp.getX();
            double dy = ev.getTargetY() - sp.getY();
            double dz = ev.getTargetZ() - sp.getZ();
            if ((dx * dx + dy * dy + dz * dz) > LONG_TELEPORT_DIST_SQ) {
                sp.stopFallFlying();
            }
        }
    }

    /** 121-07 (MC-277977): Cleanly cancel Elytra fallFlying on cross-dimension travel. */
    public static void onEntityTravelDimension(EntityTravelToDimensionEvent ev) {
        if (!enabled()) return;
        if (ev.getEntity() instanceof ServerPlayer sp && sp.isFallFlying()) {
            sp.stopFallFlying();
        }
    }
}
