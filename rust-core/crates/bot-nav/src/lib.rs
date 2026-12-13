use rayon::prelude::*;
use rustc_hash::FxHashMap;
use std::cmp::Ordering;
use std::collections::BinaryHeap;

/// Bit flags packed into one byte per block inside each 16x16x16 chunk section.
pub const FLAG_SOLID: u8 = 1 << 0;
pub const FLAG_CLIMBABLE: u8 = 1 << 1;
pub const FLAG_WATER: u8 = 1 << 2;
pub const FLAG_LAVA: u8 = 1 << 3;
pub const FLAG_HAZARD: u8 = 1 << 4;
pub const FLAG_BREAKABLE: u8 = 1 << 5;
/// Upper 2 bits encode hardness tier (0=instant/soft, 1=wood/dirt, 2=stone/ore, 3=obsidian/hard).
pub const HARDNESS_SHIFT: u8 = 6;

const WALK_COST: f32 = 4.6;
const DIAG_COST: f32 = 6.5;
const JUMP_COST: f32 = 7.0;
const SWIM_COST: f32 = 9.0;
const PLACE_COST: f32 = 12.0;
const LADDER_UP_COST: f32 = 20.0 / 2.35;
const LADDER_DOWN_COST: f32 = 20.0 / 3.0;
const LAVA_AVOID_COST: f32 = 80.0;

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub struct BlockPos {
    pub x: i32,
    pub y: i32,
    pub z: i32,
}

impl BlockPos {
    #[inline]
    pub const fn new(x: i32, y: i32, z: i32) -> Self {
        Self { x, y, z }
    }
}

/// Bit-exact 64-bit block coordinate key (26 bits X, 26 bits Z, 12 bits Y) for fast HashMap indexing.
#[inline(always)]
fn pack_pos(p: BlockPos) -> u64 {
    (((p.x as u64) & 0x3FF_FFFF) << 38)
        | (((p.z as u64) & 0x3FF_FFFF) << 12)
        | ((p.y as u64) & 0xFFF)
}

#[derive(Clone, Copy, Debug)]
pub struct NavOptions {
    pub max_nodes: usize,
    pub allow_dig: bool,
    pub allow_bridge: bool,
    pub max_safe_fall: i32,
}

impl Default for NavOptions {
    fn default() -> Self {
        Self {
            max_nodes: 16_384,
            allow_dig: true,
            allow_bridge: true,
            max_safe_fall: 3,
        }
    }
}

/// Precomputed Minecraft gravity fall ticks (0.08 blocks/tick^2 with 2% drag).
#[inline]
fn fall_ticks(drop_height: usize) -> f32 {
    static FALL: std::sync::OnceLock<[f32; 257]> = std::sync::OnceLock::new();
    let table = FALL.get_or_init(|| {
        let mut t = [0.0f32; 257];
        let mut v = 0.0f64;
        let mut d = 0.0f64;
        let mut ticks = 0u32;
        let mut n = 1usize;
        while n < t.len() {
            v = (v - 0.08) * 0.98;
            d -= v;
            ticks += 1;
            while n < t.len() && d >= n as f64 {
                t[n] = ticks as f32;
                n += 1;
            }
        }
        t
    });
    table[drop_height.min(256)]
}

#[inline]
fn break_cost(flags: u8) -> Option<f32> {
    if (flags & FLAG_SOLID) == 0 {
        return Some(0.0);
    }
    if (flags & FLAG_BREAKABLE) == 0 {
        return None;
    }
    let tier = (flags >> HARDNESS_SHIFT) & 0x3;
    Some(match tier {
        0 => 4.0,
        1 => 10.0,
        2 => 22.0,
        _ => 120.0,
    })
}

/// 1-entry inline chunk section cache eliminating repeated HashMap lookups during A* expansion.
struct CachedWorld<'a> {
    world: &'a NavWorld,
    last_key: (i32, i32, i32),
    last_sec: Option<&'a [u8; 4096]>,
}

impl<'a> CachedWorld<'a> {
    #[inline]
    fn new(world: &'a NavWorld) -> Self {
        Self {
            world,
            last_key: (i32::MIN, i32::MIN, i32::MIN),
            last_sec: None,
        }
    }

