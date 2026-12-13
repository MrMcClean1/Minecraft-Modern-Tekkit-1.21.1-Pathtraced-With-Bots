use bot_memory::MemoryStore;
use bot_nav::{BlockPos, NavOptions, NavWorld};
use bot_planner::{RecipeDatabase, RecipePlanner};
use bot_voice::VoiceBuffer;
use pt_engine::{probe_vulkan, PackedAabb, PtWorldMesher};
use rustc_hash::FxHashMap;
use std::panic::catch_unwind;
use std::slice;
use std::str;

pub const ABI_VERSION: u32 = 1;

unsafe fn read_utf8<'a>(ptr: *const u8, len: usize) -> Option<&'a str> {
    if ptr.is_null() {
        return None;
    }
    str::from_utf8(slice::from_raw_parts(ptr, len)).ok()
}

unsafe fn write_bytes(src: &[u8], out_ptr: *mut u8, out_cap: usize) -> i32 {
    if out_ptr.is_null() || out_cap == 0 {
        return -1;
    }
    let n = src.len().min(out_cap);
    std::ptr::copy_nonoverlapping(src.as_ptr(), out_ptr, n);
    n as i32
}

#[no_mangle]
pub extern "C" fn mt_abi_version() -> u32 {
    ABI_VERSION
}

// =========================================================================
// Navigation FFM API (bot-nav)
// =========================================================================

#[no_mangle]
pub extern "C" fn mt_nav_create() -> u64 {
    catch_unwind(|| Box::into_raw(Box::new(NavWorld::new())) as u64).unwrap_or(0)
}

#[no_mangle]
pub extern "C" fn mt_nav_destroy(handle: u64) {
    if handle == 0 {
        return;
    }
    let _ = catch_unwind(|| unsafe { drop(Box::from_raw(handle as *mut NavWorld)) });
}

#[no_mangle]
pub extern "C" fn mt_nav_upload_section(
    handle: u64,
    cx: i32,
    cy: i32,
    cz: i32,
    flags_ptr: *const u8,
    len: usize,
) -> i32 {
    catch_unwind(|| {
        if handle == 0 || flags_ptr.is_null() || len != 4096 {
            return -1;
        }
        let world = unsafe { &mut *(handle as *mut NavWorld) };
        let data = unsafe { slice::from_raw_parts(flags_ptr, len) };
        if world.upload_section(cx, cy, cz, data) { 0 } else { -1 }
    })
    .unwrap_or(-1)
}

#[no_mangle]
pub extern "C" fn mt_nav_find_path(
    handle: u64,
    sx: i32,
    sy: i32,
    sz: i32,
    gx: i32,
    gy: i32,
    gz: i32,
    max_nodes: u32,
    allow_dig: u8,
    allow_bridge: u8,
    out_xyz_ptr: *mut i32,
    out_cap_points: usize,
) -> i32 {
    catch_unwind(|| {
        if handle == 0 || out_xyz_ptr.is_null() || out_cap_points == 0 {
            return -1;
        }
        let world = unsafe { &*(handle as *const NavWorld) };
        let opts = NavOptions {
            max_nodes: (max_nodes as usize).clamp(64, 131_072),
            allow_dig: allow_dig != 0,
            allow_bridge: allow_bridge != 0,
            max_safe_fall: 3,
        };
        let path = world.find_path(BlockPos::new(sx, sy, sz), BlockPos::new(gx, gy, gz), opts);
        let count = path.len().min(out_cap_points);
        let out = unsafe { slice::from_raw_parts_mut(out_xyz_ptr, count * 3) };
        for (i, p) in path.iter().take(count).enumerate() {
            out[i * 3] = p.x;
            out[i * 3 + 1] = p.y;
            out[i * 3 + 2] = p.z;
        }
        count as i32
    })
    .unwrap_or(-1)
}

// =========================================================================
// Recipe-DAG & GOAP Planner FFM API (bot-planner)
// =========================================================================

#[no_mangle]
pub extern "C" fn mt_planner_create() -> u64 {
    catch_unwind(|| Box::into_raw(Box::new(RecipePlanner::new())) as u64).unwrap_or(0)
}

#[no_mangle]
pub extern "C" fn mt_planner_destroy(handle: u64) {
    if handle == 0 {
        return;
    }
    let _ = catch_unwind(|| unsafe { drop(Box::from_raw(handle as *mut RecipePlanner)) });
}

#[no_mangle]
pub extern "C" fn mt_planner_load_json(handle: u64, json_ptr: *const u8, json_len: usize) -> i32 {
    catch_unwind(|| {
        if handle == 0 {
            return -1;
        }
        let Some(text) = (unsafe { read_utf8(json_ptr, json_len) }) else {
            return -2;
        };
        let Ok(db) = serde_json::from_str::<RecipeDatabase>(text) else {
            return -3;
        };
        let planner = unsafe { &mut *(handle as *mut RecipePlanner) };
        planner.load_database(db) as i32
    })
    .unwrap_or(-1)
}

