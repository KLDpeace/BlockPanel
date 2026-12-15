'use strict'

const $ = (id) => document.getElementById(id)
const native = window.BlockPanel || null

const THEMES = {
  matcha: { name: '抹茶纸感', bg: '#F7F3E8', nav: '#FFFFFF' },
  sakura: { name: '樱花粉', bg: '#FFF5F7', nav: '#FFFFFF' },
  honey: { name: '蜂蜜奶油', bg: '#FFF9EC', nav: '#FFFFFF' },
  mint: { name: '薄荷莫奈', bg: '#F2FAF5', nav: '#FFFFFF' },
  strawberry: { name: '草莓牛奶', bg: '#FFF6F8', nav: '#FFFFFF' }
}

const Store = {
  get (key, fallback) {
    try {
      const raw = native ? native.loadData(key) : localStorage.getItem('bp_' + key)
      return raw ? JSON.parse(raw) : fallback
    } catch { return fallback }
  },
  set (key, val) {
    const str = JSON.stringify(val)
    try {
      if (native) native.saveData(key, str)
      else localStorage.setItem('bp_' + key, str)
    } catch {}
  }
}

const DEFAULT_PROFILE = {
  id: 'default',
  name: '默认服务器',
  host: '127.0.0.1',
  port: 25565,
  username: 'AdminBot',
  authmePassword: '',
  version: 'auto',
  loader: 'auto'
}

const DEFAULT_PREFS = {
  theme: 'matcha',
  autoConnect: true,
  autoReconnect: true,
  showAddress: false,
  termQuickOpen: true,
  notifyPlayerJoin: true,
  notifyCreativeMode: true,
  autoRevertCreative: false,
  notifyKeywordsEnabled: true,
  alertKeywords: [],
  keepAliveEnabled: true,
  keepAliveSilentAudio: true,
  keepAliveOnePixel: true,
  povChunks: 4,
  autoJump: true,
  controlAutoFullscreen: true,
  playerSkin: 'steve'
}

const DEFAULT_CUSTOM_PRESETS = [
  { id: 'c1', label: '查看在线列表', command: '/list' },
  { id: 'c2', label: '公告问好', command: '/say 服务器运行正常' }
]

const savedProfilesRaw = Store.get('profiles', null)
const hasSavedProfiles = Array.isArray(savedProfilesRaw) && savedProfilesRaw.length > 0
let profiles = hasSavedProfiles ? savedProfilesRaw : [{ ...DEFAULT_PROFILE }]
let activeProfileId = Store.get('activeProfileId', profiles[0].id)
let prefs = { ...DEFAULT_PREFS, ...Store.get('appPrefs', {}) }
let customPresets = Store.get('customPresets', DEFAULT_CUSTOM_PRESETS)
if (!Array.isArray(customPresets)) customPresets = []
let cmdHistory = Store.get('cmdHistory', [])
let histIdx = cmdHistory.length

let currentPage = 'home'
let termOnlyCmds = false
let termQuickOpen = prefs.termQuickOpen !== false
let expandedPlayer = null
let armedBanIpPlayer = null
let lastPlayersSig = ''
let openSheetId = null
let reqCounter = 1
const pendingReqs = new Map()
let keepAliveInfo = null
let creativeLog = []
let povRenderer = null
let povTimer = 0
let povMeshVer = -1
let povTarget = ''
let povFreeLook = false
let povControlSelf = false
let povFullscreen = false
let povLandscape = false
let mcMoveState = { joyFwd: 0, joyStr: 0, jump: false, sneakToggle: false, flyDown: false, sprint: false, flying: false }
let mcTapQueue = { fwd: 0, str: 0, jump: false }
let mcLastFwdTap = 0
let mcLastJumpTap = 0
let mcMoveTimer = 0
let mcLookQueue = { yaw: 0, pitch: 0 }
let lastHudSig = ''
let creativeCatalog = []
let creativeTab = '0'

// 参考大肥鱼MC TouchControls 9x9 像素按键图标
const MC_PIXEL_ICONS = (() => {
  const I = {
    up: ['....#....', '...###...', '..#####..', '.#######.', '#########', '...###...', '...###...', '...###...', '...###...'],
    ul: ['#####....', '####.....', '####.....', '#####....', '#..###...', '....###..', '.....###.', '......###', '.......##'],
    jump: ['....#....', '...###...', '..#####..', '.#######.', '#########', '...###...', '...###...', '.........', '#########'],
    sneak: ['..#####..', '.##...##.', '##.....##', '#.......#', '#.......#', '#.......#', '##.....##', '.##...##.', '..#####..'],
    sneakOn: ['..#####..', '.#######.', '#########', '#########', '#########', '#########', '#########', '.#######.', '..#####..']
  }
  const cw = a => a[0].split('').map((_, i) => a.map(r => r[i]).reverse().join(''))
  I.right = cw(I.up)
  I.down = cw(I.right)
  I.left = cw(I.down)
  I.ur = I.ul.map(r => [...r].reverse().join(''))
  I.descend = [...I.jump].reverse()
  const toSvg = (rows) => {
    let rects = ''
    for (let y = 0; y < rows.length; y++) {
      for (let x = 0; x < rows[y].length; x++) {
        if (rows[y][x] === '#') rects += `<rect x="${x}" y="${y}" width="1" height="1"/>`
      }
    }
    return `<svg viewBox="0 0 9 9" fill="#ffffff">${rects}</svg>`
  }
  const out = {}
  for (const [k, v] of Object.entries(I)) out[k] = toSvg(v)
  return out
})()

function applyTouchPixelIcons () {
  const map = { ul: 'ul', up: 'up', ur: 'ur', left: 'left', right: 'right', down: 'down' }
  document.querySelectorAll('#mcTouchLeft [data-dpad]').forEach(btn => {
    const k = map[btn.dataset.dpad]
    if (k && MC_PIXEL_ICONS[k]) btn.innerHTML = MC_PIXEL_ICONS[k]
  })
  $('btnMcSneakToggle').innerHTML = mcMoveState.sneakToggle ? MC_PIXEL_ICONS.sneakOn : MC_PIXEL_ICONS.sneak
  $('btnMcJump').innerHTML = MC_PIXEL_ICONS.jump
  $('btnMcFlyDown').innerHTML = MC_PIXEL_ICONS.descend
}

let mcState = {
  state: 'disconnected',
  stage: '-',
  error: '',
  host: '',
  port: 25565,
  username: '',
  hasAuthme: false,
  opLevel: 0,
  worldTimeSlot: '',
  worldWeather: 'clear',
  selfGamemode: -1,
  worldDifficulty: -1,
  version: '',
  loaderName: '',
  motd: '',
  modCount: 0,
  latency: 0,
  onlinePlayers: 0,
  maxPlayers: 0,
  players: [],
  terminal: []
}

