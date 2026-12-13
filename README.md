# BlockPanel

**BlockPanel** 是一款轻量级、独立运行的 **Minecraft Java 版离线服务器手机控制器（Android）**。无需电脑中转、无需安装 Termux 或 Node.js，手机直接通过原生 TCP 连接服务器，适合服主或管理员在手机上随时查看在线玩家、执行 OP 指令和触发常用管理预设。

## 功能特性

- **直连多版本与模组服（1.7.10 ~ 1.21.11）**
  - 内置覆盖 50 个正式版本的协议映射表（`protocol_map.json`），自动通过 Ping 探测识别服务器版本与模组加载器。
  - 原生支持 **Vanilla / Spigot / Paper / Purpur**、**Forge FML1 (1.7.10~1.12.2)**、**Forge FML2/FML3 (1.13~1.20.1)** 镜像握手，以及 **Fabric 1.20.2+** 注册表同步。
- **多服务器配置与 AuthMe 自动登录**
  - 支持保存并快速切换多组服务器配置（地址、端口、离线用户名、可选 AuthMe 密码、版本与加载器覆盖、自动重连）。
  - 填写 AuthMe 密码后，进服自动执行 `/login <密码>`；若服务端提示未注册，自动补发 `/register <密码> <密码>`。
- **实时概览与 OP 权限检测**
  - 展示服务器在线人数（`online / max`）、延迟、版本、加载器 / 模组数与 MOTD。
  - 实时监听服务端 `entity_status` 权限等级，账号拥有 OP 时顶部自动展示 `OP 4` 徽章。
- **交互式玩家终端（带真实服务端回执）**
  - 支持执行任意 `/指令` 与聊天消息，触控友好历史记录（`↑` / `↓` 按钮）和快捷指令条。
  - 自动解析 JSON 与 1.20.3+ 匿名 NBT 聊天组件，标注 **`[回执]`**；若 2.5 秒内未收到服务端反馈，明确提示 **`[无回执]`**，方便排查权限或插件拦截问题。
- **预设管理面板与自定义收藏**
  - 内置时间、天气、自身游戏模式、难度、保存世界、TPS、清理掉落物、白名单管理及 AuthMe 快捷验证按钮。
  - 支持添加/删除自定义快捷命令，持久化保存在手机本地。
- **实时在线玩家列表与单玩家操作**
  - 实时同步服务器完整 Tab 玩家列表（未连接时可先 Ping 探测查看采样），支持按名字搜索。
  - 点击任意玩家即可弹出操作面板：给予/取消 OP、切换创造/生存、传送到他身边、拉到我身边、私聊、给物品、踢出、封禁。

## 项目结构

```text
mc-server-controller/
├─ app/src/main/
│  ├─ AndroidManifest.xml
│  ├─ assets/
│  │  ├─ protocol_map.json          # 1.7.10 ~ 1.21.11 协议包 ID 映射表
│  │  └─ ui/                        # 本地离线移动端界面 (HTML/CSS/JS)
│  ├─ java/
│  │  ├─ com/mccontroller/mc/       # 纯 Java 零依赖 MC Java 协议引擎
│  │  └─ com/blockpanel/app/        # Android Activity 与 WebView 桥接
│  └─ res/                          # 主题、名称与启动图标
├─ scripts/
│  ├─ gen-protocol-map.js           # 从 minecraft-data 重新生成协议表
│  └─ gen-icon.js                   # 生成应用图标
├─ test/                            # 1.12.2 / 1.20.1 / 1.21.1 协议集成测试
├─ build.ps1                        # 一键编译打包签名 APK 脚本
├─ dist/BlockPanel-v1.0.0.apk       # 构建产物
├─ LICENSE                          # MIT License
└─ README.md
```

## 安装与构建

### 安装 APK
将 `dist/BlockPanel-v1.0.0.apk` 发送到 Android 7.0（API 24）及以上手机直接安装，或使用 ADB 安装：

```powershell
adb install -r dist\BlockPanel-v1.0.0.apk
```

### 本地重新构建 APK
依赖工具均默认位于 `G:\android-dev\sdk`（Android Platform 34 + Build-Tools 34.0.0）与本机 JDK：

```powershell
powershell -ExecutionPolicy Bypass -File .\build.ps1
```

### 运行协议引擎测试
验证 1.12.2 Forge FML1、1.20.1 Forge FML3 + AuthMe、1.21.1 Configuration + Fabric + NBT 聊天回执：

```powershell
node .\test\run-engine-test.js
```

## 注意事项

- 仅适用于**离线模式 (`online-mode=false`)** 的 Minecraft Java 版服务器。
- NeoForge / Forge 1.20.2+ 若服务端强制校验客户端模组，可能会拒绝无客户端模组的连接；纯服务端模组服或允许原版客户端的服务器可正常连接。

## 开源协议

本项目基于 [MIT License](LICENSE) 开源。
