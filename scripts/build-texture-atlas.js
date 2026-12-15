'use strict'
/**
 * 完整版开源 Minetest Game (CC-BY-SA 3.0) 32x32 资源包图集生成器：
 * - blocks_atlas.png (256x256, 8x8 = 64 个 32x32 格子，覆盖全部常见地形/建筑/矿石/多色羊毛/TNT/皮肤脸)
 * - items_atlas.png  (256x256, 8x8 = 64 个 32x32 格子，覆盖工具/武器/护甲/食物/材料/红石/交通/花卉/刷怪蛋)
 */
const fs = require('node:fs')
const path = require('node:path')
const https = require('node:https')
const zlib = require('node:zlib')

const CACHE_DIR = 'G:/android-dev/dl/minetest-tex'
const OUT_BLOCKS = path.resolve(__dirname, '../app/src/main/assets/ui/blocks_atlas.png')
const OUT_ITEMS = path.resolve(__dirname, '../app/src/main/assets/ui/items_atlas.png')
const BASE_URL = 'https://testingcf.jsdelivr.net/gh/minetest/minetest_game@master/mods/'

const NEEDED = [
  // 方块
  'default/textures/default_grass.png', 'default/textures/default_grass_side.png', 'default/textures/default_dirt.png',
  'default/textures/default_stone.png', 'default/textures/default_coal_block.png', 'default/textures/default_water.png',
  'default/textures/default_lava.png', 'default/textures/default_sand.png', 'default/textures/default_gravel.png',
  'default/textures/default_tree.png', 'default/textures/default_tree_top.png', 'default/textures/default_leaves_simple.png',
  'default/textures/default_wood.png', 'default/textures/default_brick.png', 'default/textures/default_glass.png',
  'default/textures/default_mineral_coal.png', 'default/textures/default_mineral_iron.png', 'default/textures/default_mineral_gold.png',
  'default/textures/default_mineral_diamond.png', 'default/textures/default_mineral_mese.png', 'default/textures/default_obsidian.png',
  'default/textures/default_snow.png', 'wool/textures/wool_white.png', 'default/textures/default_desert_stone.png',
  'default/textures/default_sandstone.png', 'default/textures/default_chest_front.png', 'default/textures/default_cobble.png',
  'default/textures/default_furnace_front.png', 'default/textures/default_bookshelf.png', 'default/textures/default_stone_brick.png',
  'default/textures/default_mossycobble.png', 'default/textures/default_aspen_tree.png', 'default/textures/default_aspen_wood.png',
  'default/textures/default_pine_tree.png', 'default/textures/default_pine_wood.png', 'default/textures/default_ice.png',
  'default/textures/default_clay.png', 'default/textures/default_desert_sand.png', 'default/textures/default_cactus_side.png',
  'default/textures/default_diamond_block.png', 'default/textures/default_gold_block.png', 'default/textures/default_steel_block.png',
  'default/textures/default_obsidian_brick.png',
  // 多色羊毛 & TNT
  'wool/textures/wool_red.png', 'wool/textures/wool_orange.png', 'wool/textures/wool_yellow.png', 'wool/textures/wool_green.png',
  'wool/textures/wool_cyan.png', 'wool/textures/wool_blue.png', 'wool/textures/wool_violet.png', 'wool/textures/wool_pink.png',
  'wool/textures/wool_black.png', 'wool/textures/wool_grey.png', 'wool/textures/wool_brown.png', 'wool/textures/wool_magenta.png',
  'tnt/textures/tnt_side.png',
  // 完整物品贴图
  'default/textures/default_tool_diamondsword.png', 'default/textures/default_tool_diamondpick.png',
  'default/textures/default_tool_diamondaxe.png', 'default/textures/default_tool_diamondshovel.png',
  'default/textures/default_tool_steelsword.png', 'default/textures/default_tool_steelpick.png',
  'default/textures/default_tool_steelaxe.png', 'default/textures/default_tool_steelshovel.png',
  'default/textures/default_tool_stonesword.png', 'default/textures/default_tool_stonepick.png',
  'farming/textures/farming_tool_steelhoe.png', 'default/textures/default_apple.png',
  'farming/textures/farming_bread.png', 'default/textures/default_stick.png',
  'default/textures/default_coal_lump.png', 'default/textures/default_steel_ingot.png',
  'default/textures/default_gold_ingot.png', 'default/textures/default_diamond.png',
  'bucket/textures/bucket.png', 'bucket/textures/bucket_water.png', 'bucket/textures/bucket_lava.png',
  'default/textures/default_torch_on_floor.png', 'default/textures/default_tool_woodsword.png',
  'default/textures/default_tool_woodpick.png', 'default/textures/default_tool_woodaxe.png',
  'default/textures/default_tool_woodshovel.png', 'default/textures/default_tool_mesesword.png',
  'default/textures/default_tool_mesepick.png', 'default/textures/default_copper_ingot.png',
  'default/textures/default_flint.png', 'fire/textures/fire_flint_steel.png',
  'doors/textures/doors_item_wood.png', 'doors/textures/doors_item_steel.png', 'doors/textures/doors_trapdoor.png',
  'beds/textures/beds_bed.png', 'boats/textures/boats_inventory.png', 'carts/textures/carts_cart.png',
  'carts/textures/carts_rail_straight.png', 'carts/textures/carts_rail_straight_pwr.png',
  'tnt/textures/tnt_gunpowder_inventory.png', 'vessels/textures/vessels_glass_bottle.png',
  'default/textures/default_book.png', 'default/textures/default_paper.png', 'map/textures/map_mapping_kit.png',
  'default/textures/default_ladder_wood.png', 'xpanes/textures/xpanes_item_steel_bar.png',
  'flowers/textures/flowers_rose.png', 'flowers/textures/flowers_dandelion_yellow.png',
  'flowers/textures/flowers_mushroom_red.png', 'flowers/textures/flowers_mushroom_brown.png',
  'default/textures/default_sapling.png', 'farming/textures/farming_wheat.png', 'farming/textures/farming_wheat_seed.png',
  'dye/textures/dye_red.png', 'dye/textures/dye_blue.png', 'dye/textures/dye_yellow.png', 'dye/textures/dye_green.png',
  'default/textures/default_sign_wall_wood.png', 'default/textures/default_key.png'
]