#[no_mangle]
pub extern "C" fn mt_planner_solve(
    handle: u64,
    inv_json_ptr: *const u8,
    inv_len: usize,
    available_emc: u64,
    target_ptr: *const u8,
    target_len: usize,
    count: u32,
    out_json_ptr: *mut u8,
    out_cap: usize,
) -> i32 {
    catch_unwind(|| {
        if handle == 0 {
            return -1;
        }
        let Some(inv_str) = (unsafe { read_utf8(inv_json_ptr, inv_len) }) else {
            return -2;
        };
        let Some(target) = (unsafe { read_utf8(target_ptr, target_len) }) else {
            return -3;
        };
        let inv: FxHashMap<String, u32> = serde_json::from_str(inv_str).unwrap_or_default();
        let planner = unsafe { &*(handle as *const RecipePlanner) };
        let res = planner.solve(&inv, available_emc, target, count);
        let Ok(bytes) = serde_json::to_vec(&res) else {
            return -4;
        };
        unsafe { write_bytes(&bytes, out_json_ptr, out_cap) }
    })
    .unwrap_or(-1)
}

// =========================================================================
// Episodic Memory & Voyager Skills FFM API (bot-memory)
// =========================================================================

#[no_mangle]
pub extern "C" fn mt_mem_create() -> u64 {
    catch_unwind(|| Box::into_raw(Box::new(MemoryStore::new())) as u64).unwrap_or(0)
}

#[no_mangle]
pub extern "C" fn mt_mem_destroy(handle: u64) {
    if handle == 0 {
        return;
    }
    let _ = catch_unwind(|| unsafe { drop(Box::from_raw(handle as *mut MemoryStore)) });
}

#[no_mangle]
pub extern "C" fn mt_mem_add(
    handle: u64,
    bot_ptr: *const u8,
    bot_len: usize,
    kind_ptr: *const u8,
    kind_len: usize,
    text_ptr: *const u8,
    text_len: usize,
    x: i32,
    y: i32,
    z: i32,
    importance: f32,
) -> i64 {
    catch_unwind(|| {
        if handle == 0 {
            return -1;
        }
        let Some(bot) = (unsafe { read_utf8(bot_ptr, bot_len) }) else { return -2 };
        let Some(kind) = (unsafe { read_utf8(kind_ptr, kind_len) }) else { return -3 };
        let Some(text) = (unsafe { read_utf8(text_ptr, text_len) }) else { return -4 };
        let store = unsafe { &mut *(handle as *mut MemoryStore) };
        store.add_memory(bot, kind, text, x, y, z, importance) as i64
    })
    .unwrap_or(-1)
}

#[no_mangle]
pub extern "C" fn mt_mem_query(
    handle: u64,
    bot_ptr: *const u8,
    bot_len: usize,
    query_ptr: *const u8,
    query_len: usize,
    top_k: u32,
    out_json_ptr: *mut u8,
    out_cap: usize,
) -> i32 {
    catch_unwind(|| {
        if handle == 0 {
            return -1;
        }
        let Some(bot) = (unsafe { read_utf8(bot_ptr, bot_len) }) else { return -2 };
        let Some(query) = (unsafe { read_utf8(query_ptr, query_len) }) else { return -3 };
        let store = unsafe { &*(handle as *const MemoryStore) };
        let hits = store.query_memories(bot, query, (top_k as usize).clamp(1, 32));
        let Ok(bytes) = serde_json::to_vec(&hits) else { return -4 };
        unsafe { write_bytes(&bytes, out_json_ptr, out_cap) }
    })
    .unwrap_or(-1)
}

#[no_mangle]
pub extern "C" fn mt_mem_save_skill(
    handle: u64,
    name_ptr: *const u8,
    name_len: usize,
    desc_ptr: *const u8,
    desc_len: usize,
    steps_ptr: *const u8,
    steps_len: usize,
) -> i32 {
    catch_unwind(|| {
        if handle == 0 {
            return -1;
        }
        let Some(name) = (unsafe { read_utf8(name_ptr, name_len) }) else { return -2 };
        let Some(desc) = (unsafe { read_utf8(desc_ptr, desc_len) }) else { return -3 };
        let Some(steps) = (unsafe { read_utf8(steps_ptr, steps_len) }) else { return -4 };
        let store = unsafe { &mut *(handle as *mut MemoryStore) };
        store.save_skill(name, desc, steps);
        0
    })
    .unwrap_or(-1)
}

