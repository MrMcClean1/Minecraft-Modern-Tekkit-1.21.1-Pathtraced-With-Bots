use rustc_hash::FxHashMap;
use serde::{Deserialize, Serialize};

#[derive(Clone, Debug, Serialize, Deserialize, PartialEq, Eq)]
pub struct Ingredient {
    pub item: String,
    pub count: u32,
}

#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct Recipe {
    pub id: String,
    /// e.g. "crafting", "smelting", "create:milling", "mekanism:enriching", "ae2:inscriber"
    pub machine: String,
    pub output: String,
    pub output_count: u32,
    pub inputs: Vec<Ingredient>,
}

#[derive(Clone, Debug, Default, Serialize, Deserialize)]
pub struct RecipeDatabase {
    pub recipes: Vec<Recipe>,
    /// Optional ProjectE EMC values per item id ("minecraft:diamond" -> 8192).
    #[serde(default)]
    pub emc_values: FxHashMap<String, u64>,
}

#[derive(Clone, Debug, Serialize, Deserialize, PartialEq, Eq)]
pub struct PlanStep {
    pub action: String,
    pub machine: String,
    pub recipe_id: String,
    pub output: String,
    pub times: u32,
    pub produced: u32,
}

#[derive(Clone, Debug, Serialize, Deserialize, PartialEq, Eq)]
pub struct PlanResult {
    pub solvable: bool,
    pub target: String,
    pub requested: u32,
    pub steps: Vec<PlanStep>,
    pub missing_raw: Vec<Ingredient>,
    pub emc_used: u64,
}

#[derive(Clone)]
struct CompactRecipe {
    orig_idx: usize,
    output: u32,
    output_count: u32,
    inputs: Vec<(u32, u32)>,
    is_reversible_unpack: bool,
}

#[derive(Clone, Copy)]
enum CompactStep {
    Emc { item: u32, count: u32 },
    Craft { recipe_idx: usize, output: u32, times: u32, produced: u32 },
}

/// Interned integer-indexed Recipe-DAG + GOAP planner with precomputed reversible-unpack
/// cycle guards and ProjectE EMC shortcuts (zero String allocations during search).
#[derive(Default)]
pub struct RecipePlanner {
    recipes: Vec<Recipe>,
    compact: Vec<CompactRecipe>,
    item_to_id: FxHashMap<String, u32>,
    id_to_item: Vec<String>,
    by_output: Vec<Vec<usize>>,
    emc: Vec<u64>,
}

impl RecipePlanner {
    pub fn new() -> Self {
        Self::default()
    }

    fn intern(&mut self, name: &str) -> u32 {
        if let Some(&id) = self.item_to_id.get(name) {
            return id;
        }
        let id = self.id_to_item.len() as u32;
        self.id_to_item.push(name.to_string());
        self.item_to_id.insert(name.to_string(), id);
        self.by_output.push(Vec::new());
        self.emc.push(0);
        id
    }

    pub fn load_database(&mut self, db: RecipeDatabase) -> usize {
        self.recipes = db.recipes;
        self.compact.clear();
        self.item_to_id.clear();
        self.id_to_item.clear();
        self.by_output.clear();
        self.emc.clear();

        let recipe_count = self.recipes.len();
        self.compact.reserve(recipe_count);

        for idx in 0..recipe_count {
            let output_count = self.recipes[idx].output_count;
            if output_count == 0 {
                continue;
            }
            let out_name = self.recipes[idx].output.clone();
            let out_id = self.intern(&out_name);
            let mut inputs = Vec::with_capacity(self.recipes[idx].inputs.len());
            for j in 0..self.recipes[idx].inputs.len() {
                let in_name = self.recipes[idx].inputs[j].item.clone();
                let in_cnt = self.recipes[idx].inputs[j].count;
                let in_id = self.intern(&in_name);
                inputs.push((in_id, in_cnt));
            }
            let cidx = self.compact.len();
            self.by_output[out_id as usize].push(cidx);
            self.compact.push(CompactRecipe {
                orig_idx: idx,
                output: out_id,
                output_count,
                inputs,
                is_reversible_unpack: false,
            });
        }

        for (item, val) in db.emc_values {
            let id = self.intern(&item);
            self.emc[id as usize] = val;
        }

        // Precompute reversible storage-block unpack flags ONCE at load time (O(1) during solve!)
        for cidx in 0..self.compact.len() {
            if self.compact[cidx].inputs.len() == 1 {
                let (in_id, in_cnt) = self.compact[cidx].inputs[0];
                let out_id = self.compact[cidx].output;
                let out_cnt = self.compact[cidx].output_count;
                if out_cnt > in_cnt {
                    let rev = self.by_output[in_id as usize].iter().any(|&ri| {
                        self.compact[ri].inputs.iter().any(|&(ring, _)| ring == out_id)
                    });
                    self.compact[cidx].is_reversible_unpack = rev;
                }
            }
        }

        self.recipes.len()
    }

