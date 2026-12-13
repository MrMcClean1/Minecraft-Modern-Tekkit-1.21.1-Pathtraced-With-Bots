package com.mrmcclean.moderntekkitbots.machine;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.energy.IEnergyStorage;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.fluids.capability.IFluidHandler;
import net.neoforged.neoforge.items.IItemHandler;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Universal Machine Doctor 2.0 using NeoForge 1.21.1 strongly-typed BlockCapabilities.
 * Automatically inspects ANY modded machine across Mekanism, Create, AE2, Industrial Foregoing,
 * Powah, Modern Industrialization, ProjectE, and Ender IO with zero mod-specific reflection.
 */
public final class MachineDoctor {
    private MachineDoctor() {}

    public record Diagnosis(
            String blockId,
            boolean hasCapabilities,
            int energyStored,
            int energyMax,
            int totalSlots,
            int occupiedSlots,
            int fullSlots,
            int totalTanks,
            String fluidSummary,
            List<String> issues
    ) {
        public String toChatLine() {
            if (!hasCapabilities && issues.isEmpty()) {
                return blockId + " does not expose NeoForge Energy, Item, or Fluid capabilities.";
            }
            StringBuilder sb = new StringBuilder();
            sb.append(blockId).append(": ");
            if (energyMax > 0) {
                int pct = (int) Math.round(100.0 * energyStored / energyMax);
                sb.append("Energy ").append(energyStored).append("/").append(energyMax).append(" FE (").append(pct).append("%). ");
            }
            if (totalSlots > 0) {
                sb.append("Items ").append(occupiedSlots).append("/").append(totalSlots).append(" slots. ");
            }
            if (totalTanks > 0 && !fluidSummary.isEmpty()) {
                sb.append("Fluids: ").append(fluidSummary).append(". ");
            }
            if (issues.isEmpty()) {
                sb.append("Looks healthy.");
            } else {
                sb.append("Issues: ").append(String.join("; ", issues)).append(".");
            }
            return sb.toString();
        }
    }

    public static Diagnosis inspect(ServerLevel level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        BlockEntity be = level.getBlockEntity(pos);
        String blockId = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();

        IEnergyStorage energy = findEnergy(level, pos, state, be);
        IItemHandler items = findItems(level, pos, state, be);
        IFluidHandler fluids = findFluids(level, pos, state, be);

        boolean any = energy != null || items != null || fluids != null;
        int eStored = energy != null ? energy.getEnergyStored() : 0;
        int eMax = energy != null ? energy.getMaxEnergyStored() : 0;

        int slots = 0, occupied = 0, full = 0;
        if (items != null) {
            slots = items.getSlots();
            for (int i = 0; i < slots; i++) {
                ItemStack st = items.getStackInSlot(i);
                if (!st.isEmpty()) {
                    occupied++;
                    if (st.getCount() >= Math.min(st.getMaxStackSize(), items.getSlotLimit(i))) {
                        full++;
                    }
                }
            }
        }

        int tanks = 0;
        List<String> fluidParts = new ArrayList<>();
        List<String> issues = new ArrayList<>();

        if (energy != null && eMax > 0 && eStored == 0 && energy.canReceive()) {
            issues.add("no power (0 FE) - connect FE cable or generator");
        }
        if (items != null && slots > 0) {
            if (occupied == 0) {
                issues.add("inventory is empty (nothing to process)");
            } else if (full == slots) {
                issues.add("all item slots are full (output may be backed up)");
            }
        }
        if (fluids != null) {
            tanks = fluids.getTanks();
            for (int t = 0; t < tanks; t++) {
                FluidStack fs = fluids.getFluidInTank(t);
                int cap = fluids.getTankCapacity(t);
                if (!fs.isEmpty()) {
                    String fname = BuiltInRegistries.FLUID.getKey(fs.getFluid()).getPath();
                    fluidParts.add(fname + " " + fs.getAmount() + "/" + cap + " mB");
                    if (cap > 0 && fs.getAmount() >= cap) {
                        issues.add("fluid tank #" + (t + 1) + " (" + fname + ") is 100% full");
                    }
                }
            }
        }

        diagnoseMultiblock(level, pos, blockId, issues);

        return new Diagnosis(blockId, any, eStored, eMax, slots, occupied, full, tanks,
                String.join(", ", fluidParts), issues);
    }

