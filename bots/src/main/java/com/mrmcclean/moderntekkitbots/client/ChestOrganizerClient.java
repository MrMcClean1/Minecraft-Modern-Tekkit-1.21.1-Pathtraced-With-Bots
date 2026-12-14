package com.mrmcclean.moderntekkitbots.client;

import com.mrmcclean.moderntekkitbots.net.PackActionPayload;
import com.mrmcclean.moderntekkitbots.packoptions.ChestOrganizer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.inventory.Slot;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import org.lwjgl.glfw.GLFW;

/**
 * Client-side Chest Organizer UI & Middle-Click handler:
 *  - Adds compact 1-click [Sort] [Match] [Restock] [Inv] buttons neatly above every chest/barrel/modded container GUI
 *  - Adds [Sort] above player InventoryScreen
 *  - Middle-Click over any chest slot sorts the chest; Middle-Click over player inventory sorts the player inventory (hotbar-safe)
 *  - Zero keyboard keybinds added (100% overlap-free!)
 */
public final class ChestOrganizerClient {
    private ChestOrganizerClient() {}

    public static void onScreenInit(ScreenEvent.Init.Post event) {
        if (!(event.getScreen() instanceof AbstractContainerScreen<?> scr)) return;
        if (scr instanceof CreativeModeInventoryScreen) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.getConnection() == null) return;

        int guiLeft = scr.getGuiLeft();
        int guiTop = scr.getGuiTop();
        int xSize = scr.getXSize();
        int y = Math.max(4, guiTop - 19);

        if (scr instanceof InventoryScreen) {
            event.addListener(Button.builder(Component.literal("Sort"), b -> send("sort_player"))
                    .bounds(guiLeft + xSize - 38, y, 38, 16).build());
            return;
        }

        int containerSlotCount = ChestOrganizer.findContainerSlots(scr.getMenu(), mc.player.getInventory()).size();
        if (containerSlotCount < 9) return;

        // 4 compact buttons neatly aligned across the top edge of the container (never overlaps JEI or side tabs!)
        int bx = guiLeft + xSize - 172;
        event.addListener(Button.builder(Component.literal("Sort"), b -> send("sort_container"))
                .bounds(bx, y, 36, 16).build());
        event.addListener(Button.builder(Component.literal("Match"), b -> send("deposit_matching"))
                .bounds(bx + 38, y, 42, 16).build());
        event.addListener(Button.builder(Component.literal("Restock"), b -> send("restock_container"))
                .bounds(bx + 82, y, 50, 16).build());
        event.addListener(Button.builder(Component.literal("Inv"), b -> send("sort_player"))
                .bounds(bx + 134, y, 38, 16).build());
    }

    public static void onMousePressed(ScreenEvent.MouseButtonPressed.Pre event) {
        if (event.getButton() != GLFW.GLFW_MOUSE_BUTTON_MIDDLE) return;
        if (!(event.getScreen() instanceof AbstractContainerScreen<?> scr)) return;
        if (scr instanceof CreativeModeInventoryScreen) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.getConnection() == null) return;

        Slot hovered = scr.getSlotUnderMouse();
        if (hovered == null) return;

        if (hovered.container == mc.player.getInventory()) {
            send("sort_player");
            event.setCanceled(true);
        } else if (ChestOrganizer.findContainerSlots(scr.getMenu(), mc.player.getInventory()).size() >= 9) {
            send("sort_container");
            event.setCanceled(true);
        }
    }

    private static void send(String action) {
        if (Minecraft.getInstance().getConnection() == null) return;
        PacketDistributor.sendToServer(new PackActionPayload(action, ""));
    }
}
