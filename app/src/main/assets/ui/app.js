'use strict'

const $ = (id) => document.getElementById(id)
const native = window.BlockPanel || null

// ---------- 本地存储（优先 Android SharedPreferences，浏览器预览自动降级 localStorage） ----------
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
  loader: 'auto',
  autoConnect: true,
  autoReconnect: true
}

const DEFAULT_CUSTOM_PRESETS = [
  { id: 'c1', label: '查看在线列表', command: '/list' },
  { id: 'c2', label: '公告问好', command: '/say 服务器运行正常' }
]

const savedProfilesRaw = Store.get('profiles', null)
const hasSavedProfiles = Array.isArray(savedProfilesRaw) && savedProfilesRaw.length > 0
let profiles = hasSavedProfiles ? savedProfilesRaw : [{ ...DEFAULT_PROFILE }]
let activeProfileId = Store.get('activeProfileId', profiles[0].id)
let customPresets = Store.get('customPresets', DEFAULT_CUSTOM_PRESETS)
if (!Array.isArray(customPresets)) customPresets = []

let mcState = {
  state: 'disconnected',
  stage: '-',
  error: '',
  host: '',
  port: 25565,
  username: '',
  hasAuthme: false,
  opLevel: 0,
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

let cmdHistory = Store.get('cmdHistory', [])
let histIdx = cmdHistory.length
let reqCounter = 1
const pendingReqs = new Map()
let openSheetId = null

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

function toast (msg, isErr = false) {
  const el = document.createElement('div')
  el.className = 'toast' + (isErr ? ' toast-err' : '')
  el.textContent = msg
  const host = $('toastHost')
  host.appendChild(el)
  setTimeout(() => el.remove(), 3200)
}

// ---------- 页面与弹窗控制 ----------
function switchPage (name) {
  document.querySelectorAll('.page').forEach(p => p.classList.toggle('active', p.id === 'page-' + name))
  document.querySelectorAll('.tab-item').forEach(t => t.classList.toggle('active', t.dataset.page === name))
  if (name === 'terminal') {
    const w = $('termWell')
    w.scrollTop = w.scrollHeight
  }
}

function openSheet (id) {
  openSheetId = id
  $(id).classList.remove('hidden')
}

function closeSheet (id) {
  const target = id || openSheetId
  if (!target) return false
  $(target).classList.add('hidden')
  if (openSheetId === target) openSheetId = null
  return true
}

// 供 Android 返回键调用
window.__bpBack = function () {
  if (openSheetId) { closeSheet(openSheetId); return true }
  return false
}

// ---------- Native 事件回调 ----------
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
  }
}

// ---------- Native 调用封装 ----------
function runPing () {
  const prof = getActiveProfile()
  if (!native) { toast('请在安卓 App 内运行以连接 TCP 服务器', true); return }
  const btn = $('btnQuickPing')
  btn.disabled = true
  btn.textContent = '探测中...'
  const reqId = 'p' + (reqCounter++)
  pendingReqs.set(reqId, (res) => {
    btn.disabled = false
    btn.textContent = 'Ping 探测'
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
    openConfigSheet()
    toast('请先填写服务器地址与用户名', true)
    return
  }
  if (!native) { toast('当前为浏览器预览模式，无法直接建立 TCP 连接', true); return }
  native.connect(JSON.stringify(prof))
}

function runDisconnect () {
  if (!native) return
  native.disconnect()
}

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
    return '已拦截：禁止封禁本地回环 IP (' + m[1] + ')，否则内网穿透/本地代理下所有玩家将无法进服！'
  }
  return null
}

