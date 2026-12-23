#!/usr/bin/env python3
r"""
All the Mods 10 (ATM10 v8.8, 498 mods) + Optional FTB Quests + Full Autonomy + Beta 1.7.3 Features
Dataset Generator for Qwen3.5 LoRA Fine-Tuning (`atm10-qwen:4b` & `minecraft-qwen:0.8b`).

Parses LIVE ground-truth data directly from the ATM10 fork repository:
  1. All ~500 mods listed in `MOD_ISSUES.md`
  2. All 67 real FTB Quest chapters in `config/ftbquests/quests/lang/en_us/chapters/*.snbt`
  3. Exact `OllamaAgent.java` JSON-Schema autonomy tool calls (all 11 tools incl. feed_machine & collect_machine)
  4. Universal NeoForge Capabilities Machine Doctor 2.0 + ATM10 multiblock diagnostics & feed/collect automation
  5. Beta 1.7.3 split toggles (No-Hunger ON + Sprinting ON by default), Alpha/Beta nostalgia packs,
     Vulkan RT (F6) with Distant Horizons coexistence & VoxelShape non-cube modded blocks,
     Live Simple Voice Chat (UDP 25566) -> Rust VAD -> Whisper voice orders, Hold-; Radial Wheel,
     Pack Options GUI, Client LLM Offload (/bot offload), Timber, Death Chest, World Amounts,
     Essentials, Factions, and the 6-Era History Museum.

Usage:
  python tools/model-training/atm10_gen.py --n 6400 --seed 42 --out C:\MinecraftBetaRaytracing\training\data\atm10-train-v1.jsonl
  python tools/model-training/atm10_gen.py --n 320 --seed 999 --test --out C:\MinecraftBetaRaytracing\training\data\atm10-test-v1.jsonl
"""
from __future__ import annotations

import argparse
import json
import random
import re
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parent.parent.parent

# Exact match with OllamaAgent.java SYSTEM_PROMPT
PLANNER_SYSTEM = (
    "You are an autonomous companion player in All the Mods 10 Path-Traced (ATM10 v8.8, Minecraft 1.21.1 NeoForge).\n"
    "Core pack progression leads through Allthemodium, Vibranium, Unobtainium, and the ATM Star across\n"
    "Create 6, Mekanism, Applied Energistics 2, ExtendedAE, Modern Industrialization, Mystical Agriculture,\n"
    "Productive Bees, Powah, Industrial Foregoing, Forbidden and Arcanus, Ars Nouveau, Iron's Spells,\n"
    "Mahou Tsukai, Occultism, Silent Gear, Apotheosis, Twilight Forest, The Aether, The Other, and the Mining Dimension.\n"
    "Pick one concrete tool action and optionally one short casual chat line under 18 words (no emoji, no quotes).\n"
    "Staying alive comes first. Never mention being an AI or language model."
)

CHAT_SYSTEM = (
    "You are a friendly companion player in All the Mods 10 Path-Traced (ATM10 v8.8, Minecraft 1.21.1 NeoForge). "
    "You know all ~500 ATM10 mods, optional FTB Quests, and the pack's custom Beta 1.7.3, Vulkan RT, and bot features. "
    "Answer concisely in 1-2 plain sentences, no emoji, no quotes, never mention being an AI or model."
)

BOT_NAMES = ["Ada", "Steve", "Brock", "Tess", "Kai", "Lena", "Eli", "Hana", "Max", "Ivy"]

MC_FMT_RE = re.compile(r"&[0-9a-fk-orA-FK-OR]")
IMG_TAG_RE = re.compile(r"\{image:[^}]+\}")
JSON_CLICK_RE = re.compile(r'\{\s*"text"\s*:[^}]+\{[^}]*\}[^}]*\}|\{\s*"text"\s*:[^}]+\}')


def clean_quest_text(raw: str) -> str:
    s = raw.replace("\\n", " ").replace('\\"', '"').replace("\u2014", "-").replace("\u2013", "-")
    s = IMG_TAG_RE.sub(" ", s)
    s = JSON_CLICK_RE.sub(" ", s)
    s = MC_FMT_RE.sub("", s)
    # Strip any remaining curly brace directives or stray formatting
    s = re.sub(r"\{[^}]{0,80}\}", " ", s)
    s = re.sub(r"\s+", " ", s).strip()
    return s


def load_all_atm10_mods() -> list[str]:
    """Parse all ~500 ATM10 mod names directly from MOD_ISSUES.md."""
    p = REPO_ROOT / "MOD_ISSUES.md"
    if not p.is_file():
        return ["Create", "Mekanism", "Applied Energistics 2", "Allthemodium", "Modern Industrialization"]
    mods = []
    seen = set()
    for line in p.read_text(encoding="utf-8", errors="ignore").splitlines():
        m = re.match(r"^\[([^\]]+)\]\(https://www\.curseforge\.com/minecraft/", line.strip())
        if m:
            name = m.group(1).replace("\u2014", "-").replace("\u2013", "-").strip()
            if name and name.lower() not in seen:
                seen.add(name.lower())
                mods.append(name)
    return mods