function download (relPath) {
  const local = path.join(CACHE_DIR, path.basename(relPath))
  if (fs.existsSync(local) && fs.statSync(local).size > 50) return Promise.resolve(local)
  fs.mkdirSync(CACHE_DIR, { recursive: true })
  return new Promise((resolve) => {
    const req = https.get(BASE_URL + relPath, { timeout: 10000 }, (res) => {
      if (res.statusCode !== 200) {
        res.resume()
        resolve(null)
        return
      }
      const chunks = []
      res.on('data', c => chunks.push(c))
      res.on('end', () => {
        fs.writeFileSync(local, Buffer.concat(chunks))
        resolve(local)
      })
    })
    req.on('error', () => resolve(null))
    req.on('timeout', () => { req.destroy(); resolve(null) })
  })
}

function decodePng (buf) {
  let off = 8, w = 0, h = 0, bitDepth = 8, colorType = 6, palette = null, trns = null
  const idat = []
  while (off < buf.length) {
    const len = buf.readUInt32BE(off)
    const type = buf.toString('ascii', off + 4, off + 8)
    const data = buf.subarray(off + 8, off + 8 + len)
    off += 12 + len
    if (type === 'IHDR') { w = data.readUInt32BE(0); h = data.readUInt32BE(4); bitDepth = data[8]; colorType = data[9] }
    else if (type === 'PLTE') palette = data
    else if (type === 'tRNS') trns = data
    else if (type === 'IDAT') idat.push(data)
    else if (type === 'IEND') break
  }
  const raw = zlib.inflateSync(Buffer.concat(idat))
  const bpp = colorType === 6 ? 4 : colorType === 2 ? 3 : colorType === 4 ? 2 : 1
  const stride = Math.ceil((w * bitDepth * bpp) / 8)
  const recon = Buffer.alloc(h * stride)
  const paeth = (a, b, c) => {
    const p = a + b - c
    const pa = Math.abs(p - a), pb = Math.abs(p - b), pc = Math.abs(p - c)
    return (pa <= pb && pa <= pc) ? a : (pb <= pc ? b : c)
  }
  for (let y = 0; y < h; y++) {
    const f = raw[y * (stride + 1)], src = y * (stride + 1) + 1, dst = y * stride
    for (let x = 0; x < stride; x++) {
      const val = raw[src + x]
      const a = x >= bpp ? recon[dst + x - bpp] : 0
      const b = y > 0 ? recon[dst - stride + x] : 0
      const c = (x >= bpp && y > 0) ? recon[dst - stride + x - bpp] : 0
      let r = val
      if (f === 1) r = (val + a) & 255
      else if (f === 2) r = (val + b) & 255
      else if (f === 3) r = (val + ((a + b) >> 1)) & 255
      else if (f === 4) r = (val + paeth(a, b, c)) & 255
      recon[dst + x] = r
    }
  }
  const rgba = Buffer.alloc(w * h * 4)
  for (let y = 0; y < h; y++) {
    for (let x = 0; x < w; x++) {
      const o = (y * w + x) * 4
      if (colorType === 6) {
        const s = y * stride + x * 4
        rgba[o] = recon[s]; rgba[o + 1] = recon[s + 1]; rgba[o + 2] = recon[s + 2]; rgba[o + 3] = recon[s + 3]
      } else if (colorType === 2) {
        const s = y * stride + x * 3
        rgba[o] = recon[s]; rgba[o + 1] = recon[s + 1]; rgba[o + 2] = recon[s + 2]; rgba[o + 3] = 255
      } else if (colorType === 3 && palette) {
        let idx
        if (bitDepth === 8) idx = recon[y * stride + x]
        else if (bitDepth === 4) idx = (recon[y * stride + (x >> 1)] >> ((1 - (x & 1)) * 4)) & 15
        else if (bitDepth === 2) idx = (recon[y * stride + (x >> 2)] >> ((3 - (x & 3)) * 2)) & 3
        else idx = (recon[y * stride + (x >> 3)] >> (7 - (x & 7))) & 1
        rgba[o] = palette[idx * 3] || 0; rgba[o + 1] = palette[idx * 3 + 1] || 0; rgba[o + 2] = palette[idx * 3 + 2] || 0
        rgba[o + 3] = (trns && idx < trns.length) ? trns[idx] : 255
      } else if (colorType === 4) {
        const s = y * stride + x * 2, g = recon[s]
        rgba[o] = g; rgba[o + 1] = g; rgba[o + 2] = g; rgba[o + 3] = recon[s + 1]
      } else {
        const g = recon[y * stride + x]
        rgba[o] = g; rgba[o + 1] = g; rgba[o + 2] = g; rgba[o + 3] = 255
      }
    }
  }
  return { w, h, rgba }
}

