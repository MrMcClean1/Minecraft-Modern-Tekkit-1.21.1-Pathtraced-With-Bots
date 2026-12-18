#!/usr/bin/env python3
"""
Builds authentic Alpha 1.1.2_01 and Beta 1.6.6 (Beta textures + classic pre-1.7 Cobblestone,
Mossy Cobblestone, and Bricks) texture/resource packs for EVERY modpack generation from
Beta 1.7.3 onward, fully compatible with Path Tracing (BetaPT, TekkitSMP-PT, ModernTekkit-PT):

  1. Beta 1.7.3         (texturepacks/*.zip: terrain.png + gui/items.png + misc/grasscolor.png + foliagecolor.png)
  2. Tekkit SMP 1.12.2  (resourcepacks/*.zip: pack_format 3, blocks/ + items/ + colormap/ + mobs + GUI)
  3. Modern Tekkit 1.21.1 (resourcepacks/*.zip: pack_format 34, block/ + item/ + colormap/ + entity + environment)

Reads directly from the user's local Mojang client jars in MultiMC (zero copyrighted assets in git).
"""
import argparse
import io
import json
import pathlib
import zipfile
from PIL import Image

# Default Mojang jar locations (overridable via CLI flags)
DEFAULT_MULTIMC = pathlib.Path.home() / "Desktop" / "MultiMC"
DEFAULT_ALPHA_JAR = DEFAULT_MULTIMC / "libraries/com/mojang/minecraft/a1.1.2_01/minecraft-a1.1.2_01-client.jar"
DEFAULT_BETA_JAR = DEFAULT_MULTIMC / "libraries/com/mojang/minecraft/b1.7.3/minecraft-b1.7.3-client.jar"
DEFAULT_MC112_JAR = DEFAULT_MULTIMC / "libraries/com/mojang/minecraft/1.12.2/minecraft-1.12.2-client.jar"
DEFAULT_MC121_JAR = (
    pathlib.Path(__file__).resolve().parent.parent
    / "pathtracer/build/moddev/artifacts/neoforge-21.1.268-client-extra-aka-minecraft-resources.jar"
)

# Alpha 1.1.2_01 terrain.png tile index (row * 16 + col) -> (1.12.2 name, 1.21.1 name)
ALPHA_BLOCKS = [
    (1, "stone", "stone"),
    (1, "furnace_top", "furnace_top"),
    (2, "dirt", "dirt"),
    (3, "grass_side", "grass_block_side"),
    (4, "planks_oak", "oak_planks"),
    (5, "stone_slab_side", "smooth_stone_slab_side"),
    (6, "stone_slab_top", "smooth_stone"),
    (7, "brick", "bricks"),
    (8, "tnt_side", "tnt_side"),
    (9, "tnt_top", "tnt_top"),
    (10, "tnt_bottom", "tnt_bottom"),
    (12, "flower_rose", "poppy"),
    (13, "flower_dandelion", "dandelion"),
    (15, "sapling_oak", "oak_sapling"),
    (16, "cobblestone", "cobblestone"),
    (17, "bedrock", "bedrock"),
    (18, "sand", "sand"),
    (19, "gravel", "gravel"),
    (20, "log_oak", "oak_log"),
    (21, "log_oak_top", "oak_log_top"),
    (22, "iron_block", "iron_block"),
    (23, "gold_block", "gold_block"),
    (24, "diamond_block", "diamond_block"),
    (28, "mushroom_red", "red_mushroom"),
    (29, "mushroom_brown", "brown_mushroom"),
    (32, "gold_ore", "gold_ore"),
    (33, "iron_ore", "iron_ore"),
    (34, "coal_ore", "coal_ore"),
    (35, "bookshelf", "bookshelf"),
    (36, "cobblestone_mossy", "mossy_cobblestone"),
    (37, "obsidian", "obsidian"),
    (43, "crafting_table_top", "crafting_table_top"),
    (44, "furnace_front_off", "furnace_front"),
    (45, "furnace_side", "furnace_side"),
    (48, "sponge", "sponge"),
    (49, "glass", "glass"),
    (50, "diamond_ore", "diamond_ore"),
    (51, "redstone_ore", "redstone_ore"),
    (59, "crafting_table_side", "crafting_table_side"),
    (60, "crafting_table_front", "crafting_table_front"),
    (61, "furnace_front_on", "furnace_front_on"),
    (64, "wool_colored_white", "white_wool"),
    (65, "mob_spawner", "spawner"),
    (66, "snow", "snow"),
    (67, "ice", "ice"),
    (68, "grass_side_snowed", "grass_block_snow"),
    (69, "cactus_top", "cactus_top"),
    (70, "cactus_side", "cactus_side"),
    (71, "cactus_bottom", "cactus_bottom"),
    (72, "clay", "clay"),
    (74, "jukebox_side", "jukebox_side"),
    (75, "jukebox_top", "jukebox_top"),
    (80, "torch_on", "torch"),
    (81, "door_wood_upper", "oak_door_top"),
    (82, "door_iron_upper", "iron_door_top"),
    (83, "ladder", "ladder"),
    (86, "farmland_wet", "farmland_moist"),
    (87, "farmland_dry", "farmland"),
    (96, "lever", "lever"),
    (97, "door_wood_lower", "oak_door_bottom"),
    (98, "door_iron_lower", "iron_door_bottom"),
    (99, "redstone_torch_on", "redstone_torch"),
    (112, "rail_normal_turned", "rail_corner"),
    (115, "redstone_torch_off", "redstone_torch_off"),
    (128, "rail_normal", "rail"),
]