    /**
     * Checks 5x5x5 neighbors around ATM10 multiblocks & rituals (Mekanism Fission/Turbine/SPS,
     * Modern Industrialization hatches, Forbidden & Arcanus Hephaestus Forge, Powah Energizing Orb,
     * Create Mixer/Press, AE2 Controller/Inscriber) and appends actionable structural hints.
     */
    private static void diagnoseMultiblock(ServerLevel level, BlockPos center, String blockId, List<String> issues) {
        String low = blockId.toLowerCase(Locale.ROOT);
        int ports = 0, pedestals = 0, rods = 0, burners = 0, shafts = 0, aeCables = 0;
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        for (int dy = -2; dy <= 2; dy++) {
            for (int dx = -2; dx <= 2; dx++) {
                for (int dz = -2; dz <= 2; dz++) {
                    if (dx == 0 && dy == 0 && dz == 0) continue;
                    cursor.set(center.getX() + dx, center.getY() + dy, center.getZ() + dz);
                    if (!level.isLoaded(cursor)) continue;
                    var key = BuiltInRegistries.BLOCK.getKey(level.getBlockState(cursor).getBlock());
                    if (key == null) continue;
                    String id = key.toString().toLowerCase(Locale.ROOT);
                    if (id.contains("port") || id.contains("valve") || id.contains("hatch")) ports++;
                    if (id.contains("pedestal")) pedestals++;
                    if (id.contains("energizing_rod")) rods++;
                    if (id.contains("blaze_burner") || id.contains("basin")) burners++;
                    if (id.contains("shaft") || id.contains("cogwheel")) shafts++;
                    if (id.startsWith("ae2:") && (id.contains("cable") || id.contains("acceptor") || id.contains("controller"))) aeCables++;
                }
            }
        }
        if (low.contains("hephaestus_forge") && pedestals < 4) {
            issues.add("Hephaestus Forge multiblock only sees " + pedestals + " nearby pedestals (place Darkstone Pedestals around the forge)");
        } else if (low.contains("energizing_orb") && rods == 0) {
            issues.add("Powah Energizing Orb has 0 Energizing Rods nearby (place powered Energizing Rods aimed at the orb)");
        } else if ((low.contains("fission") || low.contains("turbine") || low.contains("sps_")) && ports == 0) {
            issues.add("Mekanism multiblock sees 0 nearby ports/valves within 2 blocks (check coolant/fuel/output ports)");
        } else if (low.startsWith("modern_industrialization:") && low.contains("blast_furnace") && ports < 2) {
            issues.add("MI Blast Furnace sees only " + ports + " hatch(es) nearby (needs item/fluid/energy hatches)");
        } else if (low.startsWith("create:") && (low.contains("mixer") || low.contains("press"))) {
            if (shafts == 0) {
                issues.add("Create machine sees 0 rotational shafts/cogwheels connected nearby");
            }
            if (low.contains("mixer") && burners == 0) {
                issues.add("Create Mechanical Mixer sees no Basin/Blaze Burner underneath");
            }
        } else if (low.startsWith("ae2:") && low.contains("inscriber") && aeCables == 0) {
            issues.add("AE2 Inscriber sees no nearby ME Cable or Energy Acceptor");
        }
    }

    /**
     * Universal NeoForge Capabilities machine feeder: inserts matching items from `actor`'s inventory
     * into any accepting `IItemHandler` slot across all 6 faces of ANY ATM10 machine (100% item-conserving).
     */
    public static String feedMachine(ServerLevel level, BlockPos pos, ServerPlayer actor, String itemHint) {
        BlockState state = level.getBlockState(pos);
        BlockEntity be = level.getBlockEntity(pos);
        String blockId = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
        String needle = (itemHint == null) ? "" : itemHint.trim().toLowerCase(Locale.ROOT);

        List<IItemHandler> handlers = allItemHandlers(level, pos, state, be);
        if (handlers.isEmpty()) {
            return blockId + " has no NeoForge ItemHandler capability to feed.";
        }

        int movedTotal = 0;
        String movedName = "";
        for (int invSlot = 0; invSlot < actor.getInventory().items.size(); invSlot++) {
            ItemStack invStack = actor.getInventory().items.get(invSlot);
            if (invStack.isEmpty()) continue;
            String id = BuiltInRegistries.ITEM.getKey(invStack.getItem()).toString().toLowerCase(Locale.ROOT);
            if (!needle.isEmpty() && !id.contains(needle)) continue;

            for (IItemHandler handler : handlers) {
                for (int slot = 0; slot < handler.getSlots(); slot++) {
                    if (invStack.isEmpty()) break;
                    int before = invStack.getCount();
                    ItemStack simRem = handler.insertItem(slot, invStack.copy(), true);
                    if (simRem.getCount() < before) {
                        ItemStack realRem = handler.insertItem(slot, invStack.copy(), false);
                        int moved = before - realRem.getCount();
                        if (moved > 0) {
                            actor.getInventory().items.set(invSlot, realRem);
                            invStack = realRem;
                            movedTotal += moved;
                            movedName = id;
                        }
                        if (invStack.isEmpty()) break;
                    }
                }
                if (invStack.isEmpty()) break;
            }
            if (movedTotal > 0 && !needle.isEmpty()) break;
        }
        actor.getInventory().setChanged();
        if (movedTotal == 0) {
            return "Could not insert " + (needle.isEmpty() ? "any inventory items" : needle) + " into " + blockId + " (slots full or filtered).";
        }
        return "Fed " + movedTotal + "x " + movedName + " into " + blockId + " via NeoForge ItemHandler.";
    }

