package com.mrmcclean.moderntekkitbots.client;

import com.mrmcclean.moderntekkitbots.BotConfig;
import com.mrmcclean.moderntekkitbots.net.PackActionPayload;
import com.mrmcclean.moderntekkitbots.packoptions.ChestOrganizer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.CraftingScreen;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.CraftingContainer;
import net.minecraft.world.inventory.ResultSlot;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.neoforged.fml.ModList;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import org.lwjgl.glfw.GLFW;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

/**
 * Toggleable Inventory Tweaks QoL & Chest Organizer UI (enabled by default; toggle in Pack Options
 * or config/inventorycontrols.properties / moderntekkitbots-common.toml):
 *  - Compact [Sort] [Match] [Restock] [Inv] buttons above chests/barrels/modded containers
 *  - [Sort] above player InventoryScreen; [Clear] above CraftingScreen (returns crafting grid to inventory)
 *  - Middle-Click OR R key sorts hovered chest or player inventory (hotbar-safe, 100% SMP server-authoritative)
 *  - Ctrl+Shift+Click moves ALL matching stacks between container and player inventory (vanilla QUICK_MOVE packets)
 *  - Ctrl+Click on Crafting Result crafts up to 1 full stack cleanly
 *  - Mouse wheel scroll over slot moves items between container/inventory (auto-defers to MouseTweaks if installed)
 */
public final class ChestOrganizerClient {
    private ChestOrganizerClient() {}

    private static volatile boolean loaded = false;
    private static volatile boolean clientEnabled = true;
    private static volatile Boolean mouseTweaksLoaded = null;

    public static boolean isInvTweaksEnabled() {
        if (!loaded) loadLocalToggle();
        try {
            if (!BotConfig.INVENTORY_TWEAKS_ENABLED.get()) return false;
        } catch (Throwable ignored) {}
        return clientEnabled;
    }

    public static boolean toggleInvTweaks() {
        if (!loaded) loadLocalToggle();
        clientEnabled = !clientEnabled;
        saveLocalToggle();
        return clientEnabled;
    }

    private static void loadLocalToggle() {
        loaded = true;
        File f = new File(FMLPaths.CONFIGDIR.get().toFile(), "inventorycontrols.properties");
        Properties p = new Properties();
        if (f.isFile()) {
            try (FileInputStream in = new FileInputStream(f)) { p.load(in); } catch (Exception ignored) {}
        }
        clientEnabled = Boolean.parseBoolean(p.getProperty("enabled", "true").trim());
        saveLocalToggle();
    }

    private static void saveLocalToggle() {
        File f = new File(FMLPaths.CONFIGDIR.get().toFile(), "inventorycontrols.properties");
        Properties p = new Properties();
        p.setProperty("enabled", "" + clientEnabled);
        if (f.getParentFile() != null) f.getParentFile().mkdirs();
        try (FileOutputStream out = new FileOutputStream(f)) {
            p.store(out, "Inventory Tweaks QoL controls (enabled by default; toggle in Pack Options)");
        } catch (Exception ignored) {}
    }

    private static boolean hasMouseTweaks() {
        if (mouseTweaksLoaded == null) mouseTweaksLoaded = ModList.get().isLoaded("mousetweaks");
        return mouseTweaksLoaded;
    }

    public static void onScreenInit(ScreenEvent.Init.Post event) {
        if (!isInvTweaksEnabled()) return;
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

        if (scr instanceof CraftingScreen) {
            event.addListener(Button.builder(Component.literal("Clear"), b -> clearCraftingGrid(mc, scr.getMenu()))
                    .bounds(guiLeft + xSize - 80, y, 40, 16).build());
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
        if (!isInvTweaksEnabled()) return;
        if (!(event.getScreen() instanceof AbstractContainerScreen<?> scr)) return;
        if (scr instanceof CreativeModeInventoryScreen) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.getConnection() == null || mc.gameMode == null) return;

        Slot hovered = scr.getSlotUnderMouse();
        if (hovered == null) return;

        if (event.getButton() == GLFW.GLFW_MOUSE_BUTTON_MIDDLE) {
            if (triggerSortForSlot(mc, scr, hovered)) {
                event.setCanceled(true);
            }
            return;
        }

        if (event.getButton() == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            // Ctrl+Shift+Click: transfer ALL matching stacks from the clicked side across (100% SMP safe)
            if (Screen.hasShiftDown() && Screen.hasControlDown() && hovered.hasItem() && !(hovered instanceof ResultSlot)) {
                moveAllMatching(mc, scr.getMenu(), hovered);
                event.setCanceled(true);
                return;
            }
            // Ctrl+Click on Crafting Result: craft up to 1 full stack cleanly
            if (Screen.hasControlDown() && !Screen.hasShiftDown() && hovered instanceof ResultSlot && hovered.hasItem()) {
                craftOneStack(mc, scr.getMenu(), hovered);
                event.setCanceled(true);
            }
        }
    }