# Extra blocks added between Alpha 1.1.2_01 and Beta 1.6.6 / 1.7.3 (present in b1.7.3/terrain.png)
BETA_EXTRA_BLOCKS = [
    (11, "web", "cobweb"),
    (38, "grass_side_overlay", "grass_block_side_overlay"),
    (39, "tallgrass", "short_grass"),
    (46, "dispenser_front_horizontal", "dispenser_front"),
    (56, "fern", "fern"),
    (62, "furnace_top", "furnace_top"),
    (63, "sapling_spruce", "spruce_sapling"),
    (79, "sapling_birch", "birch_sapling"),
    (84, "trapdoor", "oak_trapdoor"),
    (102, "pumpkin_top", "pumpkin_top"),
    (103, "netherrack", "netherrack"),
    (104, "soul_sand", "soul_sand"),
    (105, "glowstone", "glowstone"),
    (106, "piston_top_sticky", "piston_top_sticky"),
    (107, "piston_top_normal", "piston_top"),
    (108, "piston_side", "piston_side"),
    (109, "piston_bottom", "piston_bottom"),
    (110, "piston_inner", "piston_inner"),
    (113, "wool_colored_black", "black_wool"),
    (114, "wool_colored_gray", "gray_wool"),
    (116, "log_spruce", "spruce_log"),
    (117, "log_birch", "birch_log"),
    (118, "pumpkin_side", "pumpkin_side"),
    (119, "pumpkin_face_off", "carved_pumpkin"),
    (120, "pumpkin_face_on", "jack_o_lantern"),
    (121, "cake_top", "cake_top"),
    (122, "cake_side", "cake_side"),
    (123, "cake_inner", "cake_inner"),
    (124, "cake_bottom", "cake_bottom"),
    (129, "wool_colored_red", "red_wool"),
    (130, "wool_colored_pink", "pink_wool"),
    (131, "repeater_off", "repeater"),
    (132, "leaves_spruce", "spruce_leaves"),
    (134, "bed_feet_top", "red_bed"),
    (144, "lapis_block", "lapis_block"),
    (145, "wool_colored_green", "green_wool"),
    (146, "wool_colored_lime", "lime_wool"),
    (147, "repeater_on", "repeater_on"),
    (160, "lapis_ore", "lapis_ore"),
    (161, "wool_colored_brown", "brown_wool"),
    (162, "wool_colored_yellow", "yellow_wool"),
    (163, "rail_golden", "powered_rail"),
    (176, "sandstone_top", "sandstone_top"),
    (177, "wool_colored_blue", "blue_wool"),
    (178, "wool_colored_light_blue", "light_blue_wool"),
    (179, "rail_golden_powered", "powered_rail_on"),
    (192, "sandstone_normal", "sandstone"),
    (193, "wool_colored_purple", "purple_wool"),
    (194, "wool_colored_magenta", "magenta_wool"),
    (195, "rail_detector", "detector_rail"),
    (208, "sandstone_bottom", "sandstone_bottom"),
    (209, "wool_colored_cyan", "cyan_wool"),
    (210, "wool_colored_orange", "orange_wool"),
    (225, "wool_colored_silver", "light_gray_wool"),
]

