use rustc_hash::{FxHashMap, FxHasher};
use serde::{Deserialize, Serialize};
use std::hash::Hasher;

const EMBED_DIM: usize = 128;

fn zero_vec() -> [f32; EMBED_DIM] {
    [0.0f32; EMBED_DIM]
}

#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct MemoryEntry {
    pub id: u64,
    pub bot: String,
    /// e.g. "episode", "reflection", "waypoint", "machine", "preference"
    pub kind: String,
    pub text: String,
    pub x: i32,
    pub y: i32,
    pub z: i32,
    pub importance: f32,
    pub timestamp: u64,
    #[serde(skip, default = "zero_vec")]
    vec: [f32; EMBED_DIM],
}

#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct MemoryHit {
    pub id: u64,
    pub kind: String,
    pub text: String,
    pub x: i32,
    pub y: i32,
    pub z: i32,
    pub score: f32,
}

#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct SkillMacro {
    pub name: String,
    pub description: String,
    pub steps_json: String,
    pub uses: u32,
    #[serde(skip, default = "zero_vec")]
    vec: [f32; EMBED_DIM],
}

/// Fast zero-allocation deterministic local text embedder (FxHash token + char trigram hashing).
/// Executes in <1 microsecond per query with zero heap allocations.
pub fn embed_text(text: &str) -> [f32; EMBED_DIM] {
    let mut v = [0.0f32; EMBED_DIM];
    let mut word_buf = [0u8; 64];
    let mut wlen = 0usize;

    let flush = |buf: &[u8], len: usize, v: &mut [f32; EMBED_DIM]| {
        if len < 2 {
            return;
        }
        let slice = &buf[..len];
        hash_add_bytes(v, slice, 2.0);
        if len >= 3 {
            for win in slice.windows(3) {
                hash_add_bytes(v, win, 1.0);
            }
        }
    };

    for &b in text.as_bytes() {
        let lower = b.to_ascii_lowercase();
        let keep = lower.is_ascii_alphanumeric() || lower == b'_' || lower == b':';
        if keep {
            if wlen < word_buf.len() {
                word_buf[wlen] = lower;
                wlen += 1;
            }
        } else if wlen > 0 {
            flush(&word_buf, wlen, &mut v);
            wlen = 0;
        }
    }
    if wlen > 0 {
        flush(&word_buf, wlen, &mut v);
    }

    let mut norm_sq = 0.0f32;
    for &x in &v {
        norm_sq += x * x;
    }
    let norm = norm_sq.sqrt();
    if norm > 1e-6 {
        let inv = 1.0 / norm;
        for x in &mut v {
            *x *= inv;
        }
    }
    v
}

#[inline(always)]
fn hash_add_bytes(v: &mut [f32; EMBED_DIM], bytes: &[u8], weight: f32) {
    let mut h = FxHasher::default();
    h.write(bytes);
    let hash = h.finish();
    let idx = (hash as usize) & (EMBED_DIM - 1);
    let sign = if (hash >> 63) == 0 { 1.0 } else { -1.0 };
    v[idx] += sign * weight;
}

#[inline(always)]
fn cosine(a: &[f32; EMBED_DIM], b: &[f32; EMBED_DIM]) -> f32 {
    let mut s0 = 0.0f32;
    let mut s1 = 0.0f32;
    let mut s2 = 0.0f32;
    let mut s3 = 0.0f32;
    let mut i = 0;
    while i < EMBED_DIM {
        s0 += a[i] * b[i];
        s1 += a[i + 1] * b[i + 1];
        s2 += a[i + 2] * b[i + 2];
        s3 += a[i + 3] * b[i + 3];
        i += 4;
    }
    (s0 + s1) + (s2 + s3)
}

/// Episodic Memory + Failure Reflection + Voyager Skill Library store.
#[derive(Default, Serialize, Deserialize)]
pub struct MemoryStore {
    next_id: u64,
    clock: u64,
    entries: Vec<MemoryEntry>,
    skills: FxHashMap<String, SkillMacro>,
}

impl MemoryStore {
    pub fn new() -> Self {
        Self::default()
    }

    pub fn add_memory(
        &mut self,
        bot: &str,
        kind: &str,
        text: &str,
        x: i32,
        y: i32,
        z: i32,
        importance: f32,
    ) -> u64 {
        self.next_id += 1;
        self.clock += 1;
        let id = self.next_id;
        let vec = embed_text(&format!("{} {}", kind, text));
        self.entries.push(MemoryEntry {
            id,
            bot: bot.to_string(),
            kind: kind.to_string(),
            text: text.to_string(),
            x,
            y,
            z,
            importance: importance.clamp(0.1, 5.0),
            timestamp: self.clock,
            vec,
        });
        // Keep store bounded per bot to prevent unbounded memory growth
        if self.entries.len() > 4096 {
            self.entries.drain(0..512);
        }
        id
    }