    public static void onKeyPressed(ScreenEvent.KeyPressed.Pre event) {
        if (!isInvTweaksEnabled()) return;
        if (event.getKeyCode() != GLFW.GLFW_KEY_R) return;
        if (!(event.getScreen() instanceof AbstractContainerScreen<?> scr)) return;
        if (scr instanceof CreativeModeInventoryScreen) return;
        if (scr.getFocused() instanceof EditBox) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.getConnection() == null) return;
        Slot hovered = scr.getSlotUnderMouse();
        if (hovered != null && triggerSortForSlot(mc, scr, hovered)) {
            event.setCanceled(true);
        }
    }

    public static void onMouseScrolled(ScreenEvent.MouseScrolled.Pre event) {
        if (!isInvTweaksEnabled() || hasMouseTweaks()) return;
        if (Math.abs(event.getScrollDeltaY()) < 0.01) return;
        if (!(event.getScreen() instanceof AbstractContainerScreen<?> scr)) return;
        if (scr instanceof CreativeModeInventoryScreen) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.getConnection() == null || mc.gameMode == null) return;
        Slot hovered = scr.getSlotUnderMouse();
        if (hovered == null || !hovered.hasItem() || hovered instanceof ResultSlot) return;
        mc.gameMode.handleInventoryMouseClick(scr.getMenu().containerId, hovered.index, 0, ClickType.QUICK_MOVE, mc.player);
        event.setCanceled(true);
    }

    private static boolean triggerSortForSlot(Minecraft mc, AbstractContainerScreen<?> scr, Slot hovered) {
        if (hovered.container == mc.player.getInventory()) {
            send("sort_player");
            return true;
        }
        if (ChestOrganizer.findContainerSlots(scr.getMenu(), mc.player.getInventory()).size() >= 9) {
            send("sort_container");
            return true;
        }
        return false;
    }

    private static void clearCraftingGrid(Minecraft mc, AbstractContainerMenu menu) {
        if (mc.gameMode == null || mc.player == null) return;
        for (Slot s : menu.slots) {
            if (s.container instanceof CraftingContainer && s.hasItem()) {
                mc.gameMode.handleInventoryMouseClick(menu.containerId, s.index, 0, ClickType.QUICK_MOVE, mc.player);
            }
        }
    }

    private static void moveAllMatching(Minecraft mc, AbstractContainerMenu menu, Slot hovered) {
        ItemStack ref = hovered.getItem().copy();
        boolean fromPlayer = hovered.container == mc.player.getInventory();
        List<Slot> targets = new ArrayList<>();
        for (Slot s : menu.slots) {
            if (s instanceof ResultSlot || !s.hasItem()) continue;
            boolean isPlayer = s.container == mc.player.getInventory();
            if (isPlayer != fromPlayer) continue;
            if (fromPlayer && s.getContainerSlot() >= 36) continue;
            if (ItemStack.isSameItemSameComponents(s.getItem(), ref)) {
                targets.add(s);
            }
        }
        for (Slot s : targets) {
            if (s.hasItem()) {
                mc.gameMode.handleInventoryMouseClick(menu.containerId, s.index, 0, ClickType.QUICK_MOVE, mc.player);
            }
        }
    }

    private static void craftOneStack(Minecraft mc, AbstractContainerMenu menu, Slot resultSlot) {
        ItemStack first = resultSlot.getItem();
        if (first.isEmpty()) return;
        int maxStack = first.getMaxStackSize();
        int crafted = 0;
        for (int i = 0; i < 64 && crafted < maxStack; i++) {
            ItemStack cur = resultSlot.getItem();
            if (cur.isEmpty() || !ItemStack.isSameItemSameComponents(cur, first)) break;
            if (crafted > 0 && crafted + cur.getCount() > maxStack) break;
            crafted += cur.getCount();
            mc.gameMode.handleInventoryMouseClick(menu.containerId, resultSlot.index, 0, ClickType.QUICK_MOVE, mc.player);
        }
    }

    private static void send(String action) {
        if (Minecraft.getInstance().getConnection() == null) return;
        PacketDistributor.sendToServer(new PackActionPayload(action, ""));
    }
}
