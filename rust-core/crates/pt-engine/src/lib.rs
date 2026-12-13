use rayon::prelude::*;
use rustc_hash::FxHashMap;
use serde::{Deserialize, Serialize};
use std::ffi::CStr;

/// Packed AABB emitted by greedy 3D chunk-section meshing for Vulkan BLAS acceleration structures.
/// Layout is C-ABI stable (16 bytes) for zero-copy Java 21 FFM `MemorySegment` transfer.
#[repr(C)]
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct PackedAabb {
    pub min_x: u8,
    pub min_y: u8,
    pub min_z: u8,
    pub max_x: u8,
    pub max_y: u8,
    pub max_z: u8,
    pub material_flags: u8,
    pub emission: u8,
    pub block_id: u32,
    pub light_packed: u32,
}

#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct VulkanDeviceInfo {
    pub vulkan_available: bool,
    pub device_name: String,
    pub api_version: String,
    pub supports_hw_rt: bool,
    pub supports_ser: bool,
    pub recommended_path: String,
    pub note: String,
}

#[derive(Default)]
pub struct PtWorldMesher {
    sections: FxHashMap<(i32, i32, i32), Vec<PackedAabb>>,
}

impl PtWorldMesher {
    pub fn new() -> Self {
        Self::default()
    }

    pub fn section_count(&self) -> usize {
        self.sections.len()
    }

    /// Greedy 3D AABB packer for a 16x16x16 chunk section.
    /// Merges adjacent identical non-air voxels along X -> Z -> Y, dramatically cutting Vulkan BLAS primitive count.
    pub fn pack_section(
        &mut self,
        cx: i32,
        cy: i32,
        cz: i32,
        block_ids: &[u32],
        meta_emission: &[u16],
    ) -> Vec<PackedAabb> {
        if block_ids.len() != 4096 || meta_emission.len() != 4096 {
            return Vec::new();
        }
        let mut visited = [false; 4096];
        let mut out = Vec::with_capacity(256);

        let idx = |x: usize, y: usize, z: usize| -> usize { (y << 8) | (z << 4) | x };

        for y in 0..16 {
            for z in 0..16 {
                for x in 0..16 {
                    let i0 = idx(x, y, z);
                    let bid = block_ids[i0];
                    if bid == 0 || visited[i0] {
                        continue;
                    }
                    let me = meta_emission[i0];

                    // Expand along +X
                    let mut w = 1usize;
                    while x + w < 16 {
                        let ii = idx(x + w, y, z);
                        if visited[ii] || block_ids[ii] != bid || meta_emission[ii] != me {
                            break;
                        }
                        w += 1;
                    }

                    // Expand along +Z
                    let mut d = 1usize;
                    'z_loop: while z + d < 16 {
                        for dx in 0..w {
                            let ii = idx(x + dx, y, z + d);
                            if visited[ii] || block_ids[ii] != bid || meta_emission[ii] != me {
                                break 'z_loop;
                            }
                        }
                        d += 1;
                    }

                    // Expand along +Y
                    let mut h = 1usize;
                    'y_loop: while y + h < 16 {
                        for dz in 0..d {
                            for dx in 0..w {
                                let ii = idx(x + dx, y + h, z + dz);
                                if visited[ii] || block_ids[ii] != bid || meta_emission[ii] != me {
                                    break 'y_loop;
                                }
                            }
                        }
                        h += 1;
                    }

                    for dy in 0..h {
                        for dz in 0..d {
                            for dx in 0..w {
                                visited[idx(x + dx, y + dy, z + dz)] = true;
                            }
                        }
                    }

                    out.push(PackedAabb {
                        min_x: x as u8,
                        min_y: y as u8,
                        min_z: z as u8,
                        max_x: (x + w) as u8,
                        max_y: (y + h) as u8,
                        max_z: (z + d) as u8,
                        material_flags: (me & 0xFF) as u8,
                        emission: ((me >> 8) & 0xFF) as u8,
                        block_id: bid,
                        light_packed: 0,
                    });
                }
            }
        }

        self.sections.insert((cx, cy, cz), out.clone());
        out
    }

    /// Parallel batch packing across dirty sections using Rayon.
    pub fn pack_sections_parallel(
        &mut self,
        batch: &[(i32, i32, i32, &[u32], &[u16])],
    ) -> usize {
        let built: Vec<((i32, i32, i32), Vec<PackedAabb>)> = batch
            .par_iter()
            .map(|&(cx, cy, cz, ids, meta)| {
                let mut tmp = PtWorldMesher::new();
                let boxes = tmp.pack_section(cx, cy, cz, ids, meta);
                ((cx, cy, cz), boxes)
            })
            .collect();
        let mut total = 0usize;
        for (k, v) in built {
            total += v.len();
            self.sections.insert(k, v);
        }
        total
    }
}

