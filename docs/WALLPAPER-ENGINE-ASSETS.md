# Wallpaper Engine 资源文件说明

## 结论（先看这里）

**Wallpaper Engine 的着色器与材质资源不能随本项目一起分发。**

如果公开发布 APK 或源码，必须排除以下目录：

```
app/src/main/assets/wpe-assets/
```

它包含 `shaders/`、`materials/`、`effects/`、`scenes/`、`gifs/`、`particleeditor/`、
`modeleditor/` 等文件，版权归 **Reallusion / Wallpaper Engine 作者** 所有。

---

## 为什么

1. 这些文件是 Wallpaper Engine 客户端安装目录的一部分（`steamapps/common/wallpaper_engine/assets`），
   不是开源资源。
2. 上游 `linux-wallpaperengine` 在其 README 中明确要求：

   > You **must own and install Wallpaper Engine** via Steam. This provides the required assets.

   即 **使用者必须自己拥有正版**，程序本身不附带这些资源。
3. 本项目的 GPL-3.0 许可仅覆盖 **我们自己编写的代码**，不能也不应该覆盖第三方的专有资源。

---

## 合法使用方式

### 个人使用
自己拥有 Steam 版 Wallpaper Engine，从自己的安装目录复制 assets 到自己设备的缓存目录，
自用没有问题。

### 分发（发布 APK / 源码）
**不能**把 `wpe-assets` 打进发布物。正确做法：

1. **源码仓库**：`.gitignore` 排除 `app/src/main/assets/wpe-assets/`
2. **APK 发布**：不打包该目录；首次启动时引导用户从自己的 Wallpaper Engine 目录导入
3. **文档**：说明「使用场景壁纸需要你拥有正版 Wallpaper Engine 并提供 assets」

---

## 当前状态（预览版）

当前预览版为了方便测试，把 assets 打包进了 APK 内部（`assets/wpe-assets/`，约 91 MB）。

**正式开源发布前必须处理掉**，方案二选一：

### 方案 A：首次运行导入（推荐）
- APK 不含 assets
- 首次选择场景壁纸时，提示用户选择 Wallpaper Engine 的 `assets` 目录
- 复制到应用私有目录后缓存复用

### 方案 B：仅源码发布
- 只发布源码与构建说明
- 明确写「自备 Wallpaper Engine assets」
- 用户自行构建

---

## 与微软账号数据的关系

账号数据与 Wallpaper Engine 资源是两件不同的事，两者都**不能**进公开仓库：

| 数据 | 位置 | 是否可公开 |
|---|---|---|
| 微软账号 accessToken / refreshToken | `/sdcard/MC实例/fusiongl_accounts.json` | ❌ 绝对不可 |
| 玩家 UUID / 用户名 | 同上 | ❌ 不可（个人信息） |
| Wallpaper Engine 着色器/材质 | `app/src/main/assets/wpe-assets/` | ❌ 不可（第三方版权） |
| 签名密钥 `.jks` | 构建机本地 | ❌ 绝对不可 |
| Azure client id（公共客户端） | 代码内常量 | ✅ 可以（非机密） |

---

*本文件随开源检查一并维护。*
