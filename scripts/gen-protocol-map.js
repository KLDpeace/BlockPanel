'use strict'
/**
 * 从 mc-bot-tester/node_modules/minecraft-data 提取全版本（1.7.10 ~ 1.21.11）
 * 控制器所需的精确数据包 ID、方块分类区间、常见生物类型 ID 与常见物品图标映射，
 * 输出为 Android assets/protocol_map.json。
 */
const fs = require('node:fs')
const path = require('node:path')
const md = require('C:/Users/Administrator/.gemini/antigravity/scratch/mc-bot-tester/node_modules/minecraft-data')

const OUT_PATH = path.resolve(__dirname, '../app/src/main/assets/protocol_map.json')

function mapIds (protocol, state, dir) {
  const m = protocol[state]?.[dir]?.types?.packet?.[1]?.[0]?.type?.[1]?.mappings
  if (!m) return {}
  const inv = {}
  for (const [hex, name] of Object.entries(m)) inv[name] = parseInt(hex, 16)
  return inv
}

function pick (obj, keys) {
  const out = {}
  for (const k of keys) {
    if (obj[k] !== undefined) out[k] = obj[k]
  }
  return out
}

/**
 * 将 1.13+ 方块名归类为 60 种常见方块类别（0=空气/透明植物，22=其它实心/模组方块）
 */
function classifyBlockName (name) {
  if (!name) return 22
  if (name === 'air' || name === 'cave_air' || name === 'void_air') return 0
  if (name === 'short_grass' || name === 'grass' || name === 'tall_grass' || name === 'fern' || name === 'large_fern' ||
      name === 'dead_bush' ||
      name.endsWith('_sapling') || name.endsWith('_flower') || name === 'dandelion' || name === 'poppy' ||
      name.includes('torch') || name === 'redstone_wire' || name === 'rail' || name.endsWith('_rail') ||
      name === 'vine' || name === 'lily_pad' || name === 'sugar_cane' || name === 'wheat' || name === 'carrots' ||
      name === 'potatoes' || name === 'beetroots' || name === 'barrier' || name === 'light' || name.endsWith('_carpet') ||
      name.endsWith('_button') || name.endsWith('_pressure_plate') || name.endsWith('_sign') || name.endsWith('_wall_sign') ||
      name === 'snow' || name === 'fire' || name === 'soul_fire') return 0
  if (name === 'seagrass' || name === 'tall_seagrass' || name === 'kelp' || name === 'kelp_plant') return 60
  if (name === 'piston' || name === 'piston_head' || name === 'moving_piston') return 29
  if (name === 'sticky_piston') return 30
  if (name === 'tnt') return 31
  if (name === 'grass_block' || name === 'mycelium' || name === 'moss_block') return 1
  if (name === 'dirt' || name === 'coarse_dirt' || name === 'podzol' || name === 'rooted_dirt' || name === 'farmland' || name === 'dirt_path' || name === 'grass_path' || name === 'mud') return 2
  if (name === 'bedrock' || name === 'coal_block') return 4
  if (name === 'water' || name === 'bubble_column') return 5
  if (name === 'lava') return 6
  if (name === 'red_sand' || name.includes('red_sandstone')) return 40
  if (name === 'sand' || name.includes('sandstone')) return 7
  if (name === 'clay') return 39
  if (name === 'gravel') return 8
  if (name === 'cactus') return 41
  if (name === 'birch_log' || name === 'birch_wood' || name === 'stripped_birch_log' || name === 'stripped_birch_wood') return 34
  if (name === 'spruce_log' || name === 'spruce_wood' || name === 'dark_oak_log' || name === 'dark_oak_wood' || name === 'stripped_spruce_log' || name === 'stripped_dark_oak_log') return 36
  if (name.endsWith('_log') || name.endsWith('_wood') || name.endsWith('_stem') || name.endsWith('_hyphae')) return 9
  if (name.endsWith('_leaves') || name === 'azalea_leaves' || name === 'flowering_azalea_leaves') return 10
  if (name.startsWith('birch_')) return 35
  if (name.startsWith('spruce_') || name.startsWith('dark_oak_')) return 37
  if (name.endsWith('_planks') || name.endsWith('_fence') || name.endsWith('_fence_gate') || name.endsWith('_door') || name.endsWith('_trapdoor') || name.includes('oak_') || name.includes('jungle_') || name.includes('acacia_') || name.includes('cherry_') || name.includes('mangrove_') || name.includes('bamboo_')) return 11
  if (name.includes('nether_brick')) return 45
  if (name.includes('brick') && !name.includes('stone') && !name.includes('deepslate')) return 12
  if (name.includes('glass') || name === 'beacon' || name === 'sea_lantern') return 13
  if (name === 'coal_ore' || name === 'deepslate_coal_ore') return 21
  if (name === 'iron_ore' || name === 'deepslate_iron_ore') return 14
  if (name === 'gold_ore' || name === 'deepslate_gold_ore' || name === 'nether_gold_ore') return 23
  if (name === 'diamond_ore' || name === 'deepslate_diamond_ore') return 24
  if (name.endsWith('_ore')) return 25
  if (name === 'diamond_block' || name === 'emerald_block' || name === 'lapis_block') return 42
  if (name === 'gold_block' || name === 'raw_gold_block' || name === 'glowstone' || name === 'sponge' || name === 'wet_sponge' || name === 'honey_block' || name === 'shroomlight') return 43
  if (name === 'iron_block' || name === 'raw_iron_block' || name === 'quartz_block' || name === 'smooth_quartz' || name === 'anvil' || name === 'chipped_anvil' || name === 'damaged_anvil') return 44
  if (name === 'obsidian' || name === 'crying_obsidian' || name === 'blackstone' || name === 'netherite_block') return 15
  if (name === 'ice' || name === 'packed_ice' || name === 'blue_ice') return 38
  if (name === 'snow_block' || name === 'powder_snow') return 16
  if (/^(red|orange|yellow|green|lime|cyan|light_blue|blue|purple|pink|black|gray|light_gray|brown|magenta)_(wool|concrete|concrete_powder|terracotta|shulker_box)$/.test(name)) {
    if (name.startsWith('red_')) return 48
    if (name.startsWith('orange_')) return 49
    if (name.startsWith('yellow_')) return 50
    if (name.startsWith('green_') || name.startsWith('lime_')) return 51
    if (name.startsWith('cyan_') || name.startsWith('light_blue_')) return 52
    if (name.startsWith('blue_')) return 53
    if (name.startsWith('purple_')) return 54
    if (name.startsWith('pink_')) return 55
    if (name.startsWith('black_')) return 56
    if (name.startsWith('gray_') || name.startsWith('light_gray_')) return 57
    if (name.startsWith('brown_')) return 58
    if (name.startsWith('magenta_')) return 59
  }
  if (name.endsWith('_wool') || name.endsWith('_concrete') || name.endsWith('_concrete_powder')) return 17
  if (name.includes('terracotta')) return 12
  if (name === 'netherrack' || name === 'magma_block' || name === 'soul_sand' || name === 'soul_soil' || name === 'crimson_nylium' || name === 'warped_nylium' || name === 'redstone_block') return 18
  if (name === 'end_stone' || name === 'end_stone_bricks' || name === 'purpur_block') return 19
  if (name === 'furnace' || name === 'blast_furnace' || name === 'smoker' || name === 'dispenser' || name === 'dropper' || name === 'observer') return 26
  if (name === 'bookshelf' || name === 'chiseled_bookshelf' || name === 'crafting_table' || name === 'lectern' || name === 'jukebox' || name === 'note_block' || name === 'enchanting_table') return 27
  if (name === 'chest' || name === 'trapped_chest' || name === 'ender_chest' || name === 'barrel') return 20
  if (name === 'mossy_cobblestone' || name === 'mossy_stone_bricks') return 33
  if (name.includes('stone_brick') || name.includes('deepslate_brick') || name.includes('polished_')) return 32
  if (name === 'cobblestone' || name === 'cobbled_deepslate') return 28
  if (name === 'stone' || name === 'granite' || name === 'diorite' || name === 'andesite' ||
      name.includes('deepslate') || name === 'tuff' || name === 'calcite' || name === 'smooth_stone' || name === 'basalt') return 3
  return 22
}

