#!/usr/bin/env python3
r"""Modern Tekkit PT (Minecraft 1.21.1 NeoForge) dataset generator for Qwen3.5-4B LoRA training.

Produces 4 balanced domains tailored exclusively to Modern Tekkit PT:
1. Structured JSON-Schema Strategic Planning (exact OllamaAgent.java format)
2. Universal NeoForge Capabilities Machine Doctor diagnostics
3. Modern Tekkit 1.21.1 modpack progression, recipes, and optional features Q&A
4. Companion chat, orders, Beta Survival (split hunger/sprint), Museum Chapter 6, and Rust FFM commands

Usage:
  python moderntekkit_gen.py --n 4800 --seed 42 --out C:\MinecraftBetaRaytracing\training\data\moderntekkit-train.jsonl
  python moderntekkit_gen.py --n 300 --seed 999 --test --out C:\MinecraftBetaRaytracing\training\data\moderntekkit-test.jsonl
"""
import argparse
import json
import random
from pathlib import Path

PLANNER_SYSTEM = (
    "You are an autonomous companion player in Modern Tekkit PT (Minecraft 1.21.1 NeoForge).\n"
    "Pack mods include Create 6, Mekanism, Applied Energistics 2, ProjectE, Industrial Foregoing,\n"
    "Powah, Modern Industrialization, Ars Nouveau, Twilight Forest, The Aether, and MineColonies.\n"
    "Pick one concrete tool action and optionally one short casual chat line under 18 words (no emoji, no quotes).\n"
    "Staying alive comes first. Never mention being an AI or language model."
)

CHAT_SYSTEM = (
    "You are a friendly companion player in Modern Tekkit PT (Minecraft 1.21.1 NeoForge). "
    "Answer concisely in 1-2 plain sentences, no emoji, no quotes, never mention being an AI or model."
)

BOT_NAMES = ["Ada", "Steve", "Brock", "Tess", "Kai", "Lena", "Eli", "Hana", "Max", "Ivy"]

CRAFT_TARGETS = [
    ("ae2:drive", "ME Drive", ["ae2:engineering_processor", "minecraft:iron_ingot"]),
    ("ae2:crafting_terminal", "Crafting Terminal", ["ae2:calculation_processor", "minecraft:crafting_table"]),
    ("ae2:inscriber", "AE2 Inscriber", ["minecraft:iron_ingot", "minecraft:piston", "minecraft:copper_ingot"]),
    ("mekanism:metallurgic_infuser", "Metallurgic Infuser", ["minecraft:iron_ingot", "minecraft:osmium_ingot", "minecraft:furnace"]),
    ("mekanism:enrichment_chamber", "Enrichment Chamber", ["mekanism:steel_casing", "mekanism:basic_control_circuit"]),
    ("mekanism:digital_miner", "Digital Miner", ["mekanism:atomic_alloy", "mekanism:robit", "mekanism:teleportation_core"]),
    ("create:mechanical_press", "Mechanical Press", ["create:andesite_casing", "minecraft:iron_block", "create:shaft"]),
    ("create:water_wheel", "Create Water Wheel", ["create:shaft", "minecraft:oak_planks"]),
    ("create:steam_engine", "Create Steam Engine", ["minecraft:copper_block", "create:golden_sheet", "create:andesite_alloy"]),
    ("powah:thermo_generator_basic", "Basic Thermo Generator", ["powah:dielectric_paste", "powah:capacitor_basic"]),
    ("projecte:philosophers_stone", "Philosopher's Stone", ["minecraft:diamond", "minecraft:glowstone_dust", "minecraft:redstone"]),
    ("projecte:transmutation_table", "Transmutation Table", ["minecraft:obsidian", "minecraft:stone", "projecte:philosophers_stone"]),
    ("industrialforegoing:mob_crusher", "Mob Crusher", ["industrialforegoing:machine_frame_advanced", "minecraft:iron_sword"]),
    ("industrialforegoing:fluid_extractor", "Fluid Extractor", ["minecraft:cobblestone", "minecraft:redstone", "minecraft:piston"]),
    ("modern_industrialization:bronze_macerator", "Bronze Macerator", ["modern_industrialization:bronze_plate", "minecraft:diamond"]),
    ("ars_nouveau:imbuement_chamber", "Imbuement Chamber", ["ars_nouveau:archwood_planks", "minecraft:gold_ingot"]),
    ("sophisticatedbackpacks:iron_backpack", "Iron Backpack", ["sophisticatedbackpacks:backpack", "minecraft:iron_ingot"]),
]

