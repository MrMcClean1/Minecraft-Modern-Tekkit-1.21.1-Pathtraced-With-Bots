package com.mrmcclean.moderntekkitbots.betasurvival;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.blaze3d.platform.InputConstants;
import com.mrmcclean.moderntekkitbots.ModernTekkitBots;
import com.mrmcclean.moderntekkitbots.client.ChestOrganizerClient;
import com.mrmcclean.moderntekkitbots.client.DigitalGuideScreen;
import com.mrmcclean.moderntekkitbots.client.PackOptionsScreen;
import com.mrmcclean.moderntekkitbots.client.RadialWheelScreen;
import com.mrmcclean.moderntekkitbots.client.WorldAmountsScreen;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.options.OptionsScreen;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.commands.Commands;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionResult;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import org.lwjgl.glfw.GLFW;

/**
 * Dedicated client-only entrypoint for ModernTekkitBots (`dist = Dist.CLIENT`).
 * Registers Beta Survival HUD/sprint hooks, the zero-conflict Hold-; Radial Wheel / Tap-; Pack Options keybind,
 * and adds an "ATM10 PT..." button directly into Minecraft's Pause and Options menus.
 */
@Mod(value = ModernTekkitBots.MOD_ID, dist = Dist.CLIENT)
public final class ModernTekkitBotsClient {
    private static final KeyMapping KEY_WHEEL_OR_MENU = new KeyMapping(
            "key.moderntekkitbots.wheel",
            InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_SEMICOLON,
            "key.categories.moderntekkitbots"
    );

    public static String getWheelKeyLabel() {
        return KEY_WHEEL_OR_MENU.getTranslatedKeyMessage().getString();
    }

    private long keyDownSinceMs = 0L;
    private boolean wheelOpenedThisHold = false;

    public ModernTekkitBotsClient(IEventBus modBus) {
        modBus.addListener(this::onRegisterKeys);
        NeoForge.EVENT_BUS.addListener(BetaSurvivalClient::onRenderGuiLayerPre);
        NeoForge.EVENT_BUS.addListener(BetaSurvivalClient::onClientTick);
        NeoForge.EVENT_BUS.addListener(BetaSurvivalClient::onItemTooltip);
        NeoForge.EVENT_BUS.addListener(this::onClientTickWheel);
        NeoForge.EVENT_BUS.addListener(this::onScreenInit);
        NeoForge.EVENT_BUS.addListener(this::onRightClickDigitalGuide);
        NeoForge.EVENT_BUS.addListener(this::onRegisterClientCommands);
        NeoForge.EVENT_BUS.addListener(ChestOrganizerClient::onScreenInit);
        NeoForge.EVENT_BUS.addListener(ChestOrganizerClient::onMousePressed);
        NeoForge.EVENT_BUS.addListener(ChestOrganizerClient::onKeyPressed);
        NeoForge.EVENT_BUS.addListener(ChestOrganizerClient::onMouseScrolled);
    }

    /** Intercepts right-click on ValkyrieLib's unfinished Digital Guide stub (`valkyrielib:guide`) and opens our working 4-tab ATM10 Digital Guide! */
    private void onRightClickDigitalGuide(PlayerInteractEvent.RightClickItem event) {
        if (!event.getLevel().isClientSide()) return;
        var key = BuiltInRegistries.ITEM.getKey(event.getItemStack().getItem());
        if (key != null && "valkyrielib".equals(key.getNamespace()) && "guide".equals(key.getPath())) {
            event.setCancellationResult(InteractionResult.SUCCESS);
            event.setCanceled(true);
            Minecraft mc = Minecraft.getInstance();
            mc.execute(() -> mc.setScreen(new DigitalGuideScreen(null)));
        }
    }

    private void onRegisterClientCommands(RegisterClientCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("guide")
                .executes(ctx -> {
                    Minecraft mc = Minecraft.getInstance();
                    mc.execute(() -> mc.setScreen(new DigitalGuideScreen(null)));
                    return 1;
                })
                .then(Commands.argument("query", StringArgumentType.greedyString()).executes(ctx -> {
                    String q = StringArgumentType.getString(ctx, "query");
                    Minecraft mc = Minecraft.getInstance();
                    mc.execute(() -> mc.setScreen(new DigitalGuideScreen(null, 2, q)));
                    return 1;
                })));
    }

    private void onRegisterKeys(RegisterKeyMappingsEvent event) {
        event.register(KEY_WHEEL_OR_MENU);
    }

    private void onClientTickWheel(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;

        boolean down = isWheelKeyDown(mc);
        long now = System.currentTimeMillis();

        if (down) {
            if (keyDownSinceMs == 0L) {
                if (mc.screen == null) {
                    keyDownSinceMs = now;
                    wheelOpenedThisHold = false;
                }
            } else if (!wheelOpenedThisHold && (now - keyDownSinceMs) >= 180L && mc.screen == null) {
                wheelOpenedThisHold = true;
                mc.setScreen(new RadialWheelScreen());
            }
        } else if (keyDownSinceMs != 0L) {
            long heldMs = now - keyDownSinceMs;
            keyDownSinceMs = 0L;
            if (wheelOpenedThisHold && mc.screen instanceof RadialWheelScreen wheel) {
                wheel.confirmAndClose();
            } else if (!wheelOpenedThisHold && heldMs < 180L && mc.screen == null) {
                mc.setScreen(new PackOptionsScreen(null));
            }
            wheelOpenedThisHold = false;
        }
    }

    private static boolean isWheelKeyDown(Minecraft mc) {
        long win = mc.getWindow().getWindow();
        InputConstants.Key key = KEY_WHEEL_OR_MENU.getKey();
        int code = key.getValue();
        if (code < 0) return false;
        if (key.getType() == InputConstants.Type.MOUSE) {
            return GLFW.glfwGetMouseButton(win, code) == GLFW.GLFW_PRESS;
        }
        return key.getType() == InputConstants.Type.KEYSYM && InputConstants.isKeyDown(win, code);
    }

    private void onScreenInit(ScreenEvent.Init.Post event) {
        if (event.getScreen() instanceof PauseScreen || event.getScreen() instanceof OptionsScreen) {
            int[] r1 = com.mrmcclean.moderntekkitbots.client.UiLayout121.placeTopRight(event, 96, 20);
            event.addListener(Button.builder(Component.literal("ATM10 PT..."),
                    b -> Minecraft.getInstance().setScreen(new PackOptionsScreen(event.getScreen())))
                    .bounds(r1[0], r1[1], r1[2], r1[3]).build());
            int[] r2 = com.mrmcclean.moderntekkitbots.client.UiLayout121.placeTopRight(event, 82, 20);
            event.addListener(Button.builder(Component.literal("Mod Guide"),
                    b -> Minecraft.getInstance().setScreen(new DigitalGuideScreen(event.getScreen())))
                    .bounds(r2[0], r2[1], r2[2], r2[3]).build());
        } else if (event.getScreen() instanceof CreateWorldScreen) {
            int[] r = com.mrmcclean.moderntekkitbots.client.UiLayout121.placeTopRight(event, 114, 20);
            event.addListener(Button.builder(Component.literal("World Amounts..."),
                    b -> Minecraft.getInstance().setScreen(new WorldAmountsScreen(event.getScreen(), true)))
                    .bounds(r[0], r[1], r[2], r[3]).build());
        }
    }
}