    /// Zero-copy top-K scan: never clones Strings for non-winning entries.
    pub fn query_memories(&self, bot: &str, query: &str, top_k: usize) -> Vec<MemoryHit> {
        if top_k == 0 || self.entries.is_empty() {
            return Vec::new();
        }
        let qv = embed_text(query);
        let inv_now = 0.5 / (self.clock.max(1) as f32);
        let any_bot = bot.is_empty();

        let mut best: Vec<(f32, usize)> = Vec::with_capacity(top_k + 1);
        let mut min_score = 0.05f32;

        for (idx, e) in self.entries.iter().enumerate() {
            if !any_bot && e.bot != bot && e.bot != "*" {
                continue;
            }
            let sim = cosine(&qv, &e.vec);
            if sim <= 0.0 {
                continue;
            }
            let recency = 0.5 + (e.timestamp as f32) * inv_now;
            let refl_boost = if e.kind == "reflection" { 1.25 } else { 1.0 };
            let score = sim * e.importance * recency * refl_boost;
            if score <= min_score {
                continue;
            }
            let pos = best
                .iter()
                .position(|&(s, _)| score > s)
                .unwrap_or(best.len());
            if pos < top_k {
                best.insert(pos, (score, idx));
                if best.len() > top_k {
                    best.pop();
                }
                if best.len() == top_k {
                    min_score = best[top_k - 1].0;
                }
            }
        }

        best.into_iter()
            .map(|(score, idx)| {
                let e = &self.entries[idx];
                MemoryHit {
                    id: e.id,
                    kind: e.kind.clone(),
                    text: e.text.clone(),
                    x: e.x,
                    y: e.y,
                    z: e.z,
                    score,
                }
            })
            .collect()
    }

    pub fn save_skill(&mut self, name: &str, description: &str, steps_json: &str) {
        let vec = embed_text(&format!("{} {}", name, description));
        let uses = self.skills.get(name).map(|s| s.uses + 1).unwrap_or(1);
        self.skills.insert(
            name.to_string(),
            SkillMacro {
                name: name.to_string(),
                description: description.to_string(),
                steps_json: steps_json.to_string(),
                uses,
                vec,
            },
        );
    }

    pub fn find_best_skill(&self, query: &str) -> Option<SkillMacro> {
        let qv = embed_text(query);
        self.skills
            .values()
            .map(|s| (cosine(&qv, &s.vec), s))
            .filter(|(sim, _)| *sim > 0.15)
            .max_by(|(a, _), (b, _)| a.total_cmp(b))
            .map(|(_, s)| s.clone())
    }

    pub fn to_json(&self) -> Result<String, serde_json::Error> {
        serde_json::to_string(self)
    }

    pub fn from_json(json: &str) -> Result<Self, serde_json::Error> {
        let mut store: Self = serde_json::from_str(json)?;
        for e in &mut store.entries {
            e.vec = embed_text(&format!("{} {}", e.kind, e.text));
        }
        for s in store.skills.values_mut() {
            s.vec = embed_text(&format!("{} {}", s.name, s.description));
        }
        Ok(store)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn recalls_relevant_machine_and_reflection_memories() {
        let mut store = MemoryStore::new();
        store.add_memory("Ada", "waypoint", "Mekanism fission reactor cooling tower", 120, 64, -40, 1.5);
        store.add_memory("Ada", "reflection", "Mekanism enrichment chamber failed because power was 0 FE", 12, 64, 8, 2.0);
        store.add_memory("Ada", "episode", "Planted wheat near the river", -50, 63, 20, 1.0);

        let hits = store.query_memories("Ada", "mekanism enrichment chamber power", 2);
        assert!(!hits.is_empty());
        assert_eq!(hits[0].kind, "reflection");
        assert!(hits[0].text.contains("0 FE"));
    }

    #[test]
    fn voyager_skill_library_matches_and_roundtrips() {
        let mut store = MemoryStore::new();
        store.save_skill(
            "setup_create_mill",
            "Place waterwheel and millstone for early Create ore crushing",
            "[{\"op\":\"place\",\"block\":\"create:water_wheel\"}]",
        );
        let json = store.to_json().unwrap();
        let loaded = MemoryStore::from_json(&json).unwrap();
        let skill = loaded.find_best_skill("create waterwheel ore crushing").unwrap();
        assert_eq!(skill.name, "setup_create_mill");
    }
}