function runCommand (cmd) {
  const trimmed = String(cmd || '').trim()
  if (!trimmed) return
  const blockReason = checkCommandSafety(trimmed)
  if (blockReason) {
    toast(blockReason, true)
    return
  }
  if (mcState.state !== 'online') {
    toast('尚未连接服务器，请先连接', true)
    return
  }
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

  $('topProfileName').textContent = prof.name || 'BlockPanel'
  $('topServerAddr').textContent = `${prof.host}:${prof.port} · ${prof.username}`

  const dot = $('topDot')
  dot.className = 'status-dot ' + (isOnline ? 'dot-on' : isBusy ? 'dot-wait' : 'dot-off')

  const opChip = $('topOpBadge')
  if (isOnline && mcState.opLevel > 0) {
    opChip.textContent = 'OP ' + mcState.opLevel
    opChip.classList.remove('hidden')
  } else {
    opChip.classList.add('hidden')
  }

  // Hero 卡片
  const stateLabel = isOnline ? '已连接' : st === 'connecting' ? `连接中 (${mcState.stage})` : st === 'reconnecting' ? '等待重连...' : '未连接'
  $('heroStateText').textContent = stateLabel
  $('heroStateText').className = 'hero-state ' + (isOnline ? 'c-green' : '')
  $('heroMeta').textContent = mcState.version
    ? `${prof.host}:${prof.port} · MC ${mcState.version}`
    : `${prof.host}:${prof.port}`
  $('heroPing').textContent = mcState.latency ? `${mcState.latency} ms` : '-- ms'

  const motdEl = $('heroMotd')
  if (mcState.motd) {
    motdEl.textContent = mcState.motd
    motdEl.classList.remove('hidden')
  } else {
    motdEl.classList.add('hidden')
  }

  $('statOnline').textContent = mcState.onlinePlayers ?? 0
  $('statMax').textContent = mcState.maxPlayers ?? 0
  $('statUser').textContent = prof.username || '-'
  $('statLoader').textContent = mcState.modCount > 0
    ? `${mcState.modCount} 模组`
    : (mcState.loaderName ? mcState.loaderName.split(' ')[0] : '自动')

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
    connBtn.className = 'btn btn-danger flex-2'
  } else {
    connBtn.textContent = '连接服务器'
    connBtn.className = 'btn btn-primary flex-2'
  }

  // 终端头部 & 完整输出
  $('termInfo').textContent = isOnline
    ? `${prof.username}${mcState.opLevel > 0 ? ' [OP ' + mcState.opLevel + ']' : ''} @ ${prof.host}:${prof.port}`
    : `未连接 · ${prof.host}:${prof.port}`
  renderTerminalFull()
  renderMiniTerm()

  // AuthMe 区块
  const hasPwd = !!(prof.authmePassword && prof.authmePassword.trim())
  $('authmePresetBlock').classList.toggle('hidden', !hasPwd)

  // 玩家列表
  renderPlayers()
}

function formatLineHtml (e) {
  const cls = e.kind === 'out' ? 't-out' : e.kind === 'sys' ? 't-sys' : e.kind === 'warn' ? 't-warn' : 't-in'
  const prefix = e.kind === 'out' ? '&gt; ' : e.kind === 'sys' ? '[系统] ' : e.kind === 'warn' ? '[无回执] ' : '[回执] '
  return `<div class="term-line ${cls}"><span class="term-ts">${esc(e.ts)}</span>${prefix}${esc(e.text)}</div>`
}

function renderTerminalFull () {
  const well = $('termWell')
  const list = mcState.terminal || []
  if (!list.length) {
    well.innerHTML = '<div class="empty-tip">连接服务器后可在此执行任意命令或发送聊天，服务端返回的消息会带 [回执] 实时显示。</div>'
    return
  }
  well.innerHTML = list.map(formatLineHtml).join('')
  well.scrollTop = well.scrollHeight
}

function appendTerminalLine (entry) {
  const well = $('termWell')
  if (well.querySelector('.empty-tip')) well.innerHTML = ''
  const wrap = document.createElement('div')
  wrap.innerHTML = formatLineHtml(entry)
  well.appendChild(wrap.firstChild)
  while (well.childElementCount > 250) well.removeChild(well.firstChild)
  well.scrollTop = well.scrollHeight
}

function renderMiniTerm () {
  const list = mcState.terminal || []
  const el = $('miniTerm')
  if (!list.length) {
    el.textContent = '暂无终端输出'
    return
  }
  const recent = list.slice(-4)
  el.innerHTML = recent.map(formatLineHtml).join('')
}

function renderPlayers () {
  const list = mcState.players || []
  const kw = $('playerSearch').value.trim().toLowerCase()
  const filtered = kw ? list.filter(p => (p.username || '').toLowerCase().includes(kw)) : list
  $('tabPlayerBadge').textContent = mcState.onlinePlayers ?? list.length
  $('playersCountText').textContent = `${mcState.onlinePlayers ?? list.length} / ${mcState.maxPlayers ?? 0}`

  const box = $('playersList')
  if (!filtered.length) {
    box.innerHTML = `<div class="empty-tip">${list.length ? '没有匹配的玩家名。' : '连接服务器或点击 Ping 探测后将在此展示在线玩家，点击任意玩家可执行快捷操作。'}</div>`
    return
  }
  box.innerHTML = filtered.map(p => {
    const initial = (p.username || '?').charAt(0).toUpperCase()
    const selfTag = p.isSelf ? '<span class="self-tag">当前账号</span>' : ''
    const pingText = p.ping >= 0 ? `${p.ping} ms` : '-'
    return `<div class="player-row" data-player="${esc(p.username)}">
      <div class="avatar mono">${esc(initial)}</div>
      <div class="player-info">
        <div class="player-name mono">${esc(p.username)}${selfTag}</div>
        <div class="player-sub">${esc(p.gamemodeName || '-')} · ${esc((p.uuid || '').slice(0, 13))}</div>
      </div>
      <div class="player-ping mono">${pingText}</div>
    </div>`
  }).join('')
}