#[no_mangle]
pub extern "C" fn mt_mem_find_skill(
    handle: u64,
    query_ptr: *const u8,
    query_len: usize,
    out_json_ptr: *mut u8,
    out_cap: usize,
) -> i32 {
    catch_unwind(|| {
        if handle == 0 {
            return -1;
        }
        let Some(query) = (unsafe { read_utf8(query_ptr, query_len) }) else { return -2 };
        let store = unsafe { &*(handle as *const MemoryStore) };
        let Some(skill) = store.find_best_skill(query) else { return 0 };
        let Ok(bytes) = serde_json::to_vec(&skill) else { return -4 };
        unsafe { write_bytes(&bytes, out_json_ptr, out_cap) }
    })
    .unwrap_or(-1)
}

// =========================================================================
// Voice DSP FFM API (bot-voice)
// =========================================================================

#[no_mangle]
pub extern "C" fn mt_voice_create() -> u64 {
    catch_unwind(|| Box::into_raw(Box::new(VoiceBuffer::default())) as u64).unwrap_or(0)
}

#[no_mangle]
pub extern "C" fn mt_voice_destroy(handle: u64) {
    if handle == 0 {
        return;
    }
    let _ = catch_unwind(|| unsafe { drop(Box::from_raw(handle as *mut VoiceBuffer)) });
}

#[no_mangle]
pub extern "C" fn mt_voice_push_pcm48k(handle: u64, pcm_ptr: *const i16, sample_count: usize) -> i32 {
    catch_unwind(|| {
        if handle == 0 || pcm_ptr.is_null() {
            return -1;
        }
        let vb = unsafe { &mut *(handle as *mut VoiceBuffer) };
        let samples = unsafe { slice::from_raw_parts(pcm_ptr, sample_count) };
        if vb.push_pcm48k(samples) { 1 } else { 0 }
    })
    .unwrap_or(-1)
}

#[no_mangle]
pub extern "C" fn mt_voice_drain_pcm16k(handle: u64, out_ptr: *mut i16, out_cap: usize) -> i32 {
    catch_unwind(|| {
        if handle == 0 || out_ptr.is_null() || out_cap == 0 {
            return -1;
        }
        let vb = unsafe { &mut *(handle as *mut VoiceBuffer) };
        let samples = vb.drain_pcm16k();
        let n = samples.len().min(out_cap);
        unsafe { std::ptr::copy_nonoverlapping(samples.as_ptr(), out_ptr, n) };
        n as i32
    })
    .unwrap_or(-1)
}

// =========================================================================
// Path Tracer Engine FFM API (pt-engine)
// =========================================================================

#[no_mangle]
pub extern "C" fn mt_pt_create() -> u64 {
    catch_unwind(|| Box::into_raw(Box::new(PtWorldMesher::new())) as u64).unwrap_or(0)
}

#[no_mangle]
pub extern "C" fn mt_pt_destroy(handle: u64) {
    if handle == 0 {
        return;
    }
    let _ = catch_unwind(|| unsafe { drop(Box::from_raw(handle as *mut PtWorldMesher)) });
}

#[no_mangle]
pub extern "C" fn mt_pt_probe_vulkan(out_json_ptr: *mut u8, out_cap: usize) -> i32 {
    catch_unwind(|| {
        let info = probe_vulkan();
        let Ok(bytes) = serde_json::to_vec(&info) else { return -2 };
        unsafe { write_bytes(&bytes, out_json_ptr, out_cap) }
    })
    .unwrap_or(-1)
}

#[no_mangle]
pub extern "C" fn mt_pt_pack_section(
    handle: u64,
    cx: i32,
    cy: i32,
    cz: i32,
    block_ids_ptr: *const u32,
    meta_ptr: *const u16,
    len: usize,
    out_aabb_ptr: *mut PackedAabb,
    out_cap: usize,
) -> i32 {
    catch_unwind(|| {
        if handle == 0 || block_ids_ptr.is_null() || meta_ptr.is_null() || out_aabb_ptr.is_null() || len != 4096 {
            return -1;
        }
        let mesher = unsafe { &mut *(handle as *mut PtWorldMesher) };
        let ids = unsafe { slice::from_raw_parts(block_ids_ptr, len) };
        let meta = unsafe { slice::from_raw_parts(meta_ptr, len) };
        let boxes = mesher.pack_section(cx, cy, cz, ids, meta);
        let n = boxes.len().min(out_cap);
        unsafe { std::ptr::copy_nonoverlapping(boxes.as_ptr(), out_aabb_ptr, n) };
        n as i32
    })
    .unwrap_or(-1)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn ffi_abi_roundtrip_smoke() {
        assert_eq!(mt_abi_version(), 1);
        let mut buf = [0u8; 4096];
        let n = mt_pt_probe_vulkan(buf.as_mut_ptr(), buf.len());
        assert!(n > 10);
        let s = str::from_utf8(&buf[..n as usize]).unwrap();
        assert!(s.contains("recommended_path"));
    }
}
