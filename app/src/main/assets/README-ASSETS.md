# 此目录下缺失的资源

为保证合规，开源仓库**不包含**以下内容，需自行准备：

| 目录/文件 | 大小 | 说明 | 获取方式 |
|---|---|---|---|
| `wpe-assets/` | ~91 MB | Wallpaper Engine 官方着色器与材质 | 从你购买的正版 Wallpaper Engine 安装目录 `assets/` 复制 |
| `runtime/` | ~575 MB | JRE 运行时（OpenJDK） | 从 OpenJDK for Android 构建或第三方 JRE 包获取 |
| `FusionGL-renderer.apk` | ~13 MB | 渲染器组件 | 见项目文档 |

缺失这些文件时，启动器仍能构建，但：
- 没有 `wpe-assets` → 场景壁纸无法渲染（会回退到简化渲染器或黑屏）
- 没有 `runtime` → 无法启动 Minecraft

详见 `docs/WALLPAPER-ENGINE-ASSETS.md`。
