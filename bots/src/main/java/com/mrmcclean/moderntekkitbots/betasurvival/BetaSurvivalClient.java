package com.mrmcclean.moderntekkitbots.betasurvival;

import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderGuiLayerEvent;
import net.neoforged.neoforge.client.gui.VanillaGuiLayers;
import net.neoforged.neoforge.event.entity.player.ItemTooltipEvent;

/**
 * Client-side hooks for Beta Survival:
 *  - Hides the food bar ONLY when `betaNoHunger` is active.
 *  - Shows classic direct-heal HP preview on food tooltips when `betaNoHunger` is active.
 *  - Suppresses client sprint key when `betaNoSprint` is active (independent from hunger!).
 */
public final class BetaSurvivalClient {
    private BetaSurvivalClient() {}

    public static void onRenderGuiLayerPre(RenderGuiLayerEvent.Pre event) {
        if (BetaSurvival.clientNoHunger && event.getName().equals(VanillaGuiLayers.FOOD_LEVEL)) {
            event.setCanceled(true);
        }
    }

    public static void onClientTick(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;
        if (BetaSurvival.clientNoHunger) {
            int targetFood = (mc.player.getHealth() < mc.player.getMaxHealth()) ? 17 : 20;
            mc.player.getFoodData().setFoodLevel(targetFood);
            mc.player.getFoodData().setSaturation(0.0f);
        }
        if (!BetaSurvival.clientNoSprint) return;
        if (mc.player.isSprinting()) {
            mc.player.setSprinting(false);
        }
        if (mc.options != null && mc.options.keySprint.isDown()) {
            mc.options.keySprint.setDown(false);
        }
    }

    public static void onItemTooltip(ItemTooltipEvent event) {
        if (!BetaSurvival.clientNoHunger) return;
        float heal = BetaSurvival.healAmountFor(event.getItemStack());
        if (heal > 0f) {
            float hearts = heal / 2.0f;
            String label = (hearts == (int) hearts) ? Integer.toString((int) hearts) : String.format("%.1f", hearts);
            event.getToolTip().add(Component.literal("Heals " + label + " hearts (Beta No-Hunger)").withStyle(ChatFormatting.GREEN));
        }
    }
}