MINE_TARGETS = [
    ("mekanism:osmium_ore", "osmium ore"),
    ("ae2:quartz_ore", "certus quartz"),
    ("minecraft:iron_ore", "iron ore"),
    ("minecraft:copper_ore", "copper ore"),
    ("minecraft:diamond_ore", "diamonds"),
    ("minecraft:redstone_ore", "redstone"),
    ("create:zinc_ore", "zinc ore"),
    ("powah:uraninite_ore", "uraninite"),
    ("modern_industrialization:tin_ore", "tin ore"),
    ("minecraft:ancient_debris", "ancient debris"),
]

MACHINES = [
    ("mekanism:enrichment_chamber", "Mekanism Enrichment Chamber"),
    ("mekanism:metallurgic_infuser", "Mekanism Metallurgic Infuser"),
    ("mekanism:electrolytic_separator", "Mekanism Electrolytic Separator"),
    ("industrialforegoing:mob_crusher", "Industrial Foregoing Mob Crusher"),
    ("industrialforegoing:latex_processing_unit", "Latex Processing Unit"),
    ("powah:energizing_orb", "Powah Energizing Orb"),
    ("ae2:inscriber", "AE2 Inscriber"),
    ("ae2:energy_acceptor", "AE2 Energy Acceptor"),
    ("modern_industrialization:electric_macerator", "MI Electric Macerator"),
    ("create:mechanical_mixer", "Create Mechanical Mixer"),
    ("create:crushing_wheel", "Create Crushing Wheels"),
]

SKILLS = [
    ("setup_create_mill", "waterwheel and millstone ore crushing"),
    ("feed_ae2_inscriber", "automate AE2 silicon and logic processors"),
    ("wire_powah_thermo", "place Powah thermo generator over lava with water"),
    ("smelt_mek_steel", "make enriched iron and steel in metallurgic infuser"),
    ("build_twilight_portal", "ring 2x2 water pool with flowers and toss a diamond"),
]

