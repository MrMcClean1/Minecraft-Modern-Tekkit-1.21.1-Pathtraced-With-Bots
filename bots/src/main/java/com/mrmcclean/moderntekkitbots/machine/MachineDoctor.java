package com.mrmcclean.moderntekkitbots.machine;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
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
            if (!hasCapabilities) {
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

        return new Diagnosis(blockId, any, eStored, eMax, slots, occupied, full, tanks,
                String.join(", ", fluidParts), issues);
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
