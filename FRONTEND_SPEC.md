# BlockPanel 前端接口与重构规范（v1.20.0）

本文档整理了 **BlockPanel** 安卓客户端（Native Java + WebView + Native OpenGL ES 2.0）前端所依赖的**全部原生桥接 API、事件协议、数据结构、资源规范与硬性约束**。重画前端 UI 时只要严格遵守本文档，即可无缝对接现有原生内核，无需改动 Java 端代码。

---

## 一、运行环境与文件结构

前端位于 `app/src/main/assets/ui/`，由 Android `WebView` 加载入口 `https://appassets.androidplatform.net/ui/index.html`（或本地 assets 拦截器提供同源访问）：

| 文件 | 职责 |
| :--- | :--- |
| `index.html` | 单页应用入口 HTML（无构建工具，纯原生 HTML/CSS/JS） |
| `styles.css` | 样式表（支持 5 套纸感浅色主题） |
| `app.js` | 业务状态、事件分发、AI Agent/触发器、HUD/背包/摇杆逻辑 |
| `pov3d.js` | 3D 触控手势（视角拖拽、点触射线反投影）与 WebGL 兜底渲染器 |
| `blocks_atlas.png` | 256×256（8×8 共 64 格，每格 32×32）开源像素方块图集 |
| `items_atlas.png` | 256×256（8×8 共 64 格，每格 32×32）开源像素物品图集 |

> **约束**：禁止依赖外网 CDN（Google Fonts、Tailwind CDN、unpkg 等），必须离线可用；禁止引入需要打包编译的 ESM/JSX 语法（直接可运行的浏览器原生 ES2020 JS）。

---

## 二、原生桥接 API（JS → Android：`window.BlockPanel`）

前端通过 `const native = window.BlockPanel || null` 调用原生能力（浏览器预览模式下 `native === null`，需做空值兼容）。

### 1. 本地持久化存储
| 方法 | 参数 | 返回值 | 说明 |
| :--- | :--- | :--- | :--- |
| `loadData(key)` | `string` | `string` | 从 `SharedPreferences` 读取 JSON 字符串，不存在返回 `""` |
| `saveData(key, value)` | `string, string` | `void` | 写入 JSON 字符串。**注意**：当 `key === "appPrefs"` 时，原生层会自动刷新后台保活配置并回推 `keepAliveInfo` 事件 |

**现有存储键名约定（保留可兼容老用户数据）**：
- `profiles`: 服务器配置数组 `[{ id, name, host, port, username, authmePassword, version, loader }]`
- `activeProfileId`: 当前选中配置 ID
- `appPrefs`: 应用偏好 `{ theme, autoConnect, autoReconnect, showAddress, termQuickOpen, notifyPlayerJoin, notifyCreativeMode, autoRevertCreative, notifyKeywordsEnabled, alertKeywords, keepAliveEnabled, keepAliveSilentAudio, keepAliveOnePixel, povChunks, autoJump, controlAutoFullscreen, playerSkin }`
- `customPresets`: 自定义预设指令数组 `[{ id, label, command }]`
- `cmdHistory`: 终端历史指令字符串数组（最多 50 条）
- `aiConfig`: `{ baseUrl, apiKey, model, routerModel?, autoExec, triggersEnabled, aiNotifyEnabled? }`（`routerModel` 为可选的 L2 轻模型名，留空回退 `model`；`aiNotifyEnabled` 默认 `true`，控制 AI 按需主动通知，不影响高危待确认通知）
- `aiTriggers`: `[{ id, name, enabled, event, match, prompt, compiledRegex?, keywords?, useRouterModel?, cooldownSec, lastFiredAt, fireCount }]`

---

### 2. MC 服务器连接与指令
| 方法 | 参数 | 返回值 / 回调事件 | 说明 |
| :--- | :--- | :--- | :--- |
| `getState()` | 无 | `string` (JSON) | 同步获取当前 `mcState` 快照 |
| `pingServer(reqId, rawHost, rawPort)` | `string, string, number` | 异步推送 `pingResult` | 探测延迟、版本、模组加载器与在线人数 |
| `connect(configJson)` | `string` (JSON) | 异步推送 `state` / `terminal` | 发起 TCP 连接。JSON 字段：`host, port, username, authmePassword, version, loader, autoReconnect, viewDistance(2~12), name` |
| `disconnect()` | 无 | 异步推送 `state` | 主动断开连接（不会触发自动重连） |
| `execCommand(reqId, command)` | `string, string` | 异步推送 `execResult` | 发送 `/命令` 或聊天，原生等待最多 2.5s 收集服务端回执 |
| `clearTerminal()` | 无 | `void` | 清空服务端与本地持久化的终端日志 |
| `deleteTerminalEntry(id)` | `string` | `boolean` | 按日志条目 `id` 删除单条终端记录 |