function renderCustomPresets () {
  const grid = $('customPresetGrid')
  if (!customPresets.length) {
    grid.innerHTML = '<div class="empty-tip" style="grid-column:1/-1;padding:12px;">暂无自定义预设，点击右上角「+ 添加」收藏常用命令。</div>'
    return
  }
  grid.innerHTML = customPresets.map(p => `
    <div class="custom-preset-card">
      <button type="button" class="custom-preset-run" data-cmd="${esc(p.command)}">
        <div class="tile-title">${esc(p.label)}</div>
        <div class="tile-cmd mono">${esc(p.command)}</div>
      </button>
      <button type="button" class="custom-preset-del" data-del-preset="${esc(p.id)}" aria-label="删除">✕</button>
    </div>
  `).join('')
}

// ---------- 配置弹窗 ----------
function openConfigSheet () {
  fillProfileSelect()
  fillProfileForm(getActiveProfile())
  openSheet('configSheet')
}

function fillProfileSelect () {
  const sel = $('profileSelect')
  sel.innerHTML = profiles.map(p => `<option value="${esc(p.id)}">${esc(p.name)} (${esc(p.host)})</option>`).join('')
  sel.value = activeProfileId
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
  f.autoConnect.checked = p.autoConnect !== false
  f.autoReconnect.checked = p.autoReconnect !== false
}

function saveCurrentForm () {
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
  p.autoConnect = f.autoConnect.checked
  p.autoReconnect = f.autoReconnect.checked
  saveProfiles()
  fillProfileSelect()
  renderAll()
}

// ---------- 单玩家操作弹窗 ----------
let activePlayerName = ''
let banIpNameArmed = false

function openPlayerSheet (username) {
  const p = (mcState.players || []).find(x => x.username === username) || { username, gamemodeName: '-', ping: -1, uuid: '' }
  activePlayerName = p.username
  banIpNameArmed = false
  $('playerSheetName').textContent = p.username
  $('playerSheetMeta').textContent = `模式: ${p.gamemodeName || '-'} · 延迟: ${p.ping >= 0 ? p.ping + 'ms' : '-'} · UUID: ${p.uuid || '-'}`
  $('playerSheetActions').className = ''
  $('playerSheetActions').innerHTML = `
    <div class="ps-section">
      <div class="ps-title">权限与快速操作</div>
      <div class="preset-grid cols-2">
        <button type="button" class="preset-btn" data-paction="/op ${esc(p.username)}">设为 OP</button>
        <button type="button" class="preset-btn" data-paction="/deop ${esc(p.username)}">取消 OP</button>
        <button type="button" class="preset-btn preset-btn-danger" data-paction="/kill ${esc(p.username)}">杀死玩家</button>
        <button type="button" class="preset-btn preset-btn-danger" id="btnPsKick">踢出玩家</button>
      </div>
    </div>

    <div class="ps-section">
      <div class="ps-title">修改游戏模式</div>
      <div class="preset-grid cols-4">
        <button type="button" class="preset-btn" data-paction="/gamemode survival ${esc(p.username)}">生存</button>
        <button type="button" class="preset-btn" data-paction="/gamemode creative ${esc(p.username)}">创造</button>
        <button type="button" class="preset-btn" data-paction="/gamemode adventure ${esc(p.username)}">冒险</button>
        <button type="button" class="preset-btn" data-paction="/gamemode spectator ${esc(p.username)}">旁观</button>
      </div>
    </div>

    <div class="ps-section">
      <div class="ps-title">传送玩家</div>
      <div class="preset-grid cols-2">
        <button type="button" class="preset-btn" data-paction="/tp @s ${esc(p.username)}">传到他身边</button>
        <button type="button" class="preset-btn" data-paction="/tp ${esc(p.username)} @s">拉到我身边</button>
      </div>
      <div class="ps-row">
        <input type="text" id="psTpX" inputmode="decimal" placeholder="X" />
        <input type="text" id="psTpY" inputmode="decimal" placeholder="Y" />
        <input type="text" id="psTpZ" inputmode="decimal" placeholder="Z" />
        <button type="button" class="btn btn-primary btn-sm" id="btnPsTpCoord">传送坐标</button>
      </div>
    </div>

    <div class="ps-section">
      <div class="ps-title">封禁管理（内置 127.0.0.1 防护）</div>
      <div class="ps-row" style="margin-top:0">
        <input type="text" id="psReason" style="font-family:inherit" placeholder="踢出 / 封禁原因（可选）" />
      </div>
      <div class="preset-grid cols-2" style="margin-top:7px">
        <button type="button" class="preset-btn preset-btn-danger" id="btnPsBanName">封禁用户名</button>
        <button type="button" class="preset-btn" data-paction="/pardon ${esc(p.username)}">解封用户名</button>
      </div>
      <div class="ps-row">
        <input type="text" id="psBanIpInput" placeholder="输入 IP，留空则按用户名封 IP" />
        <button type="button" class="btn btn-danger btn-sm" id="btnPsBanIp">封禁 IP</button>
      </div>
      <div class="ps-note">已开启 127.0.0.1 / 127.* / ::1 / localhost 拦截防护。若服为 FRP 内网穿透，建议核实真实外网 IP 后再封，避免误封回环地址。</div>
    </div>
  `
  openSheet('playerSheet')
}