    #[inline(always)]
    fn get_flags(&mut self, x: i32, y: i32, z: i32) -> u8 {
        let key = (x >> 4, y >> 4, z >> 4);
        if key != self.last_key {
            self.last_key = key;
            self.last_sec = self.world.sections.get(&key).map(|b| b.as_ref());
        }
        if let Some(sec) = self.last_sec {
            let idx = (((y & 15) as usize) << 8) | (((z & 15) as usize) << 4) | ((x & 15) as usize);
            sec[idx]
        } else {
            0
        }
    }

    #[inline(always)]
    fn is_passable_for_body(&mut self, x: i32, y: i32, z: i32) -> bool {
        let feet = self.get_flags(x, y, z);
        if (feet & (FLAG_SOLID | FLAG_LAVA | FLAG_HAZARD)) != 0 {
            return false;
        }
        let head = self.get_flags(x, y + 1, z);
        (head & (FLAG_SOLID | FLAG_LAVA | FLAG_HAZARD)) == 0
    }

    #[inline(always)]
    fn can_stand_on(&mut self, x: i32, y: i32, z: i32) -> bool {
        let below = self.get_flags(x, y - 1, z);
        if (below & FLAG_SOLID) != 0 {
            return true;
        }
        let feet = self.get_flags(x, y, z);
        (feet & (FLAG_WATER | FLAG_CLIMBABLE)) != 0
    }

    #[inline(always)]
    fn near_lava_penalty(&mut self, x: i32, y: i32, z: i32) -> f32 {
        for (dx, dz) in [(1, 0), (-1, 0), (0, 1), (0, -1)] {
            if (self.get_flags(x + dx, y, z + dz) & FLAG_LAVA) != 0
                || (self.get_flags(x + dx, y - 1, z + dz) & FLAG_LAVA) != 0
            {
                return LAVA_AVOID_COST;
            }
        }
        0.0
    }
}

/// Off-heap flat voxel world cache indexed by chunk section (cx, cy, cz).
#[derive(Default)]
pub struct NavWorld {
    sections: FxHashMap<(i32, i32, i32), Box<[u8; 4096]>>,
}

impl NavWorld {
    pub fn new() -> Self {
        Self::default()
    }

    /// Uploads a 16x16x16 section indexed by `((y & 15) << 8) | ((z & 15) << 4) | (x & 15)`.
    pub fn upload_section(&mut self, cx: i32, cy: i32, cz: i32, data: &[u8]) -> bool {
        if data.len() != 4096 {
            return false;
        }
        let mut boxed = Box::new([0u8; 4096]);
        boxed.copy_from_slice(data);
        self.sections.insert((cx, cy, cz), boxed);
        true
    }

    pub fn clear_section(&mut self, cx: i32, cy: i32, cz: i32) {
        self.sections.remove(&(cx, cy, cz));
    }

    pub fn section_count(&self) -> usize {
        self.sections.len()
    }

    pub fn set_block(&mut self, x: i32, y: i32, z: i32, flags: u8) {
        let key = (x >> 4, y >> 4, z >> 4);
        let idx = (((y & 15) as usize) << 8) | (((z & 15) as usize) << 4) | ((x & 15) as usize);
        let sec = self
            .sections
            .entry(key)
            .or_insert_with(|| Box::new([0u8; 4096]));
        sec[idx] = flags;
    }

    #[inline]
    pub fn get_flags(&self, x: i32, y: i32, z: i32) -> u8 {
        let key = (x >> 4, y >> 4, z >> 4);
        if let Some(sec) = self.sections.get(&key) {
            let idx =
                (((y & 15) as usize) << 8) | (((z & 15) as usize) << 4) | ((x & 15) as usize);
            sec[idx]
        } else {
            0
        }
    }

    #[inline(always)]
    fn heuristic(a: BlockPos, b: BlockPos) -> f32 {
        let dx = (a.x - b.x).abs() as f32;
        let dz = (a.z - b.z).abs() as f32;
        let dy = (b.y - a.y) as f32;
        let diag = dx.min(dz);
        let straight = dx.max(dz) - diag;
        let horiz = diag * DIAG_COST + straight * WALK_COST;
        let vert = if dy > 0.0 {
            dy * JUMP_COST
        } else {
            fall_ticks((-dy) as usize)
        };
        horiz + vert
    }

