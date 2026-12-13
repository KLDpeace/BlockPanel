'use strict'
/**
 * 零依赖生成 BlockPanel 144x144 PNG 图标（深板岩底色 + 翡翠绿像素方框与终端提示符 >_）
 */
const fs = require('node:fs')
const path = require('node:path')
const zlib = require('node:zlib')

const W = 144; const H = 144
const rgba = Buffer.alloc(W * H * 4)

function setPx (x, y, r, g, b, a = 255) {
  if (x < 0 || x >= W || y < 0 || y >= H) return
  const i = (y * W + x) * 4
  rgba[i] = r; rgba[i + 1] = g; rgba[i + 2] = b; rgba[i + 3] = a
}

function fillRect (x0, y0, w, h, r, g, b) {
  for (let y = y0; y < y0 + h; y++) {
    for (let x = x0; x < x0 + w; x++) setPx(x, y, r, g, b)
  }
}

// 圆角深板岩背景 (#161B22)
const rad = 28
for (let y = 0; y < H; y++) {
  for (let x = 0; x < W; x++) {
    const cx = x < rad ? rad - 1 : (x >= W - rad ? W - rad : x)
    const cy = y < rad ? rad - 1 : (y >= H - rad ? H - rad : y)
    const dx = x - cx; const dy = y - cy
    if (dx * dx + dy * dy <= rad * rad) {
      setPx(x, y, 22, 27, 34, 255)
    }
  }
}

// 内框边框（翡翠绿 #38A169）
fillRect(22, 22, 100, 6, 56, 161, 105)
fillRect(22, 116, 100, 6, 56, 161, 105)
fillRect(22, 22, 6, 100, 56, 161, 105)
fillRect(116, 22, 6, 100, 56, 161, 105)

// 内井深底 (#0B0E12)
fillRect(28, 28, 88, 88, 11, 14, 18)

// 像素风格 ">" 终端符号 (#68D391)
for (let i = 0; i < 4; i++) {
  fillRect(42 + i * 7, 46 + i * 7, 9, 9, 104, 211, 145)
  fillRect(42 + i * 7, 94 - i * 7, 9, 9, 104, 211, 145)
}
// 下划线光标 "_" (#ECC94B 金锭色点缀)
fillRect(76, 89, 28, 9, 236, 201, 75)

// 编码标准 PNG
function crc32 (buf) {
  let c = 0xffffffff
  for (let i = 0; i < buf.length; i++) {
    c ^= buf[i]
    for (let k = 0; k < 8; k++) c = (c >>> 1) ^ (0xedb88320 & -(c & 1))
  }
  return (c ^ 0xffffffff) >>> 0
}
function chunk (type, data) {
  const len = Buffer.alloc(4); len.writeUInt32BE(data.length, 0)
  const t = Buffer.from(type, 'ascii')
  const crcBuf = Buffer.alloc(4); crcBuf.writeUInt32BE(crc32(Buffer.concat([t, data])), 0)
  return Buffer.concat([len, t, data, crcBuf])
}

const raw = Buffer.alloc((W * 4 + 1) * H)
for (let y = 0; y < H; y++) {
  raw[y * (W * 4 + 1)] = 0
  rgba.copy(raw, y * (W * 4 + 1) + 1, y * W * 4, (y + 1) * W * 4)
}
const ihdr = Buffer.alloc(13)
ihdr.writeUInt32BE(W, 0); ihdr.writeUInt32BE(H, 4)
ihdr[8] = 8; ihdr[9] = 6; ihdr[10] = 0; ihdr[11] = 0; ihdr[12] = 0

const png = Buffer.concat([
  Buffer.from([137, 80, 78, 71, 13, 10, 26, 10]),
  chunk('IHDR', ihdr),
  chunk('IDAT', zlib.deflateSync(raw)),
  chunk('IEND', Buffer.alloc(0))
])

const outDir = path.resolve(__dirname, '../app/src/main/res/mipmap-xxhdpi')
fs.mkdirSync(outDir, { recursive: true })
const outPath = path.join(outDir, 'ic_launcher.png')
fs.writeFileSync(outPath, png)
console.log(`Generated icon -> ${outPath} (${png.length} bytes)`)