function buildCompactBlockRanges (d) {
  if (!d.blocksArray || !d.blocksArray.length) return []
  const ranges = []
  for (const b of d.blocksArray) {
    if (b.minStateId == null || b.maxStateId == null) continue
    const cat = classifyBlockName(b.name)
    if (cat === 22) continue
    if (ranges.length && ranges[ranges.length - 1][2] === cat && ranges[ranges.length - 1][1] + 1 === b.minStateId) {
      ranges[ranges.length - 1][1] = b.maxStateId
    } else {
      ranges.push([b.minStateId, b.maxStateId, cat])
    }
  }
  const flat = []
  for (const r of ranges) flat.push(r[0], r[1], r[2])
  return flat
}

const MOB_KIND_MAP = {
  pig: 1,
  cow: 2, mooshroom: 2,
  sheep: 3,
  chicken: 4,
  zombie: 5, husk: 5, drowned: 5, zombie_villager: 5, zombified_piglin: 5,
  skeleton: 6, stray: 6, wither_skeleton: 6,
  creeper: 7,
  spider: 8, cave_spider: 8,
  enderman: 9,
  villager: 10, wandering_trader: 10,
  wolf: 11, fox: 11,
  iron_golem: 12,
  item: 13
}

function buildMobMap (d) {
  const out = {}
  if (!d.entitiesArray) return out
  for (const e of d.entitiesArray) {
    const nm = (e.name || '').toLowerCase()
    if (MOB_KIND_MAP[nm]) out[String(e.id)] = MOB_KIND_MAP[nm]
  }
  return out
}

// 从参考网页版 MC (f:\桌面\大肥鱼mc\1.0\index.html) 提取精确 10 分页映射与官方中文译名（若文件存在）
const TAB_INDEX = {
  building_blocks: 0,
  colored_blocks: 1,
  natural_blocks: 2,
  functional_blocks: 3,
  redstone_blocks: 4,
  tools_and_utilities: 5,
  combat: 6,
  food_and_drinks: 7,
  ingredients: 8,
  spawn_eggs: 9
}

const REF_TAB = {}
const REF_ZH = {}
;(function loadRefCatalog () {
  // 1) 优先加载完整官方简体中文语言包 (G:/android-dev/dl/zh_cn.json)
  const zhPath = 'G:/android-dev/dl/zh_cn.json'
  if (fs.existsSync(zhPath)) {
    try {
      const lang = JSON.parse(fs.readFileSync(zhPath, 'utf8'))
      for (const [k, v] of Object.entries(lang)) {
        if (typeof v !== 'string') continue
        if (k.startsWith('block.minecraft.') && !k.includes('.', 16)) {
          REF_ZH[k.slice(16)] = v
        } else if (k.startsWith('item.minecraft.') && !k.includes('.', 15)) {
          REF_ZH[k.slice(15)] = v
        }
      }
      console.log(`Loaded full zh_cn.json: ${Object.keys(REF_ZH).length} official zh names`)
    } catch (e) {
      console.warn('zh_cn.json skipped:', e.message)
    }
  }
  // 2) 加载参考网页版精确 10 分页映射与补充译名
  const refPath = 'f:/桌面/大肥鱼mc/1.0/index.html'
  if (!fs.existsSync(refPath)) return
  try {
    const s = fs.readFileSync(refPath, 'utf8')
    const i1 = s.indexOf('self.ITEM_DATA = [')
    if (i1 >= 0) {
      const end1 = s.indexOf('];', i1)
      if (end1 > i1) {
        const arr = JSON.parse(s.slice(i1 + 17, end1 + 1))
        for (const it of arr) {
          if (!it || !it.key) continue
          if (it.tab && TAB_INDEX[it.tab] !== undefined) REF_TAB[it.key] = TAB_INDEX[it.tab]
          if (it.cn && !REF_ZH[it.key]) REF_ZH[it.key] = it.cn
        }
      }
    }
    const reBlock = /defBlock\(\s*\d+\s*,\s*'([a-z0-9_]+)'\s*,\s*'([^']+)'/g
    let m
    while ((m = reBlock.exec(s)) !== null) {
      if (!REF_ZH[m[1]]) REF_ZH[m[1]] = m[2]
    }
    console.log(`Loaded reference catalog: ${Object.keys(REF_TAB).length} tabs, total ${Object.keys(REF_ZH).length} zh names`)
  } catch (e) {
    console.warn('Reference catalog skipped:', e.message)
  }
})()