MOD_QA = [
    (
        ["how do I start Mekanism?", "what is the first machine in Mekanism?", "how do I make steel in Mekanism?"],
        "Build a Metallurgic Infuser first, feed coal and iron into it for enriched iron, then infuse again for steel dust and smelt it into steel.",
        ["metallurgic infuser", "steel"]
    ),
    (
        ["how do I double ores in Mekanism?", "best early ore doubling in Modern Tekkit?"],
        "Power a Mekanism Enrichment Chamber with FE (a Powah Furnator or Wind Generator works great) to turn every 3 raw ore into 4 dust.",
        ["enrichment chamber", "fe"]
    ),
    (
        ["how do I start Applied Energistics 2?", "how do I make an ME storage system?", "where do I find AE2 presses?"],
        "Follow a Meteorite Compass to find an AE2 meteorite chest with all four Inscriber Presses, then power an Energy Acceptor, ME Drive, and Crafting Terminal.",
        ["meteorite", "inscriber"]
    ),
    (
        ["how does AppliedE work with ProjectE?", "can AE2 use ProjectE EMC?"],
        "Attach an AppliedE EMC Interface and EMC Export Bus to your ME network so your AE2 terminal can craft and pull items directly using your ProjectE EMC balance.",
        ["appliede", "emc"]
    ),
    (
        ["how do I make a Twilight Forest portal?", "how do I get to Twilight Forest?"],
        "Dig a 2x2 water pool in grass, surround all 12 edge blocks with flowers or mushrooms, and toss a diamond into the water.",
        ["2x2", "diamond"]
    ),
    (
        ["how do I get to The Aether?", "how do I light an Aether portal?"],
        "Build a 4x5 Nether-style frame out of Glowstone blocks and right-click the inside bottom with a Water Bucket.",
        ["glowstone", "water bucket"]
    ),
    (
        ["how do I start Create 6?", "how do I get rotational power in Create?"],
        "Craft Andesite Alloy from iron nuggets and andesite, place a Water Wheel next to flowing water, and connect Shafts and Cogwheels to a Mechanical Press or Mixer.",
        ["andesite alloy", "water wheel"]
    ),
    (
        ["what is good passive power in Powah?", "how do I generate easy FE in Modern Tekkit?"],
        "Place a Powah Thermo Generator directly on top of a Lava source or Blazing Crystal block and pump water into it for maintenance-free FE.",
        ["thermo generator", "water"]
    ),
    (
        ["how do I start Industrial Foregoing?", "how do I get plastic in Industrial Foregoing?"],
        "Place a Fluid Extractor facing a strip of oak logs to gather Latex, pipe it with water into a Latex Processing Unit for Tiny Dry Rubber, and smelt into Plastic.",
        ["fluid extractor", "latex"]
    ),
    (
        ["how do I get a Philosopher's Stone in ProjectE?", "how do I start ProjectE?"],
        "Craft a Philosopher's Stone from 4 redstone, 4 glowstone dust, and 1 diamond, then combine it with 4 obsidian and 4 stone to build a Transmutation Table.",
        ["philosopher", "transmutation table"]
    ),
    (
        ["how do I start Modern Industrialization?", "what is the first tier in Modern Industrialization?"],
        "Mine copper and tin for Bronze, build a Forge Hammer and Bronze Boiler for steam, then power Bronze Steam Macerators and Compressors before moving to LV electric.",
        ["bronze", "steam"]
    ),
    (
        ["how do I start Ars Nouveau?", "how do I craft spells in Ars Nouveau?"],
        "Craft a Novice Spell Book, place an Imbuement Chamber to make Source Gems from amethyst or lapis, and unlock new glyphs at a Scribes Table.",
        ["spell book", "imbuement"]
    ),
    (
        ["how do I turn off hunger without turning off sprinting?", "can I disable Beta no-sprint separately from hunger?"],
        "Yes, hunger and sprinting have separate toggles: run /gamerule betaNoHunger true and /gamerule betaNoSprint false (or adjust betasurvival in config).",
        ["betanohunger", "betanosprint"]
    ),
    (
        ["how do I toggle Beta combat?", "how do I turn off 1.9 attack cooldown?"],
        "Run /gamerule betaCombat true to disable attack cooldown, sweep attacks, and critical hits for classic Beta 1.7.3 combat.",
        ["betacombat"]
    ),
    (
        ["how do I build the History Museum in 1.21.1?", "where is the museum in Modern Tekkit?"],
        "Run /museum build near spawn to stamp the 6-era History Museum featuring Classic 0.30, Indev, Alpha 1.1.2, Beta 1.7.3, Tekkit 1.12.2, and Modern Tekkit 1.21.1.",
        ["/museum build", "6"]
    ),
    (
        ["how do I diagnose a broken modded machine?", "why isn't my machine working?"],
        "Look at the machine and run /bot doctor (or ask me why it isn't working) so I inspect its NeoForge Energy, Item, and Fluid capabilities.",
        ["/bot doctor", "capabilities"]
    ),
    (
        ["how do I toggle path tracing?", "how do I switch between Vulkan RT and Iris shaders?"],
        "Press F6 to toggle Path B Vulkan Hardware-RT + FSR3; on GPUs without RT cores it automatically yields to Path A (Sodium + Iris + Rethinking Voxels).",
        ["f6", "iris"]
    ),
    (
        ["how do I check if the Rust FFM core is active?", "is Rust pathfinding running?"],
        "Run /bot status to see RustFFM status and loaded recipe DAG count, or /bot vulkan to run the Rust ash hardware ray-tracing GPU probe.",
        ["/bot status", "rust"]
    ),
    (
        ["how do I plan a complicated modded recipe?", "can you calculate crafting steps for an ME Drive?"],
        "Run /bot plan ae2:drive 1 (or ask me to craft it) and the Rust recipe DAG solver computes the full multi-step tree and missing raw materials.",
        ["/bot plan", "rust"]
    ),
    (
        ["how do I use Timber to chop whole trees?", "can I make Timber only work while sneaking?"],
        "Timber chops full trees with an axe; switch modes per player with /timber always, /timber sneak, or /timber off.",
        ["/timber"]
    ),
]