---

### 3. 后台保活与系统通知
| 方法 | 参数 | 返回值 | 说明 |
| :--- | :--- | :--- | :--- |
| `getKeepAliveInfo()` | 无 | `string` (JSON) | 获取保活引擎诊断信息（Android 版本、MarsDaemon/KeepAlivePerfect 模块状态、权限状态） |
| `requestNotificationPerm()` | 无 | `void` | 申请 Android 13+ 通知权限或跳系统通知设置 |
| `requestIgnoreBatteryOpt()` | 无 | `void` | 申请忽略电池优化白名单 |
| `openOemAutoStart()` | 无 | `void` | 跳转国产手机（华为/小米/OPPO/vivo 等）自启动/后台管理页 |
| `sendTestNotification()` | 无 | `boolean` | 发送一条测试玩家加入通知 |

---

### 4. 开创记录（创造模式监控）
| 方法 | 参数 | 返回值 | 说明 |
| :--- | :--- | :--- | :--- |
| `getCreativeLog()` | 无 | `string` (JSON Array) | 获取开创历史记录 |
| `deleteCreativeLogEntry(id)` | `string` | `boolean` | 删除单条开创记录（原生会回推 `creativeLog`） |
| `clearCreativeLog()` | 无 | `void` | 清空全部开创记录 |

---

### 5. 3D 原生 OpenGL ES 2.0 渲染与角色操控
| 方法 | 参数 | 返回值 | 说明 |
| :--- | :--- | :--- | :--- |
| `startSpectate(username)` | `string` | `void` | 切旁观模式并附身目标玩家 |
| `stopSpectate()` | 无 | `void` | 停止旁观 |
| `configureNativePov(target, controlSelf, maxChunks, freeLook)` | `string, boolean, number, boolean` | `void` | 显示并配置原生 `GLSurfaceView`（OpenGL ES 2.0 硬件渲染） |
| `setNativePovBounds(leftCss, topCss, widthCss, heightCss, fullscreen)` | `number×4, boolean` | `void` | **关键**：同步 3D 视口在 WebView 里的 CSS 坐标尺寸，原生会自动乘以 `density` 定位底层 `GLSurfaceView` |
| `nudgeNativeFreeLook(dYaw, dPitch)` | `number, number` | `void` | 自由拖拽视角旋转增量 |
| `stopNativePov()` | 无 | `void` | 隐藏并暂停原生 OpenGL 渲染线程 |
| `getPovHudSnapshot(maxRenderChunks)` | `number` | `string` (JSON) | 原生 3D 模式下轻量拉取 HUD 快照（坐标、朝向、血量、饥饿、经验、快捷栏、区块数；**零网格零 Base64**） |
| `getPovSnapshot(clientMeshVer, forceMesh, maxRenderChunks)` | `number, boolean, number` | `string` (JSON) | WebGL 兜底模式使用（含网格） |
| `moveSelf(forward, strafe, jump, sneak, sprint, flying, autoJump, yawDelta, pitchDelta)` | `number, number, boolean×5, number, number` | `void` | 每 50ms（20 TPS）调用一次，支持连续浮点 `forward`（-0.22~0.22）与 `strafe`（-0.20~0.20） |
| `selectHotbarSlot(slot)` | `number` (0~8) | `void` | 切换快捷栏选中格 |
| `performBedrockRayAction(mode, rx, ry, rz)` | `number, number×3` | `void` | 基岩版点触射线操作：`mode=0` 点按放置/使用，`mode=1` 开始挖掘/攻击，`mode=2` 持续挖掘，`mode=3` 松手结束 |
| `performBedrockAction(mode)` / `performAction(useItem)` | `number` / `boolean` | `void` | 屏幕中心准星版操作（兼容保留） |
| `quickMoveInventorySlot(slotIdx)` | `number` | `void` | 生存背包槽位快速移动（Shift-Click） |
| `setCreativeSlot(slotIdx, itemId, count)` | `number, number, number` | `boolean` | 创造模式发物品到指定槽位（`slotIdx` 36~44 为快捷栏；`itemId=-1, count=0` 清空） |
| `getCreativeCatalog()` | 无 | `string` (JSON Array) | 获取当前 MC 版本的全部物品目录 `[{ id, icon, name, cat }]`（100% 中文译名） |