    pub fn recipe_count(&self) -> usize {
        self.recipes.len()
    }

    /// Computes a deterministic, cycle-safe multi-step crafting plan from current inventory + optional EMC budget.
    pub fn solve(
        &self,
        inventory: &FxHashMap<String, u32>,
        available_emc: u64,
        target: &str,
        count: u32,
    ) -> PlanResult {
        if count == 0 {
            return PlanResult {
                solvable: true,
                target: target.to_string(),
                requested: 0,
                steps: vec![],
                missing_raw: vec![],
                emc_used: 0,
            };
        }

        let Some(&target_id) = self.item_to_id.get(target) else {
            let have = *inventory.get(target).unwrap_or(&0);
            let miss = count.saturating_sub(have);
            return PlanResult {
                solvable: miss == 0,
                target: target.to_string(),
                requested: count,
                steps: vec![],
                missing_raw: if miss > 0 {
                    vec![Ingredient {
                        item: target.to_string(),
                        count: miss,
                    }]
                } else {
                    vec![]
                },
                emc_used: 0,
            };
        };

        let mut stock: FxHashMap<u32, u32> = FxHashMap::default();
        stock.reserve(inventory.len());
        for (k, &v) in inventory {
            if v > 0 {
                if let Some(&id) = self.item_to_id.get(k) {
                    stock.insert(id, v);
                }
            }
        }

        let mut emc_left = available_emc;
        let mut csteps: Vec<CompactStep> = Vec::with_capacity(16);
        let mut missing: FxHashMap<u32, u32> = FxHashMap::default();
        let mut visiting = vec![false; self.id_to_item.len()];

        self.acquire(
            target_id,
            count,
            &mut stock,
            &mut emc_left,
            &mut csteps,
            &mut missing,
            &mut visiting,
            0,
        );

        let steps = csteps
            .into_iter()
            .map(|cs| match cs {
                CompactStep::Emc { item, count } => {
                    let name = &self.id_to_item[item as usize];
                    PlanStep {
                        action: "transmute_emc".to_string(),
                        machine: "projecte:transmutation_table".to_string(),
                        recipe_id: format!("emc:{}", name),
                        output: name.clone(),
                        times: count,
                        produced: count,
                    }
                }
                CompactStep::Craft {
                    recipe_idx,
                    output,
                    times,
                    produced,
                } => {
                    let orig = &self.recipes[self.compact[recipe_idx].orig_idx];
                    PlanStep {
                        action: "craft".to_string(),
                        machine: orig.machine.clone(),
                        recipe_id: orig.id.clone(),
                        output: self.id_to_item[output as usize].clone(),
                        times,
                        produced,
                    }
                }
            })
            .collect();

        let mut missing_raw: Vec<Ingredient> = missing
            .into_iter()
            .filter(|(_, c)| *c > 0)
            .map(|(id, count)| Ingredient {
                item: self.id_to_item[id as usize].clone(),
                count,
            })
            .collect();
        missing_raw.sort_by(|a, b| a.item.cmp(&b.item));

        PlanResult {
            solvable: missing_raw.is_empty(),
            target: target.to_string(),
            requested: count,
            steps,
            missing_raw,
            emc_used: available_emc.saturating_sub(emc_left),
        }
    }

