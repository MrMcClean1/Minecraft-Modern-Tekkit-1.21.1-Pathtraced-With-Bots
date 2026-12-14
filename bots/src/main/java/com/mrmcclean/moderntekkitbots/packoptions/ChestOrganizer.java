package com.mrmcclean.moderntekkitbots.packoptions;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ResultSlot;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ArmorItem;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.DiggerItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.SwordItem;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BrewingStandBlockEntity;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.entity.BarrelBlockEntity;
import net.minecraft.world.level.block.entity.ShulkerBoxBlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;

import java.util.*;

/**
 * 100% Server-Authoritative Chest & Inventory Organizer Plugin for Minecraft 1.21.1 NeoForge:
 *  - Works on vanilla chests, double chests, barrels, ender chests, shulkers, Sophisticated Storage, Iron Chests, and player inventory
 *  - 1-click Sort Container, Sort Inventory (hotbar-safe), Deposit Matching, Restock from Chest, Dump All
 *  - AI Bot Multi-Chest Organizer (`/bot organize` or `"Ada organize my chests"`): merges & sorts all chests within 8 blocks
 *  - Strict item-conservation invariant: verifies exact item count per item before & after every sort (0 dupes, 0 losses)
 */
public final class ChestOrganizer {
    private ChestOrganizer() {}

    /** Sorts all storage slots of the player's currently open container (chests, barrels, shulkers, modded storage). */
    public static String sortOpenContainer(ServerPlayer player) {
        if (player == null) return "No player.";
        AbstractContainerMenu menu = player.containerMenu;
        if (menu == null || menu == player.inventoryMenu) {
            return sortPlayerInventory(player);
        }
        List<Slot> storageSlots = findContainerSlots(menu, player.getInventory());
        if (storageSlots.size() < 2) {
            return sortPlayerInventory(player);
        }
        int moved = sortSlotList(storageSlots);
        menu.broadcastChanges();
        return "[Organizer] Sorted " + storageSlots.size() + " container slots (" + moved + " stacks organized).";
    }

    /** Sorts the player's 27 main inventory slots (9..35), leaving hotbar (0..8), armor, and offhand untouched. */
    public static String sortPlayerInventory(ServerPlayer player) {
        if (player == null) return "No player.";
        Inventory inv = player.getInventory();
        List<ItemStack> before = new ArrayList<>(27);
        for (int i = 9; i < 36; i++) {
            ItemStack st = inv.getItem(i);
            if (!st.isEmpty()) before.add(st.copy());
        }
        Map<Item, Integer> expected = countByItem(before);
        List<ItemStack> sorted = mergeAndSort(before);
        if (!expected.equals(countByItem(sorted))) {
            return "[Organizer] Aborted sort (conservation safety check).";
        }
        for (int i = 9; i < 36; i++) {
            int idx = i - 9;
            inv.setItem(i, idx < sorted.size() ? sorted.get(idx) : ItemStack.EMPTY);
        }
        inv.setChanged();
        player.containerMenu.broadcastChanges();
        return "[Organizer] Sorted player inventory (" + sorted.size() + " stacks, hotbar preserved).";
    }

    /** Quick-Deposit Matching: moves every main-inventory stack matching an item already inside the open chest. */
    public static String depositMatching(ServerPlayer player) {
        if (player == null) return "No player.";
        AbstractContainerMenu menu = player.containerMenu;
        if (menu == null || menu == player.inventoryMenu) {
            return "[Organizer] Open a chest or storage container first.";
        }
        List<Slot> chestSlots = findContainerSlots(menu, player.getInventory());
        if (chestSlots.isEmpty()) return "[Organizer] No storage slots found in open container.";

        Set<Item> present = new HashSet<>();
        for (Slot s : chestSlots) {
            if (s.hasItem()) present.add(s.getItem().getItem());
        }
        if (present.isEmpty()) return "[Organizer] Chest is empty; nothing to match.";

        Inventory inv = player.getInventory();
        int movedItems = 0;
        for (int i = 9; i < 36; i++) {
            ItemStack st = inv.getItem(i);
            if (st.isEmpty() || !present.contains(st.getItem())) continue;
            int beforeCount = st.getCount();
            ItemStack rem = insertIntoSlots(chestSlots, st);
            inv.setItem(i, rem);
            movedItems += (beforeCount - rem.getCount());
        }
        inv.setChanged();
        menu.broadcastChanges();
        return "[Organizer] Deposited " + movedItems + " matching item(s) into container.";
    }