    /// Runs 3D A* from `start` to `goal` (feet coordinates) with merged node map + cached section reads.
    pub fn find_path(&self, start: BlockPos, goal: BlockPos, opts: NavOptions) -> Vec<BlockPos> {
        if start == goal {
            return vec![start];
        }

        #[derive(Clone, Copy)]
        struct OpenEntry {
            pos: BlockPos,
            key: u64,
            f: f32,
            g: f32,
        }
        impl PartialEq for OpenEntry {
            fn eq(&self, other: &Self) -> bool {
                self.f.to_bits() == other.f.to_bits() && self.key == other.key
            }
        }
        impl Eq for OpenEntry {}
        impl Ord for OpenEntry {
            fn cmp(&self, other: &Self) -> Ordering {
                other
                    .f
                    .partial_cmp(&self.f)
                    .unwrap_or(Ordering::Equal)
                    .then_with(|| other.g.partial_cmp(&self.g).unwrap_or(Ordering::Equal))
            }
        }
        impl PartialOrd for OpenEntry {
            fn partial_cmp(&self, other: &Self) -> Option<Ordering> {
                Some(self.cmp(other))
            }
        }

        #[derive(Clone, Copy)]
        struct NodeRec {
            g: f32,
            parent: BlockPos,
            has_parent: bool,
        }

        #[inline(always)]
        fn push_neighbor(
            open: &mut BinaryHeap<OpenEntry>,
            nodes: &mut FxHashMap<u64, NodeRec>,
            cur: OpenEntry,
            next: BlockPos,
            step_cost: f32,
            goal: BlockPos,
        ) {
            let ng = cur.g + step_cost;
            let nkey = pack_pos(next);
            let better = match nodes.get(&nkey) {
                None => true,
                Some(rec) => ng + 1e-3 < rec.g,
            };
            if better {
                nodes.insert(
                    nkey,
                    NodeRec {
                        g: ng,
                        parent: cur.pos,
                        has_parent: true,
                    },
                );
                let f = ng + NavWorld::heuristic(next, goal);
                open.push(OpenEntry {
                    pos: next,
                    key: nkey,
                    f,
                    g: ng,
                });
            }
        }

        let mut cw = CachedWorld::new(self);
        let mut open = BinaryHeap::with_capacity(512);
        let mut nodes: FxHashMap<u64, NodeRec> = FxHashMap::default();
        nodes.reserve(512);

        let h0 = Self::heuristic(start, goal);
        let start_key = pack_pos(start);
        open.push(OpenEntry {
            pos: start,
            key: start_key,
            f: h0,
            g: 0.0,
        });
        nodes.insert(
            start_key,
            NodeRec {
                g: 0.0,
                parent: start,
                has_parent: false,
            },
        );

        let mut best_pos = start;
        let mut best_h = h0;
        let mut expanded = 0usize;

        const DIRS: [(i32, i32, bool); 8] = [
            (1, 0, false),
            (-1, 0, false),
            (0, 1, false),
            (0, -1, false),
            (1, 1, true),
            (1, -1, true),
            (-1, 1, true),
            (-1, -1, true),
        ];

        let reconstruct = |nodes: &FxHashMap<u64, NodeRec>, mut end: BlockPos| -> Vec<BlockPos> {
            let mut out = vec![end];
            while let Some(rec) = nodes.get(&pack_pos(end)) {
                if !rec.has_parent {
                    break;
                }
                end = rec.parent;
                out.push(end);
            }
            out.reverse();
            out
        };

        while let Some(cur) = open.pop() {
            if cur.pos == goal {
                return reconstruct(&nodes, cur.pos);
            }
            if let Some(rec) = nodes.get(&cur.key) {
                if cur.g > rec.g + 1e-4 {
                    continue;
                }
            }
            expanded += 1;
            if expanded > opts.max_nodes {
                break;
            }

            let cur_h = Self::heuristic(cur.pos, goal);
            if cur_h < best_h {
                best_h = cur_h;
                best_pos = cur.pos;
            }

            let cur_flags = cw.get_flags(cur.pos.x, cur.pos.y, cur.pos.z);

            if (cur_flags & (FLAG_CLIMBABLE | FLAG_WATER)) != 0 {
                let up = BlockPos::new(cur.pos.x, cur.pos.y + 1, cur.pos.z);
                if cw.is_passable_for_body(up.x, up.y, up.z) {
                    let step = if (cur_flags & FLAG_CLIMBABLE) != 0 {
                        LADDER_UP_COST
                    } else {
                        SWIM_COST
                    };
                    push_neighbor(&mut open, &mut nodes, cur, up, step, goal);
                }
                let down = BlockPos::new(cur.pos.x, cur.pos.y - 1, cur.pos.z);
                if cw.is_passable_for_body(down.x, down.y, down.z) {
                    let step = if (cur_flags & FLAG_CLIMBABLE) != 0 {
                        LADDER_DOWN_COST
                    } else {
                        SWIM_COST
                    };
                    push_neighbor(&mut open, &mut nodes, cur, down, step, goal);
                }
            }

            let head_above_cur_ok = (cw.get_flags(cur.pos.x, cur.pos.y + 2, cur.pos.z)
                & (FLAG_SOLID | FLAG_LAVA | FLAG_HAZARD))
                == 0;

            for (dx, dz, is_diag) in DIRS {
                let nx = cur.pos.x + dx;
                let nz = cur.pos.z + dz;

                if is_diag
                    && (!cw.is_passable_for_body(cur.pos.x + dx, cur.pos.y, cur.pos.z)
                        || !cw.is_passable_for_body(cur.pos.x, cur.pos.y, cur.pos.z + dz))
                {
                    continue;
                }

                let base_horiz = if is_diag { DIAG_COST } else { WALK_COST };
                let feet_flags = cw.get_flags(nx, cur.pos.y, nz);
                let head_flags = cw.get_flags(nx, cur.pos.y + 1, nz);
                let lava_pen = cw.near_lava_penalty(nx, cur.pos.y, nz);

                if (feet_flags & (FLAG_SOLID | FLAG_LAVA | FLAG_HAZARD)) == 0
                    && (head_flags & (FLAG_SOLID | FLAG_LAVA | FLAG_HAZARD)) == 0
                {
                    let next = BlockPos::new(nx, cur.pos.y, nz);
                    if cw.can_stand_on(nx, cur.pos.y, nz) {
                        let move_cost = if (feet_flags & FLAG_WATER) != 0 {
                            SWIM_COST
                        } else {
                            base_horiz
                        };
                        push_neighbor(&mut open, &mut nodes, cur, next, move_cost + lava_pen, goal);
                    } else {
                        let mut drop_y = 0i32;
                        let mut landed = None;
                        while drop_y < 32 {
                            drop_y += 1;
                            let ty = cur.pos.y - drop_y;
                            let tf = cw.get_flags(nx, ty, nz);
                            if (tf & (FLAG_LAVA | FLAG_HAZARD)) != 0 {
                                break;
                            }
                            if (tf & FLAG_WATER) != 0 && cw.is_passable_for_body(nx, ty, nz) {
                                landed = Some((ty, true));
                                break;
                            }
                            if (tf & FLAG_SOLID) != 0 {
                                let stand_y = ty + 1;
                                let actual_drop = cur.pos.y - stand_y;
                                if actual_drop <= opts.max_safe_fall
                                    && cw.is_passable_for_body(nx, stand_y, nz)
                                {
                                    landed = Some((stand_y, false));
                                }
                                break;
                            }
                        }
                        if let Some((ly, wet)) = landed {
                            let drop_dist = (cur.pos.y - ly).max(0) as usize;
                            let step = base_horiz
                                + fall_ticks(drop_dist)
                                + if wet { SWIM_COST } else { 0.0 }
                                + lava_pen;
                            push_neighbor(
                                &mut open,
                                &mut nodes,
                                cur,
                                BlockPos::new(nx, ly, nz),
                                step,
                                goal,
                            );
                        } else if opts.allow_bridge && !is_diag {
                            push_neighbor(
                                &mut open,
                                &mut nodes,
                                cur,
                                next,
                                base_horiz + PLACE_COST + lava_pen,
                                goal,
                            );
                        }
                    }
                } else if opts.allow_dig && !is_diag {
                    if (feet_flags & (FLAG_LAVA | FLAG_HAZARD)) == 0
                        && (head_flags & (FLAG_LAVA | FLAG_HAZARD)) == 0
                        && cw.can_stand_on(nx, cur.pos.y, nz)
                    {
                        if let (Some(c1), Some(c2)) = (break_cost(feet_flags), break_cost(head_flags))
                        {
                            push_neighbor(
                                &mut open,
                                &mut nodes,
                                cur,
                                BlockPos::new(nx, cur.pos.y, nz),
                                base_horiz + c1 + c2 + lava_pen,
                                goal,
                            );
                        }
                    }
                }

                if head_above_cur_ok
                    && cw.is_passable_for_body(nx, cur.pos.y + 1, nz)
                    && cw.can_stand_on(nx, cur.pos.y + 1, nz)
                {
                    push_neighbor(
                        &mut open,
                        &mut nodes,
                        cur,
                        BlockPos::new(nx, cur.pos.y + 1, nz),
                        base_horiz + JUMP_COST + lava_pen,
                        goal,
                    );
                }
            }
        }

        reconstruct(&nodes, best_pos)
    }