    #[allow(clippy::too_many_arguments)]
    fn acquire(
        &self,
        item: u32,
        need: u32,
        stock: &mut FxHashMap<u32, u32>,
        emc_left: &mut u64,
        steps: &mut Vec<CompactStep>,
        missing: &mut FxHashMap<u32, u32>,
        visiting: &mut [bool],
        depth: usize,
    ) -> bool {
        let have = stock.get(&item).copied().unwrap_or(0);
        if have >= need {
            *stock.get_mut(&item).unwrap() -= need;
            return true;
        }
        if have > 0 {
            stock.insert(item, 0);
        }
        let shortfall = need - have;

        // 1. ProjectE EMC transmutation shortcut
        let unit_emc = self.emc[item as usize];
        if unit_emc > 0 {
            let total_emc = unit_emc.saturating_mul(shortfall as u64);
            if *emc_left >= total_emc {
                *emc_left -= total_emc;
                steps.push(CompactStep::Emc {
                    item,
                    count: shortfall,
                });
                return true;
            }
        }

        // 2. Integer-indexed recipe search (zero String clones!)
        if depth < 16 && !visiting[item as usize] {
            let indices = &self.by_output[item as usize];
            if !indices.is_empty() {
                visiting[item as usize] = true;

                let mut best_attempt: Option<(
                    u32,
                    FxHashMap<u32, u32>,
                    u64,
                    Vec<CompactStep>,
                    FxHashMap<u32, u32>,
                )> = None;

                for &cidx in indices {
                    let recipe = &self.compact[cidx];
                    if recipe
                        .inputs
                        .iter()
                        .any(|&(in_id, _)| in_id == item || visiting[in_id as usize])
                    {
                        continue;
                    }
                    let times = shortfall.div_ceil(recipe.output_count);
                    let mut sim_stock = stock.clone();
                    let mut sim_emc = *emc_left;
                    let mut sim_steps = Vec::new();
                    let mut sim_missing = FxHashMap::default();
                    let mut branch_valid = true;

                    for &(in_id, in_cnt) in &recipe.inputs {
                        if !self.acquire(
                            in_id,
                            in_cnt.saturating_mul(times),
                            &mut sim_stock,
                            &mut sim_emc,
                            &mut sim_steps,
                            &mut sim_missing,
                            visiting,
                            depth + 1,
                        ) {
                            branch_valid = false;
                            break;
                        }
                    }
                    if !branch_valid {
                        continue;
                    }
                    if recipe.is_reversible_unpack && !sim_missing.is_empty() {
                        continue;
                    }

                    let produced = times.saturating_mul(recipe.output_count);
                    let surplus = produced - shortfall;
                    if surplus > 0 {
                        *sim_stock.entry(item).or_insert(0) += surplus;
                    }
                    sim_steps.push(CompactStep::Craft {
                        recipe_idx: cidx,
                        output: item,
                        times,
                        produced,
                    });

                    let miss_score: u32 = sim_missing.values().copied().sum();
                    let step_count = sim_steps.len();
                    let better = match &best_attempt {
                        None => true,
                        Some((best_miss, _, _, best_steps, _)) => {
                            miss_score < *best_miss
                                || (miss_score == *best_miss && step_count < best_steps.len())
                        }
                    };
                    if better {
                        best_attempt = Some((miss_score, sim_stock, sim_emc, sim_steps, sim_missing));
                        if miss_score == 0 && step_count <= 2 {
                            break;
                        }
                    }
                }

                visiting[item as usize] = false;

                if let Some((_, sim_stock, sim_emc, sim_steps, sim_missing)) = best_attempt {
                    *stock = sim_stock;
                    *emc_left = sim_emc;
                    steps.extend(sim_steps);
                    for (k, v) in sim_missing {
                        *missing.entry(k).or_insert(0) += v;
                    }
                    return true;
                }
            }
        }

        // 3. Leaf raw resource needed
        *missing.entry(item).or_insert(0) += shortfall;
        true
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn sample_db() -> RecipeDatabase {
        let mut emc = FxHashMap::default();
        emc.insert("minecraft:iron_ingot".into(), 256);
        emc.insert("minecraft:redstone".into(), 64);

        RecipeDatabase {
            recipes: vec![
                Recipe {
                    id: "vanilla:planks".into(),
                    machine: "crafting".into(),
                    output: "minecraft:oak_planks".into(),
                    output_count: 4,
                    inputs: vec![Ingredient { item: "minecraft:oak_log".into(), count: 1 }],
                },
                Recipe {
                    id: "vanilla:furnace".into(),
                    machine: "crafting".into(),
                    output: "minecraft:furnace".into(),
                    output_count: 1,
                    inputs: vec![Ingredient { item: "minecraft:cobblestone".into(), count: 8 }],
                },
                Recipe {
                    id: "cycle:iron_block".into(),
                    machine: "crafting".into(),
                    output: "minecraft:iron_block".into(),
                    output_count: 1,
                    inputs: vec![Ingredient { item: "minecraft:iron_ingot".into(), count: 9 }],
                },
                Recipe {
                    id: "cycle:iron_from_block".into(),
                    machine: "crafting".into(),
                    output: "minecraft:iron_ingot".into(),
                    output_count: 9,
                    inputs: vec![Ingredient { item: "minecraft:iron_block".into(), count: 1 }],
                },
                Recipe {
                    id: "ae2:printed_logic".into(),
                    machine: "ae2:inscriber".into(),
                    output: "ae2:printed_logic_processor".into(),
                    output_count: 1,
                    inputs: vec![Ingredient { item: "minecraft:gold_ingot".into(), count: 1 }],
                },
                Recipe {
                    id: "ae2:logic_processor".into(),
                    machine: "ae2:inscriber".into(),
                    output: "ae2:logic_processor".into(),
                    output_count: 1,
                    inputs: vec![
                        Ingredient { item: "ae2:printed_logic_processor".into(), count: 1 },
                        Ingredient { item: "ae2:printed_silicon".into(), count: 1 },
                        Ingredient { item: "minecraft:redstone".into(), count: 1 },
                    ],
                },
            ],
            emc_values: emc,
        }
    }

    #[test]
    fn solves_partial_inventory_without_shortfall_bug() {
        let mut planner = RecipePlanner::new();
        planner.load_database(sample_db());
        let mut inv = FxHashMap::default();
        inv.insert("minecraft:cobblestone".into(), 5);
        let res = planner.solve(&inv, 0, "minecraft:furnace", 1);
        assert!(!res.solvable);
        assert_eq!(res.missing_raw.len(), 1);
        assert_eq!(res.missing_raw[0].item, "minecraft:cobblestone");
        assert_eq!(res.missing_raw[0].count, 3);
    }

    #[test]
    fn handles_recipe_cycles_and_uses_projecte_emc() {
        let mut planner = RecipePlanner::new();
        planner.load_database(sample_db());
        let inv = FxHashMap::default();
        let res = planner.solve(&inv, 2560, "minecraft:iron_block", 1);
        assert!(res.solvable);
        assert_eq!(res.emc_used, 2304);
        assert!(res.steps.iter().any(|s| s.action == "transmute_emc"));
    }

    #[test]
    fn solves_modded_ae2_chain() {
        let mut planner = RecipePlanner::new();
        planner.load_database(sample_db());
        let mut inv = FxHashMap::default();
        inv.insert("minecraft:gold_ingot".into(), 2);
        inv.insert("ae2:printed_silicon".into(), 2);
        inv.insert("minecraft:redstone".into(), 2);
        let res = planner.solve(&inv, 0, "ae2:logic_processor", 2);
        assert!(res.solvable);
        assert_eq!(res.steps.len(), 2);
        assert_eq!(res.steps[0].machine, "ae2:inscriber");
        assert_eq!(res.steps[1].output, "ae2:logic_processor");
    }
}
