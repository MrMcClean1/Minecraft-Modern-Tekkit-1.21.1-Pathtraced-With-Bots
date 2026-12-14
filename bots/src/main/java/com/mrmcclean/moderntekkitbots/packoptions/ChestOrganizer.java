package com.mrmcclean.moderntekkitbots.packoptions;

import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.*;
import net.minecraft.world.item.*;
import net.minecraft.world.level.block.entity.*;
import net.minecraft.world.level.chunk.LevelChunk;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 100% Server-Authoritative Chest & Inventory Organizer for Minecraft 1.21.1 NeoForge.
 * O(N) HashMap stack-merging + cached item sort keys + component-aware conservation & machine-slot guards.
 */
public final class ChestOrganizer {
    private static final Map<Item, SortMeta> ITEM_META_CACHE = new ConcurrentHashMap<>(512);

    private record SortMeta(int category, String regId) {}
    private record StackKey(Item item, DataComponentPatch patch) {}
    private record DecoratedStack(ItemStack stack, int cat, String regId, String patchKey) {}

    private ChestOrganizer() {}

    public static String sortOpenContainer(ServerPlayer player) {
        if (player == null) return "No player.";
        AbstractContainerMenu menu = player.containerMenu;
        if (menu == null || menu == player.inventoryMenu || isUnsafeMachineMenu(menu)) {
            return sortPlayerInventory(player);
        }
        List<Slot> storageSlots = findContainerSlots(menu, player.getInventory());
        if (storageSlots.size() < 2) return sortPlayerInventory(player);
        int moved = sortSlotList(storageSlots);
        menu.broadcastChanges();
        return "[Organizer] Sorted " + storageSlots.size() + " container slots (" + moved + " stacks organized).";
    }

