# 壁纸预加载架构（WpPreloader）

> 2026-11-27 记录。目的：解决"场景壁纸必须退出再进才显示"，并为未来铺路。

## 根因（查清了，不是猜）

场景壁纸首次进入慢/黑屏/必须退出重进，根因是**线程时序错乱**：

旧流程：
1. `WpView.init` 后台线程解包 → `renderer.load()`
2. `load()` 里直接调 `uploadAll()`（GL 调用）——但这是在**后台线程**，GL 调用无效/错乱
3. 靠 `onDrawFrame` 的 `if (glIds.isEmpty() && texes.isNotEmpty()) uploadAll()` 兜底，但 `texes` 是后台线程写的，与 GL 线程的 onDrawFrame 存在竞态：
   - onDrawFrame 先跑 → texes 空 → 不上传
   - load 完成后若没有新的 requestRender → 永远不上传 → 黑屏
4. 退出重进时缓存已存在、load 瞬间完成，时序碰巧对了 → 显示正常

## 修复架构：磁盘层 / GPU 层解耦

**核心原则：磁盘层可在任意线程，GPU 层必须在 GL 线程。**

### 磁盘层（`WpPreloader`）
- 后台解包 mpkg → manifest.json + 贴图 bin
- 校验缓存版本 `v`（必须 == WpView.CACHE_VERSION）和时间戳
- 同一路径多次调用只解包一次，回调全部收到
- 接入点：
  - 应用启动 `preload()` 里 `WpPreloader.warmCurrent()`
  - 选壁纸后先 `preload(path) { recreate() }`，解包完成再重建

### GPU 层（`WpRenderer`）
- `onSurfaceCreated`（GL 线程）：编译 shader
- `load()` 现在由 `queueEvent {}` 放到 **GL 线程**执行
- `onDrawFrame` 兜底上传：`prog != 0 && glIds.isEmpty() && texes.isNotEmpty() → uploadAll()`
- 因为 load 和 onDrawFrame 都在 GL 线程，竞态消除

### WpView
- init：后台解包（磁盘层）→ `queueEvent { renderer.load(); loaded=true; requestRender() }`（GPU 层）

## 为什么对未来重要

1. **预热接口已就绪**：`WpPreloader.preload(ctx, path, callback)` 可在任何时机提前解包（启动、设置页、空闲）
2. **缓存校验统一**：版本 + 时间戳，解包逻辑升级只需递增 `CACHE_VERSION`（Rust wp::CACHE_VERSION 与 Kotlin WpView.CACHE_VERSION 必须一致）
3. **两层解耦**：未来做"壁纸切换动画""多壁纸缓存池"时，磁盘层可批量预热，GPU 层按需上传，不会互相阻塞

## 相关文件
- `app/src/main/java/com/fusiongl/shell/WpPreloader.kt` — 磁盘层预加载器
- `app/src/main/java/com/fusiongl/shell/WpView.kt` — 视图（线程时序）
- `app/src/main/java/com/fusiongl/shell/WpRenderer.kt` — GPU 层
- `LauncherActivity.kt` — preload() 与选壁纸流程