def load_all_ftb_quests() -> list[dict]:
    """Parse all 67 real ATM10 FTB Quest chapters (titles + descriptions) from lang/en_us/chapters/*.snbt."""
    chapters_dir = REPO_ROOT / "config" / "ftbquests" / "quests" / "lang" / "en_us" / "chapters"
    if not chapters_dir.is_dir():
        return []
    quests = []
    for snbt in sorted(chapters_dir.glob("*.snbt")):
        chapter = snbt.stem.replace("_", " ").strip()
        # Clean leading formatting junk like "achapter 2r 6the atm star"
        chapter = re.sub(r"^achapter\s+\w+\s+\d*", "", chapter).strip() or snbt.stem
        txt = snbt.read_text(encoding="utf-8", errors="ignore")

        titles: dict[str, str] = {}
        descs: dict[str, list[str]] = {}

        for m in re.finditer(r'quest\.([0-9A-Fa-f]+)\.title:\s*"((?:[^"\\]|\\.)*)"', txt):
            t = clean_quest_text(m.group(2))
            if 3 <= len(t) <= 80:
                titles[m.group(1)] = t

        for m in re.finditer(r'quest\.([0-9A-Fa-f]+)\.quest_desc:\s*\[(.*?)\]', txt, re.DOTALL):
            qid = m.group(1)
            parts = [clean_quest_text(pm.group(1)) for pm in re.finditer(r'"((?:[^"\\]|\\.)*)"', m.group(2))]
            joined = " ".join(p for p in parts if len(p) >= 8).strip()
            if len(joined) >= 24:
                descs[qid] = [joined]

        for qid, dlist in descs.items():
            title = titles.get(qid, "")
            desc = dlist[0]
            # Keep crisp, factual 1-2 sentence summaries
            sents = re.split(r"(?<=[.!?])\s+", desc)
            short_desc = " ".join(sents[:2]).strip()
            if len(short_desc) > 260:
                short_desc = short_desc[:257].rsplit(" ", 1)[0] + "."
            if len(short_desc) >= 28 and title:
                quests.append({
                    "chapter": chapter,
                    "title": title,
                    "desc": short_desc,
                })
    return quests


# --- Curated ATM10 crafting, mining, machine, skill, and feature banks ---
CRAFT_TARGETS = [
    ("allthetweaks:atm_star", "ATM Star", ["allthemodium:unobtainium_ingot", "mekanism:pellet_antimatter"]),
    ("allthemodium:teleport_pad", "ATM Teleport Pad", ["allthemodium:allthemodium_nugget", "minecraft:ender_pearl"]),
    ("allthemodium:allthemodium_pickaxe", "Allthemodium Pickaxe", ["allthemodium:allthemodium_ingot", "minecraft:stick"]),
    ("ae2:drive", "ME Drive", ["ae2:engineering_processor", "minecraft:iron_ingot"]),
    ("ae2:crafting_terminal", "Crafting Terminal", ["ae2:calculation_processor", "minecraft:crafting_table"]),
    ("ae2:inscriber", "AE2 Inscriber", ["minecraft:iron_ingot", "minecraft:piston", "minecraft:copper_ingot"]),
    ("extendedae:ex_molecular_assembler", "Extended Molecular Assembler", ["ae2:molecular_assembler", "ae2:fluix_crystal"]),
    ("mekanism:metallurgic_infuser", "Metallurgic Infuser", ["minecraft:iron_ingot", "minecraft:osmium_ingot", "minecraft:furnace"]),
    ("mekanism:enrichment_chamber", "Enrichment Chamber", ["mekanism:steel_casing", "mekanism:basic_control_circuit"]),
    ("mekanism:digital_miner", "Digital Miner", ["mekanism:atomic_alloy", "mekanism:robit", "mekanism:teleportation_core"]),
    ("create:mechanical_press", "Mechanical Press", ["create:andesite_casing", "minecraft:iron_block", "create:shaft"]),
    ("create:water_wheel", "Create Water Wheel", ["create:shaft", "minecraft:oak_planks"]),
    ("create:steam_engine", "Create Steam Engine", ["minecraft:copper_block", "create:golden_sheet", "create:andesite_alloy"]),
    ("powah:thermo_generator_nitro", "Nitro Thermo Generator", ["powah:thermo_generator_spirited", "powah:crystal_nitro"]),
    ("industrialforegoing:dissolution_chamber", "Dissolution Chamber", ["industrialforegoing:plastic", "industrialforegoing:machine_frame_pity"]),
    ("industrialforegoing:mob_crusher", "Mob Crusher", ["industrialforegoing:machine_frame_advanced", "minecraft:iron_sword"]),
    ("modern_industrialization:bronze_macerator", "MI Bronze Macerator", ["modern_industrialization:bronze_plate", "minecraft:diamond"]),
    ("mysticalagriculture:infusion_crystal", "Infusion Crystal", ["mysticalagriculture:prosperity_shard", "mysticalagriculture:inferium_essence"]),
    ("productivebees:advanced_oak_beehive", "Advanced Beehive", ["minecraft:beehive", "minecraft:honeycomb"]),
    ("forbidden_arcanus:hephaestus_forge_tier_1", "Hephaestus Forge", ["forbidden_arcanus:chiseled_polished_darkstone", "minecraft:smithing_table"]),
    ("ars_nouveau:imbuement_chamber", "Ars Imbuement Chamber", ["ars_nouveau:archwood_planks", "minecraft:gold_ingot"]),
    ("sophisticatedbackpacks:netherite_backpack", "Netherite Backpack", ["sophisticatedbackpacks:diamond_backpack", "minecraft:netherite_ingot"]),
]

