package com.mrmcclean.moderntekkitbots.betasurvival;

import com.mrmcclean.moderntekkitbots.BotConfig;
import com.mrmcclean.moderntekkitbots.ModernTekkitBots;
import net.minecraft.core.component.DataComponents;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.food.FoodProperties;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.event.entity.living.LivingEntityUseItemEvent;
import net.neoforged.neoforge.event.entity.living.LivingKnockBackEvent;
import net.neoforged.neoforge.event.entity.player.CriticalHitEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.tick.PlayerTickEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;

/**
 * Beta 1.7.3 survival & combat rules for Minecraft 1.21.1 NeoForge with FULLY INDEPENDENT toggles:
 *  - `betaNoHunger` (GameRule + config): disables hunger bar, eating food heals HP directly
 *  - `betaNoSprint` (GameRule + config): disables sprinting independently from hunger!
 *  - `betaCombat`   (GameRule + config): removes 1.9 attack cooldown, critical hits, and sprint knockback
 */
public final class BetaSurvival {
    public static GameRules.Key<GameRules.BooleanValue> RULE_NO_HUNGER;
    public static GameRules.Key<GameRules.BooleanValue> RULE_NO_SPRINT;
    public static GameRules.Key<GameRules.BooleanValue> RULE_BETA_COMBAT;

    private static final ResourceLocation NO_COOLDOWN_ID =
            ResourceLocation.fromNamespaceAndPath(ModernTekkitBots.MOD_ID, "beta_no_attack_cooldown");

    // Client-side synced state
    public static volatile boolean clientNoHunger = false;
    public static volatile boolean clientNoSprint = false;
    public static volatile boolean clientBetaCombat = false;

    private static int syncTick = 0;
    private static boolean lastNoHunger, lastNoSprint, lastBetaCombat;
    private static boolean lastSynced = false;

    private BetaSurvival() {}

    /** Must be called during FMLCommonSetupEvent (BEFORE any World/GameRules instance is constructed). */
    public static synchronized void registerGameRules() {
        if (RULE_NO_HUNGER == null) {
            RULE_NO_HUNGER = GameRules.register("betaNoHunger", GameRules.Category.PLAYER,
                    GameRules.BooleanValue.create(false));
        }
        if (RULE_NO_SPRINT == null) {
            RULE_NO_SPRINT = GameRules.register("betaNoSprint", GameRules.Category.PLAYER,
                    GameRules.BooleanValue.create(false));
        }
        if (RULE_BETA_COMBAT == null) {
            RULE_BETA_COMBAT = GameRules.register("betaCombat", GameRules.Category.PLAYER,
                    GameRules.BooleanValue.create(false));
        }
    }

    public static void applyConfigDefaults(MinecraftServer server) {
        GameRules gr = server.getGameRules();
        if (RULE_NO_HUNGER != null && BotConfig.BETA_NO_HUNGER_DEFAULT.get()) {
            gr.getRule(RULE_NO_HUNGER).set(true, server);
        }
        if (RULE_NO_SPRINT != null && BotConfig.BETA_NO_SPRINT_DEFAULT.get()) {
            gr.getRule(RULE_NO_SPRINT).set(true, server);
        }
        if (RULE_BETA_COMBAT != null && BotConfig.BETA_COMBAT_DEFAULT.get()) {
            gr.getRule(RULE_BETA_COMBAT).set(true, server);
        }
        org.slf4j.LoggerFactory.getLogger("ModernTekkitBots").info(
                "BetaSurvival active: betaNoHunger={} (Beta direct-heart food healing), betaNoSprint={} (sprinting {}), betaCombat={}",
                isNoHunger(server.overworld()),
                isNoSprint(server.overworld()),
                isNoSprint(server.overworld()) ? "disabled" : "enabled",
                isBetaCombat(server.overworld()));
    }

    public static boolean isNoHunger(Level level) {
        if (level == null) return false;
        if (level.isClientSide) return clientNoHunger;
        if (RULE_NO_HUNGER == null) return false;
        GameRules.BooleanValue rule = level.getGameRules().getRule(RULE_NO_HUNGER);
        return rule != null && rule.get();
    }

    public static boolean isNoSprint(Level level) {
        if (level == null) return false;
        if (level.isClientSide) return clientNoSprint;
        if (RULE_NO_SPRINT == null) return false;
        GameRules.BooleanValue rule = level.getGameRules().getRule(RULE_NO_SPRINT);
        return rule != null && rule.get();
    }

