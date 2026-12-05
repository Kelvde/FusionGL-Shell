# 开源前检查报告

检查对象：FusionGL Shell 当前工作版本（预览版）
检查范围：`app/src/main/java`、`app/src/main/cpp`、`FGL-RustProto/src`、`app/src/main/assets`、构建配置
检查时间：本轮

---

## 一、结论速览

| 项目 | 状态 | 处置 |
|---|---|---|
| 微软正版账号数据（token/UUID） | ✅ 未出现在源码树 | 保持忽略 |
| 签名密钥 `.jks` | ✅ 在源码树之外 | 保持忽略 |
| 硬编码密码/密钥 | ✅ 未发现 | — |
| 个人绝对路径（/root、/home） | ✅ 未发现 | — |
| 个人邮箱/手机号 | ✅ 未发现 | — |
| Azure client id | ⚠️ 公共客户端 id，可公开 | 保留，加注释说明 |
| Wallpaper Engine 资源（wpe-assets，91 MB） | ❌ **第三方版权，不可分发** | 开源发布前必须排除 |
| 打包进 assets 的渲染器 APK（12 MB） | ⚠️ 需确认来源与许可 | 见第四节 |
| JRE / 运行时二进制 | ⚠️ GPL-2.0 + CPE，允许分发但需附声明 | 保留声明 |
| 项目许可证 | ✅ GPL-3.0（因链接上游 GPL 代码，强制） | 已就位 |

---

## 二、逐项检查详情

### 2.1 微软正版账号数据

检查方式：在源码树内搜索账号 JSON 结构、32 位 UUID、token 字段、真实用户名。

```
grep -rn "accessToken|refreshToken" --include=*.json --include=*.kt app/src/main
grep -rn '"[0-9a-f]{32}"' app/src/main
find . -name 'fusiongl_*'
```

结果：**未命中**。

账号数据实际存放位置在设备侧（`/sdcard/MC实例/fusiongl_accounts.json`），
属于运行时用户数据，不在代码仓库中。

⚠️ 仍需注意：**不要把手机上的 `/sdcard/MC实例/` 整个目录打进备份包**，
其中包含 `fusiongl_accounts.json`（含 refreshToken）。

### 2.2 签名密钥

`savefix.jks` 位于 `/root/workspace/FusionGL-build/`，**不在** `FGL-Shell/` 源码树内。

⚠️ 开源仓库需在 `.gitignore` 中排除 `*.jks`、`*.keystore`、`keystore.properties`。

### 2.3 硬编码凭据

```
grep -iE '(password|secret|apiKey|token)\s*[=:]\s*"[^"]{8,}"'
```

结果：**未发现**。

唯一敏感常量是 Azure client id：

```kotlin
// MicrosoftLogin.kt
private const val DEFAULT_CLIENT_ID = "c36a9fb6-..."
```

这是 **OAuth 公共客户端 id**，按 OAuth 2.0 规范本身就不是机密，设备码流不需要 client secret，
公开无害。已在代码注释中说明可覆盖。

### 2.4 Wallpaper Engine 资源（重点）

`app/src/main/assets/wpe-assets/` 约 **91 MB**，包含：

```
effects/  fonts/  materials/  models/  particles/  presets/
scenes/   scripts/ shaders/   zcompat/
```

其中 `shaders/HLSL/`、`shaders/genericimage4.vert` 等是 Wallpaper Engine 官方着色器。

上游 `linux-wallpaperengine` README 明确：

> You must own and install Wallpaper Engine via Steam.

**结论：这些资源不可随项目分发。**

处置方案见 `docs/WALLPAPER-ENGINE-ASSETS.md`。

### 2.5 渲染器 APK（待确认）

`app/src/main/assets/FusionGL-renderer.apk`（12.7 MB）是运行时注入的渲染器组件。

需确认：
- 它的源码在哪个仓库、什么许可证
- 是否包含第三方专有二进制

在确认前，**不建议随开源代码发布**。

### 2.6 运行时二进制

```
assets/jre_libs/   libawt_xawt.so、libjsound.so 等
assets/runtime/    JRE 运行时
assets/terracotta/ 联机组件（当前为空）
```

JRE 为 OpenJDK（GPL-2.0 + Classpath Exception），允许再分发，但需保留许可证文本与版权声明。
建议随发布附 `THIRD-PARTY-NOTICES.md`（已创建）。

### 2.7 许可证合规

项目链接了 GPL-3.0 的 `linux-wallpaperengine`，并包含 GPL-3.0 的 FCL 代码
（`com.tungsten.fclcore` 等）。

**因此整个项目必须以 GPL-3.0 发布**，`LICENSE` 已就位（GNU GPL v3.0 全文，674 行）。

不能改成 MIT/Apache 等更宽松协议，除非移除全部 GPL 代码。

---

## 三、必须执行的清理动作

发布前按顺序执行：

1. **排除 wpe-assets**
   ```gitignore
   app/src/main/assets/wpe-assets/
   ```

2. **排除账号与密钥**
   ```gitignore
   *.jks
   *.keystore
   keystore.properties
   local.properties
   fusiongl_accounts.json
   fusiongl_settings.json
   ```

3. **排除构建产物**
   ```gitignore
   build/
   .gradle/
   app/build/
   target/
   ```

4. **发布 APK 前重新打包**，确认 `assets/wpe-assets/` 未被打入

5. **确认渲染器 APK 来源与许可**，决定是否随包发布

---

## 四、待办

- [ ] 确认 `FusionGL-renderer.apk` 的源码位置与许可证
- [ ] 决定 APK 分发策略（打包 assets vs 首次导入）
- [ ] 发布前用 `unzip -l` 检查 APK 内是否含 `wpe-assets`
- [ ] 在 README 标注「预览版，功能未完成」
- [ ] 补齐 `.gitignore`

---

*本报告随代码一同维护；每次发布前应重新跑一遍检查。*