# Classic gui/items.png tile -> (1.12.2 name, 1.21.1 name)
CLASSIC_ITEMS = [
    (1, "chainmail_helmet", "chainmail_helmet"),
    (2, "iron_helmet", "iron_helmet"),
    (3, "diamond_helmet", "diamond_helmet"),
    (4, "gold_helmet", "golden_helmet"),
    (5, "flint_and_steel", "flint_and_steel"),
    (6, "flint", "flint"),
    (7, "coal", "coal"),
    (8, "string", "string"),
    (9, "seeds_wheat", "wheat_seeds"),
    (10, "apple", "apple"),
    (11, "apple_golden", "golden_apple"),
    (12, "egg", "egg"),
    (14, "snowball", "snowball"),
    (17, "chainmail_chestplate", "chainmail_chestplate"),
    (18, "iron_chestplate", "iron_chestplate"),
    (19, "diamond_chestplate", "diamond_chestplate"),
    (20, "gold_chestplate", "golden_chestplate"),
    (21, "bow_standby", "bow"),
    (22, "brick", "brick"),
    (23, "iron_ingot", "iron_ingot"),
    (24, "feather", "feather"),
    (25, "wheat", "wheat"),
    (26, "painting", "painting"),
    (27, "reeds", "sugar_cane"),
    (30, "slimeball", "slime_ball"),
    (33, "chainmail_leggings", "chainmail_leggings"),
    (34, "iron_leggings", "iron_leggings"),
    (35, "diamond_leggings", "diamond_leggings"),
    (36, "gold_leggings", "golden_leggings"),
    (37, "arrow", "arrow"),
    (39, "gold_ingot", "gold_ingot"),
    (40, "gunpowder", "gunpowder"),
    (41, "bread", "bread"),
    (42, "sign", "oak_sign"),
    (43, "door_wood", "oak_door"),
    (44, "door_iron", "iron_door"),
    (49, "chainmail_boots", "chainmail_boots"),
    (50, "iron_boots", "iron_boots"),
    (51, "diamond_boots", "diamond_boots"),
    (52, "gold_boots", "golden_boots"),
    (53, "stick", "stick"),
    (55, "diamond", "diamond"),
    (56, "redstone_dust", "redstone"),
    (57, "clay_ball", "clay_ball"),
    (58, "paper", "paper"),
    (59, "book_normal", "book"),
    (64, "wood_sword", "wooden_sword"),
    (65, "stone_sword", "stone_sword"),
    (66, "iron_sword", "iron_sword"),
    (67, "diamond_sword", "diamond_sword"),
    (68, "gold_sword", "golden_sword"),
    (69, "fishing_rod_uncast", "fishing_rod"),
    (71, "bowl", "bowl"),
    (72, "mushroom_stew", "mushroom_stew"),
    (74, "bucket_empty", "bucket"),
    (75, "bucket_water", "water_bucket"),
    (76, "bucket_lava", "lava_bucket"),
    (77, "bucket_milk", "milk_bucket"),
    (80, "wood_shovel", "wooden_shovel"),
    (81, "stone_shovel", "stone_shovel"),
    (82, "iron_shovel", "iron_shovel"),
    (83, "diamond_shovel", "diamond_shovel"),
    (84, "gold_shovel", "golden_shovel"),
    (87, "porkchop_raw", "porkchop"),
    (88, "porkchop_cooked", "cooked_porkchop"),
    (96, "wood_pickaxe", "wooden_pickaxe"),
    (97, "stone_pickaxe", "stone_pickaxe"),
    (98, "iron_pickaxe", "iron_pickaxe"),
    (99, "diamond_pickaxe", "diamond_pickaxe"),
    (100, "gold_pickaxe", "golden_pickaxe"),
    (103, "leather", "leather"),
    (104, "saddle", "saddle"),
    (112, "wood_axe", "wooden_axe"),
    (113, "stone_axe", "stone_axe"),
    (114, "iron_axe", "iron_axe"),
    (115, "diamond_axe", "diamond_axe"),
    (116, "gold_axe", "golden_axe"),
    (128, "wood_hoe", "wooden_hoe"),
    (129, "stone_hoe", "stone_hoe"),
    (130, "iron_hoe", "iron_hoe"),
    (131, "diamond_hoe", "diamond_hoe"),
    (132, "gold_hoe", "golden_hoe"),
    (135, "minecart_normal", "minecart"),
    (136, "oak_boat", "oak_boat"),
    (151, "minecart_chest", "chest_minecart"),
    (167, "minecart_furnace", "furnace_minecart"),
    (240, "record_13", "music_disc_13"),
    (241, "record_cat", "music_disc_cat"),
]

# Authentic Alpha 1.1.2_01 tiles that actually existed in terrain.png (never copy empty pink placeholders!)
ALPHA_VALID_TERRAIN_TILES = {
    0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 15,
    16, 17, 18, 19, 20, 21, 22, 23, 24, 25, 26, 27, 28, 29,
    32, 33, 34, 35, 36, 37, 41, 42, 43, 44, 45,
    48, 49, 50, 51, 52, 53, 57, 58, 59, 60, 61,
    64, 65, 66, 67, 68, 69, 70, 71, 72, 73, 74, 75,
    80, 81, 82, 83, 86, 87, 88, 89, 90, 91, 92, 93, 94, 95,
    96, 97, 98, 99, 112, 115, 128,
    240, 241, 242, 243, 244, 245, 246, 247, 248, 249,
}

# Pre-Beta-1.7 changed blocks (Beta 1.6.6 = Beta 1.7.3 textures + classic old Cobblestone, Mossy Cobble, & Bricks!)
BETA_166_OLD_TILES = {16, 36, 7}

# Whole entity/environment textures shared across classic -> 1.12.2 / 1.21.1
WHOLE_FILES_112 = [
    ("mob/zombie.png", "entity/zombie/zombie.png"),
    ("mob/pig.png", "entity/pig/pig.png"),
    ("mob/cow.png", "entity/cow/cow.png"),
    ("mob/sheep.png", "entity/sheep/sheep.png"),
    ("mob/sheep_fur.png", "entity/sheep/sheep_fur.png"),
    ("mob/chicken.png", "entity/chicken.png"),
    ("mob/creeper.png", "entity/creeper/creeper.png"),
    ("mob/skeleton.png", "entity/skeleton/skeleton.png"),
    ("mob/slime.png", "entity/slime/slime.png"),
    ("mob/spider.png", "entity/spider/spider.png"),
    ("mob/spider_eyes.png", "entity/spider_eyes.png"),
    ("armor/iron_1.png", "models/armor/iron_layer_1.png"),
    ("armor/iron_2.png", "models/armor/iron_layer_2.png"),
    ("armor/gold_1.png", "models/armor/gold_layer_1.png"),
    ("armor/gold_2.png", "models/armor/gold_layer_2.png"),
    ("armor/diamond_1.png", "models/armor/diamond_layer_1.png"),
    ("armor/diamond_2.png", "models/armor/diamond_layer_2.png"),
    ("armor/chain_1.png", "models/armor/chainmail_layer_1.png"),
    ("armor/chain_2.png", "models/armor/chainmail_layer_2.png"),
    ("terrain/sun.png", "environment/sun.png"),
    ("clouds.png", "environment/clouds.png"),
    ("rain.png", "environment/rain.png"),
    ("snow.png", "environment/snow.png"),
]