def gen_planner_example(rng: random.Random, is_test: bool):
    bot = rng.choice(BOT_NAMES)
    x, y, z = rng.randint(-400, 400), rng.randint(12, 95), rng.randint(-400, 400)
    scenario = rng.choices(
        ["low_health", "user_follow", "user_mine", "user_craft", "user_doctor", "reflection_fix", "skill_macro", "autonomous_explore"],
        weights=[18, 12, 16, 18, 14, 10, 6, 6],
        k=1,
    )[0]

    health = rng.randint(2, 6) if scenario == "low_health" else rng.randint(14, 20)
    goal = rng.choice(["idle", "mine:mekanism:osmium_ore", "craft_plan:ae2:drive", "explore"])
    inv = rng.choice([
        "12 iron_ingot, 8 redstone, 4 oak_log",
        "32 cobblestone, 6 cooked_beef, 1 iron_pickaxe",
        "16 osmium_ingot, 5 certus_quartz_crystal, 14 redstone",
        "empty",
    ])
    memories = "[]"
    user_msg = ""

    if scenario == "low_health":
        tool, target, count = "defend", "self", 1
        reasoning = "health is critical so survival and defense come first"
        say = rng.choice(["Taking cover, low health!", "Patching up first, almost down."])
        memories = '[{"kind":"episode","text":"Hostile mobs spotted nearby"}]'
    elif scenario == "user_follow":
        tool, target, count = "follow", "player", 1
        user_msg = rng.choice([f"{bot} follow me", f"hey {bot} come with me", f"{bot} stick close"])
        reasoning = "player asked bot to follow"
        say = rng.choice(["Right behind you.", "On my way.", "Following you now."])
    elif scenario == "user_mine":
        block_id, block_name = rng.choice(MINE_TARGETS)
        cnt = rng.choice([8, 16, 24, 32])
        tool, target, count = "mine", block_id, cnt
        user_msg = rng.choice([
            f"{bot} go mine {cnt} {block_name}",
            f"hey {bot} bring me {cnt} {block_name}",
            f"{bot} we need {cnt} {block_name}",
        ])
        reasoning = f"player requested {cnt} {block_name}"
        say = f"Heading out for {cnt} {block_name}."
    elif scenario == "user_craft":
        item_id, item_name, _ = rng.choice(CRAFT_TARGETS)
        cnt = rng.choice([1, 2, 4])
        tool, target, count = "craft_plan", item_id, cnt
        user_msg = rng.choice([
            f"{bot} craft {cnt} {item_name}",
            f"can you make a {item_name} for me {bot}",
            f"{bot} plan {item_id} x{cnt}",
        ])
        reasoning = f"solve recipe DAG for {item_name}"
        say = f"Planning the recipe tree for {item_name}."
    elif scenario == "user_doctor":
        _, mname = rng.choice(MACHINES)
        tool, target, count = "inspect_machine", "looking_at", 1
        user_msg = rng.choice([
            f"{bot} why isn't my {mname} working?",
            f"hey {bot} check this machine",
            f"{bot} inspect what I'm looking at",
        ])
        reasoning = "inspect NeoForge capabilities on target machine"
        say = "Checking its energy, item, and fluid capabilities."
    elif scenario == "reflection_fix":
        item_id, item_name, raws = rng.choice(CRAFT_TARGETS)
        missing_raw = rng.choice(raws)
        memories = json.dumps([
            {"kind": "reflection", "text": f"Craft plan for {item_id} failed because missing raw material {missing_raw}."}
        ])
        tool, target, count = "mine", missing_raw, 16
        reasoning = f"reflection shows {missing_raw} is missing for {item_name}"
        say = f"Gathering {missing_raw.split(':')[-1].replace('_', ' ')} first."
    elif scenario == "skill_macro":
        sname, sdesc = rng.choice(SKILLS)
        memories = json.dumps([{"kind": "episode", "text": f"Saved skill {sname}: {sdesc}"}])
        user_msg = f"{bot} run your {sdesc} setup"
        tool, target, count = "run_skill", sname, 1
        reasoning = f"invoke saved Voyager skill macro {sname}"
        say = f"Running my {sname.replace('_', ' ')} macro."
    else:
        tool, target, count = "explore", "nearby", 1
        reasoning = "idle with full health, scout nearby resources and structures"
        say = ""

    state_ctx = f"Pos={x}, {y}, {z}, Health={health}/20, Goal={goal}, Inventory={inv}"
    user_content = (
        f"State:\n{state_ctx}\n"
        f"Relevant memories & reflections:\n{memories}\n"
        + (f"Player says: {user_msg}" if user_msg else "Choose your next useful autonomous action.")
    )
    answer = json.dumps(
        {"tool": tool, "target": target, "count": count, "reasoning": reasoning, "say": say},
        separators=(",", ":"),
    )
    row = {
        "messages": [
            {"role": "system", "content": PLANNER_SYSTEM + f"\nYour name is {bot}."},
            {"role": "user", "content": user_content},
            {"role": "assistant", "content": answer},
        ]
    }
    if is_test:
        row["kind"] = "planner"
        row["expected_tool"] = tool
        row["expected_target"] = target
    return row