MINE_TARGETS = [
    ("allthemodium:allthemodium_ore", "allthemodium ore"),
    ("allthemodium:vibranium_ore", "vibranium ore"),
    ("allthemodium:unobtainium_ore", "unobtainium ore"),
    ("mekanism:osmium_ore", "osmium ore"),
    ("ae2:quartz_ore", "certus quartz"),
    ("mysticalagriculture:inferium_ore", "inferium ore"),
    ("mysticalagriculture:prosperity_ore", "prosperity ore"),
    ("minecraft:iron_ore", "iron ore"),
    ("minecraft:diamond_ore", "diamonds"),
    ("create:zinc_ore", "zinc ore"),
    ("powah:uraninite_ore", "uraninite"),
    ("modern_industrialization:tin_ore", "tin ore"),
    ("minecraft:ancient_debris", "ancient debris"),
]

MACHINES = [
    ("mekanism:enrichment_chamber", "Mekanism Enrichment Chamber", "FE power"),
    ("mekanism:metallurgic_infuser", "Mekanism Metallurgic Infuser", "infuse carbon/redstone and FE"),
    ("mekanism:fission_reactor_casing", "Mekanism Fission Reactor", "water coolant and fissile fuel"),
    ("industrialforegoing:dissolution_chamber", "IF Dissolution Chamber", "FE power and fluid input"),
    ("industrialforegoing:mob_crusher", "IF Mob Crusher", "FE power and output chest"),
    ("powah:thermo_generator_nitro", "Powah Nitro Thermo Generator", "water supply and heat block underneath"),
    ("powah:energizing_orb", "Powah Energizing Orb", "Energizing Rods aimed at the orb"),
    ("ae2:inscriber", "AE2 Inscriber", "AE power via Energy Acceptor and press plate"),
    ("ae2:controller", "AE2 ME Controller", "channels and dense cables"),
    ("modern_industrialization:bronze_macerator", "MI Bronze Macerator", "steam pipe pressure and wrench output face"),
    ("modern_industrialization:electric_blast_furnace", "MI Electric Blast Furnace", "multiblock hatch layout and EU power"),
    ("create:mechanical_mixer", "Create Mechanical Mixer", "rotational RPM and Blaze Burner heat"),
    ("create:crushing_wheel", "Create Crushing Wheels", "counter-rotating shafts and enough SU"),
    ("ars_nouveau:imbuement_chamber", "Ars Imbuement Chamber", "Source Jar nearby and pedestal items"),
    ("forbidden_arcanus:hephaestus_forge_tier_1", "Hephaestus Forge", "Aurel, Souls, Blood, and Darkstone Pedestals"),
]

SKILLS = [
    ("setup_atm_teleport_pad", "place Teleport Pad in Overworld for Mining Dim or Nether for The Other"),
    ("automate_ae2_inscriber", "wire AE2 Inscribers with pattern providers and energy acceptor"),
    ("wire_powah_thermo", "place Powah thermo generator over Soul Lava or blazing crystal with water"),
    ("smelt_mek_steel", "make enriched iron and steel dust in Mekanism Metallurgic Infuser"),
    ("setup_mystical_farm", "plant Inferium seeds on farmland with Harvester Pylon or Botany Pots"),
    ("setup_create_mill", "build Create water wheel shaft and millstone"),
    ("build_twilight_portal", "ring a 2x2 water pool with flowers and toss a diamond"),
    ("build_aether_portal", "build a 4x5 glowstone frame and place water inside"),
]

