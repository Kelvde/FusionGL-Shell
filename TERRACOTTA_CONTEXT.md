# Terracotta 虚拟局域网联机 —— 上下文与实现状态

> 2026-11-27 记录。目的：防止后续接手时重复踩坑。

## 结论（最重要）

**Terracotta 联机是"游戏运行时"功能，不是启动器首页功能。**

在启动器首页点"创建房间"永远失败，原因不是节点、不是 VPN、不是时序，而是：

- ZL2 的联机入口在 `GameScreen.kt` / `GameMenuSubscreen`（**游戏内菜单**）；
- 游戏进程里注入了 Terracotta agent，agent 才是建立局域网的一端；
- 启动器侧的 `libterracotta.so` core 只负责 VPN / 节点协调；
- 我们的 GameActivity **没有注入任何 agent**，所以 core 的 server scanner 扫描不到任何游戏进程 → 状态从 SCANNING 退回 WAITING，卡在 `host-scanning`。

原生日志实证：
```
[Core]: Setting to state SCANNING.
[Server Scanner]: Starting server scanner at IP: [...]
[Core]: Setting to state WAITING.   ← 扫描不到 agent，退回
```

VPN 授权回调（`onStartVpnService`）没触发也正常：core 还没走到建连接那一步。

## 当前实现状态（0.2.x）

- 已打包 `libterracotta.so`（GPLv3，7.8MB）+ `TerracottaAndroidAPI.java`（原包名 `net.burningtnt.terracotta`）
- 已实现 `FglVpnService`（VpnService + BIND_VPN_SERVICE）
- 已实现 `FglTerracotta`（初始化/状态轮询/回调）
- **首页联机页的"创建房间/加入房间"是无效的，已移除**
- 现在联机页只有：启用开关 + 教程说明

## 以后要真正接入游戏内联机，必须做

1. **游戏侧注入 agent**
   - 参考 ZL2：Terracotta agent 以 javaagent / classpath 注入游戏进程
   - 需要找到 ZL2 里 agent jar 的位置和 launch 参数拼装方式
   - 关键文件：`ZL2-source/ZalithLauncher/src/main/java/com/movtery/zalithlauncher/game/launch/` 下 GameHandler / JVM 参数构造
2. **游戏内联机菜单**
   - ZL2 在 `GameMenuSubscreen` 有按钮 → 打开 `TerracottaOperation`（Compose Dialog）
   - 我们需要在游戏渲染的 Surface 之上加一个悬浮按钮/菜单
   - 触发 `setScanning(null, userName, nodes)` / `setGuesting(code, userName, nodes)`
3. **正确流程**
   - 先启动游戏 → 进世界 → 游戏内打开联机菜单 → 创建/加入房间
   - 首次会弹系统 VPN 授权（`VpnService.prepare()`），ZL2 由 `initialize` callback 发事件触发
4. **节点**
   - 默认从 `https://terracotta.glavo.site/nodes` 拉取（返回节点发现 URL）
   - 实测国内：`https://etnode.zkitefly.eu.org/node1` → `tcp://183.66.27.22:39409`（端口通）
   - `public.easytier.top` 国内 DNS 解析不了，不要用作默认
   - API `setScanning(room, player, extraNodes)` 的 extraNodes 用 `\0` 分隔（`String.join`）

## 许可

- libterracotta.so：AGPLv3 / GPLv3（见 ACKNOWLEDGEMENTS.md），打包即需 GPLv3 兼容分发
- 用户已明确同意 VPN 授权和 GPLv3

## 相关文件

- `app/src/main/java/net/burningtnt/terracotta/TerracottaAndroidAPI.java` — 原生 JNI 封装（勿改包名）
- `app/src/main/java/com/fusiongl/shell/FglTerracotta.kt` — Kotlin 封装
- `app/src/main/java/com/fusiongl/shell/FglVpnService.java` — VPN 服务
- `app/src/main/jniLibs/arm64-v8a/libterracotta.so` — 原生核心
- `app/src/main/java/com/fusiongl/shell/LauncherActivity.kt` — showTerracottaPage（首页联机页）