---

### 6. 系统栏、全屏与 AI 原生请求
| 方法 | 参数 | 返回值 / 回调事件 | 说明 |
| :--- | :--- | :--- | :--- |
| `setSystemBars(statusHex, navHex)` | `string, string` | `void` | 同步 Android 状态栏、导航栏及底层 `rootLayout` 背景色（切换主题时必须调用） |
| `setFullscreen(enable, landscape)` | `boolean, boolean` | `void` | 进入/退出沉浸全屏，支持横屏（`landscape=true`）与竖屏切换 |
| `aiRequest(reqId, payloadJson)` | `string, string` | 异步推送 `aiResult` | 原生 `HttpURLConnection` 调用 OpenAI 兼容 `/v1/chat/completions`（无 CORS 限制）。JSON 字段：`baseUrl, apiKey, model, messages, temperature, timeoutMs` |

### 7. 本地 SQLite + FTS5 长期记忆库（v1.19.0 新增）
按 `profile_id` 严格隔离，不支持 FTS5 的设备自动降级为 `LIKE` + `tags` 检索；写入前自动脱敏 `apiKey`、`authmePassword`、`sk-...`、`Bearer ...`、`/login`、`/register` 等凭据。

| 方法 | 参数 | 返回值 | 说明 |
| :--- | :--- | :--- | :--- |
| `listMemories(profileId, category)` | `string, string` | `string` (JSON Array) | 列出指定服务器记忆；`category` 支持 `core` / `playbook` / `summary`，传 `""` 返回全部 |
| `searchMemories(profileId, query, limit)` | `string, string, number` | `string` (JSON Array) | 关键词 + `updated_at` + `hit_count` 加权检索 Top N（默认 5），命中后自动 `hit_count + 1` |
| `upsertMemory(itemJson)` | `string` (JSON) | `string` (JSON) | 新增或更新记忆：`{ id?, profile_id, category, tags, content }`，返回保存后的完整记录 |
| `deleteMemory(id)` | `string` | `boolean` | 删除单条记忆 |
| `clearMemories(profileId)` | `string` | `boolean` | 清空指定服务器的全部记忆 |

**记忆条目数据结构**：
`{ id, profile_id, category: "core"|"playbook"|"summary", tags, content, updated_at, hit_count }`

### 8. 后台三级日志唤醒引擎（v1.19.0 新增）
挂载在应用级 `McSessionHolder`（由保活 Service 维持，退后台/熄屏仍持续生效）：
- **L0**：绝对跳过 `kind === "out"`，并检查单条 `cooldownSec`。
- **L1**：本地安全正则校验（≤200 字符、禁止嵌套量词与反向引用，非法时自动降级 `keywords` 子串匹配）+ 50 行环形缓存抓取「前 3 行 + 命中行 + 延迟 1.5s 后 3 行」窗口。
- **L2**：`useRouterModel === true` 时向 `routerModel` 发起无上下文复核（`temperature=0`），`wake=false` 静默拦截。
- **L3**：按 `profileId` 加单飞锁排队，自动注入 `mcState` + `core` 记忆 + `searchMemories` Top 5 经验；拦截回环 `ban-ip`，高危指令（`/stop`、`/restart`、`/ban-ip`、`/pardon-ip`、`/deop`、`/save-off`、`/whitelist off`、`/kill @a`、`/kill @e`）禁止后台自动执行，改发高优先级通知并推送 `aiPendingConfirm`。