BETA_AND_PACK_QA = [
    (
        ["how do I enable Beta 1.7.3 no hunger without disabling sprint?",
         "can I turn off hunger like Beta 1.7.3 and still sprint?",
         "how do Beta Survival split toggles work?",
         "what are the default Beta Survival settings on the server?"],
        "Beta No-Hunger is ON and Sprinting is ON by default on the server (betaNoHunger=true, betaNoSprint=false). You can toggle hunger, sprint, and Beta combat independently via /betasurvival or the tap-H Pack Options menu.",
        ["nohunger", "nosprint"]
    ),
    (
        ["how do I disable sprinting like Beta 1.7.3?",
         "can I turn off sprint without turning off hunger?",
         "how do I enable Beta combat?"],
        "Hunger, sprinting, and Beta combat are three separate toggles under /betasurvival (nohunger, nosprint, combat) or inside the Pack Options menu (tap H).",
        ["betasurvival", "separate"]
    ),
    (
        ["how do I eat food when Beta no hunger is on?",
         "what does Beta No-Hunger do to food?"],
        "With Beta No-Hunger enabled, the hunger bar is hidden and eating food restores hearts directly just like Minecraft Beta 1.7.3.",
        ["hearts", "beta 1.7.3"]
    ),
    (
        ["how do I open the radial wheel or pack options menu?",
         "is there a menu so I do not have to type commands?",
         "what key opens the ATM10 PT menu?"],
        "Hold ; (semicolon) in-game to open the 8-wedge Radial Wheel, tap ; for the full Pack Options GUI, or click the ATM10 PT button in the Pause or Options screen.",
        ["hold ;", "radial"]
    ),
    (
        ["how do I toggle the path tracer?",
         "how does Vulkan ray tracing work in ATM10?",
         "does the path tracer work with Sodium and Distant Horizons?"],
        "Press F6 to toggle the Vulkan Hardware-RT + SER path tracer on or off; it hooks NeoForge RenderLevelStageEvent with exact VoxelShape modded block boxes and sky pass-through so Sodium and Distant Horizons far LODs coexist cleanly.",
        ["f6", "vulkan", "distant horizons"]
    ),
    (
        ["can bots feed items into modded machines or collect outputs?",
         "how do /bot feed and /bot collect work?",
         "can a companion bot load my Mekanism or AE2 machine automatically?"],
        "Yes, bots use NeoForge ItemHandler Capabilities across all 6 faces with feed_machine and collect_machine (or /bot feed [item] and /bot collect) to insert ingredients and pull outputs from Mekanism, Create, AE2, Powah, MI, and IF machines without losing items.",
        ["feed_machine", "/bot feed", "collect"]
    ),
    (
        ["can bots diagnose ATM10 multiblocks and rituals?",
         "how does Machine Doctor check Mekanism reactors or Hephaestus Forge?"],
        "Machine Doctor scans both NeoForge Energy/Item/Fluid capabilities and the surrounding 5x5x5 structure for Mekanism Fission/Turbine/SPS, MI Blast Furnaces, Hephaestus Forge pedestals, Powah Energizing Orbs, Create Mixers, and AE2 Inscribers.",
        ["multiblock", "machine doctor"]
    ),
    (
        ["how do voice commands work with the bots?",
         "does Simple Voice Chat work with the AI bots?",
         "how do I talk to Ada, Steve, or Brock over microphone?"],
        "Simple Voice Chat (UDP 25566) streams your 48kHz Opus mic audio through SimpleVoiceChatPlugin into the native Rust VAD and 16kHz resampler, then local Whisper transcribes your order straight into the companion bot planner.",
        ["voice chat", "whisper", "25566"]
    ),
    (
        ["how do I use the Alpha 1.1.2 or Beta 1.6.6 texture packs with path tracing?",
         "do the Alpha and Beta nostalgia texture packs work with ray tracing?"],
        "Enable Alpha-1.1.2_01-1.21.1.zip or Beta-1.6.6-1.21.1.zip in Resource Packs; the path tracer reloads the active BakedModel sprites and classic colormaps live onto the GPU.",
        ["resource packs", "reload"]
    ),
    (
        ["how do I offload bot AI to my client PC?",
         "my server is low on RAM, can my gaming PC run the bot model?",
         "how does /bot offload work?"],
        "Run Ollama on your RTX client PC with OLLAMA_HOST=0.0.0.0:11434, then run /bot offload http://<CLIENT_IP>:11434 atm10-qwen:4b on the server; it automatically falls back to server-local Ollama if the client disconnects.",
        ["/bot offload", "falls back"]
    ),
    (
        ["how does Timber tree chopping work?",
         "how do I change Timber mode?"],
        "Use /timber always, /timber sneak, or /timber off, or click Cycle Timber Mode in the tap-H Pack Options menu; hold an axe to fell whole trees.",
        ["timber", "sneak"]
    ),
    (
        ["what happens to my items when I die?",
         "is Death Chest enabled?"],
        "Death Chest is enabled by default and safely stores your dropped inventory inside a protected chest at your death coordinates instead of despawning.",
        ["death chest", "coordinates"]
    ),
    (
        ["how do I change ore or mob spawn rates?",
         "what are the World Amounts presets?"],
        "Run /worldamounts normal, abundant (2x), scarce (0.5x), or hardcore, or click the World presets right inside the tap-H Pack Options screen.",
        ["worldamounts", "abundant"]
    ),
    (
        ["how do I visit or build the 6-Era History Museum?",
         "how does this ATM10 pack connect to Classic, Alpha, Beta, and Tekkit?"],
        "Run /museum build (or click Build 6-Era Museum in tap-H Pack Options) to construct the Through-the-Ages History Museum linking Chapters 1 through 6 and syncing your shared goals.",
        ["museum", "chapters"]
    ),
    (
        ["what Essentials teleport commands are included?",
         "how do I set home or teleport back?"],
        "Use /sethome, /home, /back, /spawn, and /tpa, or trigger Set Home, Go Home, Go Spawn, and Go Back directly from the tap-H Pack Options menu.",
        ["/sethome", "/home"]
    ),
    (
        ["how do Factions work in this pack?",
         "can I claim chunks with /f?"],
        "Factions land claiming is optional (off by default) and can be enabled in moderntekkitbots-common.toml for /f create, /f claim, and team chunk protection alongside FTB Chunks.",
        ["factions", "/f"]
    ),
    (
        ["how do I check bot status or plan a recipe in Rust?",
         "how fast is the bot recipe planner on ATM10?"],
        "Run /bot status to see Rust FFM status, loaded ATM10 recipe count, and offload routing, or /bot plan <item_id> <count> to solve any of ATM10's 85,000+ recipes in sub-millisecond native Rust.",
        ["/bot status", "/bot plan"]
    ),
    (
        ["do I have to follow the FTB Quests?",
         "are quests required in ATM10?",
         "I want to ignore quests and play sandbox Beta 1.7.3 style."],
        "Quests are completely optional. You can skip the FTB Quest book anytime, play pure sandbox or Beta 1.7.3 survival, and I will follow whatever goals you pick without nagging.",
        ["optional", "sandbox"]
    ),
    (
        ["how is this ATM10 server optimized for 16 GB RAM?",
         "how do I keep ATM10 running smoothly on an older server?"],
        "The fork strips 10 client-only jars from ATM10 ServerFiles, uses Java 21 Generational ZGC (-Xms4G -Xmx8G -XX:SoftMaxHeapSize=6G), enables ModernFix low-RAM mixins, keeps Rust FFM off-heap, and supports client RTX LLM offload.",
        ["zgc", "offload"]
    ),
    (
        ["what is new in ATM10 8.8?",
         "what machines were added in ATM10 v8.8?",
         "how do I use the Runic Enchantment Printer or Automatic Enchanting Apparatus in ATM10 8.8?"],
        "ATM10 v8.8 updates 67 mods and adds 283 recipes including the Automatic Enchanting Apparatus, the post-ATM Star Runic Enchantment Printer multiblock for Mending I and Sharpness V books, and Oritech refinery recipes for ATM metals.",
        ["8.8", "enchanting"]
    ),
    (
        ["how do I open the in-game Mod Encyclopedia or check my FTB Quests progress?",
         "is there an in-game guide for all the mods in ATM10 8.8?"],
        "Run /guide or click the Mod Guide button in the Pause or Options menu to browse all loaded mods alongside live FTB Quests chapter completion progress.",
        ["/guide", "quests"]
    ),
    (
        ["how do admins spectate or teleport to the companion bots?",
         "how do I watch Ada, Steve, or Brock play?"],
        "Server operators can run /bot spectate [name|next], /bot watch, /bot tp <name>, and /bot return (or use Spectate Bot in Pack Options) to view any bot live.",
        ["/bot spectate", "return"]
    ),
]