const CRC_TABLE = (() => {
  const t = new Uint32Array(256)
  for (let n = 0; n < 256; n++) {
    let c = n
    for (let k = 0; k < 8; k++) c = (c & 1) ? (0xedb88320 ^ (c >>> 1)) : (c >>> 1)
    t[n] = c >>> 0
  }
  return t
})()
function crc32 (buf) {
  let c = 0xffffffff
  for (let i = 0; i < buf.length; i++) c = CRC_TABLE[(c ^ buf[i]) & 0xff] ^ (c >>> 8)
  return (c ^ 0xffffffff) >>> 0
}
function chunk (type, data) {
  const head = Buffer.alloc(8)
  head.writeUInt32BE(data.length, 0); head.write(type, 4, 4, 'ascii')
  const crc = Buffer.alloc(4)
  crc.writeUInt32BE(crc32(Buffer.concat([head.subarray(4), data])), 0)
  return Buffer.concat([head, data, crc])
}
function encodePng (w, h, rgba) {
  const ihdr = Buffer.alloc(13)
  ihdr.writeUInt32BE(w, 0); ihdr.writeUInt32BE(h, 4); ihdr[8] = 8; ihdr[9] = 6
  const rows = Buffer.alloc(h * (1 + w * 4))
  for (let y = 0; y < h; y++) {
    rows[y * (1 + w * 4)] = 0
    rgba.copy(rows, y * (1 + w * 4) + 1, y * w * 4, (y + 1) * w * 4)
  }
  return Buffer.concat([Buffer.from([137, 80, 78, 71, 13, 10, 26, 10]), chunk('IHDR', ihdr), chunk('IDAT', zlib.deflateSync(rows, { level: 9 })), chunk('IEND', Buffer.alloc(0))])
}