function esc (s) {
  return String(s ?? '').replace(/[&<>"']/g, ch => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[ch]))
}

function getActiveProfile () {
  return profiles.find(p => p.id === activeProfileId) || profiles[0]
}

function saveProfiles () {
  Store.set('profiles', profiles)
  Store.set('activeProfileId', activeProfileId)
}

function savePrefs () {
  Store.set('appPrefs', prefs)
}

function applyTheme (id) {
  const key = THEMES[id] ? id : 'matcha'
  prefs.theme = key
  document.documentElement.setAttribute('data-theme', key)
  document.querySelectorAll('[data-theme-pick]').forEach(btn => {
    btn.classList.toggle('active', btn.dataset.themePick === key)
  })
  if (native && typeof native.setSystemBars === 'function') {
    const t = THEMES[key]
    try { native.setSystemBars(t.bg, t.nav) } catch {}
  }
}

function toast (msg, isErr = false) {
  const el = document.createElement('div')
  el.className = 'toast' + (isErr ? ' toast-err' : '')
  el.textContent = msg
  $('toastHost').appendChild(el)
  setTimeout(() => el.remove(), 3200)
}

// ---------- 127.0.0.1 回环 IP 安全防护 ----------
function isBlockedLoopbackIp (raw) {
  const s = String(raw || '').trim().toLowerCase().replace(/^\[|\]$/g, '')
  if (!s) return false
  if (s === 'localhost' || s === '::1' || s === '0:0:0:0:0:0:0:1' || s === '0.0.0.0' || s === '::ffff:127.0.0.1') return true
  if (/^127\.\d{1,3}\.\d{1,3}\.\d{1,3}$/.test(s)) return true
  return false
}

function checkCommandSafety (cmd) {
  const m = String(cmd || '').trim().match(/^\/?ban-ip\s+(\S+)/i)
  if (m && isBlockedLoopbackIp(m[1])) {
    return `已拦截：禁止封禁本地回环 IP (${m[1]})，否则内网穿透/本地代理下所有玩家将无法进服！`
  }
  return null
}

// ---------- 页面与弹窗 ----------
function switchPage (name) {
  currentPage = name
  document.querySelectorAll('.page').forEach(p => p.classList.toggle('active', p.id === 'page-' + name))
  document.querySelectorAll('.tab-item').forEach(t => t.classList.toggle('active', t.dataset.page === name))
  ;['Home', 'Terminal', 'Presets', 'Players', 'Settings'].forEach(k => {
    $('topRight' + k).classList.toggle('hidden', k.toLowerCase() !== name)
  })
  if (name === 'terminal') {
    const w = $('termWell')
    w.scrollTop = w.scrollHeight
  } else if (name === 'settings') {
    renderSettingsProfiles()
    fillProfileForm(getActiveProfile())
    renderGeneralSwitches()
  }
}

function openSheet (id) {
  openSheetId = id
  $(id).classList.remove('hidden')
}

function closeSheet (id) {
  const target = id || openSheetId
  if (!target) return false
  if (target === 'pov3dSheet') stopPov3D()
  $(target).classList.add('hidden')
  if (openSheetId === target) openSheetId = null
  return true
}

function compassLabel (yaw) {
  const a = ((yaw % 360) + 360) % 360
  if (a >= 315 || a < 45) return '南 (+Z)'
  if (a < 135) return '西 (-X)'
  if (a < 225) return '北 (-Z)'
  return '东 (+X)'
}

function getPovChunks () {
  const n = parseInt(prefs.povChunks, 10)
  return (n >= 1 && n <= 32) ? n : 4
}

function iconStyle (iconCode) {
  if (iconCode === undefined || iconCode === null) return ''
  const isBlock = iconCode >= 100
  const idx = isBlock ? (iconCode - 100) : iconCode
  const col = idx % 8
  const row = Math.floor(idx / 8)
  const file = isBlock ? 'blocks_atlas.png' : 'items_atlas.png'
  return `background-image:url('${file}');background-position:-${col * 22}px -${row * 22}px;`
}

function slotHtml (slotData, slotIdx, extraCls = '') {
  if (!slotData) {
    return `<button type="button" class="mc-slot ${extraCls}" data-inv-slot="${slotIdx}"></button>`
  }
  const isBlk = slotData.icon >= 100
  const cnt = slotData.count > 1 ? `<span class="mc-cnt mono">${slotData.count}</span>` : ''
  return `<button type="button" class="mc-slot ${extraCls}" data-inv-slot="${slotIdx}" title="${esc(slotData.name || '')}"><span class="mc-icon ${isBlk ? 'mc-icon-blk' : ''}" style="${iconStyle(slotData.icon)}"></span>${cnt}</button>`
}

function renderMcHud (snap) {
  const s = snap || mcState
  const inv = mcState.inventory || []
  const held = s.heldSlot !== undefined ? s.heldSlot : (mcState.heldSlot || 0)
  const gm = s.gamemode !== undefined ? s.gamemode : mcState.selfGamemode
  const hp = Math.round(s.health !== undefined ? s.health : (mcState.health ?? 20))
  const food = Math.round(s.food !== undefined ? s.food : (mcState.food ?? 20))
  const lvl = s.expLevel !== undefined ? s.expLevel : (mcState.expLevel || 0)
  const prog = s.expProgress !== undefined ? s.expProgress : (mcState.expProgress || 0)

  const sig = `${held}|${gm}|${hp}|${food}|${lvl}|${Math.round(prog * 100)}|` +
    inv.slice(36, 46).map(x => x ? `${x.id}:${x.count}` : '').join(',')
  if (sig === lastHudSig) return
  lastHudSig = sig

  const showSurvivalBars = (gm !== 1 && gm !== 3)
  $('mcStatusBars').classList.toggle('hidden', !showSurvivalBars)
  $('mcXpWrap').classList.toggle('hidden', !showSurvivalBars)
  if (showSurvivalBars) {
    let hHtml = ''
    for (let i = 0; i < 10; i++) {
      const v = hp - i * 2
      hHtml += v >= 2 ? '<span class="mc-h-full">♥</span>' : v === 1 ? '<span class="mc-h-half">♥</span>' : '<span class="mc-h-empty">♡</span>'
    }
    $('mcHearts').innerHTML = hHtml
    let fHtml = ''
    for (let i = 0; i < 10; i++) {
      const v = food - i * 2
      fHtml += v >= 1 ? '<span class="mc-f-full">●</span>' : '<span class="mc-f-empty">○</span>'
    }
    $('mcFoods').innerHTML = fHtml
    $('mcXpLvl').textContent = lvl > 0 ? String(lvl) : ''
    $('mcXpFill').style.width = Math.max(0, Math.min(100, Math.round(prog * 100))) + '%'
  }

  let hb = ''
  for (let i = 0; i < 9; i++) {
    hb += slotHtml(inv[36 + i], 36 + i, i === held ? 'sel' : '')
  }
  $('mcHotbar').innerHTML = hb

  const heldItem = inv[36 + held]
  if (heldItem && heldItem.name) {
    $('mcItemTip').textContent = heldItem.name
    $('mcItemTip').classList.remove('hidden')
  } else {
    $('mcItemTip').classList.add('hidden')
  }
}

let crFilteredList = []
let crRenderedCount = 0
let selectedCreativeItem = null

function crSlotHtml (it) {
  const isBlk = it.icon >= 100
  const selCls = (selectedCreativeItem && selectedCreativeItem.id === it.id) ? ' sel' : ''
  return `<button type="button" class="mc-slot${selCls}" data-cr-item="${it.id}" data-cr-cat="${it.cat}" data-cr-icon="${it.icon}" data-cr-name="${esc(it.name)}" title="${esc(it.name)}"><span class="mc-icon ${isBlk ? 'mc-icon-blk' : ''}" style="${iconStyle(it.icon)}"></span></button>`
}

function appendMoreCreativeItems () {
  const grid = $('mcCreativeGrid')
  if (!grid || crRenderedCount >= crFilteredList.length) return
  const next = crFilteredList.slice(crRenderedCount, crRenderedCount + 120)
  crRenderedCount += next.length
  grid.insertAdjacentHTML('beforeend', next.map(crSlotHtml).join(''))
}

function placeCreativeItemInHotbar (hs, item) {
  const slot = 36 + hs
  const count = (item.cat === 5 || item.cat === 6) ? 1 : 64
  mcState.heldSlot = hs
  if (!Array.isArray(mcState.inventory)) mcState.inventory = new Array(46).fill(null)
  mcState.inventory[slot] = { id: item.id, count, name: item.name, icon: item.icon }
  if (native && typeof native.setCreativeSlot === 'function') {
    native.setCreativeSlot(slot, item.id, count)
  }
  if (native && typeof native.selectHotbarSlot === 'function') {
    native.selectHotbarSlot(hs)
  }
  $('mcCrTip').textContent = `已放入快捷栏第 ${hs + 1} 格：${item.name} ×${count}（可直接关闭背包放置）`
  let chot = ''
  for (let i = 36; i <= 44; i++) chot += slotHtml(mcState.inventory[i], i, (i - 36) === hs ? 'sel' : '')
  $('mcCrHotSlots').innerHTML = chot
  lastHudSig = ''
  renderMcHud()
}

function renderInventoryWindow () {
  const isCreative = mcState.selfGamemode === 1
  const inv = mcState.inventory || []
  const held = mcState.heldSlot || 0
  $('mcInvUser').textContent = getActiveProfile().username || 'Player'

  // 同步皮肤预览
  const isAlex = prefs.playerSkin === 'alex'
  $('mpHeadFace').classList.toggle('alex', isAlex)
  $('mpBodyShirt').classList.toggle('alex', isAlex)
  $('mpLegsPants').classList.toggle('alex', isAlex)

  $('mcCreativeTabs').classList.toggle('hidden', !isCreative)
  const showCreativeCatalog = isCreative && creativeTab !== 'inv'
  $('mcInvTitle').textContent = isCreative ? '创造模式物品栏' : '物品栏 & 背包'
  $('mcCreativeBody').classList.toggle('hidden', !showCreativeCatalog)
  $('mcSurvivalBody').classList.toggle('hidden', showCreativeCatalog)

  if (showCreativeCatalog) {
    if (!creativeCatalog.length && native && typeof native.getCreativeCatalog === 'function') {
      try { creativeCatalog = JSON.parse(native.getCreativeCatalog()) } catch {}
    }
    $('mcCrSearchWrap').classList.toggle('hidden', creativeTab !== 'search')
    const q = creativeTab === 'search' ? ($('mcCrSearch').value || '').trim().toLowerCase() : ''
    crFilteredList = creativeCatalog.filter(it => {
      if (creativeTab === 'search') return !q || (it.name || '').toLowerCase().includes(q)
      return String(it.cat) === String(creativeTab)
    })
    crRenderedCount = 0
    const grid = $('mcCreativeGrid')
    grid.innerHTML = ''
    grid.scrollTop = 0
    if (crFilteredList.length) {
      appendMoreCreativeItems()
    } else {
      grid.innerHTML = '<div class="empty-tip" style="grid-column:1/-1;padding:16px">未找到匹配物品</div>'
    }
    if (selectedCreativeItem) {
      $('mcCrTip').textContent = `已选中：${selectedCreativeItem.name} · 点下方快捷栏格子放入（或再点一次直接放第 ${held + 1} 格）`
    } else {
      $('mcCrTip').textContent = `当前分类共 ${crFilteredList.length} 项（全服 ${creativeCatalog.length} 项）· 点物品高亮选中，再点快捷栏放入`
    }

    let chot = ''
    for (let i = 36; i <= 44; i++) chot += slotHtml(inv[i], i, (i - 36) === held ? 'sel' : '')
    $('mcCrHotSlots').innerHTML = chot
    return
  }

  let armor = ''
  for (let i = 5; i <= 8; i++) armor += slotHtml(inv[i], i)
  $('mcArmorSlots').innerHTML = armor

  let craft = ''
  for (let i = 1; i <= 4; i++) craft += slotHtml(inv[i], i)
  $('mcCraftSlots').innerHTML = craft

  $('mcOffhandSlot').innerHTML = slotHtml(inv[45], 45)

  let main = ''
  for (let i = 9; i <= 35; i++) main += slotHtml(inv[i], i)
  $('mcMainInvSlots').innerHTML = main

  let hot = ''
  for (let i = 36; i <= 44; i++) hot += slotHtml(inv[i], i, (i - 36) === held ? 'sel' : '')
  $('mcInvHotSlots').innerHTML = hot
}

const useNative3D = !!(native && typeof native.configureNativePov === 'function')

function syncNativePovBounds () {
  if (!useNative3D || openSheetId !== 'pov3dSheet') return
  const canvas = $('povCanvas')
  if (!canvas) return
  if (povFullscreen) {
    try { native.setNativePovBounds(0, 0, window.innerWidth, window.innerHeight, true) } catch {}
  } else {
    const r = canvas.getBoundingClientRect()
    if (r.width > 1 && r.height > 1) {
      try { native.setNativePovBounds(r.left, r.top, r.width, r.height, false) } catch {}
    }
  }
}

window.addEventListener('resize', () => syncNativePovBounds())

function setPovFullscreen (enable, landscape) {
  povFullscreen = !!enable
  povLandscape = povFullscreen && !!landscape
  $('pov3dSheet').classList.toggle('pov-fullscreen', povFullscreen)
  $('povFsActs').classList.toggle('hidden', !povFullscreen)
  $('btnFsLandscape').textContent = povLandscape ? '竖屏' : '横屏'
  $('btnFsLandscape').classList.toggle('active', povLandscape)
  if (native && typeof native.setFullscreen === 'function') {
    try { native.setFullscreen(povFullscreen, povLandscape) } catch {}
  }
  applyPovModeUi()
  if (useNative3D) {
    requestAnimationFrame(() => syncNativePovBounds())
    setTimeout(syncNativePovBounds, 180)
  }
}

function applyPovModeUi () {
  $('mcTouchLeft').classList.toggle('hidden', !povControlSelf || povFreeLook)
  $('mcTouchRight').classList.toggle('hidden', !povControlSelf || povFreeLook)
  // 基岩版点触模式下隐藏中心准星（点哪放哪/长按哪挖哪）；仅观战锁定时显示准星
  $('povCrosshair').classList.toggle('hidden', povControlSelf || povFreeLook)
  const modeTxt = povControlSelf ? '切回观战' : '操控自己'
  $('btnPovToggleMode').textContent = modeTxt
  $('btnPovToggleMode').classList.toggle('active', povControlSelf)
  $('btnPovReattach').classList.toggle('hidden', povControlSelf)
  $('btnFsMode').textContent = modeTxt
  $('btnFsMode').classList.toggle('active', povControlSelf)
  $('btnFsFree').classList.toggle('active', povFreeLook)
  $('btnFsReattach').classList.toggle('hidden', povControlSelf)
  if (povRenderer && typeof povRenderer.setControlSelf === 'function') {
    povRenderer.setControlSelf(povControlSelf && !povFreeLook)
  }
  if (useNative3D && openSheetId === 'pov3dSheet') {
    try { native.configureNativePov(povTarget, povControlSelf, getPovChunks(), povFreeLook) } catch {}
  }
}

function openPov3D (username, selfMode = false) {
  if (mcState.state !== 'online') { toast('请先连接服务器再查看 3D 视角', true); return }
  const maxChunks = getPovChunks()
  povControlSelf = !!selfMode || (getActiveProfile().username || '').toLowerCase() === String(username || '').toLowerCase()
  povTarget = povControlSelf ? '' : username
  povMeshVer = -1
  povFreeLook = false
  lastHudSig = ''
  $('povTitle').textContent = povControlSelf ? `${getActiveProfile().username} · 角色操控` : `${username} · 3D 视角`
  $('povChunkBadge').textContent = `0/${maxChunks} 区块`
  $('povFootTip').textContent = `当前渲染周围最近 ${maxChunks} 区块（32×32 像素贴图 + 常见生物模型），可在设置页调整视距（最大 32 区块）。`
  $('povHud').textContent = povControlSelf ? '第一人称操控中 · 拖动屏幕转视角' : '正在切旁观并同步区块...'
  $('btnPovFreeLook').classList.remove('active')
  $('povCrosshair').classList.remove('hidden')
  openSheet('pov3dSheet')

  let ringTimer = 0
  const showTouchRing = (x, y, digging, autoHideMs) => {
    const ring = $('mcTouchRing')
    if (!ring) return
    if (ringTimer) { clearTimeout(ringTimer); ringTimer = 0 }
    if (x === null) { ring.classList.add('hidden'); ring.classList.remove('digging'); return }
    ring.style.left = x + 'px'
    ring.style.top = y + 'px'
    ring.classList.toggle('digging', !!digging)
    ring.classList.remove('hidden')
    if (autoHideMs > 0) {
      ringTimer = setTimeout(() => ring.classList.add('hidden'), autoHideMs)
    }
  }

  if (!povRenderer && window.BlockPanelPov3D) {
    povRenderer = window.BlockPanelPov3D.create($('povCanvas'), {
      nativeMode: useNative3D,
      onFreeLookDelta: (dyaw, dpitch) => {
        if (useNative3D && typeof native.nudgeNativeFreeLook === 'function') {
          native.nudgeNativeFreeLook(dyaw, dpitch)
        }
      },
      onLookDelta: (dyaw, dpitch) => {
        mcLookQueue.yaw += dyaw
        mcLookQueue.pitch += dpitch
      },
      onTapUse: (ray) => {
        if (!ray) return
        showTouchRing(ray.x, ray.y, false, 180)
        if (native && typeof native.performBedrockRayAction === 'function') {
          native.performBedrockRayAction(0, ray.rx, ray.ry, ray.rz)
        }
      },
      onHoldAttack: (phase, ray) => {
        if (!native || typeof native.performBedrockRayAction !== 'function') return
        if ((phase === 1 || phase === 2) && ray) {
          showTouchRing(ray.x, ray.y, true, 0)
          native.performBedrockRayAction(phase, ray.rx, ray.ry, ray.rz)
        } else {
          showTouchRing(null)
          native.performBedrockRayAction(3, 0, 0, 0)
        }
      }
    })
  }
  if (!povRenderer) {
    $('povHud').textContent = '当前设备 WebView 不支持 WebGL'
    return
  }
  povRenderer.setFreeLook(false)
  applyPovModeUi()
  povRenderer.start()
  renderMcHud()

  if (!povControlSelf && native && typeof native.startSpectate === 'function') {
    native.startSpectate(username)
  } else if (povControlSelf && native && typeof native.stopSpectate === 'function') {
    native.stopSpectate()
  }

  if (useNative3D) {
    document.documentElement.classList.add('native-3d-active')
    document.body.classList.add('native-3d-active')
    try { native.configureNativePov(povTarget, povControlSelf, maxChunks, povFreeLook) } catch {}
    requestAnimationFrame(() => syncNativePovBounds())
    setTimeout(syncNativePovBounds, 180)
  }
  if (povControlSelf && prefs.controlAutoFullscreen !== false) {
    setPovFullscreen(true, true)
  }

  let physTickCount = 0
  let lastChunkTxt = ''
  let lastHudTxt = ''
  const tick = (forceMesh) => {
    if (!native) return
    try {
      if (povControlSelf) {
        const isFlyActive = mcMoveState.flying || mcState.selfGamemode === 3
        const sneakNow = isFlyActive ? (mcMoveState.flyDown || mcMoveState.sneakToggle) : mcMoveState.sneakToggle
        let fwd = mcMoveState.joyFwd * 0.22
        let str = mcMoveState.joyStr * 0.20
        if (Math.abs(fwd) < 0.001 && mcTapQueue.fwd !== 0) fwd = mcTapQueue.fwd
        if (Math.abs(str) < 0.001 && mcTapQueue.str !== 0) str = mcTapQueue.str
        const wantJump = mcMoveState.jump || mcTapQueue.jump
        mcTapQueue.fwd = 0
        mcTapQueue.str = 0
        mcTapQueue.jump = false

        if (typeof native.moveSelf === 'function') {
          native.moveSelf(fwd, str, wantJump, sneakNow, mcMoveState.sprint, isFlyActive, prefs.autoJump !== false, mcLookQueue.yaw, mcLookQueue.pitch)
        }
        mcLookQueue.yaw = 0
        mcLookQueue.pitch = 0
      }
      physTickCount++
      // 原生 OpenGL ES 2.0 渲染模式下，仅每 200ms 拉取极轻纯 HUD 状态（零网格/零 Base64）
      const hudStep = useNative3D ? 4 : 3
      if (!forceMesh && (physTickCount % hudStep) !== 0) return
      const curMax = getPovChunks()
      const snap = useNative3D && typeof native.getPovHudSnapshot === 'function'
        ? JSON.parse(native.getPovHudSnapshot(curMax))
        : JSON.parse(native.getPovSnapshot(povMeshVer, !!forceMesh, curMax))
      if (!useNative3D && snap.meshVersion !== undefined && snap.facesB64 !== undefined) {
        povMeshVer = snap.meshVersion
      }
      povRenderer.update(snap)
      renderMcHud(snap)
      const cTxt = `${snap.chunkCount || 0}/${snap.maxChunks || curMax} 区块`
      if (cTxt !== lastChunkTxt) { lastChunkTxt = cTxt; $('povChunkBadge').textContent = cTxt }
      const lockTxt = povControlSelf ? '原生 3D 操控' : (snap.lockedEntity ? '原生 3D 锁定' : '跟随坐标')
      const hTxt = `${lockTxt} · X ${snap.x} Y ${snap.y} Z ${snap.z} · 朝${compassLabel(snap.yaw || 0)}`
      if (hTxt !== lastHudTxt) { lastHudTxt = hTxt; $('povHud').textContent = hTxt }
    } catch {}
  }
  tick(true)
  if (povTimer) clearInterval(povTimer)
  povTimer = setInterval(() => tick(false), 50)
}

function stopPov3D () {
  if (povFullscreen) setPovFullscreen(false, false)
  if (useNative3D) {
    document.documentElement.classList.remove('native-3d-active')
    document.body.classList.remove('native-3d-active')
    try { native.stopNativePov() } catch {}
  }
  if (povTimer) { clearInterval(povTimer); povTimer = 0 }
  mcMoveState = { joyFwd: 0, joyStr: 0, jump: false, sneakToggle: false, flyDown: false, sprint: false, flying: false }
  $('mcTouchLeft').querySelectorAll('[data-dpad]').forEach(b => b.classList.remove('active'))
  $('btnMcSneakToggle').classList.remove('active')
  $('btnMcJump').classList.remove('flying')
  $('btnMcFlyDown').classList.add('hidden')
  $('povCrosshair').classList.remove('holding')
  $('mcTouchRing').classList.add('hidden')
  if (povRenderer) povRenderer.stop()
  if (povTarget && native && typeof native.stopSpectate === 'function') {
    native.stopSpectate()
  }
  povTarget = ''
}

window.__bpBack = function () {
  if (!$('inventorySheet').classList.contains('hidden')) { $('inventorySheet').classList.add('hidden'); return true }
  if (openSheetId === 'pov3dSheet' && povFullscreen) { setPovFullscreen(false, false); return true }
  if (openSheetId) { closeSheet(openSheetId); return true }
  if (currentPage !== 'home') { switchPage('home'); return true }
  return false
}

// ---------- Native 事件与调用 ----------
window.__bpEvent = function (type, payload) {
  if (type === 'state') {
    mcState = payload || mcState
    renderAll()
  } else if (type === 'terminal') {
    if (!mcState.terminal) mcState.terminal = []
    mcState.terminal.push(payload)
    if (mcState.terminal.length > 250) mcState.terminal.shift()
    appendTerminalLine(payload)
    renderMiniTerm()
  } else if (type === 'pingResult' || type === 'execResult') {
    const cb = pendingReqs.get(payload.reqId)
    if (cb) {
      pendingReqs.delete(payload.reqId)
      cb(payload)
    }
  } else if (type === 'keepAliveInfo') {
    keepAliveInfo = payload || keepAliveInfo
    renderKeepAliveCard()
  } else if (type === 'openTab' && typeof payload === 'string') {
    switchPage(payload)
  } else if (type === 'playerJoined' && payload && payload.username) {
    toast(`${payload.username} 加入了游戏（当前在线 ${payload.onlineCount || 1} 人）`)
  } else if (type === 'keywordMatched' && payload && payload.keyword) {
    toast(`特定词「${payload.keyword}」：${String(payload.text || '').slice(0, 48)}`)
  } else if (type === 'creativeLog' && Array.isArray(payload)) {
    creativeLog = payload
    renderCreativeLog()
  } else if (type === 'creativeRecorded' && payload && payload.username) {
    toast(payload.reverted
      ? `开创提醒：${payload.username} 已自动切回生存`
      : `开创提醒：${payload.username} 开启了创造模式`, true)
  }
}

function runPing () {
  const prof = getActiveProfile()
  if (!native) { toast('当前为浏览器预览模式，需在安卓 App 内连接 TCP', true); return }
  const btn = $('btnQuickPing')
  btn.disabled = true
  btn.textContent = '探测中...'
  const reqId = 'p' + (reqCounter++)
  pendingReqs.set(reqId, (res) => {
    btn.disabled = false
    btn.textContent = 'Ping'
    if (res.ok) {
      const s = res.server
      toast(`在线 · ${s.version || s.versionName} · ${s.online}/${s.max} 人 · ${s.latency}ms`)
    } else {
      toast('Ping 失败: ' + res.error, true)
    }
  })
  native.pingServer(reqId, prof.host, parseInt(prof.port, 10) || 25565)
}

function runConnect () {
  const prof = getActiveProfile()
  if (!prof.host || !prof.username) {
    switchPage('settings')
    toast('请先填写服务器地址与用户名', true)
    return
  }
  if (!native) { toast('当前为浏览器预览模式', true); return }
  const pc = getPovChunks()
  const viewDistance = pc <= 4 ? 2 : pc <= 9 ? 3 : pc <= 16 ? 4 : 6
  native.connect(JSON.stringify({ ...prof, autoReconnect: prefs.autoReconnect !== false, viewDistance }))
}

function runDisconnect () {
  if (native) native.disconnect()
}

function runCommand (cmd) {
  const trimmed = String(cmd || '').trim()
  if (!trimmed) return
  const blockReason = checkCommandSafety(trimmed)
  if (blockReason) { toast(blockReason, true); return }
  if (mcState.state !== 'online') { toast('尚未连接服务器，请先连接', true); return }
  if (!native) { toast('当前为预览模式', true); return }

  if (cmdHistory[cmdHistory.length - 1] !== trimmed) {
    cmdHistory.push(trimmed)
    if (cmdHistory.length > 50) cmdHistory.shift()
    Store.set('cmdHistory', cmdHistory)
  }
  histIdx = cmdHistory.length

  const reqId = 'c' + (reqCounter++)
  const sendBtn = $('btnTermSend')
  sendBtn.disabled = true
  sendBtn.textContent = '...'
  pendingReqs.set(reqId, (res) => {
    sendBtn.disabled = false
    sendBtn.textContent = '执行'
    if (!res.ok) {
      toast(res.error || '执行失败', true)
    } else if (res.replies && res.replies.length) {
      const first = res.replies[0].slice(0, 64) + (res.replies.length > 1 ? ` (+${res.replies.length - 1}条)` : '')
      toast(`回执 (${res.latencyMs}ms): ${first}`)
    } else if (res.timedOut) {
      toast('已发送，但 2.5s 内未收到服务端回执', true)
    }
  })
  native.execCommand(reqId, trimmed)
}

// ---------- 渲染 ----------
function renderAll () {
  const prof = getActiveProfile()
  const st = mcState.state || 'disconnected'
  const isOnline = st === 'online'
  const isBusy = st === 'connecting' || st === 'reconnecting'

  // 顶部栏：服务器名 + 右侧延迟 / 离线红 ×；地址默认隐藏
  $('topTitle').textContent = prof.name || 'BlockPanel'
  const pingEl = $('topPing')
  if (isOnline) {
    pingEl.className = 'top-ping ping-ok mono'
    pingEl.textContent = (mcState.latency > 0 ? mcState.latency : 1) + 'ms'
  } else if (isBusy) {
    pingEl.className = 'top-ping ping-wait mono'
    pingEl.textContent = '…'
  } else {
    pingEl.className = 'top-ping ping-off'
    pingEl.textContent = '×'
  }

  const addrEl = $('topAddr')
  if (prefs.showAddress) {
    addrEl.textContent = `${prof.host}:${prof.port}`
    addrEl.classList.remove('hidden')
  } else {
    addrEl.classList.add('hidden')
  }
  $('topVerTag').textContent = mcState.version || ''

  // 概览页（方案 A：数据主导型）
  const onlineNum = mcState.onlinePlayers ?? 0
  const maxNum = mcState.maxPlayers ?? 0
  $('statOnline').textContent = onlineNum
  $('statMax').textContent = maxNum
  const pct = maxNum > 0 ? Math.min(100, Math.round((onlineNum / maxNum) * 100)) : (isOnline ? 10 : 0)
  $('capFill').style.width = pct + '%'

  const stTag = $('heroStateTag')
  if (isOnline) { stTag.textContent = '已连接'; stTag.className = 'hero-state-tag st-on' }
  else if (isBusy) { stTag.textContent = st === 'reconnecting' ? '重连中' : `连接中 (${mcState.stage})`; stTag.className = 'hero-state-tag st-wait' }
  else { stTag.textContent = '未连接'; stTag.className = 'hero-state-tag' }

  // 权限等级显示在登录账号旁
  $('statUser').textContent = prof.username || '-'
  const opEl = $('statOpBadge')
  if (isOnline && mcState.opLevel > 0) {
    opEl.textContent = 'OP ' + mcState.opLevel
    opEl.classList.remove('hidden')
  } else {
    opEl.classList.add('hidden')
  }

  $('statLoader').textContent = mcState.modCount > 0
    ? `${mcState.version ? mcState.version + ' · ' : ''}${mcState.modCount} 模组`
    : (mcState.loaderName || '自动识别')
  $('statMotd').textContent = mcState.motd || (isOnline ? '已连接，无自定义标语' : '点击下方连接服务器或 Ping 探测')

  const errEl = $('heroError')
  if (mcState.error && !isOnline) {
    errEl.textContent = mcState.error
    errEl.classList.remove('hidden')
  } else {
    errEl.classList.add('hidden')
  }

  const connBtn = $('btnConnectToggle')
  if (isOnline || isBusy) {
    connBtn.textContent = isOnline ? '断开连接' : '取消连接'
    connBtn.className = 'btn btn-danger-soft flex-2'
  } else {
    connBtn.textContent = '连接服务器'
    connBtn.className = 'btn btn-primary flex-2'
  }

  // 预设页：按服务器实时协议状态同步 4 个分段滑块
  syncSegmentedState()
  const hasPwd = !!(prof.authmePassword && prof.authmePassword.trim())
  $('authmePresetBlock').classList.toggle('hidden', !hasPwd)

  // 终端 & 玩家 & 背包 HUD
  renderTerminalFull()
  renderMiniTerm()
  renderPlayers()
  if (openSheetId === 'pov3dSheet') renderMcHud()
  if (openSheetId === 'inventorySheet') renderInventoryWindow()
}

function setSegActive (segId, slotVal) {
  const seg = $(segId)
  if (!seg) return
  seg.querySelectorAll('.seg-btn').forEach(btn => {
    btn.classList.toggle('active', slotVal !== '' && slotVal !== null && slotVal !== undefined && String(btn.dataset.slot) === String(slotVal))
  })
}

function syncSegmentedState () {
  const online = mcState.state === 'online'
  setSegActive('segTime', online ? mcState.worldTimeSlot : '')
  setSegActive('segWeather', online ? mcState.worldWeather : '')
  setSegActive('segGamemode', online && mcState.selfGamemode >= 0 ? mcState.selfGamemode : '')
  setSegActive('segDifficulty', online && mcState.worldDifficulty >= 0 ? mcState.worldDifficulty : '')

  const timeNames = { day: '清晨', noon: '正午', sunset: '黄昏', midnight: '午夜' }
  const weatherNames = { clear: '晴朗', rain: '下雨', thunder: '雷暴' }
  const gmNames = ['生存', '创造', '冒险', '旁观']
  const diffNames = ['和平', '简单', '普通', '困难']

  $('syncTimeText').textContent = online && timeNames[mcState.worldTimeSlot] ? `实时 · ${timeNames[mcState.worldTimeSlot]}` : '/time set'
  $('syncWeatherText').textContent = online && weatherNames[mcState.worldWeather] ? `实时 · ${weatherNames[mcState.worldWeather]}` : '/weather'
  $('syncGmText').textContent = online && gmNames[mcState.selfGamemode] ? `实时 · ${gmNames[mcState.selfGamemode]}` : '/gamemode'
  $('syncDiffText').textContent = online && diffNames[mcState.worldDifficulty] ? `实时 · ${diffNames[mcState.worldDifficulty]}` : '/difficulty'
}

// ---------- 终端渲染（组件 3A 纯净色条流） ----------
function isPassiveChat (entry) {
  return entry && entry.kind === 'in' && /^<[^>]+>\s/.test(entry.text || '')
}

function formatLineHtml (e, withDelete = true) {
  const cls = e.kind === 'out' ? 't-out' : e.kind === 'sys' ? 't-sys' : e.kind === 'warn' ? 't-warn' : 't-in'
  const prefix = e.kind === 'out' ? '&gt; ' : ''
  const hiddenCls = (termOnlyCmds && isPassiveChat(e)) ? ' hidden' : ''
  const hitCls = e.matchedKeyword ? ' t-kw-hit' : ''
  const kwTag = e.matchedKeyword ? `<span class="t-kw-tag">命中:${esc(e.matchedKeyword)}</span>` : ''
  const idAttr = e.id ? ` data-tid="${esc(e.id)}"` : ''
  const delBtn = (withDelete && e.id) ? `<button type="button" class="t-del" data-del-term="${esc(e.id)}" aria-label="删除此条">×</button>` : ''
  return `<div class="t-line ${cls}${hiddenCls}${hitCls}" data-chat="${isPassiveChat(e) ? '1' : '0'}"${idAttr}><div class="t-body"><span class="t-ts">${esc(e.ts)}</span>${kwTag}${prefix}${esc(e.text)}</div>${delBtn}</div>`
}

function renderTerminalFull () {
  const well = $('termWell')
  const list = mcState.terminal || []
  if (!list.length) {
    well.innerHTML = '<div class="empty-tip">连接服务器后可在此执行命令或发言，历史对话将自动保存在本地，支持单条删除或清空。</div>'
    return
  }
  well.innerHTML = list.map(e => formatLineHtml(e, true)).join('')
  well.scrollTop = well.scrollHeight
}

function appendTerminalLine (entry) {
  const well = $('termWell')
  if (well.querySelector('.empty-tip')) well.innerHTML = ''
  const wrap = document.createElement('div')
  wrap.innerHTML = formatLineHtml(entry, true)
  well.appendChild(wrap.firstChild)
  while (well.childElementCount > 400) well.removeChild(well.firstChild)
  well.scrollTop = well.scrollHeight
}

function renderMiniTerm () {
  const list = mcState.terminal || []
  const el = $('miniTerm')
  if (!list.length) { el.textContent = '暂无终端输出'; return }
  el.innerHTML = list.slice(-3).map(e => formatLineHtml(e, false)).join('')
}

function applyTermQuickBar () {
  $('termQuickBar').classList.toggle('hidden', !termQuickOpen)
  $('btnTermQuickToggle').classList.toggle('active', termQuickOpen)
}

// ---------- 玩家页渲染（组件 5B 零弹窗行内展开手风琴） ----------
function renderPlayers (force = false) {
  const list = mcState.players || []
  const kw = $('playerSearch').value.trim().toLowerCase()
  const filtered = kw ? list.filter(p => (p.username || '').toLowerCase().includes(kw)) : list
  const countText = `${mcState.onlinePlayers ?? list.length} / ${mcState.maxPlayers ?? 0}`
  $('tabPlayerBadge').textContent = mcState.onlinePlayers ?? list.length
  $('topPlayersCount').textContent = countText

  const sig = kw + '|' + expandedPlayer + '|' + filtered.map(p => `${p.username}:${p.gamemode}:${p.ping}`).join(',')
  if (!force && sig === lastPlayersSig) return
  lastPlayersSig = sig

  // 若某个玩家正处于展开态，缓存用户已输入的坐标/原因/IP 防止刷新丢失
  const draft = {}
  if (expandedPlayer) {
    ;['tpX', 'tpY', 'tpZ', 'reason', 'banIp'].forEach(k => {
      const inp = document.querySelector(`[data-pinput="${k}"]`)
      if (inp) draft[k] = inp.value
    })
  }

  const box = $('playersList')
  if (!filtered.length) {
    box.innerHTML = `<div class="empty-tip">${list.length ? '没有匹配的玩家名。' : '连接服务器或执行 Ping 探测后将在此展示在线玩家，点任意玩家直接展开操作区。'}</div>`
    return
  }

  box.innerHTML = filtered.map(p => {
    const isExp = expandedPlayer === p.username
    const initial = (p.username || '?').charAt(0).toUpperCase()
    const selfTag = p.isSelf ? '<span class="self-tag">当前</span>' : ''
    const pingText = p.ping >= 0 ? `${p.ping}ms` : '-'
    const gm = p.gamemode
    const panelHtml = isExp ? `
      <div class="p-panel" data-panel-user="${esc(p.username)}">
        <div class="seg seg-4">
          <button type="button" class="seg-btn ${gm === 0 ? 'active' : ''}" data-cmd="/gamemode survival ${esc(p.username)}">生存</button>
          <button type="button" class="seg-btn ${gm === 1 ? 'active' : ''}" data-cmd="/gamemode creative ${esc(p.username)}">创造</button>
          <button type="button" class="seg-btn ${gm === 2 ? 'active' : ''}" data-cmd="/gamemode adventure ${esc(p.username)}">冒险</button>
          <button type="button" class="seg-btn ${gm === 3 ? 'active' : ''}" data-cmd="/gamemode spectator ${esc(p.username)}">旁观</button>
        </div>
        <div class="p-btn-row">
          <button type="button" class="p-btn" data-cmd="/op ${esc(p.username)}">设 OP</button>
          <button type="button" class="p-btn" data-cmd="/deop ${esc(p.username)}">去 OP</button>
          <button type="button" class="p-btn p-btn-danger" data-cmd="/kill ${esc(p.username)}">杀死</button>
          <button type="button" class="p-btn p-btn-danger" data-pkick="${esc(p.username)}">踢出</button>
        </div>
        <div class="p-input-row">
          <button type="button" class="p-btn p-btn-primary flex-1" data-ppov="${esc(p.username)}">查看 3D 视角（${getPovChunks()} 区块 · 常见方块）</button>
        </div>
        <div class="p-btn-row-2">
          <button type="button" class="p-btn" data-cmd="/tp @s ${esc(p.username)}">传到他身边</button>
          <button type="button" class="p-btn" data-cmd="/tp ${esc(p.username)} @s">拉到我身边</button>
        </div>
        <div class="p-input-row">
          <input type="text" class="p-in mono" data-pinput="tpX" inputmode="decimal" placeholder="X" value="${esc(draft.tpX || '')}" />
          <input type="text" class="p-in mono" data-pinput="tpY" inputmode="decimal" placeholder="Y" value="${esc(draft.tpY || '')}" />
          <input type="text" class="p-in mono" data-pinput="tpZ" inputmode="decimal" placeholder="Z" value="${esc(draft.tpZ || '')}" />
          <button type="button" class="p-btn p-btn-primary" data-ptp="${esc(p.username)}">传送</button>
        </div>
        <div class="p-input-row">
          <input type="text" class="p-in" data-pinput="reason" placeholder="踢出 / 封禁原因（可选）" value="${esc(draft.reason || '')}" />
        </div>
        <div class="p-btn-row-2">
          <button type="button" class="p-btn p-btn-danger" data-pban="${esc(p.username)}">封禁用户名</button>
          <button type="button" class="p-btn" data-cmd="/pardon ${esc(p.username)}">解封用户名</button>
        </div>
        <div class="p-input-row">
          <input type="text" class="p-in mono" data-pinput="banIp" placeholder="输入 IP，留空按用户名封 IP" value="${esc(draft.banIp || '')}" />
          <button type="button" class="p-btn p-btn-danger" data-pbanip="${esc(p.username)}">${armedBanIpPlayer === p.username ? '确认封 IP' : '封 IP'}</button>
        </div>
        <div class="p-shield">已开启 127.0.0.1 / 127.* / ::1 / localhost 自动拦截防护。若走 FRP 内网穿透请核实外网 IP，避免误封回环锁死全服。</div>
      </div>
    ` : ''
    return `<div class="p-item">
      <button type="button" class="p-head" data-ptoggle="${esc(p.username)}">
        <div class="p-av mono">${esc(initial)}</div>
        <div class="p-info">
          <div class="p-name mono">${esc(p.username)}${selfTag}</div>
          <div class="p-sub">${esc(p.gamemodeName || '-')} · ${esc(pingText)}</div>
        </div>
        <span class="p-exp-lbl">${isExp ? '收起' : '操作'}</span>
      </button>
      ${panelHtml}
    </div>`
  }).join('')
}

// ---------- 自定义预设渲染 ----------
function renderCustomPresets () {
  const list = $('customPresetList')
  if (!customPresets.length) {
    list.innerHTML = '<div class="empty-tip" style="padding:18px">暂无自定义指令，点右上角「+ 自定义」收藏常用命令。</div>'
    return
  }
  list.innerHTML = customPresets.map(p => `
    <div class="custom-row">
      <button type="button" class="custom-row-run" data-cmd="${esc(p.command)}">
        <span>${esc(p.label)}</span>
        <span class="row-cmd mono">${esc(p.command)}</span>
      </button>
      <button type="button" class="custom-row-del" data-del-preset="${esc(p.id)}" aria-label="删除">✕</button>
    </div>
  `).join('')
}

// ---------- 设置页（组件 6C 双子标签） ----------
function renderSettingsProfiles () {
  const box = $('profilePills')
  box.innerHTML = profiles.map(p =>
    `<button type="button" class="prof-pill ${p.id === activeProfileId ? 'active' : ''}" data-pick-prof="${esc(p.id)}">${esc(p.name)}</button>`
  ).join('') + '<button type="button" class="prof-pill" id="btnNewProfile">+ 新建</button>'
}

function fillProfileForm (p) {
  const f = $('profileForm')
  f.name.value = p.name || ''
  f.host.value = p.host || ''
  f.port.value = p.port || 25565
  f.username.value = p.username || ''
  f.authmePassword.value = p.authmePassword || ''
  f.version.value = p.version || 'auto'
  f.loader.value = p.loader || 'auto'
}

function saveCurrentProfileForm () {
  const f = $('profileForm')
  const p = getActiveProfile()
  let host = f.host.value.trim()
  let port = parseInt(f.port.value, 10) || 25565
  const m = host.match(/^\[?([^\]]+?)\]?:(\d+)$/)
  if (m) { host = m[1]; port = parseInt(m[2], 10) }
  p.name = f.name.value.trim() || host || '未命名服务器'
  p.host = host
  p.port = port
  p.username = f.username.value.trim() || 'AdminBot'
  p.authmePassword = f.authmePassword.value
  p.version = f.version.value.trim() || 'auto'
  p.loader = f.loader.value || 'auto'
  saveProfiles()
  renderSettingsProfiles()
  renderAll()
}

function renderGeneralSwitches () {
  $('swAutoConnect').classList.toggle('on', prefs.autoConnect !== false)
  $('swAutoReconnect').classList.toggle('on', prefs.autoReconnect !== false)
  $('swShowAddress').classList.toggle('on', !!prefs.showAddress)
  $('swTermQuick').classList.toggle('on', prefs.termQuickOpen !== false)
  $('swNotifyPlayerJoin').classList.toggle('on', prefs.notifyPlayerJoin !== false)
  $('swNotifyCreative').classList.toggle('on', prefs.notifyCreativeMode !== false)
  $('swAutoRevertCreative').classList.toggle('on', !!prefs.autoRevertCreative)
  $('swNotifyKeywords').classList.toggle('on', prefs.notifyKeywordsEnabled !== false)
  $('swKeepAlive').classList.toggle('on', prefs.keepAliveEnabled !== false)
  $('swKeepAliveAudio').classList.toggle('on', prefs.keepAliveSilentAudio !== false)
  $('swKeepAliveOnePixel').classList.toggle('on', prefs.keepAliveOnePixel !== false)
  $('swAutoJump').classList.toggle('on', prefs.autoJump !== false)
  $('swControlAutoFullscreen').classList.toggle('on', prefs.controlAutoFullscreen !== false)
  const sk = prefs.playerSkin === 'alex' ? 'alex' : 'steve'
  $('lblPlayerSkin').textContent = sk === 'alex' ? '艾莉克斯' : '史蒂夫'
  document.querySelectorAll('#segPlayerSkin [data-skin-pick]').forEach(btn => {
    btn.classList.toggle('active', btn.dataset.skinPick === sk)
  })
  const pc = getPovChunks()
  $('lblPovChunks').textContent = `${pc} 区块`
  document.querySelectorAll('#segPovChunks [data-pov-chunks]').forEach(btn => {
    btn.classList.toggle('active', parseInt(btn.dataset.povChunks, 10) === pc)
  })
  applyTheme(prefs.theme)
  renderKeywordChips()
  renderKeepAliveCard()
}

function renderKeywordChips () {
  const box = $('kwChipList')
  if (!box) return
  const list = Array.isArray(prefs.alertKeywords) ? prefs.alertKeywords : []
  if (!list.length) {
    box.innerHTML = '<span class="kw-empty">暂未添加特定词，添加后当聊天出现对应词条会立即弹出提醒。</span>'
    return
  }
  box.innerHTML = list.map((kw, idx) =>
    `<span class="kw-chip"><span>${esc(kw)}</span><button type="button" class="kw-chip-del" data-del-kw="${idx}" aria-label="删除">×</button></span>`
  ).join('')
}

function renderCreativeLog () {
  const badge = $('creativeCountBadge')
  if (badge) badge.textContent = creativeLog.length
  const box = $('creativeLogList')
  if (!box) return
  if (!creativeLog.length) {
    box.innerHTML = '<div class="empty-tip">暂无开创记录，当有玩家切换至创造模式时将自动记录。</div>'
    return
  }
  box.innerHTML = creativeLog.map(r => `
    <div class="cr-row">
      <div class="cr-main">
        <div class="cr-title">
          <span class="mono">${esc(r.username)}</span>
          <span class="cr-badge ${r.reverted ? '' : 'cr-badge-warn'}">${r.reverted ? '已自动切回生存' : esc(r.event || '开启创造')}</span>
        </div>
        <div class="cr-sub mono">${esc(r.date || '')} ${esc(r.ts || '')} · ${esc(r.server || '')}</div>
      </div>
      <button type="button" class="t-del" data-del-cr="${esc(r.id)}" aria-label="删除记录">×</button>
    </div>
  `).join('')
}

function renderKeepAliveCard () {
  const info = keepAliveInfo || {
    androidRelease: '14',
    apiLevel: 34,
    engineId: 'keep_alive_perfect',
    engineName: 'KeepAlivePerfect 引擎',
    engineDesc: '适配 Android 7–16：前台服务 + 无声音乐 + 一像素 Activity + 双进程守护 + 定时检测',
    modules: ['前台服务', '无声音乐', '一像素 Activity', '双进程守护', 'JobScheduler 定时检测'],
    serviceRunning: false,
    notifGranted: true,
    batteryIgnored: false
  }
  const isLegacy = info.engineId === 'mars_daemon'
  $('kaEngineBadge').textContent = `Android ${info.androidRelease} · API ${info.apiLevel}`
  $('kaEngineTitle').textContent = info.engineName || 'KeepAlivePerfect 引擎'
  $('kaEngineDesc').textContent = info.engineDesc || ''

  const pill = $('kaRunPill')
  if (info.serviceRunning) {
    pill.textContent = '保活运行中'
    pill.className = 'ka-pill on'
  } else {
    pill.textContent = prefs.keepAliveEnabled === false ? '已关闭' : '连接后启动'
    pill.className = 'ka-pill'
  }

  const mods = Array.isArray(info.modules) ? info.modules : []
  $('kaModules').innerHTML = mods.map(m => `<span class="ka-mod-tag">${esc(m)}</span>`).join('')
  $('swKeepAliveAudio').classList.toggle('hidden', isLegacy)
  $('swKeepAliveOnePixel').classList.toggle('hidden', isLegacy)

  $('lblPermNotif').textContent = info.notifGranted ? '已授权' : '去授权'
  $('lblPermBattery').textContent = info.batteryIgnored ? '已忽略优化' : '去开启'
}

// ---------- 禁止除终端与输入框外的长按选择与复制 ----------
function isCopyAllowedTarget (target) {
  const el = target && target.nodeType === 3 ? target.parentElement : target
  if (!el || typeof el.closest !== 'function') return false
  return !!el.closest('#termWell, #miniTerm, input, textarea')
}

document.addEventListener('selectstart', (e) => {
  if (!isCopyAllowedTarget(e.target)) e.preventDefault()
})
document.addEventListener('copy', (e) => {
  if (!isCopyAllowedTarget(e.target)) e.preventDefault()
})
document.addEventListener('contextmenu', (e) => {
  if (!isCopyAllowedTarget(e.target)) e.preventDefault()
})

// ---------- 事件绑定 ----------
function bindEvents () {
  document.querySelectorAll('.tab-item').forEach(btn => {
    btn.addEventListener('click', () => switchPage(btn.dataset.page))
  })
  $('btnGoPresets').addEventListener('click', () => switchPage('presets'))
  $('btnGoTerminal').addEventListener('click', () => switchPage('terminal'))

  $('btnConnectToggle').addEventListener('click', () => {
    if (mcState.state === 'online' || mcState.state === 'connecting' || mcState.state === 'reconnecting') runDisconnect()
    else runConnect()
  })
  $('btnQuickPing').addEventListener('click', runPing)
  $('btnControlSelf').addEventListener('click', () => openPov3D(getActiveProfile().username || 'AdminBot', true))

  // 终端顶部按钮
  $('btnTermFilter').addEventListener('click', () => {
    termOnlyCmds = !termOnlyCmds
    $('btnTermFilter').classList.toggle('active', termOnlyCmds)
    $('termWell').querySelectorAll('[data-chat="1"]').forEach(el => el.classList.toggle('hidden', termOnlyCmds))
  })
  $('btnTermQuickToggle').addEventListener('click', () => {
    termQuickOpen = !termQuickOpen
    applyTermQuickBar()
  })
  $('btnTermClear').addEventListener('click', () => {
    if (native) native.clearTerminal()
    mcState.terminal = []
    renderTerminalFull()
    renderMiniTerm()
  })

  // 终端输入与历史
  $('termForm').addEventListener('submit', (ev) => {
    ev.preventDefault()
    const inp = $('termInput')
    const cmd = inp.value.trim()
    if (!cmd) return
    inp.value = ''
    runCommand(cmd)
  })
  $('btnHistUp').addEventListener('click', () => {
    if (!cmdHistory.length) return
    histIdx = Math.max(0, histIdx - 1)
    $('termInput').value = cmdHistory[histIdx] || ''
    $('termInput').focus()
  })
  $('btnHistDown').addEventListener('click', () => {
    if (!cmdHistory.length) return
    histIdx = Math.min(cmdHistory.length, histIdx + 1)
    $('termInput').value = cmdHistory[histIdx] || ''
    $('termInput').focus()
  })
  document.querySelectorAll('[data-qcmd]').forEach(btn => {
    btn.addEventListener('click', () => {
      const cmd = btn.dataset.qcmd
      if (cmd.endsWith(' ')) { $('termInput').value = cmd; $('termInput').focus() }
      else runCommand(cmd)
    })
  })

  // AuthMe 快捷
  $('btnAuthLogin').addEventListener('click', () => {
    const pwd = (getActiveProfile().authmePassword || '').trim()
    if (pwd) runCommand('/login ' + pwd)
  })
  $('btnAuthReg').addEventListener('click', () => {
    const pwd = (getActiveProfile().authmePassword || '').trim()
    if (pwd) runCommand(`/register ${pwd} ${pwd}`)
  })

  // 自定义预设弹窗
  $('btnAddCustomPreset').addEventListener('click', () => {
    $('customPresetForm').reset()
    openSheet('customPresetSheet')
  })
  $('customPresetForm').addEventListener('submit', (ev) => {
    ev.preventDefault()
    const f = ev.target
    const label = f.label.value.trim()
    const command = f.command.value.trim()
    if (!label || !command) return
    customPresets.push({ id: 'cp_' + Date.now(), label, command })
    Store.set('customPresets', customPresets)
    renderCustomPresets()
    closeSheet('customPresetSheet')
    toast('已添加预设：' + label)
  })

  // 设置页双子标签
  document.querySelectorAll('#settingsSubTabs .sub-tab').forEach(tab => {
    tab.addEventListener('click', () => {
      const sub = tab.dataset.sub
      document.querySelectorAll('#settingsSubTabs .sub-tab').forEach(t => t.classList.toggle('active', t === tab))
      $('sub-server').classList.toggle('hidden', sub !== 'server')
      $('sub-general').classList.toggle('hidden', sub !== 'general')
    })
  })

  // 设置页表单操作
  $('btnDelProfile').addEventListener('click', () => {
    if (profiles.length <= 1) { toast('至少保留一个服务器配置', true); return }
    profiles = profiles.filter(p => p.id !== activeProfileId)
    activeProfileId = profiles[0].id
    saveProfiles()
    renderSettingsProfiles()
    fillProfileForm(getActiveProfile())
    renderAll()
    toast('已删除配置')
  })
  $('btnSaveOnly').addEventListener('click', () => {
    saveCurrentProfileForm()
    toast('配置已保存')
  })
  $('profileForm').addEventListener('submit', (ev) => {
    ev.preventDefault()
    saveCurrentProfileForm()
    switchPage('home')
    runConnect()
  })

  // 主题与开关
  document.querySelectorAll('[data-theme-pick]').forEach(btn => {
    btn.addEventListener('click', () => {
      applyTheme(btn.dataset.themePick)
      savePrefs()
      toast('已切换主题：' + THEMES[prefs.theme].name)
    })
  })
  const bindSwitch = (id, key, onChange) => {
    $(id).addEventListener('click', () => {
      prefs[key] = !prefs[key]
      savePrefs()
      renderGeneralSwitches()
      if (onChange) onChange(prefs[key])
    })
  }
  document.querySelectorAll('#segPovChunks [data-pov-chunks]').forEach(btn => {
    btn.addEventListener('click', () => {
      prefs.povChunks = parseInt(btn.dataset.povChunks, 10) || 4
      savePrefs()
      renderGeneralSwitches()
      renderPlayers(true)
      toast(`已设为 ${prefs.povChunks} 区块观战视距`)
    })
  })

  bindSwitch('swAutoConnect', 'autoConnect')
  bindSwitch('swAutoReconnect', 'autoReconnect')
  bindSwitch('swShowAddress', 'showAddress', () => renderAll())
  bindSwitch('swTermQuick', 'termQuickOpen', (v) => { termQuickOpen = v; applyTermQuickBar() })
  bindSwitch('swAutoJump', 'autoJump', (v) => toast(v ? '已开启 3D 操控自动跳跃' : '已关闭自动跳跃'))
  bindSwitch('swControlAutoFullscreen', 'controlAutoFullscreen', (v) => toast(v ? '已开启：操控模式直接横屏全屏' : '已关闭操控自动全屏'))
  document.querySelectorAll('#segPlayerSkin [data-skin-pick]').forEach(btn => {
    btn.addEventListener('click', () => {
      prefs.playerSkin = btn.dataset.skinPick === 'alex' ? 'alex' : 'steve'
      savePrefs()
      renderGeneralSwitches()
      toast('已切换皮肤：' + (prefs.playerSkin === 'alex' ? '艾莉克斯' : '史蒂夫'))
    })
  })
  bindSwitch('swNotifyPlayerJoin', 'notifyPlayerJoin', (v) => {
    if (v && native && keepAliveInfo && !keepAliveInfo.notifGranted) {
      native.requestNotificationPerm()
    }
  })
  bindSwitch('swNotifyCreative', 'notifyCreativeMode', (v) => {
    if (v && native && keepAliveInfo && !keepAliveInfo.notifGranted) {
      native.requestNotificationPerm()
    }
  })
  bindSwitch('swAutoRevertCreative', 'autoRevertCreative', (v) => {
    toast(v ? '已开启：发现玩家开创将自动切回生存' : '已关闭自动切回生存')
  })
  bindSwitch('swNotifyKeywords', 'notifyKeywordsEnabled', (v) => {
    if (v && native && keepAliveInfo && !keepAliveInfo.notifGranted) {
      native.requestNotificationPerm()
    }
  })
  bindSwitch('swKeepAlive', 'keepAliveEnabled')
  bindSwitch('swKeepAliveAudio', 'keepAliveSilentAudio')
  bindSwitch('swKeepAliveOnePixel', 'keepAliveOnePixel')

  const addKeywordsFromInput = () => {
    const inp = $('kwInput')
    const raw = (inp.value || '').trim()
    if (!raw) return
    if (!Array.isArray(prefs.alertKeywords)) prefs.alertKeywords = []
    const parts = raw.split(/[,，\s]+/).map(s => s.trim()).filter(Boolean)
    let added = 0
    for (const w of parts) {
      if (!prefs.alertKeywords.some(x => x.toLowerCase() === w.toLowerCase())) {
        prefs.alertKeywords.push(w)
        added++
      }
    }
    inp.value = ''
    if (added > 0) {
      savePrefs()
      renderKeywordChips()
      toast(`已添加 ${added} 个特定词`)
    }
  }
  $('btnAddKeyword').addEventListener('click', addKeywordsFromInput)
  $('kwInput').addEventListener('keydown', (ev) => {
    if (ev.key === 'Enter') { ev.preventDefault(); addKeywordsFromInput() }
  })

  $('btnOpenCreativeLog').addEventListener('click', () => {
    if (native && typeof native.getCreativeLog === 'function') {
      try { creativeLog = JSON.parse(native.getCreativeLog()) } catch {}
    }
    renderCreativeLog()
    openSheet('creativeLogSheet')
  })
  $('btnClearCreativeLog').addEventListener('click', () => {
    if (native && typeof native.clearCreativeLog === 'function') native.clearCreativeLog()
    creativeLog = []
    renderCreativeLog()
    toast('已清空开创记录')
  })

  $('btnPermNotif').addEventListener('click', () => {
    if (!native) { toast('请在安卓设备上开启系统通知权限'); return }
    native.requestNotificationPerm()
  })
  $('btnPermBattery').addEventListener('click', () => {
    if (!native) { toast('请在安卓设备上设置电池优化白名单'); return }
    native.requestIgnoreBatteryOpt()
  })
  $('btnOemAutoStart').addEventListener('click', () => {
    if (!native) { toast('请在安卓设备上开启自启动与后台运行权限'); return }
    native.openOemAutoStart()
  })
  $('btnTestNotify').addEventListener('click', () => {
    if (!native) { toast('Steve 加入了游戏（预览模式）'); return }
    const ok = native.sendTestNotification()
    toast(ok ? '已发送测试通知，请查看系统通知栏' : '通知权限未开启，请先点击「系统通知权限」授权', !ok)
  })

  $('btnClosePov').addEventListener('click', () => closeSheet('pov3dSheet'))
  $('btnPovFullscreen').addEventListener('click', () => setPovFullscreen(true, true))
  $('btnFsExit').addEventListener('click', () => setPovFullscreen(false, false))
  $('btnFsClose').addEventListener('click', () => closeSheet('pov3dSheet'))
  $('btnFsLandscape').addEventListener('click', () => setPovFullscreen(true, !povLandscape))
  $('btnFsMode').addEventListener('click', () => $('btnPovToggleMode').click())
  $('btnFsFree').addEventListener('click', () => $('btnPovFreeLook').click())
  $('btnFsReattach').addEventListener('click', () => $('btnPovReattach').click())
  $('btnPovFreeLook').addEventListener('click', () => {
    povFreeLook = !povFreeLook
    $('btnPovFreeLook').classList.toggle('active', povFreeLook)
    $('povCrosshair').classList.toggle('hidden', povFreeLook)
    if (povRenderer) povRenderer.setFreeLook(povFreeLook)
    applyPovModeUi()
  })
  $('btnPovReattach').addEventListener('click', () => {
    if (povTarget && native && typeof native.startSpectate === 'function') {
      povMeshVer = -1
      native.startSpectate(povTarget)
      toast('已重新发送旁观传送与附身请求')
    }
  })
  $('btnPovToggleMode').addEventListener('click', () => {
    povControlSelf = !povControlSelf
    if (povControlSelf) {
      if (native && typeof native.stopSpectate === 'function') native.stopSpectate()
      $('povTitle').textContent = `${getActiveProfile().username} · 角色操控`
    } else {
      const fallback = (mcState.players || []).find(p => !p.isSelf)
      const tgt = povTarget || (fallback ? fallback.username : '')
      if (!tgt) {
        povControlSelf = true
        toast('当前没有其他在线玩家可供旁观', true)
        return
      }
      povTarget = tgt
      $('povTitle').textContent = `${tgt} · 3D 视角`
      if (native && typeof native.startSpectate === 'function') native.startSpectate(tgt)
    }
    povMeshVer = -1
    applyPovModeUi()
    if (povControlSelf && !povFullscreen && prefs.controlAutoFullscreen !== false) {
      setPovFullscreen(true, true)
    }
  })
  $('btnOpenInventory').addEventListener('click', () => {
    renderInventoryWindow()
    $('inventorySheet').classList.remove('hidden')
  })
  // 摇杆逻辑 + 保留基岩版十字键样式（360° 连续方向与力度 + 滑出键区持续响应 + 上推到底/双击疾跑 + 中心点击潜行/拖出即移动）
  const dpadEl = $('mcTouchLeft')
  const dpadBtns = Array.from(dpadEl.querySelectorAll('[data-dpad]'))
  const sneakBtn = $('btnMcSneakToggle')
  let joyPointerId = null
  let joyCx = 0
  let joyCy = 0
  let joyDeadzone = 10
  let joyMaxR = 34
  let joySprintR = 72
  let joyStartedOnSneak = false
  let joyStartX = 0
  let joyStartY = 0
  let joyDraggedFromSneak = false
  let joyDoubleTapSprint = false

  const highlightDpadByAngle = (activeSet) => {
    for (const b of dpadBtns) {
      b.classList.toggle('active', activeSet ? activeSet.has(b.dataset.dpad) : false)
    }
  }

  const updateJoystick = (clientX, clientY, isInitial) => {
    const dx = clientX - joyCx
    const dy = joyCy - clientY // 向上为正（前进）
    const dist = Math.hypot(dx, dy)
    if (dist < joyDeadzone) {
      mcMoveState.joyFwd = 0
      mcMoveState.joyStr = 0
      mcMoveState.sprint = false
      highlightDpadByAngle(null)
      return
    }
    const nx = dx / dist
    const ny = dy / dist
    const mag = Math.min(1, Math.max(0.28, (dist - joyDeadzone) / Math.max(1, joyMaxR - joyDeadzone)))
    mcMoveState.joyFwd = ny * mag
    mcMoveState.joyStr = nx * mag

    if (isInitial && ny > 0.55) {
      const now = Date.now()
      if (now - mcLastFwdTap < 320) joyDoubleTapSprint = true
      mcLastFwdTap = now
    }
    const pushFarForward = ny > 0.72 && dist >= joySprintR
    mcMoveState.sprint = ny > 0.35 && (joyDoubleTapSprint || pushFarForward)

    if (isInitial) {
      // 锁存单次快速点击，确保极短点击也必定移动一步
      mcTapQueue.fwd = mcMoveState.joyFwd * 0.24
      mcTapQueue.str = mcMoveState.joyStr * 0.22
    }

    const deg = Math.atan2(ny, nx) * 180 / Math.PI
    const dirs = new Set()
    if (deg >= 67.5 && deg <= 112.5) dirs.add('up')
    else if (deg > 112.5 && deg <= 157.5) dirs.add('ul')
    else if (deg >= 22.5 && deg < 67.5) dirs.add('ur')
    else if (deg >= -22.5 && deg < 22.5) dirs.add('right')
    else if (deg > 157.5 || deg < -157.5) dirs.add('left')
    else if (deg >= -112.5 && deg <= -67.5) dirs.add('down')
    else if (deg >= -157.5 && deg < -112.5) { dirs.add('down'); dirs.add('left') }
    else { dirs.add('down'); dirs.add('right') }
    highlightDpadByAngle(dirs)
  }

  dpadEl.addEventListener('pointerdown', (e) => {
    if (joyPointerId !== null) return
    e.preventDefault()
    const rect = dpadEl.getBoundingClientRect()
    joyCx = rect.left + rect.width * 0.5
    joyCy = rect.top + rect.height * 0.5
    joyDeadzone = Math.max(8, rect.width * 0.11)
    joyMaxR = Math.max(24, rect.width * 0.34)
    joySprintR = Math.max(58, rect.width * 0.76)
    joyPointerId = e.pointerId
    joyDoubleTapSprint = false
    joyStartedOnSneak = !!e.target.closest('#btnMcSneakToggle')
    joyStartX = e.clientX
    joyStartY = e.clientY
    joyDraggedFromSneak = false
    try { dpadEl.setPointerCapture(e.pointerId) } catch {}
    if (!joyStartedOnSneak) {
      updateJoystick(e.clientX, e.clientY, true)
    }
  })

  dpadEl.addEventListener('pointermove', (e) => {
    if (e.pointerId !== joyPointerId) return
    e.preventDefault()
    if (joyStartedOnSneak && !joyDraggedFromSneak) {
      if (Math.hypot(e.clientX - joyStartX, e.clientY - joyStartY) <= 10) return
      joyDraggedFromSneak = true
    }
    updateJoystick(e.clientX, e.clientY, false)
  })

  const stopJoystick = (e) => {
    if (joyPointerId === null || (e && e.pointerId !== undefined && e.pointerId !== joyPointerId)) return
    const wasSneakTap = joyStartedOnSneak && !joyDraggedFromSneak && (!e || e.type === 'pointerup')
    joyPointerId = null
    joyStartedOnSneak = false
    joyDraggedFromSneak = false
    joyDoubleTapSprint = false
    mcMoveState.joyFwd = 0
    mcMoveState.joyStr = 0
    mcMoveState.sprint = false
    highlightDpadByAngle(null)
    if (wasSneakTap) {
      mcMoveState.sneakToggle = !mcMoveState.sneakToggle
      sneakBtn.classList.toggle('active', mcMoveState.sneakToggle)
      sneakBtn.innerHTML = mcMoveState.sneakToggle ? MC_PIXEL_ICONS.sneakOn : MC_PIXEL_ICONS.sneak
    }
  }
  dpadEl.addEventListener('pointerup', stopJoystick)
  dpadEl.addEventListener('pointercancel', stopJoystick)
  dpadEl.addEventListener('lostpointercapture', stopJoystick)

  // 基岩版跳跃键（创造/旁观模式双击切换飞行，飞行时显示下降键）
  const jumpBtn = $('btnMcJump')
  const flyDownBtn = $('btnMcFlyDown')
  const syncFlyUi = () => {
    const canFly = mcState.selfGamemode === 1 || mcState.selfGamemode === 3
    const on = canFly && (mcMoveState.flying || mcState.selfGamemode === 3)
    jumpBtn.classList.toggle('flying', on)
    flyDownBtn.classList.toggle('hidden', !on)
  }
  jumpBtn.addEventListener('pointerdown', (e) => {
    e.preventDefault()
    const now = Date.now()
    if ((mcState.selfGamemode === 1 || mcState.selfGamemode === 3) && now - mcLastJumpTap < 320) {
      mcMoveState.flying = !mcMoveState.flying
      syncFlyUi()
      toast(mcMoveState.flying ? '已开启飞行（▲上升 / ▼下降）' : '已关闭飞行')
      mcLastJumpTap = 0
    } else {
      mcLastJumpTap = now
    }
    mcMoveState.jump = true
    mcTapQueue.jump = true
    jumpBtn.classList.add('active')
    try { jumpBtn.setPointerCapture(e.pointerId) } catch {}
  })
  const endJump = () => { mcMoveState.jump = false; jumpBtn.classList.remove('active') }
  jumpBtn.addEventListener('pointerup', endJump)
  jumpBtn.addEventListener('pointercancel', endJump)

  flyDownBtn.addEventListener('pointerdown', (e) => {
    e.preventDefault()
    mcMoveState.flyDown = true
    flyDownBtn.classList.add('active')
    try { flyDownBtn.setPointerCapture(e.pointerId) } catch {}
  })
  const endFlyDown = () => { mcMoveState.flyDown = false; flyDownBtn.classList.remove('active') }
  flyDownBtn.addEventListener('pointerup', endFlyDown)
  flyDownBtn.addEventListener('pointercancel', endFlyDown)

  $('mcHotbar').addEventListener('click', (ev) => {
    const btn = ev.target.closest('[data-inv-slot]')
    if (!btn) return
    const slot = parseInt(btn.dataset.invSlot, 10)
    if (slot >= 36 && slot <= 44) {
      const hs = slot - 36
      mcState.heldSlot = hs
      if (native && typeof native.selectHotbarSlot === 'function') native.selectHotbarSlot(hs)
      renderMcHud()
    }
  })
  // 创造模式标签切换、搜索、拿取物品与垃圾桶
  document.querySelectorAll('#mcCreativeTabs [data-crtab]').forEach(tab => {
    tab.addEventListener('click', () => {
      creativeTab = tab.dataset.crtab
      document.querySelectorAll('#mcCreativeTabs [data-crtab]').forEach(t => t.classList.toggle('active', t === tab))
      renderInventoryWindow()
    })
  })
  $('mcCrSearch').addEventListener('input', () => renderInventoryWindow())
  $('mcCreativeGrid').addEventListener('scroll', (ev) => {
    const el = ev.currentTarget
    if (el.scrollTop + el.clientHeight >= el.scrollHeight - 120) appendMoreCreativeItems()
  })
  $('btnMcCrTrash').addEventListener('click', () => {
    const hs = mcState.heldSlot || 0
    const slot = 36 + hs
    selectedCreativeItem = null
    if (Array.isArray(mcState.inventory)) mcState.inventory[slot] = null
    if (native && typeof native.setCreativeSlot === 'function') {
      native.setCreativeSlot(slot, -1, 0)
      toast('已清空当前快捷栏格子')
    }
    lastHudSig = ''
    renderInventoryWindow()
    renderMcHud()
  })

  $('inventorySheet').addEventListener('click', (ev) => {
    const crBtn = ev.target.closest('[data-cr-item]')
    if (crBtn) {
      const id = parseInt(crBtn.dataset.crItem, 10)
      const cat = parseInt(crBtn.dataset.crCat, 10)
      const icon = parseInt(crBtn.dataset.crIcon, 10)
      const name = crBtn.dataset.crName || ('#' + id)
      const hs = mcState.heldSlot || 0
      // 若再次点击当前已高亮选中的物品，直接放入当前选中的快捷栏格
      if (selectedCreativeItem && selectedCreativeItem.id === id) {
        placeCreativeItemInHotbar(hs, selectedCreativeItem)
        return
      }
      selectedCreativeItem = { id, cat, icon, name }
      $('mcCreativeGrid').querySelectorAll('.mc-slot.sel').forEach(el => el.classList.remove('sel'))
      crBtn.classList.add('sel')
      $('mcCrTip').textContent = `已选中：${name} · 点下方快捷栏格子放入（或再点一次直接放第 ${hs + 1} 格）`
      return
    }
    const btn = ev.target.closest('[data-inv-slot]')
    if (!btn) return
    const slot = parseInt(btn.dataset.invSlot, 10)
    if (mcState.selfGamemode === 1 && creativeTab !== 'inv' && slot >= 36 && slot <= 44) {
      const hs = slot - 36
      if (selectedCreativeItem) {
        placeCreativeItemInHotbar(hs, selectedCreativeItem)
      } else {
        mcState.heldSlot = hs
        if (native && typeof native.selectHotbarSlot === 'function') native.selectHotbarSlot(hs)
        let chot = ''
        for (let i = 36; i <= 44; i++) chot += slotHtml((mcState.inventory || [])[i], i, (i - 36) === hs ? 'sel' : '')
        $('mcCrHotSlots').innerHTML = chot
        lastHudSig = ''
        renderMcHud()
      }
      return
    }
    const item = (mcState.inventory || [])[slot]
    $('mcInvHoverTip').textContent = item ? `${item.name} ×${item.count}（已发送快捷移动）` : '空格子'
    if (native && typeof native.quickMoveInventorySlot === 'function') {
      native.quickMoveInventorySlot(slot)
    }
  })

  $('playerSearch').addEventListener('input', () => renderPlayers(true))

  // 全局事件委托（预设指令、玩家行内展开与管理操作、配置胶囊切换、关闭弹窗）
  document.body.addEventListener('click', (ev) => {
    const pickProf = ev.target.closest('[data-pick-prof]')
    if (pickProf) {
      activeProfileId = pickProf.dataset.pickProf
      saveProfiles()
      renderSettingsProfiles()
      fillProfileForm(getActiveProfile())
      renderAll()
      return
    }
    if (ev.target.id === 'btnNewProfile') {
      const np = { ...DEFAULT_PROFILE, id: 'p_' + Date.now(), name: '新服务器 ' + (profiles.length + 1), host: '' }
      profiles.push(np)
      activeProfileId = np.id
      saveProfiles()
      renderSettingsProfiles()
      fillProfileForm(np)
      return
    }

    const pPov = ev.target.closest('[data-ppov]')
    if (pPov) {
      openPov3D(pPov.dataset.ppov)
      return
    }

    const pToggle = ev.target.closest('[data-ptoggle]')
    if (pToggle) {
      const name = pToggle.dataset.ptoggle
      expandedPlayer = (expandedPlayer === name) ? null : name
      armedBanIpPlayer = null
      renderPlayers(true)
      return
    }

    const pKick = ev.target.closest('[data-pkick]')
    if (pKick) {
      const panel = pKick.closest('.p-panel')
      const reason = (panel?.querySelector('[data-pinput="reason"]')?.value || '').trim()
      const u = pKick.dataset.pkick
      runCommand(reason ? `/kick ${u} ${reason}` : `/kick ${u}`)
      return
    }

    const pBan = ev.target.closest('[data-pban]')
    if (pBan) {
      const panel = pBan.closest('.p-panel')
      const reason = (panel?.querySelector('[data-pinput="reason"]')?.value || '').trim()
      const u = pBan.dataset.pban
      runCommand(reason ? `/ban ${u} ${reason}` : `/ban ${u}`)
      return
    }

    const pTp = ev.target.closest('[data-ptp]')
    if (pTp) {
      const panel = pTp.closest('.p-panel')
      const x = (panel?.querySelector('[data-pinput="tpX"]')?.value || '').trim()
      const y = (panel?.querySelector('[data-pinput="tpY"]')?.value || '').trim()
      const z = (panel?.querySelector('[data-pinput="tpZ"]')?.value || '').trim()
      if (!x || !y || !z) { toast('请完整输入 X、Y、Z 坐标（支持 ~ 相对坐标）', true); return }
      runCommand(`/tp ${pTp.dataset.ptp} ${x} ${y} ${z}`)
      return
    }

    const pBanIp = ev.target.closest('[data-pbanip]')
    if (pBanIp) {
      const u = pBanIp.dataset.pbanip
      const panel = pBanIp.closest('.p-panel')
      const ip = (panel?.querySelector('[data-pinput="banIp"]')?.value || '').trim()
      const reason = (panel?.querySelector('[data-pinput="reason"]')?.value || '').trim()
      if (ip) {
        if (isBlockedLoopbackIp(ip)) { toast(`已拦截：禁止封禁本地回环 IP (${ip})！`, true); return }
        runCommand(reason ? `/ban-ip ${ip} ${reason}` : `/ban-ip ${ip}`)
        return
      }
      const prof = getActiveProfile()
      if (isBlockedLoopbackIp(prof?.host)) {
        toast('已拦截：当前连接的是本地回环服务器 (127.0.0.1)，禁止按用户名执行 /ban-ip！', true)
        return
      }
      if (armedBanIpPlayer !== u) {
        armedBanIpPlayer = u
        pBanIp.textContent = '确认封 IP'
        toast('提醒：若服务端走 FRP 转发，按用户名封 IP 可能封掉 127.0.0.1。确认请再点一次', true)
        return
      }
      armedBanIpPlayer = null
      pBanIp.textContent = '封 IP'
      runCommand(reason ? `/ban-ip ${u} ${reason}` : `/ban-ip ${u}`)
      return
    }

    const cmdBtn = ev.target.closest('[data-cmd]')
    if (cmdBtn) {
      // 点击分段条按钮时提供即时视觉反馈，服务端下发真实状态后会再次校准
      if (cmdBtn.classList.contains('seg-btn') && mcState.state === 'online') {
        cmdBtn.parentElement.querySelectorAll('.seg-btn').forEach(b => b.classList.remove('active'))
        cmdBtn.classList.add('active')
      }
      runCommand(cmdBtn.dataset.cmd)
      return
    }

    const delBtn = ev.target.closest('[data-del-preset]')
    if (delBtn) {
      customPresets = customPresets.filter(x => x.id !== delBtn.dataset.delPreset)
      Store.set('customPresets', customPresets)
      renderCustomPresets()
      toast('已删除自定义预设')
      return
    }

    const delTerm = ev.target.closest('[data-del-term]')
    if (delTerm) {
      const tid = delTerm.dataset.delTerm
      if (native && typeof native.deleteTerminalEntry === 'function') native.deleteTerminalEntry(tid)
      mcState.terminal = (mcState.terminal || []).filter(e => e.id !== tid)
      renderTerminalFull()
      renderMiniTerm()
      return
    }

    const delKw = ev.target.closest('[data-del-kw]')
    if (delKw) {
      const idx = parseInt(delKw.dataset.delKw, 10)
      if (Array.isArray(prefs.alertKeywords) && idx >= 0 && idx < prefs.alertKeywords.length) {
        prefs.alertKeywords.splice(idx, 1)
        savePrefs()
        renderKeywordChips()
      }
      return
    }

    const delCr = ev.target.closest('[data-del-cr]')
    if (delCr) {
      const cid = delCr.dataset.delCr
      if (native && typeof native.deleteCreativeLogEntry === 'function') native.deleteCreativeLogEntry(cid)
      creativeLog = creativeLog.filter(x => x.id !== cid)
      renderCreativeLog()
      return
    }

    const closeBtn = ev.target.closest('[data-close]')
    if (closeBtn) { closeSheet(closeBtn.dataset.close); return }
    if (ev.target.classList.contains('sheet-backdrop')) { closeSheet(ev.target.id) }
  })
}

applyTheme(prefs.theme)
applyTouchPixelIcons()
bindEvents()
applyTermQuickBar()
renderCustomPresets()
renderSettingsProfiles()
fillProfileForm(getActiveProfile())
renderGeneralSwitches()

if (native) {
  try { mcState = JSON.parse(native.getState()) } catch {}
  try {
    if (typeof native.getKeepAliveInfo === 'function') {
      keepAliveInfo = JSON.parse(native.getKeepAliveInfo())
    }
  } catch {}
  try {
    if (typeof native.getCreativeLog === 'function') {
      creativeLog = JSON.parse(native.getCreativeLog())
    }
  } catch {}
}
renderKeepAliveCard()
renderCreativeLog()
renderAll()

// 启动时若已保存服务器配置且开启自动连接，自动发起连接
if (native && mcState.state === 'disconnected') {
  const prof = getActiveProfile()
  if (prof && prefs.autoConnect !== false && prof.host && prof.username && (hasSavedProfiles || prof.host !== '127.0.0.1')) {
    runConnect()
  }
}
