package com.mrmcclean.moderntekkitbots.packoptions;

import com.mrmcclean.moderntekkitbots.BotConfig;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.neoforged.neoforge.event.level.BlockEvent;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Optional Factions & Land Claims (`/f create|claim|unclaim|info`), off by default like BetaPT/TekkitSMP.
 */
public final class Factions {
    public static final class Faction {
        public final String name;
        public final UUID leader;
        public final Set<UUID> members = ConcurrentHashMap.newKeySet();
        public final Set<String> claims = ConcurrentHashMap.newKeySet();

        Faction(String name, UUID leader) {
            this.name = name;
            this.leader = leader;
            this.members.add(leader);
        }
    }

    private static final Map<String, Faction> BY_NAME = new ConcurrentHashMap<>();
    private static final Map<UUID, Faction> BY_PLAYER = new ConcurrentHashMap<>();
    private static final Map<String, Faction> BY_CHUNK = new ConcurrentHashMap<>();

    private Factions() {}

    private static String chunkKey(ServerPlayer p) {
        ChunkPos cp = p.chunkPosition();
        return p.level().dimension().location() + ":" + cp.x + "," + cp.z;
    }

    public static String create(ServerPlayer p, String name) {
        if (!BotConfig.FACTIONS_ENABLED.get()) return "Factions are off (enable factionsEnabled in config).";
        if (BY_PLAYER.containsKey(p.getUUID())) return "You are already in faction " + BY_PLAYER.get(p.getUUID()).name + ".";
        String key = name.toLowerCase(Locale.ROOT);
        if (BY_NAME.containsKey(key)) return "Faction " + name + " already exists.";
        Faction f = new Faction(name, p.getUUID());
        BY_NAME.put(key, f);
        BY_PLAYER.put(p.getUUID(), f);
        return "Created faction " + name + ".";
    }

    public static String claim(ServerPlayer p) {
        if (!BotConfig.FACTIONS_ENABLED.get()) return "Factions are off.";
        Faction f = BY_PLAYER.get(p.getUUID());
        if (f == null) return "Join or create a faction first (/f create <name>).";
        int max = Math.max(4, f.members.size() * 8);
        if (f.claims.size() >= max) return "Claim limit reached (" + f.claims.size() + "/" + max + ").";
        String ck = chunkKey(p);
        Faction owner = BY_CHUNK.get(ck);
        if (owner != null && owner != f) return "Chunk already claimed by " + owner.name + ".";
        BY_CHUNK.put(ck, f);
        f.claims.add(ck);
        return "Claimed chunk " + ck + " for " + f.name + " (" + f.claims.size() + "/" + max + ").";
    }

    public static String unclaim(ServerPlayer p) {
        if (!BotConfig.FACTIONS_ENABLED.get()) return "Factions are off.";
        Faction f = BY_PLAYER.get(p.getUUID());
        String ck = chunkKey(p);
        if (f == null || BY_CHUNK.get(ck) != f) return "Your faction does not own this chunk.";
        BY_CHUNK.remove(ck);
        f.claims.remove(ck);
        return "Unclaimed chunk " + ck + ".";
    }

    public static String info(ServerPlayer p) {
        if (!BotConfig.FACTIONS_ENABLED.get()) return "Factions are off (enable factionsEnabled in config).";
        Faction mine = BY_PLAYER.get(p.getUUID());
        Faction here = BY_CHUNK.get(chunkKey(p));
        return "Your faction: " + (mine == null ? "none" : mine.name + " (" + mine.claims.size() + " claims)")
                + " | Standing in: " + (here == null ? "Wilderness" : here.name);
    }

    public static void onBlockBreak(BlockEvent.BreakEvent event) {
        if (!BotConfig.FACTIONS_ENABLED.get()) return;
        if (!(event.getPlayer() instanceof ServerPlayer sp)) return;
        ChunkPos cp = new ChunkPos(event.getPos());
        String ck = sp.level().dimension().location() + ":" + cp.x + "," + cp.z;
        Faction owner = BY_CHUNK.get(ck);
        if (owner != null && !owner.members.contains(sp.getUUID()) && !sp.hasPermissions(2)) {
            event.setCanceled(true);
            sp.sendSystemMessage(Component.literal("[Factions] Protected territory of " + owner.name + "."));
        }
    }
}