// 完整 64 格物品/方块图标索引（0..61 对应 items_atlas.png，100..160 对应 blocks_atlas.png 的 idx-100）
function classifyItemIcon (name) {
  if (!name) return 22
  // 武器与工具
  if (name === 'diamond_sword' || name === 'netherite_sword' || name === 'trident') return 0
  if (name === 'diamond_pickaxe' || name === 'netherite_pickaxe') return 1
  if (name === 'diamond_axe' || name === 'netherite_axe') return 2
  if (name === 'diamond_shovel' || name === 'netherite_shovel') return 3
  if (name === 'iron_sword' || name === 'bow' || name === 'crossbow') return 4
  if (name === 'iron_pickaxe') return 5
  if (name === 'iron_axe') return 6
  if (name === 'iron_shovel') return 7
  if (name === 'stone_sword') return 8
  if (name === 'stone_pickaxe' || name === 'stone_axe' || name === 'stone_shovel') return 9
  if (name === 'wooden_sword') return 23
  if (name === 'wooden_pickaxe') return 24
  if (name === 'wooden_axe') return 25
  if (name === 'wooden_shovel') return 26
  if (name === 'golden_sword') return 27
  if (name === 'golden_pickaxe' || name === 'golden_axe' || name === 'golden_shovel') return 28
  if (name.endsWith('_hoe') || name === 'shears' || name === 'fishing_rod') return 10
  // 护甲
  if (name.startsWith('diamond_') || name.startsWith('netherite_')) {
    if (name.endsWith('_helmet') || name.endsWith('_chestplate') || name.endsWith('_leggings') || name.endsWith('_boots') || name.endsWith('_horse_armor')) return 59
  }
  if (name.endsWith('_helmet') || name.endsWith('_chestplate') || name.endsWith('_leggings') || name.endsWith('_boots') || name.endsWith('_horse_armor') || name === 'shield' || name === 'elytra') {
    if (name.startsWith('leather_')) return 61
    return 60
  }
  // 刷怪蛋
  if (name.endsWith('_spawn_egg') || name === 'spawn_egg') {
    if (/zombie|skeleton|creeper|spider|enderman|blaze|ghast|slime|witch|wither|warden|pillager|vindicator|evoker|ravager|hoglin|piglin|phantom|drowned|husk|stray|guardian|shulker|silverfish|endermite|vex|magma/.test(name)) return 57
    return 56
  }
  // 食物
  if (name === 'apple' || name === 'golden_apple' || name === 'enchanted_golden_apple' || name === 'sweet_berries' || name === 'glow_berries' || name === 'melon_slice' || name === 'chorus_fruit') return 11
  if (name === 'bread' || name.startsWith('cooked_') || name === 'beef' || name === 'porkchop' || name === 'chicken' || name === 'mutton' || name === 'rabbit' || name === 'cod' || name === 'salmon' || name === 'cake' || name === 'cookie' || name === 'pumpkin_pie' || name === 'carrot' || name === 'golden_carrot' || name === 'potato' || name === 'baked_potato' || name === 'beetroot' || name.endsWith('_stew') || name.endsWith('_soup')) return 12
  // 常见材料/道具
  if (name === 'stick' || name === 'blaze_rod' || name === 'breeze_rod' || name === 'bone' || name === 'arrow' || name === 'spectral_arrow' || name === 'tipped_arrow' || name === 'bamboo' || name === 'sugar_cane') return 13
  if (name === 'coal' || name === 'charcoal') return 14
  if (name === 'iron_ingot' || name === 'iron_nugget' || name === 'raw_iron' || name === 'netherite_ingot' || name === 'netherite_scrap' || name === 'quartz' || name === 'ghast_tear' || name === 'feather' || name === 'string') return 15
  if (name === 'gold_ingot' || name === 'gold_nugget' || name === 'raw_gold' || name === 'glowstone_dust' || name === 'blaze_powder' || name === 'honeycomb' || name === 'totem_of_undying') return 16
  if (name === 'copper_ingot' || name === 'raw_copper' || name === 'brick' || name === 'nether_brick' || name === 'leather' || name === 'rabbit_hide' || name === 'resin_brick') return 29
  if (name === 'diamond' || name === 'emerald' || name === 'lapis_lazuli' || name === 'amethyst_shard' || name === 'prismarine_shard' || name === 'prismarine_crystals' || name === 'ender_pearl' || name === 'ender_eye' || name === 'heart_of_the_sea' || name === 'nether_star' || name === 'echo_shard') return 17
  if (name === 'bucket' || name === 'milk_bucket' || name === 'powder_snow_bucket') return 18
  if (name === 'water_bucket' || name.endsWith('_bucket') && name !== 'lava_bucket') return 19
  if (name === 'lava_bucket') return 20
  if (name === 'torch' || name === 'soul_torch' || name === 'redstone_torch' || name === 'lantern' || name === 'soul_lantern' || name.endsWith('_candle') || name === 'candle' || name === 'end_rod') return 21
  if (name === 'flint' || name === 'fire_charge') return 30
  if (name === 'flint_and_steel') return 31
  if (name.endsWith('_door') && !name.includes('iron') && !name.includes('copper')) return 32
  if (name === 'iron_door' || name.includes('copper_door')) return 33
  if (name.endsWith('_trapdoor')) return 34
  if (name.endsWith('_bed')) return 35
  if (name.endsWith('_boat') || name.endsWith('_raft')) return 36
  if (name.endsWith('minecart')) return 37
  if (name === 'rail') return 38
  if (name === 'powered_rail' || name === 'detector_rail' || name === 'activator_rail') return 39
  if (name === 'gunpowder' || name === 'sugar' || name === 'bone_meal' || name === 'clay_ball' || name === 'snowball' || name === 'slime_ball' || name === 'magma_cream' || name === 'wind_charge') return 40
  if (name === 'glass_bottle' || name.includes('potion') || name === 'experience_bottle' || name === 'dragon_breath' || name === 'honey_bottle') return 41
  if (name === 'book' || name === 'enchanted_book' || name === 'writable_book' || name === 'written_book' || name === 'knowledge_book') return 42
  if (name === 'paper' || name === 'name_tag' || name.endsWith('_banner_pattern') || name.endsWith('_smithing_template')) return 43
  if (name === 'map' || name === 'filled_map' || name === 'compass' || name === 'recovery_compass' || name === 'clock' || name === 'spyglass') return 44
  if (name === 'ladder' || name === 'scaffolding' || name === 'vine' || name === 'chain') return 45
  if (name === 'iron_bars' || name.endsWith('_fence') || name.endsWith('_fence_gate')) return 46
  if (name === 'poppy' || name === 'rose_bush' || name === 'red_tulip' || name === 'peony' || name === 'pink_tulip' || name === 'allium' || name === 'lilac' || name === 'torchflower' || name === 'wither_rose') return 47
  if (name === 'dandelion' || name === 'sunflower' || name === 'orange_tulip' || name === 'oxeye_daisy' || name === 'cornflower' || name === 'blue_orchid' || name === 'azure_bluet' || name === 'lily_of_the_valley' || name === 'white_tulip' || name === 'pitcher_plant') return 48
  if (name === 'red_mushroom' || name === 'crimson_fungus') return 49
  if (name === 'brown_mushroom' || name === 'warped_fungus') return 50
  if (name.endsWith('_sapling') || name === 'azalea' || name === 'flowering_azalea' || name === 'mangrove_propagule' || name === 'fern' || name === 'short_grass' || name === 'tall_grass' || name === 'kelp' || name === 'seagrass') return 51
  if (name === 'wheat' || name === 'hay_block') return 52
  if (name.endsWith('_seeds') || name === 'cocoa_beans' || name === 'nether_wart') return 53
  if (name.endsWith('_dye') || name === 'ink_sac' || name === 'glow_ink_sac' || name === 'firework_rocket' || name === 'firework_star') return 54
  if (name.endsWith('_sign') || name.endsWith('_hanging_sign') || name === 'item_frame' || name === 'glow_item_frame' || name === 'painting') return 55
  if (name === 'piston') return 163
  if (name === 'sticky_piston') return 162
  if (name === 'redstone' || name === 'repeater' || name === 'comparator' || name === 'lever' || name === 'tripwire_hook' || name === 'redstone_block' || name === 'redstone_lamp' || name === 'observer' || name === 'dispenser' || name === 'dropper' || name === 'hopper' || name === 'daylight_detector' || name === 'target' || name === 'sculk_sensor' || name.endsWith('_button') || name.endsWith('_pressure_plate')) return 58
  // 方块类物品直接映射 blocks_atlas.png (100 + tileIdx)
  if (name === 'tnt') return 160
  if (name === 'grass_block' || name === 'grass' || name === 'moss_block' || name === 'mycelium') return 100
  if (name === 'dirt' || name === 'coarse_dirt' || name === 'podzol' || name === 'rooted_dirt' || name === 'farmland' || name === 'mud' || name === 'dirt_path') return 102
  if (name === 'stone' || name === 'deepslate' || name === 'granite' || name === 'diorite' || name === 'andesite' || name === 'tuff' || name === 'calcite' || name === 'smooth_stone' || name === 'basalt') return 103
  if (name === 'bedrock' || name === 'coal_block') return 104
  if (name === 'sand' || name === 'sandstone' || name.includes('sandstone')) return 107
  if (name === 'red_sand' || name.includes('red_sandstone')) return 138
  if (name === 'gravel') return 108
  if (name === 'clay') return 137
  if (name === 'cactus') return 139
  if (name === 'diamond_block' || name === 'emerald_block' || name === 'lapis_block') return 140
  if (name === 'gold_block' || name === 'raw_gold_block' || name === 'honey_block' || name === 'sponge' || name === 'wet_sponge' || name === 'glowstone' || name === 'shroomlight') return 141
  if (name === 'iron_block' || name === 'raw_iron_block' || name === 'quartz_block' || name === 'anvil' || name === 'chipped_anvil' || name === 'damaged_anvil' || name === 'cauldron') return 142
  if (name === 'birch_log' || name === 'birch_wood' || name === 'stripped_birch_log') return 132
  if (name === 'birch_planks' || name.startsWith('birch_')) return 133
  if (name === 'spruce_log' || name === 'spruce_wood' || name === 'dark_oak_log') return 134
  if (name === 'spruce_planks' || name.startsWith('spruce_') || name.startsWith('dark_oak_')) return 135
  if (name.endsWith('_log') || name.endsWith('_wood') || name.endsWith('_stem') || name.endsWith('_hyphae')) return 109
  if (name.endsWith('_leaves')) return 111
  if (name.endsWith('_planks') || name.endsWith('_stairs') && /oak|spruce|birch|jungle|acacia|mangrove|cherry|bamboo|crimson|warped/.test(name) || name.endsWith('_slab') && /oak|spruce|birch|jungle|acacia|mangrove|cherry|bamboo|crimson|warped/.test(name)) return 112
  if (name === 'bricks' || name === 'brick_stairs' || name === 'brick_slab' || name.includes('terracotta') || name.includes('copper')) return 113
  if (name.includes('glass') || name === 'beacon' || name === 'sea_lantern') return 114
  if (name === 'iron_ore' || name === 'deepslate_iron_ore') return 115
  if (name === 'coal_ore' || name === 'deepslate_coal_ore') return 124
  if (name === 'gold_ore' || name === 'deepslate_gold_ore' || name === 'nether_gold_ore') return 125
  if (name === 'diamond_ore' || name === 'deepslate_diamond_ore') return 126
  if (name.endsWith('_ore')) return 127
  if (name === 'obsidian' || name === 'crying_obsidian' || name === 'blackstone' || name.includes('deepslate_brick') || name === 'netherite_block') return 116
  if (name.includes('nether_brick')) return 143
  if (name === 'ice' || name === 'packed_ice' || name === 'blue_ice') return 136
  if (name === 'snow_block' || name === 'snow' || name === 'powder_snow') return 117
  // 12 色羊毛/混凝土/地毯/潜影盒/旗帜
  if (/^(red|orange|yellow|green|lime|cyan|light_blue|blue|purple|pink|black|gray|light_gray|brown|magenta|white)_(wool|concrete|concrete_powder|carpet|shulker_box|banner)$/.test(name)) {
    if (name.startsWith('red_')) return 148
    if (name.startsWith('orange_')) return 149
    if (name.startsWith('yellow_')) return 150
    if (name.startsWith('green_') || name.startsWith('lime_')) return 151
    if (name.startsWith('cyan_') || name.startsWith('light_blue_')) return 152
    if (name.startsWith('blue_')) return 153
    if (name.startsWith('purple_')) return 154
    if (name.startsWith('pink_')) return 155
    if (name.startsWith('black_')) return 156
    if (name.startsWith('gray_') || name.startsWith('light_gray_')) return 157
    if (name.startsWith('brown_')) return 158
    if (name.startsWith('magenta_')) return 159
    return 118
  }
  if (name === 'netherrack' || name === 'magma_block' || name === 'soul_sand' || name === 'soul_soil' || name === 'crimson_nylium') return 119
  if (name === 'end_stone' || name === 'end_stone_bricks' || name === 'purpur_block') return 120
  if (name === 'chest' || name === 'trapped_chest' || name === 'ender_chest' || name === 'barrel' || name === 'shulker_box') return 121
  if (name === 'mossy_cobblestone' || name === 'mossy_stone_bricks') return 131
  if (name.includes('stone_brick') || name.includes('polished_') || name.includes('chiseled_')) return 130
  if (name === 'cobblestone' || name === 'cobbled_deepslate' || name.endsWith('_stairs') || name.endsWith('_slab') || name.endsWith('_wall')) return 122
  if (name === 'furnace' || name === 'blast_furnace' || name === 'smoker' || name === 'stonecutter') return 128
  if (name === 'bookshelf' || name === 'chiseled_bookshelf' || name === 'crafting_table' || name === 'lectern' || name === 'loom' || name === 'cartography_table' || name === 'fletching_table' || name === 'smithing_table' || name === 'enchanting_table' || name === 'brewing_stand' || name === 'jukebox' || name === 'note_block') return 129
  return 22
}