// ---------- 事件绑定 ----------
function bindEvents () {
  document.querySelectorAll('.tab-item').forEach(btn => {
    btn.addEventListener('click', () => switchPage(btn.dataset.page))
  })
  $('btnOpenConfig').addEventListener('click', openConfigSheet)
  $('btnConfigGear').addEventListener('click', openConfigSheet)
  $('btnMorePresets').addEventListener('click', () => switchPage('presets'))
  $('btnGoTerminal').addEventListener('click', () => switchPage('terminal'))

  $('btnConnectToggle').addEventListener('click', () => {
    if (mcState.state === 'online' || mcState.state === 'connecting' || mcState.state === 'reconnecting') runDisconnect()
    else runConnect()
  })
  $('btnQuickPing').addEventListener('click', runPing)

  // 通用 data-cmd 预设按钮
  document.body.addEventListener('click', (ev) => {
    const cmdBtn = ev.target.closest('[data-cmd]')
    if (cmdBtn) { runCommand(cmdBtn.dataset.cmd); return }

    const delBtn = ev.target.closest('[data-del-preset]')
    if (delBtn) {
      customPresets = customPresets.filter(x => x.id !== delBtn.dataset.delPreset)
      Store.set('customPresets', customPresets)
      renderCustomPresets()
      toast('已删除自定义预设')
      return
    }

    const closeBtn = ev.target.closest('[data-close]')
    if (closeBtn) { closeSheet(closeBtn.dataset.close); return }

    if (ev.target.classList.contains('sheet-backdrop')) {
      closeSheet(ev.target.id)
      return
    }

    const playerRow = ev.target.closest('[data-player]')
    if (playerRow) { openPlayerSheet(playerRow.dataset.player); return }

    const pAct = ev.target.closest('[data-paction]')
    if (pAct) { closeSheet('playerSheet'); runCommand(pAct.dataset.paction); return }

    const pFill = ev.target.closest('[data-pfill]')
    if (pFill) {
      closeSheet('playerSheet')
      switchPage('terminal')
      $('termInput').value = pFill.dataset.pfill
      $('termInput').focus()
      return
    }

    if (ev.target.id === 'btnPsKick') {
      const reason = ($('psReason')?.value || '').trim()
      closeSheet('playerSheet')
      runCommand(reason ? `/kick ${activePlayerName} ${reason}` : `/kick ${activePlayerName}`)
      return
    }

    if (ev.target.id === 'btnPsBanName') {
      const reason = ($('psReason')?.value || '').trim()
      closeSheet('playerSheet')
      runCommand(reason ? `/ban ${activePlayerName} ${reason}` : `/ban ${activePlayerName}`)
      return
    }

    if (ev.target.id === 'btnPsTpCoord') {
      const x = ($('psTpX')?.value || '').trim()
      const y = ($('psTpY')?.value || '').trim()
      const z = ($('psTpZ')?.value || '').trim()
      if (!x || !y || !z) {
        toast('请完整输入 X、Y、Z 坐标（支持 ~ 相对坐标）', true)
        return
      }
      closeSheet('playerSheet')
      runCommand(`/tp ${activePlayerName} ${x} ${y} ${z}`)
      return
    }

    if (ev.target.id === 'btnPsBanIp') {
      const ip = ($('psBanIpInput')?.value || '').trim()
      const reason = ($('psReason')?.value || '').trim()
      if (ip) {
        if (isBlockedLoopbackIp(ip)) {
          toast(`已拦截：禁止封禁本地回环 IP (${ip})！`, true)
          return
        }
        closeSheet('playerSheet')
        runCommand(reason ? `/ban-ip ${ip} ${reason}` : `/ban-ip ${ip}`)
        return
      }
      // 未填 IP、按用户名封 IP 时：若连接的是本地服务器直接拦截；否则二次确认防 FRP 误封 127.0.0.1
      const prof = getActiveProfile()
      if (isBlockedLoopbackIp(prof?.host)) {
        toast('已拦截：当前连接的是本地回环服务器 (127.0.0.1)，禁止按用户名执行 /ban-ip！', true)
        return
      }
      if (!banIpNameArmed) {
        banIpNameArmed = true
        ev.target.textContent = '确认封 IP'
        toast('提醒：若服务端走 FRP 转发，按用户名封 IP 可能封掉 127.0.0.1。确认非本地转发请再点一次', true)
        return
      }
      closeSheet('playerSheet')
      runCommand(reason ? `/ban-ip ${activePlayerName} ${reason}` : `/ban-ip ${activePlayerName}`)
    }
  })

  // 终端
  $('termForm').addEventListener('submit', (ev) => {
    ev.preventDefault()
    const inp = $('termInput')
    const cmd = inp.value.trim()
    if (!cmd) return
    inp.value = ''
    runCommand(cmd)
  })
  $('btnTermClear').addEventListener('click', () => {
    if (native) native.clearTerminal()
    mcState.terminal = []
    renderTerminalFull()
    renderMiniTerm()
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
      if (cmd.endsWith(' ')) {
        $('termInput').value = cmd
        $('termInput').focus()
      } else {
        runCommand(cmd)
      }
    })
  })

  // AuthMe 预设
  $('btnAuthLogin').addEventListener('click', () => {
    const pwd = (getActiveProfile().authmePassword || '').trim()
    if (pwd) runCommand('/login ' + pwd)
  })
  $('btnAuthReg').addEventListener('click', () => {
    const pwd = (getActiveProfile().authmePassword || '').trim()
    if (pwd) runCommand(`/register ${pwd} ${pwd}`)
  })

  // 自定义预设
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

  // 配置管理
  $('profileSelect').addEventListener('change', (ev) => {
    activeProfileId = ev.target.value
    saveProfiles()
    fillProfileForm(getActiveProfile())
    renderAll()
  })
  $('btnNewProfile').addEventListener('click', () => {
    const np = { ...DEFAULT_PROFILE, id: 'p_' + Date.now(), name: '新服务器 ' + (profiles.length + 1), host: '' }
    profiles.push(np)
    activeProfileId = np.id
    saveProfiles()
    fillProfileSelect()
    fillProfileForm(np)
  })
  $('btnDelProfile').addEventListener('click', () => {
    if (profiles.length <= 1) { toast('至少保留一个服务器配置', true); return }
    profiles = profiles.filter(p => p.id !== activeProfileId)
    activeProfileId = profiles[0].id
    saveProfiles()
    fillProfileSelect()
    fillProfileForm(getActiveProfile())
    renderAll()
    toast('已删除配置')
  })
  $('btnSaveOnly').addEventListener('click', () => {
    saveCurrentForm()
    closeSheet('configSheet')
    toast('配置已保存')
  })
  $('profileForm').addEventListener('submit', (ev) => {
    ev.preventDefault()
    saveCurrentForm()
    closeSheet('configSheet')
    runConnect()
  })

  $('playerSearch').addEventListener('input', renderPlayers)
}

bindEvents()
renderCustomPresets()
if (native) {
  try { mcState = JSON.parse(native.getState()) } catch {}
}
renderAll()

// 启动时若已保存服务器配置且开启自动连接，直接发起连接
if (native && mcState.state === 'disconnected') {
  const prof = getActiveProfile()
  if (prof && prof.autoConnect !== false && prof.host && prof.username && (hasSavedProfiles || prof.host !== '127.0.0.1')) {
    runConnect()
  }
}
