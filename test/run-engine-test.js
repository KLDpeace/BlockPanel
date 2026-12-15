'use strict'
const assert = require('node:assert/strict')
const path = require('node:path')
const { spawn } = require('node:child_process')
const mc = require('C:/Users/Administrator/.gemini/antigravity/scratch/mc-bot-tester/node_modules/minecraft-protocol')
const md = require('C:/Users/Administrator/.gemini/antigravity/scratch/mc-bot-tester/node_modules/minecraft-data')
const { Writer, Reader } = require('C:/Users/Administrator/.gemini/antigravity/scratch/mc-bot-tester/lib/util')

function encodeForgeD (mods) {
  const w = new Writer().bool(false).byte(mods.length >> 8).byte(mods.length & 0xff)
  for (const m of mods) {
    w.varint(0).string(m.modId).string(m.modmarker)
  }
  const buf = w.build()
  const size = buf.length
  let out = String.fromCharCode(size & 0x7fff, (size >>> 15) & 0x7fff)
  let acc = 0; let bits = 0
  for (const b of buf) {
    acc |= b << bits; bits += 8
    while (bits >= 15) { out += String.fromCharCode(acc & 0x7fff); acc >>>= 15; bits -= 15 }
  }
  if (bits > 0) out += String.fromCharCode(acc & 0x7fff)
  return out
}

function wrapLogin (inner, payload) {
  return new Writer().string(inner).varint(payload.length).bytes(payload).build()
}

