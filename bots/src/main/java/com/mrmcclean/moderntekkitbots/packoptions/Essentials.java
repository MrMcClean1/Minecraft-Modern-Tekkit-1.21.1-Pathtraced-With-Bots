package com.mrmcclean.moderntekkitbots.packoptions;

import com.mrmcclean.moderntekkitbots.BotConfig;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Optional Essentials commands (`/sethome`, `/home`, `/back`, `/spawn`, `/tpa`, `/tpaccept`),
 * matching the BetaPT/TekkitSMP server feature set (configurable via `essentialsEnabled`).
 */
public final class Essentials {
    public record Spot(ResourceKey<Level> dim, double x, double y, double z, float yaw) {}

    private static final Map<UUID, Spot> HOMES = new ConcurrentHashMap<>();
    private static final Map<UUID, Spot> BACKS = new ConcurrentHashMap<>();
    private static final Map<UUID, UUID> TPA_PENDING = new ConcurrentHashMap<>();

    private Essentials() {}

    public static void onDeath(LivingDeathEvent event) {
        if (event.getEntity() instanceof ServerPlayer p) {
            BACKS.put(p.getUUID(), new Spot(p.level().dimension(), p.getX(), p.getY(), p.getZ(), p.getYRot()));
        }
    }

    public static String setHome(ServerPlayer p) {
        if (!BotConfig.ESSENTIALS_ENABLED.get()) return "Essentials commands are disabled in config.";
        HOMES.put(p.getUUID(), new Spot(p.level().dimension(), p.getX(), p.getY(), p.getZ(), p.getYRot()));
        return "Home set at " + p.blockPosition().toShortString() + " (" + p.level().dimension().location() + ").";
    }

    public static String goHome(ServerPlayer p) {
        if (!BotConfig.ESSENTIALS_ENABLED.get()) return "Essentials commands are disabled in config.";
        Spot s = HOMES.get(p.getUUID());
        if (s == null) return "No home set yet. Use /sethome first.";
        return teleport(p, s, "Teleported home.");
    }

    public static String goBack(ServerPlayer p) {
        if (!BotConfig.ESSENTIALS_ENABLED.get()) return "Essentials commands are disabled in config.";
        Spot s = BACKS.get(p.getUUID());
        if (s == null) return "No previous location recorded.";
        return teleport(p, s, "Teleported back.");
    }

    public static String goSpawn(ServerPlayer p) {
        if (!BotConfig.ESSENTIALS_ENABLED.get()) return "Essentials commands are disabled in config.";
        ServerLevel ow = p.server.overworld();
        BlockPos sp = ow.getSharedSpawnPos();
        return teleport(p, new Spot(Level.OVERWORLD, sp.getX() + 0.5, sp.getY() + 1, sp.getZ() + 0.5, 0f), "Teleported to spawn.");
    }

    public static String tpa(ServerPlayer from, ServerPlayer target) {
        if (!BotConfig.ESSENTIALS_ENABLED.get()) return "Essentials commands are disabled in config.";
        TPA_PENDING.put(target.getUUID(), from.getUUID());
        target.sendSystemMessage(Component.literal("[TPA] " + from.getName().getString() + " wants to teleport to you. Run /tpaccept."));
        return "Sent teleport request to " + target.getName().getString() + ".";
    }

    public static String tpAccept(ServerPlayer target) {
        if (!BotConfig.ESSENTIALS_ENABLED.get()) return "Essentials commands are disabled in config.";
        UUID reqId = TPA_PENDING.remove(target.getUUID());
        if (reqId == null) return "No pending teleport request.";
        ServerPlayer from = target.server.getPlayerList().getPlayer(reqId);
        if (from == null) return "Requesting player is offline.";
        return teleport(from, new Spot(target.level().dimension(), target.getX(), target.getY(), target.getZ(), target.getYRot()),
                "Teleported " + from.getName().getString() + " to " + target.getName().getString() + ".");
    }

    private static String teleport(ServerPlayer p, Spot s, String okMsg) {
        ServerLevel dst = p.server.getLevel(s.dim());
        if (dst == null) return "Target dimension not loaded: " + s.dim().location();
        BACKS.put(p.getUUID(), new Spot(p.level().dimension(), p.getX(), p.getY(), p.getZ(), p.getYRot()));
        p.teleportTo(dst, s.x(), s.y(), s.z(), s.yaw(), 0f);
        return okMsg;
    }

    public static ResourceKey<Level> dimKey(String id) {
        return ResourceKey.create(Registries.DIMENSION, ResourceLocation.parse(id));
    }
}