const ZH_EXACT = {
  air: '空气', stone: '石头', granite: '花岗岩', diorite: '闪长岩', andesite: '安山岩',
  deepslate: '深板岩', cobbled_deepslate: '深板岩圆石', grass_block: '草方块', dirt: '泥土',
  coarse_dirt: '砂土', podzol: '灰化土', cobblestone: '圆石', mossy_cobblestone: '苔石',
  bedrock: '基岩', sand: '沙子', red_sand: '红沙', sandstone: '砂岩', gravel: '沙砾',
  clay: '粘土块', clay_ball: '粘土球', glass: '玻璃', glass_pane: '玻璃板',
  coal_ore: '煤矿石', iron_ore: '铁矿石', gold_ore: '金矿石', diamond_ore: '钻石矿石',
  emerald_ore: '绿宝石矿石', lapis_ore: '青金石矿石', redstone_ore: '红石矿石', copper_ore: '铜矿石',
  deepslate_coal_ore: '深层煤矿石', deepslate_iron_ore: '深层铁矿石', deepslate_gold_ore: '深层金矿石',
  deepslate_diamond_ore: '深层钻石矿石', deepslate_emerald_ore: '深层绿宝石矿石',
  deepslate_lapis_ore: '深层青金石矿石', deepslate_redstone_ore: '深层红石矿石', deepslate_copper_ore: '深层铜矿石',
  bricks: '红砖块', brick: '红砖', stone_bricks: '石砖', obsidian: '黑曜石', crying_obsidian: '哭泣的黑曜石',
  netherrack: '下界岩', soul_sand: '灵魂沙', soul_soil: '灵魂土', glowstone: '荧石',
  end_stone: '末地石', end_stone_bricks: '末地石砖', snow_block: '雪块', snow: '雪', ice: '冰',
  packed_ice: '浮冰', blue_ice: '蓝冰', chest: '箱子', trapped_chest: '陷阱箱', ender_chest: '末影箱',
  barrel: '木桶', crafting_table: '工作台', furnace: '熔炉', blast_furnace: '高炉', smoker: '烟熏炉',
  bookshelf: '书架', anvil: '铁砧', enchanting_table: '附魔台', brewing_stand: '酿造台',
  torch: '火把', soul_torch: '灵魂火把', redstone_torch: '红石火把', lantern: '灯笼',
  ladder: '梯子', rail: '铁轨', powered_rail: '动力铁轨', lever: '拉杆',
  tnt: 'TNT', sponge: '海绵', piston: '活塞', sticky_piston: '粘性活塞', dispenser: '发射器', dropper: '投掷器', hopper: '漏斗',
  stick: '木棍', coal: '煤炭', charcoal: '木炭', iron_ingot: '铁锭', raw_iron: '粗铁',
  gold_ingot: '金锭', raw_gold: '粗金', copper_ingot: '铜锭', raw_copper: '粗铜',
  diamond: '钻石', emerald: '绿宝石', netherite_ingot: '下界合金锭', lapis_lazuli: '青金石', redstone: '红石粉', quartz: '下界石英',
  flint: '燧石', flint_and_steel: '打火石', shears: '剪刀', compass: '指南针', clock: '时钟',
  fishing_rod: '钓鱼竿', bow: '弓', crossbow: '弩', arrow: '箭', shield: '盾牌', trident: '三叉戟',
  elytra: '鞘翅', firework_rocket: '烟花火箭', ender_pearl: '末影珍珠', ender_eye: '末影之眼',
  bucket: '铁桶', water_bucket: '水桶', lava_bucket: '岩浆桶', milk_bucket: '奶桶',
  apple: '苹果', golden_apple: '金苹果', enchanted_golden_apple: '附魔金苹果',
  bread: '面包', wheat: '小麦', wheat_seeds: '小麦种子', carrot: '胡萝卜', golden_carrot: '金胡萝卜',
  potato: '马铃薯', baked_potato: '烤马铃薯', melon_slice: '西瓜片', sweet_berries: '甜浆果',
  beef: '生牛肉', cooked_beef: '牛排', porkchop: '生猪排', cooked_porkchop: '熟猪排',
  chicken: '生鸡肉', cooked_chicken: '熟鸡肉', mutton: '生羊肉', cooked_mutton: '熟羊肉',
  cod: '生鳕鱼', cooked_cod: '熟鳕鱼', salmon: '生鲑鱼', cooked_salmon: '熟鲑鱼',
  rotten_flesh: '腐肉', bone: '骨头', bone_meal: '骨粉', string: '线', spider_eye: '蜘蛛眼',
  gunpowder: '火药', blaze_rod: '烈焰棒', blaze_powder: '烈焰粉', slime_ball: '粘液球',
  leather: '皮革', feather: '羽毛', egg: '鸡蛋', paper: '纸', book: '书', map: '地图',
  totem_of_undying: '不死图腾', experience_bottle: '附魔之瓶', saddle: '鞍', lead: '拴绳', name_tag: '命名牌'
}

