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
 * or config/inventorycontrols.properties / moderntekkitbots-common.toml).
 *
 * Strict zero-conflict deferral when dedicated mods are installed (e.g. ATM10 v8.8):
 *  - Defers R / Middle-Click sort, [Sort]/[Inv] buttons, and Ctrl+Shift transfer when `invtweaks` is loaded
 *  - Defers mouse-wheel transfer and multi-stack transfer when `mousetweaks` is loaded
 *  - Defers [Clear] button and Ctrl+Click crafting when `craftingtweaks` is loaded
 *  - Keeps unique [Match] and [Restock] chest buttons (not provided by invtweaks) cleanly above chests
 *  - Activates the full built-in suite automatically on packs without those mods (e.g. Tekkit Classic PT)
 */
public final class ChestOrganizerClient {
    private ChestOrganizerClient() {}

    private static volatile boolean loaded = false;
    private static volatile boolean clientEnabled = true;
    private static volatile String sortKeyName = "R";
    private static volatile int minContainerSlots = 9;
    private static volatile int maxCraftClicks = 64;
    private static volatile String deferInvTweaksMods = "invtweaks,inventorytweaks";
    private static volatile String deferMouseTweaksMods = "mousetweaks";
    private static volatile String deferCraftingTweaksMods = "craftingtweaks";
    private static volatile Boolean invTweaksLoaded = null;
    private static volatile Boolean mouseTweaksLoaded = null;
    private static volatile Boolean craftingTweaksLoaded = null;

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
        sortKeyName = p.getProperty("sortKey", sortKeyName).trim().toUpperCase(java.util.Locale.ROOT);
        try { minContainerSlots = Math.max(1, Math.min(54, Integer.parseInt(p.getProperty("minContainerSlots", "9").trim()))); } catch (Exception ignored) {}
        try { maxCraftClicks = Math.max(1, Math.min(256, Integer.parseInt(p.getProperty("maxCraftClicks", "64").trim()))); } catch (Exception ignored) {}
        deferInvTweaksMods = p.getProperty("deferInvTweaksMods", deferInvTweaksMods).trim();
        deferMouseTweaksMods = p.getProperty("deferMouseTweaksMods", deferMouseTweaksMods).trim();
        deferCraftingTweaksMods = p.getProperty("deferCraftingTweaksMods", deferCraftingTweaksMods).trim();
        invTweaksLoaded = null;
        mouseTweaksLoaded = null;
        craftingTweaksLoaded = null;
        saveLocalToggle();
    }

    private static void saveLocalToggle() {
        File f = new File(FMLPaths.CONFIGDIR.get().toFile(), "inventorycontrols.properties");
        Properties p = new Properties();
        p.setProperty("enabled", "" + clientEnabled);
        p.setProperty("sortKey", sortKeyName);
        p.setProperty("minContainerSlots", "" + minContainerSlots);
        p.setProperty("maxCraftClicks", "" + maxCraftClicks);
        p.setProperty("deferInvTweaksMods", deferInvTweaksMods);
        p.setProperty("deferMouseTweaksMods", deferMouseTweaksMods);
        p.setProperty("deferCraftingTweaksMods", deferCraftingTweaksMods);
        if (f.getParentFile() != null) f.getParentFile().mkdirs();
        try (FileOutputStream out = new FileOutputStream(f)) {
            p.store(out, "Inventory Tweaks QoL controls (enabled by default; toggle in Pack Options)");
        } catch (Exception ignored) {}
    }

    private static boolean anyModLoaded(String csv) {
        if (csv == null || csv.isEmpty()) return false;
        for (String id : csv.split(",")) {
            String t = id.trim();
            if (!t.isEmpty() && ModList.get().isLoaded(t)) return true;
        }
        return false;
    }

    private static int resolveSortKeyCode() {
        if (sortKeyName == null || sortKeyName.isEmpty() || "NONE".equalsIgnoreCase(sortKeyName)) return -1;
        if (sortKeyName.length() == 1) {
            char c = sortKeyName.charAt(0);
            if (c >= 'A' && c <= 'Z') return GLFW.GLFW_KEY_A + (c - 'A');
            if (c >= '0' && c <= '9') return GLFW.GLFW_KEY_0 + (c - '0');
        }
        return GLFW.GLFW_KEY_R;
    }

    private static boolean hasInvTweaks() {
        if (invTweaksLoaded == null) invTweaksLoaded = anyModLoaded(deferInvTweaksMods);
        return invTweaksLoaded;
    }

    private static boolean hasMouseTweaks() {
        if (mouseTweaksLoaded == null) mouseTweaksLoaded = anyModLoaded(deferMouseTweaksMods);
        return mouseTweaksLoaded;
    }

    private static boolean hasCraftingTweaks() {
        if (craftingTweaksLoaded == null) craftingTweaksLoaded = anyModLoaded(deferCraftingTweaksMods);
        return craftingTweaksLoaded;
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
        boolean extInv = hasInvTweaks();

        if (scr instanceof InventoryScreen) {
            if (!extInv) {
                event.addListener(Button.builder(Component.literal("Sort"), b -> send("sort_player"))
                        .bounds(guiLeft + xSize - 38, y, 38, 16).build());
            }
            return;
        }

        if (scr instanceof CraftingScreen) {
            if (!hasCraftingTweaks()) {
                event.addListener(Button.builder(Component.literal("Clear"), b -> clearCraftingGrid(mc, scr.getMenu()))
                        .bounds(guiLeft + xSize - (extInv ? 40 : 80), y, 40, 16).build());
            }
            if (!extInv) {
                event.addListener(Button.builder(Component.literal("Sort"), b -> send("sort_player"))
                        .bounds(guiLeft + xSize - 38, y, 38, 16).build());
            }
            return;
        }

        int containerSlotCount = ChestOrganizer.findContainerSlots(scr.getMenu(), mc.player.getInventory()).size();
        if (containerSlotCount < minContainerSlots) return;

        if (extInv) {
            // Defer Sort buttons to invtweaks; expose only our unique [Match] and [Restock] buttons cleanly
            int bx = guiLeft + xSize - 94;
            event.addListener(Button.builder(Component.literal("Match"), b -> send("deposit_matching"))
                    .bounds(bx, y, 42, 16).build());
            event.addListener(Button.builder(Component.literal("Restock"), b -> send("restock_container"))
                    .bounds(bx + 44, y, 50, 16).build());
            return;
        }

        // Standalone / Tekkit Classic PT: full 4-button organizer bar above container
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
            if (!hasInvTweaks() && triggerSortForSlot(mc, scr, hovered)) {
                event.setCanceled(true);
            }
            return;
        }

        if (event.getButton() == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            // Ctrl+Shift+Click: transfer ALL matching stacks (deferred if invtweaks or mousetweaks handles it)
            if (!hasInvTweaks() && !hasMouseTweaks() && Screen.hasShiftDown() && Screen.hasControlDown()
                    && hovered.hasItem() && !(hovered instanceof ResultSlot)) {
                moveAllMatching(mc, scr.getMenu(), hovered);
                event.setCanceled(true);
                return;
            }
            // Ctrl+Click on Crafting Result: craft up to 1 full stack (deferred if craftingtweaks is loaded)
            if (!hasCraftingTweaks() && Screen.hasControlDown() && !Screen.hasShiftDown()
                    && hovered instanceof ResultSlot && hovered.hasItem()) {
                craftOneStack(mc, scr.getMenu(), hovered);
                event.setCanceled(true);
            }
        }
    }

    public static void onKeyPressed(ScreenEvent.KeyPressed.Pre event) {
        if (!isInvTweaksEnabled() || hasInvTweaks()) return;
        int sortKey = resolveSortKeyCode();
        if (sortKey < 0 || event.getKeyCode() != sortKey) return;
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
        if (ChestOrganizer.findContainerSlots(scr.getMenu(), mc.player.getInventory()).size() >= minContainerSlots) {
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
        for (int i = 0; i < maxCraftClicks && crafted < maxStack; i++) {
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