function solidTile32 (r, g, b, a = 255) {
  const out = Buffer.alloc(32 * 32 * 4)
  for (let i = 0; i < out.length; i += 4) { out[i] = r; out[i + 1] = g; out[i + 2] = b; out[i + 3] = a }
  return out
}

function loadTile32 (name, detailBoost = true, fallbackRgb = [150, 150, 150]) {
  const p = path.join(CACHE_DIR, name)
  if (!fs.existsSync(p)) return solidTile32(fallbackRgb[0], fallbackRgb[1], fallbackRgb[2], 255)
  const img = decodePng(fs.readFileSync(p))
  const out = Buffer.alloc(32 * 32 * 4)
  for (let y = 0; y < 32; y++) {
    const sy = Math.floor((y * img.h) / 32)
    for (let x = 0; x < 32; x++) {
      const sx = Math.floor((x * img.w) / 32)
      const s = (sy * img.w + sx) * 4, d = (y * 32 + x) * 4
      const a = img.rgba[s + 3]
      let r = img.rgba[s], g = img.rgba[s + 1], b = img.rgba[s + 2]
      if (detailBoost && a > 200) {
        const delta = ((x + y) & 1) === 0 ? 3 : -3
        r = Math.max(0, Math.min(255, r + delta))
        g = Math.max(0, Math.min(255, g + delta))
        b = Math.max(0, Math.min(255, b + delta))
      }
      out[d] = r; out[d + 1] = g; out[d + 2] = b; out[d + 3] = a
    }
  }
  return out
}

function compositeOver (base, overlay) {
  const out = Buffer.from(base)
  for (let i = 0; i < out.length; i += 4) {
    const a = overlay[i + 3] / 255
    if (a <= 0) continue
    out[i] = Math.round(overlay[i] * a + out[i] * (1 - a))
    out[i + 1] = Math.round(overlay[i + 1] * a + out[i + 1] * (1 - a))
    out[i + 2] = Math.round(overlay[i + 2] * a + out[i + 2] * (1 - a))
    out[i + 3] = 255
  }
  return out
}

function drawPixelFace32 (skinRgb, hairRgb, eyeRgb, mouthRgb, pupilRgb = [255, 255, 255]) {
  const out = solidTile32(skinRgb[0], skinRgb[1], skinRgb[2], 255)
  const setPx = (x, y, rgb) => {
    for (let dy = 0; dy < 4; dy++) for (let dx = 0; dx < 4; dx++) {
      const d = ((y * 4 + dy) * 32 + (x * 4 + dx)) * 4
      out[d] = rgb[0]; out[d + 1] = rgb[1]; out[d + 2] = rgb[2]; out[d + 3] = 255
    }
  }
  for (let x = 0; x < 8; x++) { setPx(x, 0, hairRgb); setPx(x, 1, hairRgb) }
  setPx(0, 2, hairRgb); setPx(7, 2, hairRgb)
  setPx(1, 4, pupilRgb); setPx(2, 4, eyeRgb); setPx(5, 4, eyeRgb); setPx(6, 4, pupilRgb)
  for (let x = 2; x <= 5; x++) setPx(x, 6, mouthRgb)
  return out
}