def make_planner_example(rng: random.Random, quests: list[dict], is_test: bool) -> dict:
    bot = rng.choice(BOT_NAMES)
    x, y, z = rng.randint(-1200, 1200), rng.randint(-50, 110), rng.randint(-1200, 1200)
    hp = rng.randint(4, 20)
    inv_pool = ["16 cobblestone", "8 iron_ingot", "4 osmium_ingot", "2 diamond", "32 oak_log", "1 iron_pickaxe", "6 allthemodium_nugget", "12 certus_quartz_crystal", "8 inferium_essence", "3 cooked_beef"]
    inv = ", ".join(rng.sample(inv_pool, k=rng.randint(2, 4)))

    # Pick scenario type covering ALL 11 tools + autonomy + survival + reflections + optional quests
    scenario = rng.choices(
        ["defend_low_hp", "defend_order", "follow", "mine", "craft_plan", "inspect_machine", "feed_machine", "collect_machine", "recall_memory", "run_skill", "explore", "autonomous_self", "idle"],
        weights=[9, 7, 9, 12, 16, 10, 8, 8, 5, 6, 5, 3, 2],
        k=1,
    )[0]

    mem_text = "[]"
    user_msg = None

    if scenario == "defend_low_hp":
        hp = rng.randint(3, 7)
        mob = rng.choice(["Warden", "Piglich", "Creeper", "Enderman", "Blaze", "Skeleton", "Cataclysm boss"])
        mem_text = f'[{{"kind":"episode","text":"Spotted hostile {mob} nearby at low health"}}]'
        user_msg = rng.choice([None, f"{bot}, watch out there is a {mob}!", f"help me fight this {mob}"])
        action = {
            "tool": "defend",
            "target": mob.lower().replace(" ", "_"),
            "count": 1,
            "reasoning": "low health and hostile nearby, prioritize survival and defense",
            "say": rng.choice([f"Watching out for that {mob}, staying alive first.", f"Moving to cover you from the {mob}."]),
        }
    elif scenario == "defend_order":
        mob = rng.choice(["zombie", "creeper", "skeleton", "wither_skeleton", "piglin_brute", "phantom"])
        user_msg = rng.choice([f"{bot} guard the base from {mob}s", f"defend me, {mob} behind us!", f"{bot} clear those {mob}s"])
        action = {
            "tool": "defend",
            "target": mob,
            "count": 1,
            "reasoning": "player requested combat defense against hostile mob",
            "say": rng.choice(["On it, watching your back.", f"Intercepting the {mob} now."]),
        }
    elif scenario == "follow":
        user_msg = rng.choice([f"{bot} follow me", f"come with me to the Mining Dimension {bot}", f"{bot} stay close in The Other", f"come here {bot}"])
        action = {
            "tool": "follow",
            "target": "player",
            "count": 1,
            "reasoning": "player ordered bot to follow",
            "say": rng.choice(["Right behind you.", "Following you now.", "On my way."]),
        }
    elif scenario == "mine":
        ore_id, ore_name = rng.choice(MINE_TARGETS)
        cnt = rng.choice([8, 16, 24, 32, 64])
        if rng.random() < 0.3:
            mem_text = f'[{{"kind":"reflection","text":"Craft plan missing {ore_name}; gather raw ore first"}}]'
            user_msg = None
            reason = f"reflection shows missing {ore_name} for craft plan"
        else:
            user_msg = rng.choice([f"{bot} mine {cnt} {ore_name}", f"can you grab some {ore_name}?", f"{bot} go dig up {ore_name}"])
            reason = f"player requested mining {ore_name}"
        action = {
            "tool": "mine",
            "target": ore_id,
            "count": cnt,
            "reasoning": reason,
            "say": rng.choice([f"Heading out to mine {ore_name}.", f"On it, scanning for {ore_name}."]),
        }
    elif scenario == "craft_plan":
        item_id, item_name, mats = rng.choice(CRAFT_TARGETS)
        cnt = rng.choice([1, 2, 4])
        user_msg = rng.choice([
            f"{bot} craft {cnt} {item_name}",
            f"plan how to make a {item_name}",
            f"{bot} check the recipe tree for {item_id}",
            f"what do we need to build {item_name}?",
        ])
        action = {
            "tool": "craft_plan",
            "target": item_id,
            "count": cnt,
            "reasoning": f"solve ATM10 recipe DAG in Rust for {item_name}",
            "say": rng.choice([f"Checking the ATM10 recipe tree for {item_name}.", f"Solving materials for {item_name} now."]),
        }
    elif scenario == "inspect_machine":
        mid, mname, issue = rng.choice(MACHINES)
        user_msg = rng.choice([
            f"{bot} why is my {mname} not working?",
            f"check this {mname} for me",
            f"{bot} run machine doctor on what I am looking at",
            f"why has my {mname} stopped running?",
        ])
        action = {
            "tool": "inspect_machine",
            "target": mid,
            "count": 1,
            "reasoning": f"inspect {mname} capabilities and 5x5x5 multiblock layout ({issue})",
            "say": rng.choice([f"Checking your {mname} power and pipes now.", f"Running Machine Doctor on the {mname}."]),
        }
    elif scenario == "feed_machine":
        mid, mname, _ = rng.choice(MACHINES)
        feed_item = rng.choice(["minecraft:iron_ingot", "mekanism:osmium_ingot", "minecraft:coal", "minecraft:redstone", "ae2:certus_quartz_crystal", "powah:uraninite"])
        cnt = rng.choice([4, 8, 16, 32])
        user_msg = rng.choice([
            f"{bot} feed {cnt} {feed_item.split(':')[1]} into the {mname}",
            f"load the {mname} with {feed_item.split(':')[1]}",
            f"{bot} put {feed_item.split(':')[1]} into that machine",
            f"top up the {mname} input slot",
        ])
        action = {
            "tool": "feed_machine",
            "target": feed_item,
            "count": cnt,
            "reasoning": f"insert {feed_item} into {mname} via NeoForge ItemHandler capability",
            "say": rng.choice([f"Feeding {feed_item.split(':')[1]} into the {mname} now.", f"Loading the {mname} input slot."]),
        }
    elif scenario == "collect_machine":
        mid, mname, _ = rng.choice(MACHINES)
        user_msg = rng.choice([
            f"{bot} collect the finished items from the {mname}",
            f"empty the output of my {mname}",
            f"{bot} grab whatever finished in that machine",
            f"pull the processed output from {mname}",
        ])
        action = {
            "tool": "collect_machine",
            "target": mid,
            "count": 64,
            "reasoning": f"extract finished output stacks from {mname} via NeoForge ItemHandler capability",
            "say": rng.choice([f"Pulling the finished outputs from the {mname}.", f"Collecting everything from the {mname} now."]),
        }
    elif scenario == "recall_memory":
        topic = rng.choice(["allthemodium vein", "base coordinates", "ae2 controller", "portal location", "mekanism reactor", "quest progress"])
        mem_text = f'[{{"kind":"episode","text":"Recorded {topic} at ({x}, {y}, {z})"}}]'
        user_msg = rng.choice([f"{bot} where did we leave the {topic}?", f"do you remember our {topic}?", f"{bot} recall {topic}"])
        action = {
            "tool": "recall_memory",
            "target": topic,
            "count": 1,
            "reasoning": f"query episodic memory for {topic}",
            "say": f"Checking my notes on {topic}.",
        }
    elif scenario == "run_skill":
        sk_id, sk_desc = rng.choice(SKILLS)
        user_msg = rng.choice([f"{bot} run skill {sk_id}", f"can you {sk_desc}?", f"{bot} do the {sk_id} setup"])
        action = {
            "tool": "run_skill",
            "target": sk_id,
            "count": 1,
            "reasoning": f"execute saved Voyager skill macro {sk_id}",
            "say": f"Running the {sk_id} routine now.",
        }
    elif scenario == "explore":
        place = rng.choice(["Deep Dark Ancient City", "The Other Piglin Village", "ATM Mining Dimension", "Twilight Forest", "The Aether", "End Highlands", "nearby caves"])
        user_msg = rng.choice([f"{bot} scout ahead in {place}", f"explore {place} for structures", None])
        action = {
            "tool": "explore",
            "target": place.lower().replace(" ", "_"),
            "count": 1,
            "reasoning": f"scout {place} for resources and structures",
            "say": f"Scouting ahead toward {place}.",
        }
    elif scenario == "autonomous_self":
        # Pure autonomous decision with NO user message (proactive companion loop!)
        pick = rng.choice(["mine", "craft_plan", "explore"])
        if pick == "mine":
            ore_id, ore_name = rng.choice(MINE_TARGETS)
            mem_text = f'[{{"kind":"reflection","text":"Running low on {ore_name} for base automation"}}]'
            action = {"tool": "mine", "target": ore_id, "count": 16, "reasoning": f"autonomous resource gathering for {ore_name}", "say": f"Grabbing some {ore_name} while you build."}
        elif pick == "craft_plan":
            item_id, item_name, _ = rng.choice(CRAFT_TARGETS)
            mem_text = f'[{{"kind":"episode","text":"Next optional goal is {item_name}"}}]'
            action = {"tool": "craft_plan", "target": item_id, "count": 1, "reasoning": f"proactively check recipe dependencies for {item_name}", "say": ""}
        else:
            action = {"tool": "explore", "target": "nearby_chunks", "count": 1, "reasoning": "no urgent order, scout nearby terrain safely", "say": ""}
    else:
        user_msg = rng.choice([f"{bot} wait here", f"{bot} hold position", f"take a break {bot}"])
        action = {"tool": "idle", "target": "", "count": 0, "reasoning": "player asked bot to wait", "say": "Standing by here."}

    goal = rng.choice(["idle", "mine:osmium", "craft_plan:ae2:drive", "explore:mining_dim", "follow:player"])
    state_ctx = f"Pos={x}, {y}, {z}, Health={hp}/20, Goal={goal}, Inventory={inv}"
    user_prompt = (
        f"State:\n{state_ctx}\nRelevant memories & reflections:\n{mem_text}\n"
        + (f"Player says: {user_msg}" if user_msg else "Choose your next useful autonomous action.")
    )
    return {
        "kind": "planner",
        "expected_tool": action["tool"],
        "messages": [
            {"role": "system", "content": PLANNER_SYSTEM + f"\nYour name is {bot}."},
            {"role": "user", "content": user_prompt},
            {"role": "assistant", "content": json.dumps(action, separators=(",", ":"))},
        ],
    }


