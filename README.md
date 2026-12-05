# FusionGL Shell

> ⚠️ **当前为预览版（Preview）**
> 功能尚未完成，目前只支持最基础的游玩。接口、配置格式与行为都可能变化，不建议作为日常主用启动器。

一个 Android 上的 Minecraft: Java 版启动器，带完整的 Wallpaper Engine 场景壁纸渲染。

---

## 特性

### 已可用
- Minecraft Java 版启动（离线账号 / 微软正版 / authlib-injector 外置账号）
- 实例管理、Mod / 资源包 / 整合包导入
- **Wallpaper Engine 场景壁纸完整渲染**：effect pass 管线、2.5D 视差、粒子
- **Puppet 骨骼动画**：解析 `.mdl` 的骨骼树、关键帧，逐顶点蒙皮
- 自定义虚拟按键布局，支持多指并行、控件分层、游戏内外不同显隐

### 未完成 / 实验性
- 联机功能（Terracotta）未实装
- 音频频谱可视化（Android 无桌面音频采集）
- 部分 Wallpaper Engine 高级效果（如带物理约束的骨骼次级运动）仅在特定资源生效
- 大量 UI 细节仍在打磨

---

## 截图

（待补充）

---

## 构建

### 环境要求
- Android SDK（compileSdk 34+）
- NDK 27.3.13750724（或兼容版本）
- Rust（`aarch64-linux-android` target）
- JDK 17+

### 步骤

```bash
# 1. Rust 核心
cd FGL-RustProto
cargo build --release --target aarch64-linux-android

# 2. C++ 壁纸引擎
cmake -DCMAKE_TOOLCHAIN_FILE=$NDK/build/cmake/android.toolchain.cmake \
      -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-26 \
      -DCMAKE_BUILD_TYPE=Release \
      app/src/main/cpp/wallpaper-engine/android-port
cmake --build .

# 3. APK
./gradlew assembleDebug
```

---

## 关于 Wallpaper Engine 资源

场景壁纸渲染需要 Wallpaper Engine 的官方资源（着色器、材质）。

**本项目不包含这些资源**，你必须自己拥有并安装 Steam 版 Wallpaper Engine，
从其安装目录的 `assets` 文件夹导入。

详见 [`docs/WALLPAPER-ENGINE-ASSETS.md`](docs/WALLPAPER-ENGINE-ASSETS.md)。

---

## 许可证

本项目以 **GNU GPL v3.0** 发布，见 [`LICENSE`](LICENSE)。

原因是本项目链接并修改了以下 GPL-3.0 项目：

- [linux-wallpaperengine](https://github.com/Almamu/linux-wallpaperengine) — 壁纸引擎基础
- [Fold Craft Launcher](https://github.com/FCL-Team/FoldCraftLauncher) — Minecraft 启动核心
- [PojavLauncher](https://github.com/PojavLauncherTeam/PojavLauncher) — Android 运行时方案

完整的第三方组件与许可清单见 [`THIRD-PARTY-NOTICES.md`](THIRD-PARTY-NOTICES.md)。

---

## 免责声明

- 本项目与 Mojang、Microsoft、Reallusion / Wallpaper Engine 官方均无关联
- 使用本项目需要自行拥有合法的 Minecraft 与 Wallpaper Engine 授权
- 请勿将本项目用于任何侵犯他人版权的用途

---

## 致谢

见 [`THIRD-PARTY-NOTICES.md`](THIRD-PARTY-NOTICES.md)。感谢所有开源项目的作者。