    /** Quick-Restock: tops up partial stacks in the player's hotbar & inventory (0..35) from the open chest. */
    public static String restockFromContainer(ServerPlayer player) {
        if (player == null) return "No player.";
        AbstractContainerMenu menu = player.containerMenu;
        if (menu == null || menu == player.inventoryMenu) {
            return "[Organizer] Open a chest or storage container first.";
        }
        List<Slot> chestSlots = findContainerSlots(menu, player.getInventory());
        if (chestSlots.isEmpty()) return "[Organizer] No storage slots found in open container.";

        Inventory inv = player.getInventory();
        int pulled = 0;
        for (int i = 0; i < 36; i++) {
            ItemStack dst = inv.getItem(i);
            if (dst.isEmpty() || dst.getCount() >= dst.getMaxStackSize()) continue;
            for (Slot srcSlot : chestSlots) {
                if (!srcSlot.hasItem()) continue;
                ItemStack src = srcSlot.getItem();
                if (!ItemStack.isSameItemSameComponents(dst, src)) continue;
                int need = dst.getMaxStackSize() - dst.getCount();
                int take = Math.min(need, src.getCount());
                if (take <= 0) continue;
                dst.grow(take);
                src.shrink(take);
                if (src.isEmpty()) srcSlot.set(ItemStack.EMPTY);
                else srcSlot.setChanged();
                pulled += take;
                if (dst.getCount() >= dst.getMaxStackSize()) break;
            }
        }
        inv.setChanged();
        menu.broadcastChanges();
        return "[Organizer] Restocked " + pulled + " item(s) from container.";
    }

    /** Dump All: moves all non-hotbar items (9..35) into the open container. */
    public static String depositAll(ServerPlayer player) {
        if (player == null) return "No player.";
        AbstractContainerMenu menu = player.containerMenu;
        if (menu == null || menu == player.inventoryMenu) {
            return "[Organizer] Open a chest or storage container first.";
        }
        List<Slot> chestSlots = findContainerSlots(menu, player.getInventory());
        if (chestSlots.isEmpty()) return "[Organizer] No storage slots found in open container.";

        Inventory inv = player.getInventory();
        int movedItems = 0;
        for (int i = 9; i < 36; i++) {
            ItemStack st = inv.getItem(i);
            if (st.isEmpty()) continue;
            int beforeCount = st.getCount();
            ItemStack rem = insertIntoSlots(chestSlots, st);
            inv.setItem(i, rem);
            movedItems += (beforeCount - rem.getCount());
        }
        inv.setChanged();
        menu.broadcastChanges();
        return "[Organizer] Deposited " + movedItems + " item(s) into container (hotbar preserved).";
    }

    /** AI Bot / Command Multi-Chest Organizer: sorts and consolidates all storage chests/barrels within radius. */
    public static String organizeNearbyChests(ServerLevel level, BlockPos center, int radius) {
        if (level == null || center == null) return "No world.";
        int ccx = center.getX() >> 4;
        int ccz = center.getZ() >> 4;
        int cRad = Math.max(1, (radius + 15) >> 4);
        int chestsSorted = 0;
        int totalStacks = 0;
        double maxDistSq = (double) radius * radius;

        for (int dx = -cRad; dx <= cRad; dx++) {
            for (int dz = -cRad; dz <= cRad; dz++) {
                LevelChunk chunk = level.getChunkSource().getChunkNow(ccx + dx, ccz + dz);
                if (chunk == null) continue;
                for (BlockEntity be : chunk.getBlockEntities().values()) {
                    if (be.getBlockPos().distSqr(center) > maxDistSq) continue;
                    if (!isSortableStorageBlockEntity(be)) continue;
                    if (be instanceof Container c && c.getContainerSize() >= 9) {
                        int stacks = sortContainerDirect(c);
                        if (stacks >= 0) {
                            chestsSorted++;
                            totalStacks += stacks;
                        }
                    }
                }
            }
        }
        if (chestsSorted == 0) {
            return "No storage chests or barrels found within " + radius + " blocks.";
        }
        return "Organized " + chestsSorted + " chest(s)/barrel(s) (" + totalStacks + " merged & sorted stacks).";
    }

    private static boolean isSortableStorageBlockEntity(BlockEntity be) {
        if (be instanceof AbstractFurnaceBlockEntity || be instanceof BrewingStandBlockEntity) return false;
        if (be instanceof ChestBlockEntity || be instanceof BarrelBlockEntity || be instanceof ShulkerBoxBlockEntity) return true;
        String id = BuiltInRegistries.BLOCK.getKey(be.getBlockState().getBlock()).getPath().toLowerCase(Locale.ROOT);
        return (id.contains("chest") || id.contains("barrel") || id.contains("crate") || id.contains("shulker"))
                && !id.contains("ender");
    }