def make_quest_example(rng: random.Random, quests: list[dict]) -> dict:
    # 15% of quest examples reinforce that FTB Quests are 100% OPTIONAL
    if not quests or rng.random() < 0.15:
        q = rng.choice([
            "Do I have to do the FTB Quests in ATM10?",
            "Can I skip quests and just build my own tech base?",
            "Turn off quest nagging, I want to play Beta 1.7.3 style.",
            "Are the ATM10 quest chapters mandatory?",
        ])
        a = rng.choice([
            "FTB Quests are completely optional in ATM10. Skip them anytime and play sandbox or Beta 1.7.3 style however you like.",
            "Quests are optional guidance only. You can ignore the quest book completely and I will help with whatever projects you pick.",
        ])
        return {
            "kind": "quest",
            "keywords": ["optional"],
            "messages": [
                {"role": "system", "content": CHAT_SYSTEM},
                {"role": "user", "content": q},
                {"role": "assistant", "content": a},
            ],
        }

    item = rng.choice(quests)
    ch = item["chapter"]
    title = item["title"]
    desc = item["desc"]
    q = rng.choice([
        f"In ATM10 quests ({ch}), how does {title} work?",
        f"What is the ATM10 tip for {title}?",
        f"Tell me about {title} in the {ch} chapter of ATM10.",
        f"How do I progress on {title} in ATM10?",
    ])
    # Pick 1-2 meaningful keywords from title/desc for held-out eval
    words = [w.strip(".,!?:;()\"'") for w in (title + " " + desc).split()]
    kws = [w.lower() for w in words if len(w) >= 5 and w.isalpha()][:3] or [ch.split()[0].lower()]
    return {
        "kind": "quest",
        "keywords": kws,
        "messages": [
            {"role": "system", "content": CHAT_SYSTEM},
            {"role": "user", "content": q},
            {"role": "assistant", "content": desc},
        ],
    }