    /// Parallel multi-bot pathfinding batch via Rayon (zero JVM tick stalls).
    pub fn find_paths_batch(
        &self,
        requests: &[(BlockPos, BlockPos, NavOptions)],
    ) -> Vec<Vec<BlockPos>> {
        requests
            .par_iter()
            .map(|&(s, g, o)| self.find_path(s, g, o))
            .collect()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn flat_floor(w: &mut NavWorld, min_x: i32, max_x: i32, min_z: i32, max_z: i32, y: i32) {
        for x in min_x..=max_x {
            for z in min_z..=max_z {
                w.set_block(x, y, z, FLAG_SOLID | FLAG_BREAKABLE);
            }
        }
    }

    #[test]
    fn detours_around_unbreakable_wall() {
        let mut w = NavWorld::new();
        flat_floor(&mut w, -4, 12, -4, 12, 63);
        for z in 0..=4 {
            w.set_block(4, 64, z, FLAG_SOLID);
            w.set_block(4, 65, z, FLAG_SOLID);
        }
        let path = w.find_path(BlockPos::new(0, 64, 2), BlockPos::new(8, 64, 2), NavOptions::default());
        assert_eq!(*path.first().unwrap(), BlockPos::new(0, 64, 2));
        assert_eq!(*path.last().unwrap(), BlockPos::new(8, 64, 2));
        assert!(path.iter().all(|p| !(p.x == 4 && (0..=4).contains(&p.z))));
    }

    #[test]
    fn digs_through_breakable_wall_when_allowed() {
        let mut w = NavWorld::new();
        flat_floor(&mut w, 0, 10, 0, 4, 63);
        for z in 0..=4 {
            w.set_block(5, 64, z, FLAG_SOLID | FLAG_BREAKABLE);
            w.set_block(5, 65, z, FLAG_SOLID | FLAG_BREAKABLE);
        }
        let opts = NavOptions { allow_dig: true, allow_bridge: false, ..Default::default() };
        let path = w.find_path(BlockPos::new(1, 64, 2), BlockPos::new(9, 64, 2), opts);
        assert_eq!(*path.last().unwrap(), BlockPos::new(9, 64, 2));
    }

    #[test]
    fn safe_water_drop_from_high_cliff() {
        let mut w = NavWorld::new();
        flat_floor(&mut w, 0, 3, 0, 2, 70);
        for x in 4..=8 {
            w.set_block(x, 61, 1, FLAG_SOLID);
            w.set_block(x, 62, 1, FLAG_WATER);
        }
        let opts = NavOptions { allow_dig: false, allow_bridge: false, max_safe_fall: 3, max_nodes: 4096 };
        let path = w.find_path(BlockPos::new(1, 71, 1), BlockPos::new(6, 62, 1), opts);
        assert_eq!(*path.last().unwrap(), BlockPos::new(6, 62, 1));
    }

    #[test]
    fn climbs_ladder_vertically() {
        let mut w = NavWorld::new();
        flat_floor(&mut w, 0, 4, 0, 4, 63);
        flat_floor(&mut w, 2, 5, 0, 4, 68);
        for y in 64..=69 {
            w.set_block(1, y, 2, FLAG_CLIMBABLE);
        }
        let path = w.find_path(BlockPos::new(0, 64, 2), BlockPos::new(3, 69, 2), NavOptions::default());
        assert_eq!(*path.last().unwrap(), BlockPos::new(3, 69, 2));
    }
}