/// Probes the local GPU via `ash` Vulkan loader for VK_KHR_ray_tracing_pipeline & NVIDIA SER.
/// Never panics on headless or non-Vulkan systems; returns recommended RenderPath ("B" vs "A").
pub fn probe_vulkan() -> VulkanDeviceInfo {
    let entry = match unsafe { ash::Entry::load() } {
        Ok(e) => e,
        Err(err) => {
            return VulkanDeviceInfo {
                vulkan_available: false,
                device_name: "none".into(),
                api_version: "0.0.0".into(),
                supports_hw_rt: false,
                supports_ser: false,
                recommended_path: "A".into(),
                note: format!("Vulkan loader unavailable ({}); use Path A (Iris + Rethinking Voxels)", err),
            };
        }
    };

    let app_info = ash::vk::ApplicationInfo::default().api_version(ash::vk::make_api_version(0, 1, 2, 0));
    let create_info = ash::vk::InstanceCreateInfo::default().application_info(&app_info);
    let instance = match unsafe { entry.create_instance(&create_info, None) } {
        Ok(inst) => inst,
        Err(err) => {
            return VulkanDeviceInfo {
                vulkan_available: false,
                device_name: "none".into(),
                api_version: "0.0.0".into(),
                supports_hw_rt: false,
                supports_ser: false,
                recommended_path: "A".into(),
                note: format!("Vulkan instance creation failed ({:?}); use Path A", err),
            };
        }
    };

    let mut best: Option<VulkanDeviceInfo> = None;
    if let Ok(devices) = unsafe { instance.enumerate_physical_devices() } {
        for pdev in devices {
            let props = unsafe { instance.get_physical_device_properties(pdev) };
            let name = unsafe { CStr::from_ptr(props.device_name.as_ptr()) }
                .to_string_lossy()
                .into_owned();
            let api = format!(
                "{}.{}.{}",
                ash::vk::api_version_major(props.api_version),
                ash::vk::api_version_minor(props.api_version),
                ash::vk::api_version_patch(props.api_version)
            );
            let exts = unsafe { instance.enumerate_device_extension_properties(pdev) }.unwrap_or_default();
            let has_ext = |target: &str| {
                exts.iter().any(|e| {
                    unsafe { CStr::from_ptr(e.extension_name.as_ptr()) }
                        .to_str()
                        .map(|s| s == target)
                        .unwrap_or(false)
                })
            };
            let hw_rt = has_ext("VK_KHR_ray_tracing_pipeline") && has_ext("VK_KHR_acceleration_structure");
            let ser = has_ext("VK_NV_ray_tracing_invocation_reorder");
            let info = VulkanDeviceInfo {
                vulkan_available: true,
                device_name: name,
                api_version: api,
                supports_hw_rt: hw_rt,
                supports_ser: ser,
                recommended_path: if hw_rt { "B".into() } else { "A".into() },
                note: if hw_rt {
                    "Hardware Vulkan RT supported (Path B ready)".into()
                } else {
                    "Vulkan available without hardware RT cores; compute PT or Path A (Iris) recommended".into()
                },
            };
            let replace = match &best {
                None => true,
                Some(b) => info.supports_hw_rt && !b.supports_hw_rt,
            };
            if replace {
                best = Some(info);
            }
        }
    }

    unsafe { instance.destroy_instance(None) };

    best.unwrap_or_else(|| VulkanDeviceInfo {
        vulkan_available: false,
        device_name: "none".into(),
        api_version: "0.0.0".into(),
        supports_hw_rt: false,
        supports_ser: false,
        recommended_path: "A".into(),
        note: "No Vulkan physical devices enumerated; use Path A".into(),
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn greedy_aabb_packer_collapses_solid_cube_to_one_primitive() {
        let mut mesher = PtWorldMesher::new();
        let ids = vec![1u32; 4096];
        let meta = vec![0u16; 4096];
        let boxes = mesher.pack_section(0, 4, 0, &ids, &meta);
        assert_eq!(boxes.len(), 1);
        assert_eq!(boxes[0].min_x, 0);
        assert_eq!(boxes[0].max_x, 16);
        assert_eq!(boxes[0].max_y, 16);
        assert_eq!(boxes[0].max_z, 16);
    }

    #[test]
    fn greedy_aabb_packer_preserves_exact_voxel_coverage() {
        let mut mesher = PtWorldMesher::new();
        let mut ids = vec![0u32; 4096];
        let mut meta = vec![0u16; 4096];
        for y in 0..4 {
            for z in 0..16 {
                for x in 0..16 {
                    let i = (y << 8) | (z << 4) | x;
                    ids[i] = if (x + z) % 5 == 0 { 89 } else { 1 };
                    meta[i] = if ids[i] == 89 { 15 << 8 } else { 0 };
                }
            }
        }
        let boxes = mesher.pack_section(1, 2, 3, &ids, &meta);
        assert!(boxes.len() < 4 * 16 * 16);
        // Reconstruct voxel grid from AABBs and verify 100% bit-for-bit equivalence
        let mut recon = vec![0u32; 4096];
        for b in &boxes {
            for y in b.min_y..b.max_y {
                for z in b.min_z..b.max_z {
                    for x in b.min_x..b.max_x {
                        let i = ((y as usize) << 8) | ((z as usize) << 4) | (x as usize);
                        assert_eq!(recon[i], 0, "overlapping AABB emitted!");
                        recon[i] = b.block_id;
                    }
                }
            }
        }
        assert_eq!(recon, ids);
    }

    #[test]
    fn vulkan_probe_is_total_and_never_panics() {
        let info = probe_vulkan();
        assert!(info.recommended_path == "A" || info.recommended_path == "B");
    }
}