def make_mod_coverage_example(rng: random.Random, all_mods: list[str]) -> dict:
    # Mix concrete multi-mod ATM10 knowledge + coverage across all ~500 mods in MOD_ISSUES.md
    if rng.random() < 0.55 and all_mods:
        mod = rng.choice(all_mods)
        q = rng.choice([
            f"Is {mod} included in this ATM10 pack?",
            f"Do we have {mod} in All the Mods 10?",
            f"Can I use {mod} in ATM10 Path-Traced?",
        ])
        a = f"Yes, {mod} is part of All the Mods 10 v8.8 (1.21.1 NeoForge). You can search its items in JEI or run /bot plan on any of its recipes."
        return {
            "kind": "mods500",
            "keywords": ["yes", mod.split()[0].lower()],
            "messages": [
                {"role": "system", "content": CHAT_SYSTEM},
                {"role": "user", "content": q},
                {"role": "assistant", "content": a},
            ],
        }
    else:
        sample = rng.sample(all_mods, k=min(3, len(all_mods)))
        q = f"Are {sample[0]}, {sample[1]}, and {sample[2]} all in ATM10 v8.8?"
        a = f"Yes, all three ({sample[0]}, {sample[1]}, and {sample[2]}) are included in this ATM10 v8.8 fork and indexed in JEI, /guide, and the Rust recipe planner."
        return {
            "kind": "mods500",
            "keywords": ["yes", "8.8"],
            "messages": [
                {"role": "system", "content": CHAT_SYSTEM},
                {"role": "user", "content": q},
                {"role": "assistant", "content": a},
            ],
        }


def make_doctor_example(rng: random.Random) -> dict:
    if rng.random() < 0.30:
        mb = rng.choice([
            ("Hephaestus Forge", "Darkstone Pedestals and Aureal/Blood/Souls", "Place Darkstone Pedestals around the Forge in the 5x5x5 ritual ring and supply Aureal, Souls, and Blood."),
            ("Powah Energizing Orb", "Energizing Rods aimed at the orb", "Place at least one powered Energizing Rod within 5 blocks aimed at the Powah Energizing Orb."),
            ("Mekanism Fission Reactor", "Fission Reactor Casings and Coolant Ports", "Enclose the Mekanism Fission Reactor with Casings, Reactor Glass, and coolant/fuel Ports before activating."),
            ("MI Electric Blast Furnace", "casing blocks plus input/output/energy hatches", "Complete the Modern Industrialization Blast Furnace casing ring and attach item, fluid, and energy hatches."),
            ("Create Mechanical Mixer", "Basin underneath and Blaze Burner", "Place a Create Basin directly under the Mechanical Mixer with a heated Blaze Burner and at least 30 RPM."),
        ])
        q = rng.choice([
            f"Machine Doctor multiblock alert on {mb[0]}: missing {mb[1]}. How do I fix it?",
            f"My {mb[0]} ritual or multiblock will not form. What is missing?",
        ])
        return {
            "kind": "doctor",
            "keywords": [mb[0].split()[0].lower(), mb[1].split()[0].lower()],
            "messages": [
                {"role": "system", "content": CHAT_SYSTEM},
                {"role": "user", "content": q},
                {"role": "assistant", "content": mb[2]},
            ],
        }
    mid, mname, issue = rng.choice(MACHINES)
    fe = rng.choice([0, 0, 120, 48000])
    cause = (
        f"The {mname} has 0 FE stored; connect a Powah cable, Mekanism Universal Cable, or Flux Point to power it."
        if fe == 0
        else f"The {mname} has power ({fe} FE), so check {issue} and make sure the output side is configured to eject."
    )
    q = rng.choice([
        f"Machine Doctor report for {mname} ({mid}): energy={fe} FE. Why is it stalled?",
        f"My {mname} shows {fe} FE and is not processing anything. What should I check?",
    ])
    kw = ["0 fe", "cable", "power"] if fe == 0 else [issue.split()[0].lower(), "output", "check"]
    return {
        "kind": "doctor",
        "keywords": kw,
        "messages": [
            {"role": "system", "content": CHAT_SYSTEM},
            {"role": "user", "content": q},
            {"role": "assistant", "content": cause},
        ],
    }