def read_png(zf: zipfile.ZipFile, name: str) -> Image.Image:
    return Image.open(io.BytesIO(zf.read(name))).convert("RGBA")


def to_png_bytes(img: Image.Image) -> bytes:
    buf = io.BytesIO()
    img.save(buf, format="PNG")
    return buf.getvalue()


def get_tile(sheet: Image.Image, idx: int) -> Image.Image:
    tx = (idx % 16) * 16
    ty = (idx // 16) * 16
    return sheet.crop((tx, ty, tx + 16, ty + 16))


def paste_tile(sheet: Image.Image, idx: int, tile_img: Image.Image) -> None:
    tx = (idx % 16) * 16
    ty = (idx // 16) * 16
    sheet.paste(tile_img, (tx, ty))


def brightest_rgb(img: Image.Image) -> tuple[int, int, int]:
    r = g = b = 1
    px = img.load()
    for y in range(img.height):
        for x in range(img.width):
            pr, pg, pb, pa = px[x, y]
            if pa < 128:
                continue
            r = max(r, pr)
            g = max(g, pg)
            b = max(b, pb)
    return (r, g, b)


def untint(img: Image.Image, tint: tuple[int, int, int]) -> Image.Image:
    """Divides a pre-colored Alpha tile by `tint` so Minecraft's biome colormap multiply reproduces it bit-for-bit."""
    tr, tg, tb = max(1, tint[0]), max(1, tint[1]), max(1, tint[2])
    out = Image.new("RGBA", img.size)
    src = img.load()
    dst = out.load()
    for y in range(img.height):
        for x in range(img.width):
            r, g, b, a = src[x, y]
            dst[x, y] = (min(255, r * 255 // tr), min(255, g * 255 // tg), min(255, b * 255 // tb), a)
    return out


def flat_colormap(rgb: tuple[int, int, int]) -> Image.Image:
    return Image.new("RGBA", (256, 256), (rgb[0], rgb[1], rgb[2], 255))


def make_pack_icon(tile_img: Image.Image) -> Image.Image:
    return tile_img.resize((64, 64), Image.NEAREST)


def convert_destroy_stage_alpha(tile_img: Image.Image) -> Image.Image:
    """Converts Alpha's opaque gray-background multiplicative crack tiles into real alpha-cutout cracks for 1.12+/1.21+."""
    rgba = tile_img.convert("RGBA")
    src = rgba.load()
    # Detect whether this tile already uses real transparency (Beta 1.7.3) vs opaque neutral gray (Alpha 1.1.2_01)
    alphas = [src[x, y][3] for y in range(rgba.height) for x in range(rgba.width)]
    if min(alphas) < 64:
        # Already transparent (Beta): just zero out faint alpha <= 12 noise
        out = Image.new("RGBA", rgba.size, (0, 0, 0, 0))
        dst = out.load()
        for y in range(rgba.height):
            for x in range(rgba.width):
                r, g, b, a = src[x, y]
                dst[x, y] = (r, g, b, a) if a >= 16 else (0, 0, 0, 0)
        return out
    # Alpha 1.1.2_01: neutral ~128 gray is transparent; darker/lighter crack strokes become opaque alpha
    out = Image.new("RGBA", rgba.size, (0, 0, 0, 0))
    dst = out.load()
    for y in range(rgba.height):
        for x in range(rgba.width):
            r, g, b, _ = src[x, y]
            lum = (r + g + b) // 3
            diff = abs(lum - 128)
            if diff <= 14:
                dst[x, y] = (0, 0, 0, 0)
            else:
                a = min(255, int(diff * 3.4))
                c = max(0, min(255, lum))
                dst[x, y] = (c, c, c, a)
    return out


def upgrade_zombie_64x32_to_64x64(im: Image.Image) -> Image.Image:
    """Upgrades a classic 64x32 zombie skin to 1.8+/1.21.1 64x64 by populating left leg (16,48) & left arm (32,48)."""
    canvas = Image.new("RGBA", (64, 64), (0, 0, 0, 0))
    canvas.paste(im, (0, 0))

    def copy_limb(src_x: int, src_y: int, dst_x: int, dst_y: int) -> None:
        # Standard 4x12x4 humanoid limb UV layout: top(4,0), bot(8,0), right(0,4), front(4,4), left(8,4), back(12,4)
        for fx, fy, fw, fh in [(4, 0, 4, 4), (8, 0, 4, 4), (0, 4, 4, 12), (4, 4, 4, 12), (8, 4, 4, 12), (12, 4, 4, 12)]:
            face = im.crop((src_x + fx, src_y + fy, src_x + fx + fw, src_y + fy + fh)).transpose(Image.FLIP_LEFT_RIGHT)
            # Swap left/right side faces when mirroring limb
            tx = 8 if fx == 0 else (0 if fx == 8 else fx)
            canvas.paste(face, (dst_x + tx, dst_y + fy))

    copy_limb(0, 16, 16, 48)   # Right leg -> Left leg
    copy_limb(40, 16, 32, 48)  # Right arm -> Left arm
    return canvas


def build_classic_121_chests(sheet: Image.Image, target_jar: zipfile.ZipFile | None) -> dict[str, Image.Image]:
    """Synthesizes authentic 1.21.1 64x64 chest sheets (normal, normal_left, normal_right) from classic terrain.png tiles."""
    top16 = get_tile(sheet, 25).convert("RGBA")
    side16 = get_tile(sheet, 26).convert("RGBA")
    front16 = get_tile(sheet, 27).convert("RGBA")
    dbl_fl = get_tile(sheet, 41).convert("RGBA")
    dbl_fr = get_tile(sheet, 42).convert("RGBA")
    dbl_bl = get_tile(sheet, 57).convert("RGBA")
    dbl_br = get_tile(sheet, 58).convert("RGBA")

    def res(tile: Image.Image, w: int, h: int) -> Image.Image:
        return tile.resize((w, h), Image.NEAREST)

    def crop_lid(tile: Image.Image, w: int) -> Image.Image:
        # Minecraft 1.15-1.21.1 chest side UVs are vertically inverted (top of lid sits at y=18, bottom seam at y=14)
        return tile.crop((0, 0, 16, 5)).resize((w, 5), Image.NEAREST).transpose(Image.FLIP_TOP_BOTTOM)

    def crop_base(tile: Image.Image, w: int) -> Image.Image:
        # Base sides are also vertically inverted (seam sits at y=42, floor edge at y=33)
        return tile.crop((0, 6, 16, 16)).resize((w, 10), Image.NEAREST).transpose(Image.FLIP_TOP_BOTTOM)

    def load_van(name: str) -> Image.Image:
        p = f"assets/minecraft/textures/entity/chest/{name}"
        if target_jar is not None and p in target_jar.namelist():
            return read_png(target_jar, p)
        return Image.new("RGBA", (64, 64), (0, 0, 0, 0))

    # 1. Single chest (normal.png): front is at x=42, sides/back at x=0,14,28; latch preserved at (0..6, 0..5)
    single = load_van("normal.png").copy()
    single.paste(res(top16, 14, 14), (28, 0))   # lid top
    single.paste(res(top16, 14, 14), (14, 19))  # base bottom
    single.paste(crop_lid(side16, 14), (0, 14))
    single.paste(crop_lid(side16, 14), (14, 14))
    single.paste(crop_lid(side16, 14), (28, 14))
    single.paste(crop_lid(front16, 14), (42, 14))
    single.paste(crop_base(side16, 14), (0, 33))
    single.paste(crop_base(side16, 14), (14, 33))
    single.paste(crop_base(side16, 14), (28, 33))
    single.paste(crop_base(front16, 14), (42, 33))

    # 2. Double chest left half (normal_left.png): back at x=14, outer side at x=29, front at x=43
    left = load_van("normal_left.png").copy()
    left_top = top16.crop((0, 0, 15, 16)).resize((15, 14), Image.NEAREST)
    left.paste(left_top, (29, 0))
    left.paste(left_top, (14, 19))
    left.paste(crop_lid(dbl_bl, 15), (14, 14))
    left.paste(crop_lid(side16, 14), (29, 14))
    left.paste(crop_lid(dbl_fl, 15), (43, 14))
    left.paste(crop_base(dbl_bl, 15), (14, 33))
    left.paste(crop_base(side16, 14), (29, 33))
    left.paste(crop_base(dbl_fl, 15), (43, 33))

    # 3. Double chest right half (normal_right.png): outer side at x=0, back at x=14, front at x=43
    right = load_van("normal_right.png").copy()
    right_top = top16.crop((1, 0, 16, 16)).resize((15, 14), Image.NEAREST)
    right.paste(right_top, (29, 0))
    right.paste(right_top, (14, 19))
    right.paste(crop_lid(side16, 14), (0, 14))
    right.paste(crop_lid(dbl_br, 15), (14, 14))
    right.paste(crop_lid(dbl_fr, 15), (43, 14))
    right.paste(crop_base(side16, 14), (0, 33))
    right.paste(crop_base(dbl_br, 15), (14, 33))
    right.paste(crop_base(dbl_fr, 15), (43, 33))

    return {
        "assets/minecraft/textures/entity/chest/normal.png": single,
        "assets/minecraft/textures/entity/chest/normal_left.png": left,
        "assets/minecraft/textures/entity/chest/normal_right.png": right,
    }


def retint_gray_plant_for_alpha(gray_img: Image.Image, alpha_grass: tuple[int, int, int]) -> Image.Image:
    """Adjusts grayscale grass/fern blades so multiplying by Alpha's flat colormap yields authentic rich Alpha green."""
    # Alpha grass_top average RGB is (117, 176, 73) vs max (176, 223, 128); scaling grayscale grass blades
    # by (0.66, 0.92, 0.56) shifts pale mint tint into Alpha's exact vibrant neon green!
    out = Image.new("RGBA", gray_img.size, (0, 0, 0, 0))
    src = gray_img.convert("RGBA").load()
    dst = out.load()
    for y in range(gray_img.height):
        for x in range(gray_img.width):
            r, g, b, a = src[x, y]
            if a < 16:
                dst[x, y] = (0, 0, 0, 0)
            else:
                dst[x, y] = (min(255, int(r * 0.68)), min(255, int(g * 0.94)), min(255, int(b * 0.56)), a)
    return out


def build_beta_173_packs(alpha_zf: zipfile.ZipFile, beta_zf: zipfile.ZipFile, out_dir: pathlib.Path) -> list[pathlib.Path]:
    out_dir.mkdir(parents=True, exist_ok=True)
    at = read_png(alpha_zf, "terrain.png")
    bt = read_png(beta_zf, "terrain.png")
    ai = read_png(alpha_zf, "gui/items.png")
    bi = read_png(beta_zf, "gui/items.png")

    alpha_grass = brightest_rgb(get_tile(at, 0))
    alpha_leaves = brightest_rgb(get_tile(at, 52))

    # 1. Alpha 1.1.2_01 for Beta 1.7.3 (compatible with BetaPT Vulkan/OpenGL path tracer!)
    a_terrain = bt.copy()
    for idx in ALPHA_VALID_TERRAIN_TILES:
        paste_tile(a_terrain, idx, get_tile(at, idx))
    # Untint grass top (0), oak leaves fancy/fast (52, 53), reeds (73) & blank grass_side_overlay (38)
    # so Beta 1.7.3 + BetaPT multiply by flat Alpha grasscolor/foliagecolor and reproduce exact Alpha 1.1.2_01 colors!
    paste_tile(a_terrain, 0, untint(get_tile(at, 0), alpha_grass))
    paste_tile(a_terrain, 52, untint(get_tile(at, 52), alpha_leaves))
    paste_tile(a_terrain, 53, untint(get_tile(at, 53), alpha_leaves))
    paste_tile(a_terrain, 73, untint(get_tile(at, 73), alpha_grass))
    paste_tile(a_terrain, 38, Image.new("RGBA", (16, 16), (0, 0, 0, 0)))

    a_items = bi.copy()
    for idx, _, _ in CLASSIC_ITEMS:
        paste_tile(a_items, idx, get_tile(ai, idx))

    p_alpha = out_dir / "Alpha-1.1.2_01-b1.7.3.zip"
    with zipfile.ZipFile(p_alpha, "w", zipfile.ZIP_DEFLATED) as z:
        z.writestr("terrain.png", to_png_bytes(a_terrain))
        z.writestr("gui/items.png", to_png_bytes(a_items))
        z.writestr("misc/grasscolor.png", to_png_bytes(flat_colormap(alpha_grass)))
        z.writestr("misc/foliagecolor.png", to_png_bytes(flat_colormap(alpha_leaves)))
        for name in alpha_zf.namelist():
            if name.startswith(("mob/", "armor/", "terrain/sun.png", "terrain/moon.png")):
                if name.endswith(".png"):
                    z.writestr(name, alpha_zf.read(name))
        z.writestr("pack.png", to_png_bytes(make_pack_icon(get_tile(at, 0))))
        z.writestr("pack.txt", "Alpha 1.1.2_01 authentic neon grass, leaves, & old cobblestone (BetaPT ready)\n")

    # 2. Beta 1.6.6 for Beta 1.7.3 (authentic Beta textures + pre-1.7 old cobblestone, mossy cobble, & bricks!)
    b166_terrain = bt.copy()
    for idx in BETA_166_OLD_TILES:
        paste_tile(b166_terrain, idx, get_tile(at, idx))

    p_beta166 = out_dir / "Beta-1.6.6-b1.7.3.zip"
    with zipfile.ZipFile(p_beta166, "w", zipfile.ZIP_DEFLATED) as z:
        z.writestr("terrain.png", to_png_bytes(b166_terrain))
        z.writestr("misc/grasscolor.png", beta_zf.read("misc/grasscolor.png"))
        z.writestr("misc/foliagecolor.png", beta_zf.read("misc/foliagecolor.png"))
        z.writestr("pack.png", to_png_bytes(make_pack_icon(get_tile(at, 16))))
        z.writestr("pack.txt", "Beta 1.6.6 textures (Beta 1.7.3 + classic old cobblestone & bricks; BetaPT ready)\n")

    return [p_alpha, p_beta166]


def build_modern_resource_pack(
    era: str,
    mc_ver: str,
    pack_format: int,
    alpha_zf: zipfile.ZipFile,
    beta_zf: zipfile.ZipFile,
    target_jar: zipfile.ZipFile | None,
    out_path: pathlib.Path,
) -> int:
    is_121 = mc_ver == "1.21.1"
    bdir = "assets/minecraft/textures/block/" if is_121 else "assets/minecraft/textures/blocks/"
    idir = "assets/minecraft/textures/item/" if is_121 else "assets/minecraft/textures/items/"
    tbase = "assets/minecraft/textures/"
    valid_targets = set(target_jar.namelist()) if target_jar is not None else None

    at = read_png(alpha_zf, "terrain.png")
    bt = read_png(beta_zf, "terrain.png")
    ai = read_png(alpha_zf, "gui/items.png")
    bi = read_png(beta_zf, "gui/items.png")

    alpha_grass = brightest_rgb(get_tile(at, 0))
    alpha_leaves = brightest_rgb(get_tile(at, 52))

    # Build source sheet for chosen era
    if era == "alpha":
        src_sheet = bt.copy()
        for idx in ALPHA_VALID_TERRAIN_TILES:
            paste_tile(src_sheet, idx, get_tile(at, idx))
        src_items = ai
        src_zf = alpha_zf
        icon_tile = get_tile(at, 0)
        desc = f"Alpha 1.1.2_01 authentic neon grass, leaves & old cobblestone ({mc_ver} PT ready)"
    else:
        src_sheet = bt.copy()
        for idx in BETA_166_OLD_TILES:
            paste_tile(src_sheet, idx, get_tile(at, idx))
        src_items = bi
        src_zf = beta_zf
        icon_tile = get_tile(at, 16)
        desc = f"Beta 1.6.6 classic textures with old cobblestone & bricks ({mc_ver} PT ready)"

    written = 0
    seen_paths: set[str] = set()
    out_path.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(out_path, "w", zipfile.ZIP_DEFLATED) as z:
        def emit(path: str, img: Image.Image, check_target: bool = True) -> None:
            nonlocal written
            if path in seen_paths:
                return
            if check_target and valid_targets is not None and path not in valid_targets:
                return
            seen_paths.add(path)
            z.writestr(path, to_png_bytes(img))
            written += 1

        # Emit Beta extra blocks first when building Beta 1.6.6 so Beta furnace_top (tile 62) overrides Alpha stone top (1)
        if era == "beta166":
            for idx, n112, n121 in BETA_EXTRA_BLOCKS:
                name = n121 if is_121 else n112
                emit(bdir + name + ".png", get_tile(src_sheet, idx))

        # 1. Core Alpha-era blocks (present in both Alpha 1.1.2_01 & Beta 1.6.6)
        for idx, n112, n121 in ALPHA_BLOCKS:
            name = n121 if is_121 else n112
            emit(bdir + name + ".png", get_tile(src_sheet, idx))

        # 2. Era-specific grass, leaves, reeds & colormaps
        if era == "beta166":
            # Beta 1.7.3 authentic grass/leaves/reeds + authentic Beta biome colormaps
            emit(bdir + ("grass_block_top.png" if is_121 else "grass_top.png"), get_tile(bt, 0))
            emit(bdir + ("oak_leaves.png" if is_121 else "leaves_oak.png"), get_tile(bt, 52))
            emit(bdir + ("birch_leaves.png" if is_121 else "leaves_birch.png"), get_tile(bt, 52))
            emit(bdir + ("sugar_cane.png" if is_121 else "reeds.png"), get_tile(bt, 73))
            z.writestr(tbase + "colormap/grass.png", beta_zf.read("misc/grasscolor.png"))
            z.writestr(tbase + "colormap/foliage.png", beta_zf.read("misc/foliagecolor.png"))
            seen_paths.add(tbase + "colormap/grass.png")
            seen_paths.add(tbase + "colormap/foliage.png")
            written += 2
        else:
            # Alpha 1.1.2_01 exact untint + flat neon colormap (zero double-tinting in vanilla AND Path Tracing!)
            emit(bdir + ("grass_block_top.png" if is_121 else "grass_top.png"), untint(get_tile(at, 0), alpha_grass))
            emit(bdir + ("oak_leaves.png" if is_121 else "leaves_oak.png"), untint(get_tile(at, 52), alpha_leaves))
            emit(bdir + ("birch_leaves.png" if is_121 else "leaves_birch.png"), untint(get_tile(at, 52), alpha_leaves))
            emit(bdir + ("spruce_leaves.png" if is_121 else "leaves_spruce.png"), untint(get_tile(at, 52), alpha_leaves))
            emit(bdir + ("sugar_cane.png" if is_121 else "reeds.png"), untint(get_tile(at, 73), alpha_grass))
            emit(bdir + ("grass_block_side_overlay.png" if is_121 else "grass_side_overlay.png"), Image.new("RGBA", (16, 16), (0, 0, 0, 0)))
            emit(tbase + "colormap/grass.png", flat_colormap(alpha_grass), check_target=False)
            emit(tbase + "colormap/foliage.png", flat_colormap(alpha_leaves), check_target=False)
            # Harmonize 1.21 short/tall grass & ferns with Alpha's vibrant neon green colormap
            if is_121 and target_jar is not None:
                for gname in ["short_grass.png", "tall_grass_bottom.png", "tall_grass_top.png", "fern.png", "large_fern_bottom.png", "large_fern_top.png"]:
                    gp = bdir + gname
                    if gp in valid_targets:
                        emit(gp, retint_gray_plant_for_alpha(read_png(target_jar, gp), alpha_grass))

        # Wheat stages & block break crack stages (with true alpha transparency so mining never turns blocks solid gray!)
        for s in range(8):
            wname = f"wheat_stage{s}.png" if is_121 else f"wheat_stage_{s}.png"
            emit(bdir + wname, get_tile(src_sheet, 88 + s))
        for s in range(10):
            emit(bdir + f"destroy_stage_{s}.png", convert_destroy_stage_alpha(get_tile(src_sheet, 240 + s)))

        # Authentic classic Single & Double Chest textures for 1.21.1
        if is_121:
            for cpath, cimg in build_classic_121_chests(src_sheet, target_jar).items():
                emit(cpath, cimg, check_target=False)

        # 3. Classic items
        for idx, n112, n121 in CLASSIC_ITEMS:
            name = n121 if is_121 else n112
            emit(idir + name + ".png", get_tile(src_items, idx))

        # 4. Classic mobs & sky environment (properly upgrade 64x32 -> 64x64 zombies with left arm & left leg!)
        for src_name, dst_rel in WHOLE_FILES_112:
            if src_name not in src_zf.namelist():
                continue
            dst_path = tbase + dst_rel
            if valid_targets is not None and dst_path not in valid_targets:
                continue
            im = read_png(src_zf, src_name)
            if target_jar is not None and dst_path in valid_targets:
                base_im = read_png(target_jar, dst_path)
                if base_im.size == (64, 64) and im.size == (64, 32) and "zombie" in dst_rel:
                    im = upgrade_zombie_64x32_to_64x64(im)
                elif base_im.size != im.size and base_im.width >= im.width and base_im.height >= im.height:
                    canvas = Image.new("RGBA", base_im.size, (0, 0, 0, 0))
                    canvas.paste(im, (0, 0))
                    im = canvas
            emit(dst_path, im, check_target=False)

        # pack.png & pack.mcmeta
        z.writestr("pack.png", to_png_bytes(make_pack_icon(icon_tile)))
        mcmeta = {"pack": {"pack_format": pack_format, "description": desc}}
        z.writestr("pack.mcmeta", json.dumps(mcmeta, indent=2) + "\n")

    return written


def main() -> int:
    ap = argparse.ArgumentParser(description="Build Alpha 1.1.2_01 and Beta 1.6.6 texture packs for Beta 1.7.3, 1.12.2, and 1.21.1")
    ap.add_argument("--alpha-jar", type=pathlib.Path, default=DEFAULT_ALPHA_JAR)
    ap.add_argument("--beta-jar", type=pathlib.Path, default=DEFAULT_BETA_JAR)
    ap.add_argument("--mc112-jar", type=pathlib.Path, default=DEFAULT_MC112_JAR)
    ap.add_argument("--mc121-jar", type=pathlib.Path, default=DEFAULT_MC121_JAR)
    ap.add_argument("--out-dir", type=pathlib.Path, default=pathlib.Path(__file__).resolve().parent.parent / "build" / "nostalgia-packs")
    ap.add_argument("--install-multimc", action="store_true", help="Install built packs into all MultiMC instances (Beta 1.7.3, 1.12.2, 1.21.1)")
    args = ap.parse_args()

    with zipfile.ZipFile(args.alpha_jar) as za, zipfile.ZipFile(args.beta_jar) as zb:
        z112 = zipfile.ZipFile(args.mc112_jar) if args.mc112_jar.is_file() else None
        z121 = zipfile.ZipFile(args.mc121_jar) if args.mc121_jar.is_file() else None
        try:
            b173_paths = build_beta_173_packs(za, zb, args.out_dir / "b1.7.3")
            print(f"[b1.7.3] Built: {', '.join(p.name for p in b173_paths)}")

            p112_a = args.out_dir / "1.12.2" / "Alpha-1.1.2_01-1.12.2.zip"
            p112_b = args.out_dir / "1.12.2" / "Beta-1.6.6-1.12.2.zip"
            c112_a = build_modern_resource_pack("alpha", "1.12.2", 3, za, zb, z112, p112_a)
            c112_b = build_modern_resource_pack("beta166", "1.12.2", 3, za, zb, z112, p112_b)
            print(f"[1.12.2] Built: {p112_a.name} ({c112_a} textures), {p112_b.name} ({c112_b} textures)")

            p121_a = args.out_dir / "1.21.1" / "Alpha-1.1.2_01-1.21.1.zip"
            p121_b = args.out_dir / "1.21.1" / "Beta-1.6.6-1.21.1.zip"
            c121_a = build_modern_resource_pack("alpha", "1.21.1", 34, za, zb, z121, p121_a)
            c121_b = build_modern_resource_pack("beta166", "1.21.1", 34, za, zb, z121, p121_b)
            print(f"[1.21.1] Built: {p121_a.name} ({c121_a} textures), {p121_b.name} ({c121_b} textures)")

            if args.install_multimc:
                inst_root = DEFAULT_MULTIMC / "instances"
                targets = [
                    ("BetaPT-Modpack", "texturepacks", b173_paths),
                    ("BetaPT", "texturepacks", b173_paths),
                    ("BetaPT-Pack1Test", "texturepacks", b173_paths),
                    ("TekkitSMP-J25", "resourcepacks", [p112_a, p112_b]),
                    ("TekkitSMP", "resourcepacks", [p112_a, p112_b]),
                    ("ModernTekkit-PT", "resourcepacks", [p121_a, p121_b]),
                ]
                for inst, sub, files in targets:
                    dst = inst_root / inst / ".minecraft" / sub
                    if (inst_root / inst).is_dir():
                        dst.mkdir(parents=True, exist_ok=True)
                        for f in files:
                            (dst / f.name).write_bytes(f.read_bytes())
                        print(f"  [INSTALLED] {inst}\\.minecraft\\{sub} <- {', '.join(f.name for f in files)}")
        finally:
            if z112:
                z112.close()
            if z121:
                z121.close()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