const ZH_WOOD = { oak: '橡木', spruce: '云杉木', birch: '白桦木', jungle: '丛林木', acacia: '金合欢木', dark_oak: '深色橡木', mangrove: '红树木', cherry: '樱花木', crimson: '绯红木', warped: '诡异木', bamboo: '竹' }
const ZH_WOOD_PART = { log: '原木', wood: '木', planks: '木板', leaves: '树叶', sapling: '树苗', stairs: '楼梯', slab: '台阶', fence: '栅栏', fence_gate: '栅栏门', door: '门', trapdoor: '活板门', boat: '船', sign: '告示牌', button: '按钮', pressure_plate: '压力板', stem: '菌柄', hyphae: '菌核' }
const ZH_MAT = { wooden: '木', stone: '石', iron: '铁', golden: '金', diamond: '钻石', netherite: '下界合金', leather: '皮革', chainmail: '锁链' }
const ZH_GEAR = { sword: '剑', pickaxe: '镐', axe: '斧', shovel: '锹', hoe: '锄', helmet: '头盔', chestplate: '胸甲', leggings: '护腿', boots: '靴子', horse_armor: '马铠' }
const ZH_COLOR = { white: '白色', orange: '橙色', magenta: '品红色', light_blue: '淡蓝色', yellow: '黄色', lime: '黄绿色', pink: '粉红色', gray: '灰色', light_gray: '淡灰色', cyan: '青色', purple: '紫色', blue: '蓝色', brown: '棕色', green: '绿色', red: '红色', black: '黑色' }
const ZH_COLOR_PART = { wool: '羊毛', concrete: '混凝土', concrete_powder: '混凝土粉末', terracotta: '陶瓦', stained_glass: '染色玻璃', stained_glass_pane: '染色玻璃板', carpet: '地毯', bed: '床', shulker_box: '潜影盒', dye: '染料', banner: '旗帜' }