| 方法 | 参数 | 返回值 | 说明 |
| :--- | :--- | :--- | :--- |
| `getPendingAiActions()` | 无 | `string` (JSON Array) | 获取当前待手动确认的高危指令队列 |
| `resolvePendingAiAction(actionId, approve)` | `string, boolean` | `string` (JSON) | 人工审批或取消高危指令；`approve=true` 时才真正执行并返回 `{ ok, id, approved, executed, command, execResult?, error? }` |
| `dryRunTriggerRegex(regexOrKeywordsJson, limit)` | `string, number` | `string` (JSON) | 用最近 `limit`（默认 50）条真实终端日志本地干测正则/关键词，返回 `{ ok, valid, matchCount, sampleMatches[], error? }` |
| `sendAiNotification(title, body, urgent)` | `string, string, boolean` | `boolean` | AI 按需主动发送系统通知：`urgent=true` 走高优先级通道（不限频），`urgent=false` 走普通 AI 提醒通道（单服务器 30s 内最多 1 条），点击进入终端页（v1.20.0 新增） |

---

## 三、原生推送事件与全局回调（Android → JS）

重画前端时必须在 `window` 上注册以下两个全局函数：

### 1. `window.__bpEvent(type, payload)`
| `type` | `payload` 结构 | 说明 |
| :--- | :--- | :--- |
| `state` | `mcState` 对象 | 连接状态、延迟、版本、OP 等级、时间/天气/模式/难度、在线玩家数组 `players`、背包 `inventory`、血量/饥饿/经验 |
| `terminal` | `{ id, ts, kind, text, matchedKeyword? }` | 新增一条终端日志（`kind`: `in` / `out` / `sys` / `warn`） |
| `pingResult` | `{ reqId, ok, server?, error? }` | `pingServer` 回执 |
| `execResult` | `{ reqId, ok, command, replies[], latencyMs, timedOut?, error? }` | `execCommand` 回执 |
| `aiResult` | `{ reqId, ok, content?, error?, latencyMs }` | `aiRequest` 回执 |
| `keepAliveInfo` | `{ androidSdk, engineName, serviceRunning, modules[], notifGranted, batteryIgnored, ... }` | 后台保活与权限状态 |
| `playerJoined` | `{ username, onlineCount }` | 新玩家进服事件（可驱动 Toast 与 AI 触发器） |
| `keywordMatched` | `{ keyword, text }` | 聊天命中特定词事件 |
| `creativeRecorded` | `{ username, event, reverted, ts, date, server }` | 检测到玩家开启创造模式 |
| `creativeLog` | `Array<CreativeRecord>` | 开创记录全量更新 |
| `openTab` | `'home' \| 'terminal' \| 'presets' \| 'players' \| 'settings'` | 点击系统通知栏时跳转指定页面 |
| `aiWakeLog` | `{ ts, triggerId, stage: 'regex'\|'router'\|'main', woke, reason, commands[] }` | 后台三级日志唤醒引擎各阶段追踪日志（v1.19.0 新增） |
| `aiPendingConfirm` | `{ id, profileId, triggerName, command, reason, ts }` | 后台主模型产出的高危指令待确认推送，前端需渲染红色确认/取消按钮调用 `resolvePendingAiAction`（v1.19.0 新增） |

### 2. `window.__bpBack()`
- Android 物理/手势返回键按下时由原生调用。
- **必须返回 `boolean`**：若前端消费了返回键（如关闭弹窗、退出全屏、回到概览页）返回 `true`；否则返回 `false` 交给系统退到后台。

---

## 四、重画前端必须遵守的硬性技术规范

### 1. 原生 3D 渲染透明穿透规范（极其重要，违背会导致白屏！）
Android 层级结构为：`rootLayout (FrameLayout，主题背景色)` → 子节点 0：`NativePovView (GLSurfaceView)` → 子节点 1：`WebView (Color.TRANSPARENT)`。
- 开启 3D 视角时，必须给 `<html>` 和 `<body>` **同时**添加类名（如 `native-3d-active`），**禁止使用 CSS `:has()` 选择器**（Android 10 等旧版 WebView 不支持 `:has()`，会导致整个规则失效白屏）。
- 在 `native-3d-active` 状态下，**必须**把主应用容器设为 `visibility: hidden !important`，并把 3D 弹窗遮罩、3D 弹窗面板、3D 舞台容器和 `<canvas>` 的 `background` 全部设为 `transparent !important`，让底层的 `GLSurfaceView` 透出来；只有 3D 顶部栏/底部栏等 HUD 保留实色或半透明背景。
- 打开 3D、切换全屏/横竖屏、或窗口 `resize` 时，**必须**读取 3D 舞台元素的 `getBoundingClientRect()` 并调用 `native.setNativePovBounds(rect.left, rect.top, rect.width, rect.height, isFullscreen)`。