    private static int sortContainerDirect(Container c) {
        int n = c.getContainerSize();
        List<ItemStack> items = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            ItemStack st = c.getItem(i);
            if (!st.isEmpty()) items.add(st.copy());
        }
        if (items.isEmpty()) return 0;
        Map<Item, Integer> expected = countByItem(items);
        List<ItemStack> sorted = mergeAndSort(items);
        if (sorted.size() > n || !expected.equals(countByItem(sorted))) return -1;
        for (int i = 0; i < n; i++) {
            c.setItem(i, i < sorted.size() ? sorted.get(i) : ItemStack.EMPTY);
        }
        c.setChanged();
        return sorted.size();
    }

    public static List<Slot> findContainerSlots(AbstractContainerMenu menu, Inventory playerInv) {
        List<Slot> out = new ArrayList<>();
        for (Slot s : menu.slots) {
            if (s == null || s instanceof ResultSlot) continue;
            if (s.container == playerInv) continue;
            if (!s.isActive()) continue;
            out.add(s);
        }
        return out;
    }

    private static int sortSlotList(List<Slot> slots) {
        List<ItemStack> items = new ArrayList<>(slots.size());
        for (Slot s : slots) {
            ItemStack st = s.getItem();
            if (!st.isEmpty()) items.add(st.copy());
        }
        if (items.isEmpty()) return 0;
        Map<Item, Integer> expected = countByItem(items);
        List<ItemStack> sorted = mergeAndSort(items);
        if (sorted.size() > slots.size() || !expected.equals(countByItem(sorted))) {
            return 0;
        }
        for (int i = 0; i < slots.size(); i++) {
            slots.get(i).set(i < sorted.size() ? sorted.get(i) : ItemStack.EMPTY);
        }
        return sorted.size();
    }

    private static ItemStack insertIntoSlots(List<Slot> slots, ItemStack stack) {
        ItemStack rem = stack.copy();
        // Pass 1: top up existing matching partial stacks
        for (Slot s : slots) {
            if (rem.isEmpty()) return ItemStack.EMPTY;
            if (!s.mayPlace(rem) || !s.hasItem()) continue;
            ItemStack cur = s.getItem();
            if (!ItemStack.isSameItemSameComponents(cur, rem)) continue;
            int max = Math.min(s.getMaxStackSize(rem), cur.getMaxStackSize());
            int add = Math.min(max - cur.getCount(), rem.getCount());
            if (add > 0) {
                cur.grow(add);
                rem.shrink(add);
                s.setChanged();
            }
        }
        // Pass 2: fill empty slots
        for (Slot s : slots) {
            if (rem.isEmpty()) return ItemStack.EMPTY;
            if (s.hasItem() || !s.mayPlace(rem)) continue;
            int max = Math.min(s.getMaxStackSize(rem), rem.getMaxStackSize());
            int move = Math.min(max, rem.getCount());
            if (move > 0) {
                s.set(rem.split(move));
            }
        }
        return rem;
    }

    /** Merges identical stacks up to maxStackSize and sorts cleanly by category -> mod -> item name -> count desc. */
    public static List<ItemStack> mergeAndSort(List<ItemStack> raw) {
        List<ItemStack> merged = new ArrayList<>(raw.size());
        for (ItemStack st : raw) {
            if (st.isEmpty()) continue;
            ItemStack rem = st.copy();
            for (ItemStack existing : merged) {
                if (rem.isEmpty()) break;
                if (ItemStack.isSameItemSameComponents(existing, rem) && existing.getCount() < existing.getMaxStackSize()) {
                    int add = Math.min(existing.getMaxStackSize() - existing.getCount(), rem.getCount());
                    existing.grow(add);
                    rem.shrink(add);
                }
            }
            while (!rem.isEmpty()) {
                int take = Math.min(rem.getMaxStackSize(), rem.getCount());
                merged.add(rem.split(take));
            }
        }
        merged.sort((a, b) -> {
            int ca = categoryRank(a), cb = categoryRank(b);
            if (ca != cb) return Integer.compare(ca, cb);
            var ka = BuiltInRegistries.ITEM.getKey(a.getItem());
            var kb = BuiltInRegistries.ITEM.getKey(b.getItem());
            String sa = ka != null ? ka.toString() : "";
            String sb = kb != null ? kb.toString() : "";
            int cmp = sa.compareTo(sb);
            if (cmp != 0) return cmp;
            return Integer.compare(b.getCount(), a.getCount());
        });
        return merged;
    }

    private static int categoryRank(ItemStack st) {
        Item item = st.getItem();
        if (item instanceof SwordItem || item instanceof DiggerItem) return 0;
        if (item instanceof ArmorItem) return 1;
        if (st.getFoodProperties(null) != null) return 2;
        if (item instanceof BlockItem) return 3;
        return 4;
    }

    private static Map<Item, Integer> countByItem(List<ItemStack> list) {
        Map<Item, Integer> map = new HashMap<>();
        for (ItemStack st : list) {
            if (!st.isEmpty()) map.merge(st.getItem(), st.getCount(), Integer::sum);
        }
        return map;
    }
}