    /**
     * Universal NeoForge Capabilities output collector: extracts finished outputs from any ATM10 machine's
     * `IItemHandler` directly into `actor`'s inventory (100% item-conserving).
     */
    public static String collectMachine(ServerLevel level, BlockPos pos, ServerPlayer actor) {
        BlockState state = level.getBlockState(pos);
        BlockEntity be = level.getBlockEntity(pos);
        String blockId = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();

        List<IItemHandler> handlers = allItemHandlers(level, pos, state, be);
        if (handlers.isEmpty()) {
            return blockId + " has no NeoForge ItemHandler capability to collect from.";
        }

        int collectedTotal = 0;
        String sampleItem = "";
        for (IItemHandler handler : handlers) {
            for (int slot = 0; slot < handler.getSlots(); slot++) {
                ItemStack peek = handler.extractItem(slot, 64, true);
                if (peek.isEmpty()) continue;
                ItemStack extracted = handler.extractItem(slot, peek.getCount(), false);
                if (extracted.isEmpty()) continue;
                String id = BuiltInRegistries.ITEM.getKey(extracted.getItem()).toString();
                int extractedCount = extracted.getCount();
                ItemStack toAdd = extracted.copy();
                actor.getInventory().add(toAdd);
                int added = extractedCount - toAdd.getCount();
                if (added > 0) {
                    collectedTotal += added;
                    if (sampleItem.isEmpty()) sampleItem = id;
                }
                if (!toAdd.isEmpty()) {
                    // Inventory full: re-insert unadded remainder cleanly (or drop at actor feet if output-only)
                    ItemStack leftover = handler.insertItem(slot, toAdd, false);
                    if (!leftover.isEmpty()) {
                        actor.drop(leftover, false);
                    }
                    break;
                }
            }
            if (collectedTotal > 0) break;
        }
        actor.getInventory().setChanged();
        if (collectedTotal == 0) {
            return "No extractable output items in " + blockId + " (or inventory full).";
        }
        return "Collected " + collectedTotal + "x " + sampleItem + " from " + blockId + ".";
    }

    private static List<IItemHandler> allItemHandlers(ServerLevel level, BlockPos pos, BlockState state, BlockEntity be) {
        List<IItemHandler> out = new ArrayList<>(7);
        IItemHandler direct = level.getCapability(Capabilities.ItemHandler.BLOCK, pos, state, be, null);
        if (direct != null) out.add(direct);
        for (Direction d : Direction.values()) {
            IItemHandler sided = level.getCapability(Capabilities.ItemHandler.BLOCK, pos, state, be, d);
            if (sided != null && !out.contains(sided)) out.add(sided);
        }
        return out;
    }

    private static IEnergyStorage findEnergy(ServerLevel level, BlockPos pos, BlockState state, BlockEntity be) {
        IEnergyStorage direct = level.getCapability(Capabilities.EnergyStorage.BLOCK, pos, state, be, null);
        if (direct != null) return direct;
        for (Direction d : Direction.values()) {
            IEnergyStorage sided = level.getCapability(Capabilities.EnergyStorage.BLOCK, pos, state, be, d);
            if (sided != null) return sided;
        }
        return null;
    }

    private static IItemHandler findItems(ServerLevel level, BlockPos pos, BlockState state, BlockEntity be) {
        IItemHandler direct = level.getCapability(Capabilities.ItemHandler.BLOCK, pos, state, be, null);
        if (direct != null) return direct;
        for (Direction d : Direction.values()) {
            IItemHandler sided = level.getCapability(Capabilities.ItemHandler.BLOCK, pos, state, be, d);
            if (sided != null) return sided;
        }
        return null;
    }

    private static IFluidHandler findFluids(ServerLevel level, BlockPos pos, BlockState state, BlockEntity be) {
        IFluidHandler direct = level.getCapability(Capabilities.FluidHandler.BLOCK, pos, state, be, null);
        if (direct != null) return direct;
        for (Direction d : Direction.values()) {
            IFluidHandler sided = level.getCapability(Capabilities.FluidHandler.BLOCK, pos, state, be, d);
            if (sided != null) return sided;
        }
        return null;
    }
}