function drawCreeperFace32 () {
  const out = solidTile32(72, 178, 72, 255)
  const blk = [18, 22, 18]
  const setPx = (x, y, rgb) => {
    for (let dy = 0; dy < 4; dy++) for (let dx = 0; dx < 4; dx++) {
      const d = ((y * 4 + dy) * 32 + (x * 4 + dx)) * 4
      out[d] = rgb[0]; out[d + 1] = rgb[1]; out[d + 2] = rgb[2]; out[d + 3] = 255
    }
  }
  for (const [x, y] of [[1,2],[2,2],[1,3],[2,3],[5,2],[6,2],[5,3],[6,3],[3,4],[4,4],[2,5],[3,5],[4,5],[5,5],[2,6],[3,6],[4,6],[5,6],[2,7],[5,7]]) setPx(x, y, blk)
  return out
}

function drawEggIcon32 (baseRgb, spotRgb) {
  const out = solidTile32(0, 0, 0, 0)
  for (let y = 0; y < 32; y++) {
    for (let x = 0; x < 32; x++) {
      const nx = (x - 16) / 9.5
      const ny = (y - 17) / 11.5
      if (nx * nx + ny * ny <= 1.0) {
        const d = (y * 32 + x) * 4
        const spot = ((x >> 2) + (y >> 2) * 3) % 5 === 0
        const c = spot ? spotRgb : baseRgb
        out[d] = c[0]; out[d + 1] = c[1]; out[d + 2] = c[2]; out[d + 3] = 255
      }
    }
  }
  return out
}

function drawRedstoneDust32 () {
  const out = solidTile32(0, 0, 0, 0)
  for (let y = 8; y < 24; y++) for (let x = 8; x < 24; x++) {
    if (Math.hypot(x - 16, y - 16) < 8 && ((x + y) % 3 !== 0)) {
      const d = (y * 32 + x) * 4
      out[d] = 225; out[d + 1] = 28; out[d + 2] = 28; out[d + 3] = 255
    }
  }
  return out
}

function drawArmorIcon32 (rgb) {
  const out = solidTile32(0, 0, 0, 0)
  for (let y = 6; y < 26; y++) for (let x = 6; x < 26; x++) {
    const chest = (x >= 9 && x < 23 && y >= 8 && y < 25) || (y >= 8 && y < 16 && (x >= 5 && x < 27))
    if (chest) {
      const d = (y * 32 + x) * 4
      const sh = (x === 6 || y === 8) ? 20 : -10
      out[d] = Math.max(0, Math.min(255, rgb[0] + sh))
      out[d + 1] = Math.max(0, Math.min(255, rgb[1] + sh))
      out[d + 2] = Math.max(0, Math.min(255, rgb[2] + sh))
      out[d + 3] = 255
    }
  }
  return out
}

function drawPistonTop32 (sticky) {
  const out = solidTile32(182, 146, 94, 255)
  for (let y = 0; y < 32; y++) {
    for (let x = 0; x < 32; x++) {
      const d = (y * 32 + x) * 4
      const border = x < 3 || x >= 29 || y < 3 || y >= 29
      const innerRim = (x === 3 || x === 28 || y === 3 || y === 28)
      const grain = (((x >> 1) * 7 + (y >> 2) * 13) % 5) * 4 - 8
      let r = 186 + grain, g = 148 + grain, b = 92 + grain
      if (border) { r -= 26; g -= 22; b -= 16 }
      else if (innerRim) { r -= 52; g -= 44; b -= 32 }
      // 中心活塞推杆铆钉/粘液
      if (sticky && x >= 7 && x < 25 && y >= 7 && y < 25) {
        const edge = x === 7 || x === 24 || y === 7 || y === 24
        const spot = ((x >> 1) + (y >> 1) * 3) % 4 === 0
        r = edge ? 82 : (spot ? 132 : 108)
        g = edge ? 148 : (spot ? 208 : 182)
        b = edge ? 68 : (spot ? 104 : 84)
      } else if (!sticky && x >= 11 && x < 21 && y >= 11 && y < 21) {
        const rim = x === 11 || x === 20 || y === 11 || y === 20
        r = rim ? 96 : 148; g = rim ? 78 : 118; b = rim ? 54 : 74
      }
      out[d] = Math.max(0, Math.min(255, r))
      out[d + 1] = Math.max(0, Math.min(255, g))
      out[d + 2] = Math.max(0, Math.min(255, b))
      out[d + 3] = 255
    }
  }
  return out
}