### 2. 禁止复制与误触规则
- 全局禁止文本选择和长按系统菜单（`user-select: none; -webkit-user-select: none; -webkit-touch-callout: none` + 拦截 `selectstart` / `copy` / `contextmenu`）。
- **仅放行**：终端日志区（`#termWell` / `#miniTerm`）以及所有 `input` / `textarea`。
- 3D 操控时的浮动提示（如物品名提示）必须设 `pointer-events: none`。

### 3. 3D 操控交互约定
- **进入操控模式**：默认开启「操控模式直接横屏全屏」（设置内可关闭）。
- **左下角移动**：**视觉保留基岩版像素十字键样式**，底层采用 **360° 连续模拟摇杆逻辑**（`setPointerCapture` + 单指 `pointerId` 锁定 + 中心点击切潜行/拖出即移动 + 双击/上推到底疾跑 + 单位圆归一化）。
- **点触世界**：基岩版非分裂控制（无中心准星）——点屏幕任意位置通过射线反投影放置/使用，长按任意位置持续挖掘/攻击。
- **创造背包**：完整保留 10+2 分类标签，点击物品高亮选中，再点快捷栏槽位（或再次点击该物品）立即放入并调用 `setCreativeSlot` 同步。

### 4. 安全防护与业务红线
- **127.0.0.1 回环封禁防护**：在发送指令或玩家页「封 IP」时，前端必须拦截 `127.0.0.1`、`127.*`、`::1`、`localhost`、`0.0.0.0`，防止 FRP 内网穿透环境下误封回环锁死全服。
- **AI Agent 高危指令二次确认**：涉及 `/stop`、`/restart`、`/ban-ip`、`/pardon-ip`、`/deop`、`/save-off`、`/whitelist off`、`/kill @a`、`/kill @e` 时，即使开启自动执行也必须暂停并由用户手动点击红色按钮确认。
- **触发器防死循环**：`terminal` 事件中 `kind === 'out'`（自己或 Agent 发出的指令）绝对不能触发 AI 触发器；保留单条冷却时间与队列机制。
- **权限与版权**：遵守 MIT 许可证，不引入 Mojang 官方版权贴图（继续复用本地 `blocks_atlas.png` 与 `items_atlas.png`）。

### 5. 现有视觉与交互偏好（供设计参考）
- **5 套纸感浅色主题**（切主题时同步调用 `native.setSystemBars(bg, nav)`）：
  - 抹茶纸感：`bg #F7F3E8` / `card #FFFFFF` / `accent #8FAE7B` / `text #3F4A3A` / `border #E3DCC8`
  - 樱花粉：`bg #FFF5F7` / `card #FFFFFF` / `accent #F2A0B5` / `text #5A4048` / `border #F5DCE3`
  - 蜂蜜奶油：`bg #FFF9EC` / `card #FFFFFF` / `accent #E9B44C` / `text #5C4A2A` / `border #F0E0BC`
  - 薄荷莫奈：`bg #F2FAF5` / `card #FFFFFF` / `accent #7FBF9E` / `text #37544A` / `border #D8EBDF`
  - 草莓牛奶：`bg #FFF6F8` / `card #FFFFFF` / `accent #F49AC1` / `text #5E4250` / `border #F6DDE8`
- **布局要点**：
  - 顶栏：服务器名右侧紧跟绿色延迟（离线显示红色 `×`）；服务器地址默认隐藏（设置中可开）。
  - 概览页：OP 权限等级显示在登录账号旁。
  - 终端页：快捷栏可收起；顶栏保持清爽（仅指令 / 快捷栏 / 清空）；输入框左侧保留 `AI` 按钮切自然语言 Agent 模式；报错行右侧保留 `AI诊断` 按钮。
  - 预设页：时间 / 天气 / 游戏模式 / 难度滑块随服务器实时状态自动对齐。
  - 玩家页：行内手风琴展开操作（切模式、设/去 OP、杀死、踢出、3D 视角、传送、封禁/封 IP）。
  - 设置页：三子标签（`服务器配置` / `通用与显示` / `AI`），所有 AI API 配置与 Agent 触发器集中放在 `AI` 选项卡内。