function translateItemZh (name, fallback) {
  if (!name) return fallback || ''
  if (REF_ZH[name]) return REF_ZH[name]
  if (ZH_EXACT[name]) return ZH_EXACT[name]
  const stripped = name.startsWith('stripped_') ? name.slice(9) : name
  const stripPrefix = name.startsWith('stripped_') ? '去皮' : ''
  for (const [wk, wv] of Object.entries(ZH_WOOD)) {
    if (stripped.startsWith(wk + '_')) {
      const rest = stripped.slice(wk.length + 1)
      if (ZH_WOOD_PART[rest]) return stripPrefix + wv + ZH_WOOD_PART[rest]
    }
  }
  for (const [mk, mv] of Object.entries(ZH_MAT)) {
    if (name.startsWith(mk + '_')) {
      const rest = name.slice(mk.length + 1)
      if (ZH_GEAR[rest]) return mv + ZH_GEAR[rest]
    }
  }
  for (const [ck, cv] of Object.entries(ZH_COLOR)) {
    if (name.startsWith(ck + '_')) {
      const rest = name.slice(ck.length + 1)
      if (ZH_COLOR_PART[rest]) return cv + ZH_COLOR_PART[rest]
    }
  }
  return fallback || name
}

// 10 个与原版/参考网页版完全一致的创造分页：
// 0=建筑方块 1=染色方块 2=自然方块 3=功能方块 4=红石方块 5=工具与实用物品 6=战斗用品 7=食物与饮品 8=原材料 9=刷怪蛋
function classifyItemCategory (name) {
  if (!name) return 8
  if (REF_TAB[name] !== undefined) return REF_TAB[name]
  if (name.endsWith('_spawn_egg') || name === 'spawn_egg') return 9
  if (name.endsWith('_sword') || name.endsWith('_helmet') || name.endsWith('_chestplate') || name.endsWith('_leggings') ||
      name.endsWith('_boots') || name.endsWith('_horse_armor') || name === 'bow' || name === 'crossbow' ||
      name === 'arrow' || name === 'spectral_arrow' || name === 'tipped_arrow' || name === 'shield' || name === 'trident' || name === 'totem_of_undying') return 6
  if (name.endsWith('_pickaxe') || name.endsWith('_axe') || name.endsWith('_shovel') || name.endsWith('_hoe') ||
      name === 'flint_and_steel' || name === 'shears' || name === 'fishing_rod' || name.endsWith('bucket') ||
      name === 'compass' || name === 'clock' || name === 'map' || name === 'filled_map' || name === 'elytra' ||
      name === 'saddle' || name === 'lead' || name === 'name_tag' || name.endsWith('_boat') || name.endsWith('_raft') || name.endsWith('minecart') || name.endsWith('rail')) return 5
  if (name === 'redstone' || name === 'redstone_torch' || name === 'redstone_block' || name === 'redstone_lamp' ||
      name === 'repeater' || name === 'comparator' || name === 'lever' || name === 'piston' || name === 'sticky_piston' ||
      name === 'dispenser' || name === 'dropper' || name === 'hopper' || name === 'observer' || name === 'tnt' ||
      name === 'daylight_detector' || name === 'tripwire_hook' || name.endsWith('_button') || name.endsWith('_pressure_plate')) return 4
  if (name === 'chest' || name === 'trapped_chest' || name === 'ender_chest' || name === 'barrel' || name === 'crafting_table' ||
      name === 'furnace' || name === 'blast_furnace' || name === 'smoker' || name === 'bookshelf' || name === 'anvil' ||
      name === 'enchanting_table' || name === 'brewing_stand' || name === 'torch' || name === 'soul_torch' || name === 'lantern' ||
      name === 'ladder' || name.endsWith('_sign') || name.endsWith('_bed') || name === 'beacon' || name === 'jukebox' || name === 'painting' || name === 'item_frame') return 3
  if (name.endsWith('_wool') || name.endsWith('_concrete') || name.endsWith('_concrete_powder') || name.endsWith('_terracotta') ||
      name.endsWith('_stained_glass') || name.endsWith('_stained_glass_pane') || name.endsWith('_carpet') || name.endsWith('_shulker_box') || name.endsWith('_banner') || name.endsWith('_candle')) return 1
  if (name === 'apple' || name === 'golden_apple' || name === 'enchanted_golden_apple' || name === 'bread' ||
      name.startsWith('cooked_') || name === 'beef' || name === 'porkchop' || name === 'chicken' || name === 'mutton' ||
      name === 'cod' || name === 'salmon' || name === 'carrot' || name === 'golden_carrot' || name === 'potato' || name === 'baked_potato' ||
      name === 'melon_slice' || name === 'cake' || name === 'cookie' || name === 'pumpkin_pie' || name.includes('potion') || name.endsWith('_stew') || name.endsWith('_soup')) return 7
  if (name === 'grass_block' || name === 'grass' || name === 'dirt' || name === 'coarse_dirt' || name === 'podzol' || name === 'sand' || name === 'red_sand' ||
      name === 'gravel' || name === 'clay' || name === 'snow_block' || name === 'ice' || name === 'packed_ice' || name === 'blue_ice' ||
      name === 'obsidian' || name === 'bedrock' || name === 'netherrack' || name === 'soul_sand' || name === 'end_stone' ||
      name.endsWith('_log') || name.endsWith('_leaves') || name.endsWith('_ore') || name.endsWith('_sapling') || name.endsWith('_seeds')) return 2
  if (name === 'stone' || name === 'cobblestone' || name === 'mossy_cobblestone' || name === 'deepslate' || name === 'cobbled_deepslate' ||
      name === 'granite' || name === 'diorite' || name === 'andesite' || name === 'bricks' || name === 'stone_bricks' || name === 'sandstone' ||
      name === 'glass' || name === 'glass_pane' || name === 'glowstone' || name.endsWith('_planks') || name.endsWith('_stairs') ||
      name.endsWith('_slab') || name.endsWith('_fence') || name.endsWith('_fence_gate') || name.endsWith('_door') || name.endsWith('_trapdoor') || name.endsWith('_wall') || name.endsWith('_block')) return 0
  return 8
}

