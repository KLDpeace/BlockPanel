# BlockPanel

**BlockPanel** 是一款轻量级、独立运行的 **Minecraft Java 版离线服务器手机控制器（Android）**。无需电脑中转、无需安装 Termux 或 Node.js，手机直接通过原生 TCP 连接服务器，适合服主或管理员在手机上随时查看在线玩家、接收玩家加入通知、执行 OP 指令与触发常用管理预设。

## 功能特性

- **直连多版本与模组服（1.7.10 ~ 1.21.11）**
  - 内置覆盖 50 个正式版本的协议映射表（`protocol_map.json`），自动通过 Ping 探测识别服务器版本与模组加载器。
  - 原生支持 **Vanilla / Spigot / Paper / Purpur**、**Forge FML1 (1.7.10~1.12.2)**、**Forge FML2/FML3 (1.13~1.20.1)** 镜像握手，以及 **Fabric 1.20.2+** 注册表同步。
- **纸感极简界面与 5 套自定义配色**
  - 内置 **抹茶纸感、樱花粉、蜂蜜奶油、薄荷莫奈、草莓牛奶** 5 套柔和纸感主题，状态栏与导航栏同步变色。
  - 顶栏默认隐藏服务器 IP（防止截屏/录屏泄露，可在设置内开启），服务器名右侧直接展示实时延迟或离线红 `×`，底部 5 栏导航（概览 / 终端 / 预设 / 玩家 / 设置）。
- **玩家加入游戏通知 & 国产手机版本分流后台保活**
  - 玩家实时加入服务器时（自动过滤刚进服时的初始名单与自身账号），发送高优先级系统通知，点击通知直达玩家页。
  - 连接生命周期托管至应用级常驻服务（退后台或关闭主界面不断连），按 Android 系统版本自动分流保活引擎：
    - **Android 5.0 ~ 6.0（API < 24）**：`MarsDaemon` 兼容引擎（双进程 `:guard` 互拉守护 + Sticky 常驻 + Alarm 定时唤醒）。
    - **Android 7.0 ~ 16（API 24 ~ 36）**：`KeepAlivePerfect` 五重保活引擎（前台常驻服务 + 纯零 PCM 无声音乐 + 一像素锁屏透明 Activity + `:guard` 双进程守护 + JobScheduler 定时巡检）。
  - 设置页内置通知权限、电池优化白名单及小米/华为/荣耀/OPPO/一加/vivo/魅族/三星自启动快捷跳转。
- **启动自动连接 & AuthMe 自动登录**
  - 打开应用自动连接已保存的活跃配置；填写 AuthMe 密码后自动 `/login`，未注册自动补发 `/register`。
- **3D 玩家视角与角色操控（32×32 开源贴图 · 生物模型 · 经典物品栏/背包）**
  - 在概览页点「3D 操控」或玩家页点「查看 3D 视角」，即可用零依赖原生 WebGL 结合 **32×32 原版风像素图集**（独立区分煤/铁/金/钻石/红石矿、熔炉、书架等）与 **13 类常见生物/掉落物 3D 模型**（猪、牛、羊、鸡、僵尸、骷髅、苦力怕、蜘蛛、末影人、村民、狼、铁傀儡、掉落物）实时渲染（支持 2~32 区块视距）。
  - 支持**基岩版（MCPE）非分裂点触操作逻辑**：点哪放哪（3D 触控点射线反投影，短按方块放置/交互、短按生物攻击、长按任意位置显示触控圆圈并持续破坏方块）；支持**自动跳跃**；采用网页 MC 同款像素立体触控按键；支持**默认横屏沉浸全屏**、**全量物品 10+2 分页创造模式物品栏**（完整收录所有版本 100% 物品，无截断，含建筑/染色/自然/功能/红石/工具/战斗/食物/材料/刷怪蛋 + 搜索/背包，配完整 8×8 双 32×32 开源像素图集与 `set_creative_slot` 实时发物品）、**史蒂夫/艾莉克斯皮肤**及经典 **176×166 风格背包弹窗**。