async function main () {
  const p112 = 25621; const p120 = 25622; const p121 = 25623
  const checks = { fml1Done: false, fml3Done: false, authmeLogin: false, fabricDone: false, s112Settings: false, s112PosLook: false }

  // 1) 1.12.2 Forge FML1 mock server
  const s112 = mc.createServer({
    'online-mode': false,
    host: '127.0.0.1',
    port: p112,
    version: '1.12.2',
    beforePing: (res) => {
      res.players.online = 2
      res.players.sample = [{ name: 'Alice', id: '00000000-0000-3000-8000-000000000001' }, { name: 'Bob', id: '00000000-0000-3000-8000-000000000002' }]
      res.modinfo = { type: 'FML', modList: [{ modid: 'minecraft', version: '1.12.2' }, { modid: 'forge', version: '14.23.5' }, { modid: 'hbm', version: '1.0' }] }
      return res
    }
  })
  s112.on('login', (sc) => {
    sc.write('custom_payload', { channel: 'FML|HS', data: Buffer.from([0, 2]) })
    sc.on('custom_payload', (p) => {
      if (p.channel !== 'FML|HS') return
      const r = new Reader(p.data)
      const disc = r.sbyte()
      if (disc === 2) sc.write('custom_payload', { channel: 'FML|HS', data: new Writer().byte(2).varint(0).build() })
      else if (disc === -1) {
        const phase = r.byte()
        if (phase === 2) sc.write('custom_payload', { channel: 'FML|HS', data: new Writer().byte(3).bool(false).build() })
        else if (phase === 3) sc.write('custom_payload', { channel: 'FML|HS', data: Buffer.from([0xff, 2]) })
        else if (phase === 4) sc.write('custom_payload', { channel: 'FML|HS', data: Buffer.from([0xff, 3]) })
        else if (phase === 5) {
          checks.fml1Done = true
          sc.write('login', { entityId: 7, gameMode: 0, dimension: 0, difficulty: 1, maxPlayers: 20, levelType: 'default', reducedDebugInfo: false })
          sc.write('position', { x: 0, y: 64, z: 0, yaw: 0, pitch: 0, flags: 0, teleportId: 3 })
          sc.write('entity_status', { entityId: 7, entityStatus: 28 })
          sc.write('player_info', {
            action: 'add_player',
            data: [
              { uuid: '00000000-0000-3000-8000-000000000001', name: 'Alice', properties: [], gamemode: 0, ping: 35, displayName: null },
              { uuid: sc.uuid, name: sc.username, properties: [], gamemode: 0, ping: 10, displayName: null }
            ]
          })
          sc.write('update_time', { age: [0, 100], time: [0, 6000] })
          sc.write('game_state_change', { reason: 1, gameMode: 0 })
          sc.write('game_state_change', { reason: 3, gameMode: 1 })
          sc.write('difficulty', { difficulty: 2 })
          // 发送 1.12.2 测试区块 (0,0) Section 4 (Y=64..79) 包含草方块 (id=2 -> state=32) + Alice 实体
          {
            const sw = new Writer()
            sw.byte(4) // 4 bits per block
            sw.varint(2) // palette len: [0=air, 32=grass]
            sw.varint(0).varint(32)
            sw.varint(256) // 4096 * 4 / 64 = 256 longs
            // 仅 y=0 层 (256 个方块 -> 前 16 个 long 全为 palette index 1 = 0x1111111111111111)
            for (let i = 0; i < 16; i++) sw.bytes(Buffer.from('1111111111111111', 'hex'))
            for (let i = 16; i < 256; i++) sw.bytes(Buffer.alloc(8))
            sw.bytes(Buffer.alloc(4096)) // blockLight + skyLight
            sw.bytes(Buffer.alloc(256)) // biomes
            sc.write('map_chunk', { x: 0, z: 0, groundUp: true, bitMap: 1 << 4, chunkData: sw.build(), blockEntities: [] })
            sc.write('named_entity_spawn', {
              entityId: 42,
              playerUUID: '00000000-0000-3000-8000-000000000001',
              x: 8.5, y: 65.0, z: 8.5,
              yaw: 64, pitch: 10,
              metadata: []
            })
          }
          setTimeout(() => {
            try {
              sc.write('player_info', {
                action: 'add_player',
                data: [
                  { uuid: '00000000-0000-3000-8000-000000000003', name: 'Charlie', properties: [], gamemode: 0, ping: 22, displayName: null }
                ]
              })
              setTimeout(() => {
                try {
                  sc.write('player_info', {
                    action: 'update_game_mode',
                    data: [
                      { uuid: '00000000-0000-3000-8000-000000000003', gamemode: 1 }
                    ]
                  })
                } catch (e) { console.error('creative mock err:', e) }
              }, 120)
            } catch {}
          }, 550)
        }
      }
    })
    sc.on('settings', () => { checks.s112Settings = true })
    sc.on('position_look', () => { checks.s112PosLook = true })
    sc.on('chat', (p) => {
      if (p.message === '/op 123') {
        sc.write('chat', { message: JSON.stringify({ translate: 'commands.op.success', with: ['123'] }), position: 1 })
      }
    })
  })

  // 2) 1.20.1 Forge FML3 mock server
  const mods120 = [{ modId: 'minecraft', modmarker: '1.20.1' }, { modId: 'forge', modmarker: '47.3.0' }, { modId: 'create', modmarker: '0.5.1' }]
  const d120 = encodeForgeD(mods120)
  const login120 = md('1.20.1').loginPacket
  const s120 = mc.createServer({ 'online-mode': false, host: '127.0.0.1', port: p120, version: '1.20.1' })
  s120.removeAllListeners('connection')
  s120.on('connection', (sc) => {
    sc.on('set_protocol', (p) => {
      if (p.nextState === 2) sc.state = mc.states.LOGIN
      else if (p.nextState === 1) sc.state = mc.states.STATUS
    })
    sc.on('ping_start', () => {
      sc.write('server_info', {
        response: JSON.stringify({
          version: { name: '1.20.1', protocol: 763 },
          players: { max: 20, online: 0 },
          description: { text: 'Mock Forge 1.20.1' },
          forgeData: { fmlNetworkVersion: 3, d: d120 }
        })
      })
    })
    sc.on('ping', (p) => sc.write('ping', { time: p.time }))
    sc.on('login_start', (p) => {
      sc.username = p.username
      const w = new Writer().byte(1)
      w.varint(3); ['minecraft', 'forge', 'create'].forEach(m => w.string(m))
      w.varint(1); w.string('create:main').string('2')
      w.varint(0)
      sc.write('login_plugin_request', { messageId: 1, channel: 'fml:loginwrapper', data: wrapLogin('fml:handshake', w.build()) })
    })
    sc.on('login_plugin_response', (p) => {
      if (p.messageId === 1) {
        sc.write('login_plugin_request', { messageId: 2, channel: 'fml:loginwrapper', data: wrapLogin('fml:handshake', Buffer.from([3, 0])) })
      } else if (p.messageId === 2) {
        checks.fml3Done = true
        sc.write('success', { uuid: '00000000-0000-3000-8000-000000000020', username: sc.username, properties: [] })
        sc.state = mc.states.PLAY
        sc.write('login', { ...login120, entityId: 11 })
      }
    })
    sc.on('chat_command', (p) => {
      if (p.command === 'login secret123') {
        checks.authmeLogin = true
        sc.write('system_chat', { content: JSON.stringify({ text: 'AuthMe: Login successful!' }), isActionBar: false })
      } else if (p.command === 'gamemode creative') {
        sc.write('system_chat', { content: JSON.stringify({ text: 'Switched to creative mode' }), isActionBar: false })
      }
    })
  })

  // 3) 1.21.1 Configuration + Fabric Sync + NBT system_chat mock server
  const login121 = md('1.21.1').loginPacket
  const s121 = mc.createServer({ 'online-mode': false, host: '127.0.0.1', port: p121, version: '1.21.1' })
  s121.on('playerJoin', (sc) => {
    sc.write('login', { ...login121, entityId: 21 })
    sc.on('chat_command', (p) => {
      if (p.command === 'time set day') {
        sc.write('system_chat', { content: { type: 'compound', name: '', value: { text: { type: 'string', value: 'Time set to day' } } }, isActionBar: false })
      }
    })
  })
  // 也在 configuration 阶段测 Fabric sync
  s121.on('connection', (sc) => {
    sc.on('login_acknowledged', () => {
      setTimeout(() => {
        try { sc.write('custom_payload', { channel: 'minecraft:register', data: Buffer.from('fabric:registry/sync/direct\0') }) } catch {}
      }, 20)
    })
    sc.on('custom_payload', (p) => {
      if (p.channel === 'fabric:registry/sync/complete') checks.fabricDone = true
    })
  })

  await Promise.all([
    new Promise(r => s112.once('listening', r)),
    new Promise(r => s120.once('listening', r)),
    new Promise(r => s121.once('listening', r))
  ])

  const root = path.resolve(__dirname, '..')
  const mapPath = path.join(root, 'app/src/main/assets/protocol_map.json')
  const buildDir = 'G:/android-dev/test-classes'

  const code = await new Promise((resolve, reject) => {
    const child = spawn('java', ['-cp', buildDir, 'McEngineTest', mapPath, String(p112), String(p120), String(p121)], { stdio: 'inherit' })
    child.on('error', reject)
    child.on('exit', resolve)
  })
  s112.close(); s120.close(); s121.close()

  assert.equal(code, 0, 'Java test process failed')
  assert.equal(checks.fml1Done, true, 'FML1 handshake should complete')
  assert.equal(checks.s112Settings, true, '1.12.2 settings should be sent')
  assert.equal(checks.s112PosLook, true, '1.12.2 position_look should be sent')
  assert.equal(checks.fml3Done, true, 'FML3 handshake should complete')
  assert.equal(checks.authmeLogin, true, 'AuthMe /login should be sent automatically')
  console.log('ALL SERVER-SIDE ASSERTIONS PASSED!')
  process.exit(0)
}

main().catch((e) => { console.error(e); process.exit(1) })