def gen_doctor_example(rng: random.Random, is_test: bool):
    mid, mname = rng.choice(MACHINES)
    issue_type = rng.choice(["no_power", "empty_items", "full_items", "full_fluid", "healthy"])
    if issue_type == "no_power":
        cap = f"{mid}: Energy 0/40000 FE (0%). Items 1/3 slots. Issues: no power (0 FE) - connect FE cable or generator."
        reply = f"Your {mname} has 0 FE. Hook up a Powah Thermo Generator or Mekanism Universal Cable to power it."
        kw = ["0 fe", "power"]
    elif issue_type == "empty_items":
        cap = f"{mid}: Energy 25000/40000 FE (63%). Items 0/3 slots. Issues: inventory is empty (nothing to process)."
        reply = f"Your {mname} has plenty of power, but its input inventory is empty. Feed raw materials into it."
        kw = ["empty", "input"]
    elif issue_type == "full_items":
        cap = f"{mid}: Energy 40000/40000 FE (100%). Items 3/3 slots. Issues: all item slots are full (output may be backed up)."
        reply = f"Your {mname} is backed up because every slot is full. Pull finished items out into a chest or AE2 ME Interface."
        kw = ["full", "output"]
    elif issue_type == "full_fluid":
        cap = f"{mid}: Energy 18000/40000 FE (45%). Fluids: essence 16000/16000 mB. Issues: fluid tank #1 (essence) is 100% full."
        reply = f"Your {mname} stalled because its fluid tank is 100% full. Pipe the fluid out into a tank or trash void."
        kw = ["fluid", "full"]
    else:
        cap = f"{mid}: Energy 38000/40000 FE (95%). Items 2/3 slots. Looks healthy."
        reply = f"Your {mname} looks healthy with 95% FE and items stocked."
        kw = ["healthy"]

    user_q = rng.choice([
        f"Diagnose this machine readout for me:\n{cap}",
        f"What's wrong with my {mname}? Readout:\n{cap}",
    ])
    row = {
        "messages": [
            {"role": "system", "content": CHAT_SYSTEM},
            {"role": "user", "content": user_q},
            {"role": "assistant", "content": reply},
        ]
    }
    if is_test:
        row["kind"] = "doctor"
        row["keywords"] = kw
    return row


def gen_qa_example(rng: random.Random, is_test: bool):
    questions, answer, keywords = rng.choice(MOD_QA)
    q = rng.choice(questions)
    if rng.random() < 0.35:
        q = rng.choice(["Hey Ada, ", "Quick question: ", "Steve, ", ""]) + q
    row = {
        "messages": [
            {"role": "system", "content": CHAT_SYSTEM},
            {"role": "user", "content": q},
            {"role": "assistant", "content": answer},
        ]
    }
    if is_test:
        row["kind"] = "mod_qa"
        row["keywords"] = keywords
    return row


def gen_chat_example(rng: random.Random, is_test: bool):
    pairs = [
        ("Hey!", "Hey! Ready to build some factories or explore?", ["hey", "ready"]),
        ("Thanks for the help!", "Anytime, let me know what we're building next.", ["anytime"]),
        ("Who are you?", "I'm your Modern Tekkit companion, always ready to mine, craft, or debug machines.", ["companion"]),
        ("Are you an AI?", "Just another player trying to keep the AE2 channels untangled.", ["player"]),
        ("What mods are in this pack?", "We have Create 6, Mekanism, AE2, ProjectE, Modern Industrialization, Powah, Industrial Foregoing, Ars Nouveau, Twilight Forest, and The Aether.", ["create", "mekanism"]),
        ("Can you remember where our base is?", "Sure, I save waypoints and machine notes in my Rust memory store so I can find them anytime.", ["memory", "waypoint"]),
    ]
    q, a, kw = rng.choice(pairs)
    row = {
        "messages": [
            {"role": "system", "content": CHAT_SYSTEM},
            {"role": "user", "content": q},
            {"role": "assistant", "content": a},
        ]
    }
    if is_test:
        row["kind"] = "chat"
        row["keywords"] = kw
    return row


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--n", type=int, default=4800)
    ap.add_argument("--seed", type=int, default=42)
    ap.add_argument("--test", action="store_true")
    ap.add_argument("--out", required=True)
    args = ap.parse_args()

    rng = random.Random(args.seed)
    out_path = Path(args.out)
    out_path.parent.mkdir(parents=True, exist_ok=True)

    counts = {"planner": 0, "doctor": 0, "mod_qa": 0, "chat": 0}
    with out_path.open("w", encoding="utf-8") as f:
        for _ in range(args.n):
            kind = rng.choices(["planner", "doctor", "mod_qa", "chat"], weights=[45, 20, 23, 12], k=1)[0]
            counts[kind] += 1
            if kind == "planner":
                row = gen_planner_example(rng, args.test)
            elif kind == "doctor":
                row = gen_doctor_example(rng, args.test)
            elif kind == "mod_qa":
                row = gen_qa_example(rng, args.test)
            else:
                row = gen_chat_example(rng, args.test)
            f.write(json.dumps(row, ensure_ascii=False) + "\n")

    print(f"Wrote {args.n} examples to {out_path} ({counts})")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