- **对话记录持久化与单条/清空删除**
  - 自动在本地持久化保存最近 400 条终端与聊天对话记录，重启应用后自动恢复；支持单条删除或一键清空。
- **特定词提醒 & 玩家开创监控（含可选自动切回生存）**
  - 支持在设置页自定义多个特定词，聊天消息命中时高亮标记并发送高优先级系统通知，点击直达终端。
  - 实时监听全服玩家游戏模式切换，发现非自身玩家开启创造模式时自动写入本地**开创记录**并弹出提醒，且可选择开启**自动切换回生存**（自动下发 `/gamemode survival <玩家>`）。
- **交互式玩家终端（可收起快捷栏 + 真实回执）**
  - 左侧 2px 色条流区分指令、系统消息、服务端回执与警告；支持“仅指令”过滤、可收起快捷指令栏、历史记录 `↑`/`↓`。
- **实时状态同步的预设面板**
  - 时间、天气、自身游戏模式、世界难度 4 组滑块自动解析服务端 `update_time` / `game_state_change` / `difficulty` / `player_info` 数据包并同步高亮当前真实状态。
- **行内展开在线玩家管理（带 `127.0.0.1` 封 IP 防护）**
  - 点击任意玩家在行内直接展开操作区：修改游戏模式、设为/取消 OP、杀死、踢出、坐标传送、拉到身边、封禁/解封用户名、封禁 IP（三层拦截 `127.0.0.1` / `127.*` / `::1` / `localhost`，避免 FRP 内网穿透误封全服）。

## 项目结构

```text
mc-server-controller/
├─ app/src/main/
│  ├─ AndroidManifest.xml
│  ├─ assets/
│  │  ├─ protocol_map.json          # 1.7.10 ~ 1.21.11 协议包 ID 映射表
│  │  └─ ui/                        # 移动端界面 (HTML/CSS/JS)
│  ├─ java/
│  │  ├─ com/mccontroller/mc/       # 纯 Java 零依赖 MC Java 协议引擎
│  │  └─ com/blockpanel/app/        # MainActivity、McSessionHolder 及 keepalive 保活模块
│  └─ res/                          # 主题、状态栏矢量图标与启动图标
├─ scripts/
│  ├─ gen-protocol-map.js           # 从 minecraft-data 重新生成协议表
│  └─ gen-icon.js                   # 生成应用图标
├─ test/                            # 1.12.2 / 1.20.1 / 1.21.1 协议与通知集成测试
├─ releases/                        # 按版本号归档的完整源码与 APK 快照
├─ build.ps1                        # 一键编译打包签名并归档版本脚本
├─ dist/BlockPanel-v1.11.0.apk       # 最新构建产物
├─ LICENSE                          # MIT License
└─ README.md
```

## 安装与构建

### 安装 APK
将 `dist/BlockPanel-v1.11.0.apk` 发送到 **Android 5.0（API 21）~ Android 16** 手机直接安装，或使用 ADB 安装：

```powershell
adb install -r dist\BlockPanel-v1.11.0.apk
```

### 本地重新构建 APK
依赖工具默认位于 `G:\android-dev\sdk`（Android Platform 34 + Build-Tools 34.0.0）与 `G:\android-dev\r8.jar`：

```powershell
powershell -ExecutionPolicy Bypass -File .\build.ps1
```

### 运行协议引擎测试

```powershell
node .\test\run-engine-test.js
```

## 注意事项

- 仅适用于**离线模式 (`online-mode=false`)** 的 Minecraft Java 版服务器。
- 国产手机若希望熄屏长时间接收玩家加入通知，建议在 `设置 -> 通用与显示` 中依次开启**系统通知权限**、**忽略电池优化**和**允许自启动/后台运行**。

## 开源协议与素材致谢

- 本项目代码基于 [MIT License](LICENSE) 开源。
- 3D 视角内置的 32×32 常见方块与物品像素图集（`app/src/main/assets/ui/blocks_atlas.png`、`items_atlas.png`）取材自开源项目 [Minetest Game (Luanti)](https://github.com/minetest/minetest_game)，遵循 **CC BY-SA 3.0** 协议。
