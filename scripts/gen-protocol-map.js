'use strict'
/**
 * 从 mc-bot-tester/node_modules/minecraft-data 提取全版本（1.7.10 ~ 1.21.11）
 * 控制器所需的精确数据包 ID 与协议特性表，输出为 Android assets/protocol_map.json。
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

const byProto = {}
const seen = new Set()

// 遍历所有 pc 版本，只收集正式版（以及每个协议号的代表版本）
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
  const settingsFields = (p.configuration?.toServer?.types?.packet_settings?.[1] || p.play?.toServer?.types?.packet_settings?.[1] || []).map(x => x.name)
  const plrChatFields = (p.play?.toClient?.types?.packet_player_chat?.[1] || []).map(x => x.name)

  // loginStart 模式:
  //  0: 仅 username (<=1.18.2)
  //  1: username + opt(sig) + opt(uuid) (1.19~1.19.2)
  //  2: username + opt(uuid) (1.19.3~1.20.1)
  //  3: username + raw UUID (1.20.2+)
  let loginStartMode = 0
  if (loginStartFields.includes('signature')) loginStartMode = 1
  else if (loginStartFields.includes('playerUUID')) loginStartMode = loginStartTypes.playerUUID === 'UUID' ? 3 : 2

  // chatCmd 模式:
  //  0: 使用旧 chat 包 (<1.19)
  //  1: command+ts+salt+sigs+signedPreview+prev+lastRej (1.19~1.19.2)
  //  2: command+ts+salt+sigs+msgCount+ack (1.19.3~1.20.4)
  //  3: 仅 command (1.20.5+ 无签名命令包)
  let chatCmdMode = 0
  if (playC.chat_command !== undefined) {
    if (chatCmdFields.length === 1) chatCmdMode = 3
    else if (chatCmdFields.includes('signedPreview')) chatCmdMode = 1
    else chatCmdMode = 2
  }

  // chatMsg 模式:
  //  0: 使用旧 chat 包 (<1.19)
  //  1: 1.19~1.19.2
  //  2: 1.19.3~1.21.4 (message+ts+salt+optSig+offset+ack3)
  //  3: 1.21.5+ (同上 + checksum u8)
  let chatMsgMode = 0
  if (playC.chat_message !== undefined) {
    if (chatMsgFields.includes('signedPreview')) chatMsgMode = 1
    else if (chatMsgFields.includes('checksum')) chatMsgMode = 3
    else chatMsgMode = 2
  }

  const has = (f) => { try { return !!d.supportFeature(f) } catch { return false } }

  const settingsCount = v.version >= 768 ? 9 : v.version >= 757 ? 8 : v.version >= 755 ? 7 : 6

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
      settingsCount
    },
    cfgS: pick(cfgS, ['custom_payload', 'disconnect', 'finish_configuration', 'keep_alive', 'ping', 'select_known_packs', 'code_of_conduct']),
    cfgC: pick(cfgC, ['settings', 'custom_payload', 'finish_configuration', 'keep_alive', 'pong', 'select_known_packs', 'accept_code_of_conduct']),
    playS: pick(playS, ['keep_alive', 'ping', 'disconnect', 'kick_disconnect', 'login', 'entity_status', 'position', 'chat', 'system_chat', 'player_chat', 'profileless_chat', 'player_info', 'player_remove', 'custom_payload', 'chunk_batch_finished', 'update_health', 'start_configuration']),
    playC: pick(playC, ['keep_alive', 'pong', 'teleport_confirm', 'position_look', 'settings', 'chat', 'chat_message', 'chat_command', 'custom_payload', 'chunk_batch_received', 'client_command', 'player_loaded', 'configuration_acknowledged'])
  }
}

fs.mkdirSync(path.dirname(OUT_PATH), { recursive: true })
fs.writeFileSync(OUT_PATH, JSON.stringify({ generatedAt: new Date().toISOString(), protocols: byProto }, null, 2))
console.log(`Generated ${Object.keys(byProto).length} protocol entries -> ${OUT_PATH} (${fs.statSync(OUT_PATH).size} bytes)`)