    public static boolean isBetaCombat(Level level) {
        if (level == null) return false;
        if (level.isClientSide) return clientBetaCombat;
        if (RULE_BETA_COMBAT == null) return false;
        GameRules.BooleanValue rule = level.getGameRules().getRule(RULE_BETA_COMBAT);
        return rule != null && rule.get();
    }

    public static float healAmountFor(ItemStack stack) {
        FoodProperties food = stack.get(DataComponents.FOOD);
        if (food == null) return 0f;
        // Classic Beta scaling: 1 nutrition point = 1 half-heart (clamped 1..16 HP)
        return Math.max(1.0f, Math.min(16.0f, food.nutrition() * 1.0f));
    }

    public static void onPlayerLogin(PlayerEvent.PlayerLoggedInEvent event) {
        if (event.getEntity() instanceof ServerPlayer sp) {
            Level lvl = sp.level();
            PacketDistributor.sendToPlayer(sp, new BetaRulesPayload(
                    isNoHunger(lvl), isNoSprint(lvl), isBetaCombat(lvl)));
        }
    }

    public static void onServerTick(ServerTickEvent.Post event) {
        if (++syncTick % 20 != 0) return;
        MinecraftServer server = event.getServer();
        Level overworld = server.overworld();
        boolean nh = isNoHunger(overworld);
        boolean ns = isNoSprint(overworld);
        boolean bc = isBetaCombat(overworld);
        if (!lastSynced || nh != lastNoHunger || ns != lastNoSprint || bc != lastBetaCombat) {
            lastSynced = true;
            lastNoHunger = nh;
            lastNoSprint = ns;
            lastBetaCombat = bc;
            PacketDistributor.sendToAllPlayers(new BetaRulesPayload(nh, ns, bc));
        }
    }

    public static void onPlayerTick(PlayerTickEvent.Pre event) {
        Player p = event.getEntity();
        Level lvl = p.level();

        // 1. Independent No-Hunger rule (Beta 1.7.3 healing):
        //    - When hurt: foodLevel=17 (>6 allows sprinting, <18 blocks vanilla passive regen, <20 lets food be eaten to heal!)
        //    - When full HP: foodLevel=20 (prevents wasting regular food when already at full health)
        if (isNoHunger(lvl) && !lvl.isClientSide) {
            int targetFood = (p.getHealth() < p.getMaxHealth()) ? 17 : 20;
            if (p.getFoodData().getFoodLevel() != targetFood) {
                p.getFoodData().setFoodLevel(targetFood);
            }
            p.getFoodData().setSaturation(0.0f);
            p.getFoodData().setExhaustion(0.0f);
        }

        // 2. Independent No-Sprint rule (can be toggled separately from hunger!)
        if (isNoSprint(lvl) && p.isSprinting()) {
            p.setSprinting(false);
        }

        // 3. Independent Beta Combat rule (removes 1.9 attack cooldown)
        if (!lvl.isClientSide && p.tickCount % 20 == 0) {
            AttributeInstance speed = p.getAttribute(Attributes.ATTACK_SPEED);
            if (speed != null) {
                boolean want = isBetaCombat(lvl);
                boolean has = speed.getModifier(NO_COOLDOWN_ID) != null;
                if (want && !has) {
                    speed.addTransientModifier(new AttributeModifier(
                            NO_COOLDOWN_ID, 1024.0, AttributeModifier.Operation.ADD_VALUE));
                } else if (!want && has) {
                    speed.removeModifier(NO_COOLDOWN_ID);
                }
            }
        }
    }

    /** When betaNoHunger is on, eating any food heals HP directly like Beta 1.7.3. */
    public static void onFinishEat(LivingEntityUseItemEvent.Finish event) {
        if (!(event.getEntity() instanceof Player p) || p.level().isClientSide) return;
        if (!isNoHunger(p.level())) return;
        float heal = healAmountFor(event.getItem());
        if (heal > 0f) {
            p.heal(heal);
            p.getFoodData().setFoodLevel((p.getHealth() < p.getMaxHealth()) ? 17 : 20);
            p.getFoodData().setSaturation(0.0f);
            p.getFoodData().setExhaustion(0.0f);
        }
    }

    public static void onCriticalHit(CriticalHitEvent event) {
        if (isBetaCombat(event.getEntity().level()) && event.isVanillaCritical()) {
            event.setCriticalHit(false);
            event.setDamageMultiplier(1.0f);
        }
    }

    public static void onKnockback(LivingKnockBackEvent event) {
        if (event.getEntity().getLastHurtByMob() instanceof Player attacker && isBetaCombat(attacker.level())) {
            if (event.getStrength() > 0.4f) {
                event.setStrength(0.4f);
            }
        }
    }
}