    /** Sorts player main inventory (9..35), keeping hotbar (0..8), armor, and offhand strictly invariant. */
    public static String sortPlayerInventory(ServerPlayer player) {
        if (player == null) return "No player.";
        Inventory inv = player.getInventory();
        List<ItemStack> before = new ArrayList<>(27);
        for (int i = 9; i < 36; i++) {
            ItemStack st = inv.getItem(i);
            if (!st.isEmpty()) before.add(st.copy());
        }
        Map<StackKey, Integer> expected = countByStackKey(before);
        List<ItemStack> sorted = mergeAndSort(before);
        if (sorted.size() > 27 || !expected.equals(countByStackKey(sorted))) {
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

    public static String depositMatching(ServerPlayer player) {
        return transferFromInventory(player, true);
    }

    public static String depositAll(ServerPlayer player) {
        return transferFromInventory(player, false);
    }

    private static String transferFromInventory(ServerPlayer player, boolean matchingOnly) {
        if (player == null) return "No player.";
        AbstractContainerMenu menu = player.containerMenu;
        if (menu == null || menu == player.inventoryMenu || isUnsafeMachineMenu(menu)) {
            return "[Organizer] Open a chest or storage container first.";
        }
        List<Slot> chestSlots = findContainerSlots(menu, player.getInventory());
        if (chestSlots.isEmpty()) return "[Organizer] No storage slots found in open container.";

        Set<Item> present = null;
        if (matchingOnly) {
            present = Collections.newSetFromMap(new IdentityHashMap<>());
            for (Slot s : chestSlots) if (s.hasItem()) present.add(s.getItem().getItem());
            if (present.isEmpty()) return "[Organizer] Chest is empty; nothing to match.";
        }

        Inventory inv = player.getInventory();
        int moved = 0;
        for (int i = 9; i < 36; i++) {
            ItemStack st = inv.getItem(i);
            if (st.isEmpty() || (present != null && !present.contains(st.getItem()))) continue;
            int beforeCount = st.getCount();
            ItemStack rem = insertIntoSlots(chestSlots, st);
            inv.setItem(i, rem);
            moved += (beforeCount - rem.getCount());
        }
        inv.setChanged();
        menu.broadcastChanges();
        return matchingOnly
                ? "[Organizer] Deposited " + moved + " matching item(s) into container."
                : "[Organizer] Deposited " + moved + " item(s) into container (hotbar preserved).";
    }

    public static String restockFromContainer(ServerPlayer player) {
        if (player == null) return "No player.";
        AbstractContainerMenu menu = player.containerMenu;
        if (menu == null || menu == player.inventoryMenu || isUnsafeMachineMenu(menu)) {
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
                int take = Math.min(dst.getMaxStackSize() - dst.getCount(), src.getCount());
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

    /** AI Bot / Command Multi-Chest Organizer: non-blocking chunk scan over nearby chests/barrels. */
    public static String organizeNearbyChests(ServerLevel level, BlockPos center, int radius) {
        if (level == null || center == null) return "No world.";
        int ccx = center.getX() >> 4, ccz = center.getZ() >> 4;
        int cRad = Math.max(1, (radius + 15) >> 4);
        int chestsSorted = 0, totalStacks = 0;
        double maxDistSq = (double) radius * radius;

        for (int dx = -cRad; dx <= cRad; dx++) {
            for (int dz = -cRad; dz <= cRad; dz++) {
                LevelChunk chunk = level.getChunkSource().getChunkNow(ccx + dx, ccz + dz);
                if (chunk == null) continue;
                for (BlockEntity be : chunk.getBlockEntities().values()) {
                    if (be.getBlockPos().distSqr(center) > maxDistSq || !isSortableStorageBlockEntity(be)) continue;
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
        return chestsSorted == 0
                ? "No storage chests or barrels found within " + radius + " blocks."
                : "Organized " + chestsSorted + " chest(s)/barrel(s) (" + totalStacks + " merged & sorted stacks).";
    }

    public static boolean isUnsafeMachineMenu(AbstractContainerMenu menu) {
        return menu instanceof AbstractFurnaceMenu || menu instanceof BrewingStandMenu
                || menu instanceof CraftingMenu || menu instanceof AnvilMenu
                || menu instanceof EnchantmentMenu || menu instanceof GrindstoneMenu
                || menu instanceof LoomMenu || menu instanceof StonecutterMenu
                || menu instanceof SmithingMenu || menu instanceof BeaconMenu
                || menu instanceof MerchantMenu;
    }

    private static boolean isSortableStorageBlockEntity(BlockEntity be) {
        if (be instanceof AbstractFurnaceBlockEntity || be instanceof BrewingStandBlockEntity) return false;
        if (be instanceof ChestBlockEntity || be instanceof BarrelBlockEntity || be instanceof ShulkerBoxBlockEntity) return true;
        String id = BuiltInRegistries.BLOCK.getKey(be.getBlockState().getBlock()).getPath().toLowerCase(Locale.ROOT);
        return (id.contains("chest") || id.contains("barrel") || id.contains("crate") || id.contains("shulker")) && !id.contains("ender");
    }

    private static int sortContainerDirect(Container c) {
        int n = c.getContainerSize();
        List<ItemStack> items = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            ItemStack st = c.getItem(i);
            if (!st.isEmpty()) items.add(st.copy());
        }
        if (items.isEmpty()) return 0;
        Map<StackKey, Integer> expected = countByStackKey(items);
        List<ItemStack> sorted = mergeAndSort(items);
        if (sorted.size() > n || !expected.equals(countByStackKey(sorted))) return -1;
        for (int i = 0; i < n; i++) c.setItem(i, i < sorted.size() ? sorted.get(i) : ItemStack.EMPTY);
        c.setChanged();
        return sorted.size();
    }

    public static List<Slot> findContainerSlots(AbstractContainerMenu menu, Inventory playerInv) {
        if (isUnsafeMachineMenu(menu)) return Collections.emptyList();
        List<Slot> out = new ArrayList<>();
        for (Slot s : menu.slots) {
            if (s != null && !(s instanceof ResultSlot) && s.container != playerInv && s.isActive()) {
                out.add(s);
            }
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
        Map<StackKey, Integer> expected = countByStackKey(items);
        List<ItemStack> sorted = mergeAndSort(items);
        if (sorted.size() > slots.size() || !expected.equals(countByStackKey(sorted))) return 0;
        // Safety check: ensure every destination slot permits the placed item (guards filtered/restricted modded slots)
        for (int i = 0; i < sorted.size(); i++) {
            if (!slots.get(i).mayPlace(sorted.get(i))) return 0;
        }
        for (int i = 0; i < slots.size(); i++) {
            slots.get(i).set(i < sorted.size() ? sorted.get(i) : ItemStack.EMPTY);
        }
        return sorted.size();
    }

    private static ItemStack insertIntoSlots(List<Slot> slots, ItemStack stack) {
        ItemStack rem = stack.copy();
        for (Slot s : slots) {
            if (rem.isEmpty()) return ItemStack.EMPTY;
            if (!s.mayPlace(rem) || !s.hasItem()) continue;
            ItemStack cur = s.getItem();
            if (!ItemStack.isSameItemSameComponents(cur, rem)) continue;
            int add = Math.min(Math.min(s.getMaxStackSize(rem), cur.getMaxStackSize()) - cur.getCount(), rem.getCount());
            if (add > 0) {
                cur.grow(add);
                rem.shrink(add);
                s.setChanged();
            }
        }
        for (Slot s : slots) {
            if (rem.isEmpty()) return ItemStack.EMPTY;
            if (s.hasItem() || !s.mayPlace(rem)) continue;
            int move = Math.min(Math.min(s.getMaxStackSize(rem), rem.getMaxStackSize()), rem.getCount());
            if (move > 0) s.set(rem.split(move));
        }
        return rem;
    }

    /**
     * O(N) HashMap-bucketed stack merge + cached-key deterministic total-order sort.
     * Guarantees: exact (Item, DataComponentPatch) multiset conservation, minimal stack count, and idempotence.
     */
    public static List<ItemStack> mergeAndSort(List<ItemStack> raw) {
        Map<StackKey, List<ItemStack>> buckets = new HashMap<>(Math.max(16, raw.size()));
        List<ItemStack> merged = new ArrayList<>(raw.size());
        for (ItemStack st : raw) {
            if (st.isEmpty()) continue;
            ItemStack rem = st.copy();
            StackKey key = new StackKey(rem.getItem(), rem.getComponentsPatch());
            List<ItemStack> bucket = buckets.computeIfAbsent(key, k -> new ArrayList<>(2));
            for (ItemStack existing : bucket) {
                if (rem.isEmpty()) break;
                int space = existing.getMaxStackSize() - existing.getCount();
                if (space > 0) {
                    int add = Math.min(space, rem.getCount());
                    existing.grow(add);
                    rem.shrink(add);
                }
            }
            while (!rem.isEmpty()) {
                ItemStack piece = rem.split(Math.min(rem.getMaxStackSize(), rem.getCount()));
                bucket.add(piece);
                merged.add(piece);
            }
        }
        List<DecoratedStack> dec = new ArrayList<>(merged.size());
        for (ItemStack st : merged) {
            SortMeta m = metaOf(st);
            DataComponentPatch patch = st.getComponentsPatch();
            String pk = patch.isEmpty() ? "" : patch.toString();
            dec.add(new DecoratedStack(st, m.category, m.regId, pk));
        }
        dec.sort((a, b) -> {
            int c = Integer.compare(a.cat, b.cat);
            if (c != 0) return c;
            c = a.regId.compareTo(b.regId);
            if (c != 0) return c;
            c = a.patchKey.compareTo(b.patchKey);
            if (c != 0) return c;
            return Integer.compare(b.stack.getCount(), a.stack.getCount());
        });
        List<ItemStack> out = new ArrayList<>(dec.size());
        for (DecoratedStack d : dec) out.add(d.stack);
        return out;
    }

    private static SortMeta metaOf(ItemStack st) {
        Item item = st.getItem();
        SortMeta cached = ITEM_META_CACHE.get(item);
        if (cached != null) return cached;
        int cat = (item instanceof SwordItem || item instanceof DiggerItem) ? 0
                : (item instanceof ArmorItem) ? 1
                : (st.getFoodProperties(null) != null) ? 2
                : (item instanceof BlockItem) ? 3 : 4;
        var key = BuiltInRegistries.ITEM.getKey(item);
        SortMeta created = new SortMeta(cat, key != null ? key.toString() : "");
        ITEM_META_CACHE.put(item, created);
        return created;
    }

    private static Map<StackKey, Integer> countByStackKey(List<ItemStack> list) {
        Map<StackKey, Integer> map = new HashMap<>(Math.max(16, list.size()));
        for (ItemStack st : list) {
            if (!st.isEmpty()) {
                map.merge(new StackKey(st.getItem(), st.getComponentsPatch()), st.getCount(), Integer::sum);
            }
        }
        return map;
    }
}