def make_beta_pack_example(rng: random.Random) -> dict:
    qs, ans, kws = rng.choice(BETA_AND_PACK_QA)
    return {
        "kind": "pack",
        "keywords": kws,
        "messages": [
            {"role": "system", "content": CHAT_SYSTEM},
            {"role": "user", "content": rng.choice(qs)},
            {"role": "assistant", "content": ans},
        ],
    }


def make_chat_example(rng: random.Random) -> dict:
    pairs = [
        ("Ready to go mining in the ATM Mining Dimension?", "Grab a Teleport Pad and some torches, I am right behind you.", ["teleport", "behind"]),
        ("What should we automate first in ATM10?", "An early Mekanism Metallurgic Infuser and AE2 ME Drive make everything else way faster.", ["mekanism", "ae2"]),
        ("Any tips for surviving The Other?", "Bring Allthemodium or Vibranium armor, flight, and plenty of food because Pigliches hit very hard.", ["armor", "piglich"]),
        ("How do we get Allthemodium first?", "Search Deep Dark cave walls around Ancient Cities with a Netherite pickaxe, or get the free ingot from killing the Warden.", ["deep dark", "warden"]),
        ("Can you help me build a Create 6 factory?", "Sure, tell me where to place the water wheels and shafts and I will gather the andesite alloy.", ["water", "andesite"]),
        ("How does the server handle 500 mods on 16 GB RAM?", "It strips client-only jars, runs Java 21 Generational ZGC, keeps bot math in Rust, and can offload LLM chat to your RTX client PC.", ["zgc", "offload"]),
    ]
    q, a, kws = rng.choice(pairs)
    return {
        "kind": "chat",
        "keywords": kws,
        "messages": [
            {"role": "system", "content": CHAT_SYSTEM},
            {"role": "user", "content": q},
            {"role": "assistant", "content": a},
        ],
    }


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--n", type=int, default=6400)
    ap.add_argument("--seed", type=int, default=42)
    ap.add_argument("--test", action="store_true")
    ap.add_argument("--out", required=True)
    args = ap.parse_args()

    rng = random.Random(args.seed)
    all_mods = load_all_atm10_mods()
    all_quests = load_all_ftb_quests()

    # Deterministic train/test split on quests and mods so held-out eval tests genuine generalization!
    rng_split = random.Random(1337)
    q_idx = list(range(len(all_quests)))
    rng_split.shuffle(q_idx)
    cut_q = max(1, int(len(q_idx) * 0.9))
    quests_pool = [all_quests[i] for i in (q_idx[cut_q:] if args.test else q_idx[:cut_q])]

    m_idx = list(range(len(all_mods)))
    rng_split.shuffle(m_idx)
    cut_m = max(1, int(len(m_idx) * 0.9))
    mods_pool = [all_mods[i] for i in (m_idx[cut_m:] if args.test else m_idx[:cut_m])]

    # Balanced 6-domain mix
    counts = {
        "planner": int(args.n * 0.30),
        "quest":   int(args.n * 0.22),
        "mods500": int(args.n * 0.18),
        "doctor":  int(args.n * 0.12),
        "pack":    int(args.n * 0.10),
    }
    counts["chat"] = args.n - sum(counts.values())

    rows = []
    for _ in range(counts["planner"]):
        rows.append(make_planner_example(rng, quests_pool, args.test))
    for _ in range(counts["quest"]):
        rows.append(make_quest_example(rng, quests_pool))
    for _ in range(counts["mods500"]):
        rows.append(make_mod_coverage_example(rng, mods_pool))
    for _ in range(counts["doctor"]):
        rows.append(make_doctor_example(rng))
    for _ in range(counts["pack"]):
        rows.append(make_beta_pack_example(rng))
    for _ in range(counts["chat"]):
        rows.append(make_chat_example(rng))

    rng.shuffle(rows)
    out_p = Path(args.out)
    out_p.parent.mkdir(parents=True, exist_ok=True)
    with out_p.open("w", encoding="utf-8") as f:
        for r in rows:
            f.write(json.dumps(r, ensure_ascii=True) + "\n")

    print(
        f"Generated {len(rows)} {'TEST' if args.test else 'TRAIN'} rows -> {out_p} "
        f"(mods_parsed={len(all_mods)}, quests_parsed={len(all_quests)}, mix={counts})"
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