function drawPistonSide32 () {
  const out = solidTile32(126, 126, 126, 255)
  for (let y = 0; y < 32; y++) {
    for (let x = 0; x < 32; x++) {
      const d = (y * 32 + x) * 4
      const n = (((x >> 1) * 11 + (y >> 1) * 17) % 5) * 5 - 10
      let r, g, b
      if (y < 8) {
        // 顶部木质活塞头
        r = 184 + n; g = 146 + n; b = 92 + n
        if (y === 0 || y === 7) { r -= 32; g -= 26; b -= 18 }
      } else if (y < 12) {
        // 深铁色金属箍带
        r = 72 + (n >> 1); g = 74 + (n >> 1); b = 78 + (n >> 1)
        if ((x >= 6 && x < 10) || (x >= 22 && x < 26)) { r += 34; g += 34; b += 34 }
      } else {
        // 下半部深灰圆石底座 + 两侧金属滑轨
        r = 114 + n; g = 114 + n; b = 116 + n
        if (x < 4 || x >= 28 || y >= 29) { r -= 24; g -= 24; b -= 24 }
        if ((x === 14 || x === 17) && y >= 14 && y < 27) { r -= 30; g -= 30; b -= 30 }
      }
      out[d] = Math.max(0, Math.min(255, r))
      out[d + 1] = Math.max(0, Math.min(255, g))
      out[d + 2] = Math.max(0, Math.min(255, b))
      out[d + 3] = 255
    }
  }
  return out
}

function packAtlas32 (tiles, cols, rows, outPath) {
  const W = cols * 32, H = rows * 32
  const atlas = Buffer.alloc(W * H * 4)
  for (let idx = 0; idx < Math.min(tiles.length, cols * rows); idx++) {
    const col = idx % cols, row = Math.floor(idx / cols), t = tiles[idx]
    for (let y = 0; y < 32; y++) for (let x = 0; x < 32; x++) {
      const s = (y * 32 + x) * 4, d = ((row * 32 + y) * W + (col * 32 + x)) * 4
      atlas[d] = t[s]; atlas[d + 1] = t[s + 1]; atlas[d + 2] = t[s + 2]; atlas[d + 3] = t[s + 3]
    }
  }
  fs.writeFileSync(outPath, encodePng(W, H, atlas))
  console.log(`Generated ${W}x${H} 32x32 atlas (${tiles.length} tiles) -> ${outPath} (${fs.statSync(outPath).size} bytes)`)
}