function buildItemMap (d) {
  const out = {}
  if (!d.itemsArray) return out
  for (const it of d.itemsArray) {
    if (!it || it.name === 'air') continue
    const icon = classifyItemIcon(it.name)
    const zh = translateItemZh(it.name, it.displayName || it.name)
    out[String(it.id)] = [icon, zh, classifyItemCategory(it.name)]
  }
  return out
}

const byProto = {}
const seen = new Set()

for (const v of md.versions.pc) {
  if (!v.minecraftVersion || v.version == null) continue
  if (!/^\d+\.\d+(\.\d+)?$/.test(v.minecraftVersion)) continue
  if (seen.has(v.version)) continue

  let d
  try { d = md(v.minecraftVersion) } catch { continue }
  if (!d || !d.protocol || !d.protocol.play) continue
  seen.add(v.version)

  const p = d.protocol
  const playS = mapIds(p, 'play', 'toClient')
  const playC = mapIds(p, 'play', 'toServer')
  const cfgS = mapIds(p, 'configuration', 'toClient')
  const cfgC = mapIds(p, 'configuration', 'toServer')

  const loginStartFields = (p.login?.toServer?.types?.packet_login_start?.[1] || []).map(x => x.name)
  const loginStartTypes = Object.fromEntries((p.login?.toServer?.types?.packet_login_start?.[1] || []).map(x => [x.name, typeof x.type === 'string' ? x.type : x.type[0]]))
  const kaType = p.play?.toClient?.types?.packet_keep_alive?.[1]?.[0]?.type
  const posFields = (p.play?.toClient?.types?.packet_position?.[1] || []).map(x => x.name)
  const chatCmdFields = (p.play?.toServer?.types?.packet_chat_command?.[1] || []).map(x => x.name)
  const chatMsgFields = (p.play?.toServer?.types?.packet_chat_message?.[1] || []).map(x => x.name)
  const plrChatFields = (p.play?.toClient?.types?.packet_player_chat?.[1] || []).map(x => x.name)

  let loginStartMode = 0
  if (loginStartFields.includes('signature')) loginStartMode = 1
  else if (loginStartFields.includes('playerUUID')) loginStartMode = loginStartTypes.playerUUID === 'UUID' ? 3 : 2

  let chatCmdMode = 0
  if (playC.chat_command !== undefined) {
    if (chatCmdFields.length === 1) chatCmdMode = 3
    else if (chatCmdFields.includes('signedPreview')) chatCmdMode = 1
    else chatCmdMode = 2
  }

  let chatMsgMode = 0
  if (playC.chat_message !== undefined) {
    if (chatMsgFields.includes('signedPreview')) chatMsgMode = 1
    else if (chatMsgFields.includes('checksum')) chatMsgMode = 3
    else chatMsgMode = 2
  }

  const has = (f) => { try { return !!d.supportFeature(f) } catch { return false } }
  const settingsCount = v.version >= 768 ? 9 : v.version >= 757 ? 8 : v.version >= 755 ? 7 : 6
  const chunkFmt = v.version < 107 ? 0 : v.version <= 340 ? 1 : v.version <= 756 ? 2 : v.version <= 763 ? 3 : v.version <= 769 ? 4 : 5

  byProto[String(v.version)] = {
    version: v.minecraftVersion,
    protocol: v.version,
    features: {
      hasConfig: has('hasConfigurationState'),
      chatNbt: has('chatPacketsUseNbtComponents'),
      bitfieldPlayerInfo: has('playerInfoActionIsBitfield'),
      teleportConfirm: has('teleportUsesOwnPacket'),
      playerLoaded: has('sendsPlayerLoadedPacket'),
      keepAliveLong: kaType === 'i64',
      posTeleportFirst: posFields[0] === 'teleportId',
      loginStartMode,
      chatCmdMode,
      chatMsgMode,
      plrChatGlobalIndex: plrChatFields[0] === 'globalIndex',
      settingsCount,
      chunkFmt,
      entityTeleportV2: v.version >= 768
    },
    cfgS: pick(cfgS, ['custom_payload', 'disconnect', 'finish_configuration', 'keep_alive', 'ping', 'select_known_packs', 'code_of_conduct']),
    cfgC: pick(cfgC, ['settings', 'custom_payload', 'finish_configuration', 'keep_alive', 'pong', 'select_known_packs', 'accept_code_of_conduct']),
    playS: pick(playS, [
      'keep_alive', 'ping', 'disconnect', 'kick_disconnect', 'login', 'respawn',
      'entity_status', 'position', 'chat', 'system_chat', 'player_chat', 'profileless_chat',
      'player_info', 'player_remove', 'custom_payload', 'chunk_batch_finished', 'update_health',
      'experience', 'window_items', 'set_slot', 'held_item_slot',
      'start_configuration', 'update_time', 'game_state_change', 'difficulty',
      'map_chunk', 'unload_chunk', 'block_change',
      'named_entity_spawn', 'spawn_entity', 'spawn_entity_living', 'rel_entity_move', 'entity_move_look',
      'entity_look', 'entity_head_rotation', 'entity_teleport', 'entity_position_sync',
      'entity_destroy', 'camera'
    ]),
    playC: pick(playC, [
      'keep_alive', 'pong', 'teleport_confirm', 'position_look', 'settings',
      'chat', 'chat_message', 'chat_command', 'custom_payload', 'chunk_batch_received',
      'client_command', 'player_loaded', 'configuration_acknowledged', 'spectate',
      'held_item_slot', 'window_click', 'set_creative_slot', 'arm_animation', 'use_item', 'block_dig', 'block_place', 'use_entity'
    ]),
    b: v.version >= 393 ? buildCompactBlockRanges(d) : [],
    mobs: buildMobMap(d),
    items: buildItemMap(d)
  }
}

fs.mkdirSync(path.dirname(OUT_PATH), { recursive: true })
fs.writeFileSync(OUT_PATH, JSON.stringify({ generatedAt: new Date().toISOString(), protocols: byProto }))
console.log(`Generated ${Object.keys(byProto).length} protocol entries -> ${OUT_PATH} (${fs.statSync(OUT_PATH).size} bytes)`)