async function main () {
  console.log(`Downloading full minetest_game 32x32 pack (${NEEDED.length} files) to ${CACHE_DIR}...`)
  await Promise.all(NEEDED.map(rel => download(rel)))

  const dirt = loadTile32('default_dirt.png')
  const stone = loadTile32('default_stone.png')
  const blockTiles = [
    loadTile32('default_grass.png'),                                      // 0
    compositeOver(dirt, loadTile32('default_grass_side.png')),            // 1
    dirt,                                                                 // 2
    stone,                                                                // 3
    loadTile32('default_coal_block.png'),                                 // 4
    loadTile32('default_water.png'),                                      // 5
    loadTile32('default_lava.png'),                                       // 6
    loadTile32('default_sand.png'),                                       // 7
    loadTile32('default_gravel.png'),                                     // 8
    loadTile32('default_tree.png'),                                       // 9
    loadTile32('default_tree_top.png'),                                   // 10
    compositeOver(solidTile32(36, 72, 26, 255), loadTile32('default_leaves_simple.png')), // 11
    loadTile32('default_wood.png'),                                       // 12
    loadTile32('default_brick.png'),                                      // 13
    loadTile32('default_glass.png'),                                      // 14
    compositeOver(stone, loadTile32('default_mineral_iron.png')),         // 15
    loadTile32('default_obsidian.png'),                                   // 16
    loadTile32('default_snow.png'),                                       // 17
    loadTile32('wool_white.png'),                                         // 18
    loadTile32('default_desert_stone.png'),                               // 19
    loadTile32('default_sandstone.png'),                                  // 20
    loadTile32('default_chest_front.png'),                                // 21
    loadTile32('default_cobble.png'),                                     // 22
    solidTile32(255, 255, 255, 255),                                      // 23
    compositeOver(stone, loadTile32('default_mineral_coal.png')),         // 24
    compositeOver(stone, loadTile32('default_mineral_gold.png')),         // 25
    compositeOver(stone, loadTile32('default_mineral_diamond.png')),      // 26
    compositeOver(stone, loadTile32('default_mineral_mese.png')),         // 27
    loadTile32('default_furnace_front.png'),                              // 28
    loadTile32('default_bookshelf.png'),                                  // 29
    loadTile32('default_stone_brick.png'),                                // 30
    loadTile32('default_mossycobble.png'),                                // 31
    loadTile32('default_aspen_tree.png'),                                 // 32
    loadTile32('default_aspen_wood.png'),                                 // 33
    loadTile32('default_pine_tree.png'),                                  // 34
    loadTile32('default_pine_wood.png'),                                  // 35
    loadTile32('default_ice.png'),                                        // 36
    loadTile32('default_clay.png'),                                       // 37
    loadTile32('default_desert_sand.png'),                                // 38
    loadTile32('default_cactus_side.png'),                                // 39
    loadTile32('default_diamond_block.png'),                              // 40
    loadTile32('default_gold_block.png'),                                 // 41
    loadTile32('default_steel_block.png'),                                // 42
    loadTile32('default_obsidian_brick.png'),                             // 43
    drawPixelFace32([232, 194, 156], [58, 36, 22], [68, 86, 178], [134, 82, 62]),      // 44: Steve
    drawPixelFace32([240, 204, 170], [198, 108, 44], [64, 148, 72], [202, 126, 114]),  // 45: Alex
    drawPixelFace32([96, 152, 76], [54, 92, 46], [24, 34, 24], [58, 94, 48], [32, 44, 32]), // 46: Zombie
    drawCreeperFace32(),                                                  // 47: Creeper
    loadTile32('wool_red.png'),                                           // 48
    loadTile32('wool_orange.png'),                                        // 49
    loadTile32('wool_yellow.png'),                                        // 50
    loadTile32('wool_green.png'),                                         // 51
    loadTile32('wool_cyan.png'),                                          // 52
    loadTile32('wool_blue.png'),                                          // 53
    loadTile32('wool_violet.png'),                                        // 54
    loadTile32('wool_pink.png'),                                          // 55
    loadTile32('wool_black.png'),                                         // 56
    loadTile32('wool_grey.png'),                                          // 57
    loadTile32('wool_brown.png'),                                         // 58
    loadTile32('wool_magenta.png'),                                       // 59
    loadTile32('tnt_side.png', true, [200, 48, 36]),                      // 60: TNT
    drawPistonTop32(false),                                               // 61: 活塞顶面
    drawPistonTop32(true),                                                // 62: 粘性活塞顶面
    drawPistonSide32()                                                    // 63: 活塞侧面
  ]
  packAtlas32(blockTiles, 8, 8, OUT_BLOCKS)

  const itemTiles = [
    loadTile32('default_tool_diamondsword.png', false),   // 0
    loadTile32('default_tool_diamondpick.png', false),    // 1
    loadTile32('default_tool_diamondaxe.png', false),     // 2
    loadTile32('default_tool_diamondshovel.png', false),  // 3
    loadTile32('default_tool_steelsword.png', false),     // 4
    loadTile32('default_tool_steelpick.png', false),      // 5
    loadTile32('default_tool_steelaxe.png', false),       // 6
    loadTile32('default_tool_steelshovel.png', false),    // 7
    loadTile32('default_tool_stonesword.png', false),     // 8
    loadTile32('default_tool_stonepick.png', false),      // 9
    loadTile32('farming_tool_steelhoe.png', false),       // 10
    loadTile32('default_apple.png', false),               // 11
    loadTile32('farming_bread.png', false),               // 12
    loadTile32('default_stick.png', false),               // 13
    loadTile32('default_coal_lump.png', false),           // 14
    loadTile32('default_steel_ingot.png', false),         // 15
    loadTile32('default_gold_ingot.png', false),          // 16
    loadTile32('default_diamond.png', false),             // 17
    loadTile32('bucket.png', false),                      // 18
    loadTile32('bucket_water.png', false),                // 19
    loadTile32('bucket_lava.png', false),                 // 20
    loadTile32('default_torch_on_floor.png', false),      // 21
    loadTile32('default_cobble.png', false),              // 22
    loadTile32('default_tool_woodsword.png', false),      // 23
    loadTile32('default_tool_woodpick.png', false),       // 24
    loadTile32('default_tool_woodaxe.png', false),        // 25
    loadTile32('default_tool_woodshovel.png', false),     // 26
    loadTile32('default_tool_mesesword.png', false),      // 27 (金剑)
    loadTile32('default_tool_mesepick.png', false),       // 28 (金镐)
    loadTile32('default_copper_ingot.png', false),        // 29 (铜锭)
    loadTile32('default_flint.png', false),               // 30 (燧石)
    loadTile32('fire_flint_steel.png', false),            // 31 (打火石)
    loadTile32('doors_item_wood.png', false),             // 32 (木门)
    loadTile32('doors_item_steel.png', false),            // 33 (铁门)
    loadTile32('doors_trapdoor.png', false),              // 34 (活板门)
    loadTile32('beds_bed.png', false),                    // 35 (床)
    loadTile32('boats_inventory.png', false),             // 36 (船)
    loadTile32('carts_cart.png', false),                  // 37 (矿车)
    loadTile32('carts_rail_straight.png', false),         // 38 (铁轨)
    loadTile32('carts_rail_straight_pwr.png', false),     // 39 (动力铁轨)
    loadTile32('tnt_gunpowder_inventory.png', false),     // 40 (火药)
    loadTile32('vessels_glass_bottle.png', false),        // 41 (药水/玻璃瓶)
    loadTile32('default_book.png', false),                // 42 (书)
    loadTile32('default_paper.png', false),               // 43 (纸)
    loadTile32('map_mapping_kit.png', false),             // 44 (地图/指南针)
    loadTile32('default_ladder_wood.png', false),         // 45 (梯子)
    loadTile32('xpanes_item_steel_bar.png', false),       // 46 (铁栏杆)
    loadTile32('flowers_rose.png', false),                // 47 (红花)
    loadTile32('flowers_dandelion_yellow.png', false),    // 48 (黄花)
    loadTile32('flowers_mushroom_red.png', false),        // 49 (红蘑菇)
    loadTile32('flowers_mushroom_brown.png', false),      // 50 (棕蘑菇)
    loadTile32('default_sapling.png', false),             // 51 (树苗)
    loadTile32('farming_wheat.png', false),               // 52 (小麦)
    loadTile32('farming_wheat_seed.png', false),          // 53 (种子)
    loadTile32('dye_red.png', false),                     // 54 (染料)
    loadTile32('default_sign_wall_wood.png', false),      // 55 (告示牌)
    drawEggIcon32([232, 160, 168], [160, 72, 86]),        // 56 (刷怪蛋-友善)
    drawEggIcon32([78, 148, 78], [26, 44, 26]),           // 57 (刷怪蛋-敌对)
    drawRedstoneDust32(),                                 // 58 (红石)
    drawArmorIcon32([100, 215, 225]),                     // 59 (钻石护甲)
    drawArmorIcon32([205, 205, 210]),                     // 60 (铁护甲)
    drawArmorIcon32([168, 112, 72])                       // 61 (皮革护甲)
  ]
  packAtlas32(itemTiles, 8, 8, OUT_ITEMS)
}

main().catch(e => { console.error(e); process.exit(1) })
