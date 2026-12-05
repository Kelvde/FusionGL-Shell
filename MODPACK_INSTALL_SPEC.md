# 整合包安装系统 —— 完整工作流（Internal Spec）

> 2026-11-27 写。这是给我自己看的持久备忘（我记性差），**开工前必读**。
> 用户明确：没同意不准动代码；功能先做完、UI 排版最后弄。
> 设计参考 ZL2/HMCL 的行为；**HMCL 代码可直接移植**（用户已授权，见第 8 节），ZL2 代码禁止照搬。致谢见 ACKNOWLEDGEMENTS.md。

## 0. 现状事实（查证过）
- `src/modpack.rs` 只有 3 种：CurseForge(manifest.json) / Modrinth(modrinth.index.json) / MCBBS(mcbbs.packmeta)
- `detect_kind()` 解包到 `temp_dir()/fgl_pack_<pid>`，按文件名判断，无内容判别
- `install_modpack()` 直接重复解包，3 分支，progress 只写 android_log（Kotlin 看不到）
- JNI: `nativeInstallModpack(zip|gameRoot|packName)` → `ERROR|`/`OK|path|downloaded|skipped`
- 版本 JSON 现状有缺陷：`mainClass: ""`、`jar` 缺失 → 别的启动器识别差
- 外部分享导入已加 intent-filter（Manifest），但删除路径写错（删了 modpacks 目录，应清临时缓存）
- 临时缓存目前是系统 temp_dir + pid，**没有"重试"时清理的约定**

## 1. 用户最终决策（已拍板）
- **必须自动装**：玩家手机手动装不了；中途失败必须有完整兜底措施，能重新安装
- Cleanroom 识别：**只认包内特征**（config/cleanroom.cfg、CleanroomRelauncher*.jar、fugue*.jar），这三种够了；用户没弄过 Cleanroom、识别特征不清楚，做到"扫到就装"
- **Server 类型不接**（用得少）
- 范围：4 种格式（CF/Modrinth/MCBBS/MultiMC）+ Cleanroom 附加标记
- manifest.json 歧义必须**内容判别**
- 重点：优化、兼容性、内存泄露、储存泄漏都要做好
- UI 排版先不做，功能完成后再弄

## 2. 格式判定（Rust，内容判别）
优先级（zip 内文件）：
1. `modrinth.index.json` → Modrinth
2. `mmc-pack.json` + `instance.cfg`（cfg 可能在 zip 子目录 → 算 rootEntryName 偏移）→ MultiMC
3. `mcbbs.packmeta` → MCBBS
4. `manifest.json` → **读内容判别**：
   - `manifestType == "minecraftModpack"` 且 `minecraft.modLoaders` 存在 → CurseForge
   - 带 mcbbs 特有字段（如 `oldVersion`/`launchWrapper`）→ MCBBS
   - 都不像 → 报错
5. 都不匹配 → 报错"无法识别的格式"

**Cleanroom 标记扫描**（上面任一格式命中后再扫）：
- `config/cleanroom.cfg` 或 `config/cleanroom/*.cfg`
- 文件名含 `CleanroomRelauncher` 或 `fugue` 的 `.jar`
- 命中 → 需要额外自动安装 Cleanroom，不能跳过

## 3. 工作流（完整）
### 阶段 0 入口归一（3 入口 → 1 流程）
- 外部分享 ACTION_SEND/SEND_MULTIPLE → URI
- 内部 FglFilePicker 选 zip/mrpack → 路径
- 手输路径（保留）
统一：复制到 `cacheDir/modpack_install/installer.zip`；复制前**只清这个临时目录**（这就是用户说的"清理缓存"，ZL2 清的是它自己的 temp modpack dir，不是 modpacks 目录、不是游戏缓存；我之前删 modpacks 是错的，已记录）

### 阶段 1 解包+识别（Rust）
- 解压 installer.zip 到 `cacheDir/modpack_install/unpacked/`
- 按第 2 节判格式 + Cleanroom 标记
- 输出：格式、MC 版本、加载器需求（含 Cleanroom）、mod 列表

### 阶段 2 安装加载器（前台，进度）
- Forge/NeoForge/Fabric/Quilt → 现有 modloader 模块
- **Cleanroom（命中必装，不许跳过/手动）**：
  - 从 GitHub release 查最新 `cleanroom-x.y.z-installer.jar`（当前 0.7.16-alpha）
  - 下载 installer.jar → 解析 `install_profile.json` 手动装（纯 Rust，不依赖外部 Java）
  - 若 installer 结构特殊 → 退回用自带 Java 跑 installer（jar 位置查渲染器/JRE 模块）
  - 下载失败 → 换镜像重试（如 ghproxy）→ 仍失败 → 报错并**支持重试**（阶段 0 重来）
- 生成版本 JSON（继承关系）：修 `mainClass: ""` → 省略；补 `"jar": "<父版本id>"`

### 阶段 3 下载 mod（前台，进度）
- CF：api.curse.tools 镜像；Modrinth：官方 API；MultiMC：无远程 mod（自带）
- 每个回调 `下载 mod i/N`，断点续传复用 `net::download_to`
- 失败 mod 记录，最后统一报"X 个下载失败"，可重试

### 阶段 4 生成实例（Rust）
- copy overrides / MultiMC .minecraft 内容 → `versions/<name>/`
- 生成版本 JSON（见阶段 2 修复）、description、图标
- **储存泄漏防护**：临时目录装完即删（installer.zip/unpacked/下载缓存），只保留已安装实例

### 阶段 5 完成（Kotlin）
- 关进度 Dialog → 弹「已完成安装」+「不保留源文件」勾选
- 下载页来源默认勾选删源文件；外部分享/本地导入默认不勾选
- 删的只能是源文件（路径写死校验），实例目录绝不碰
- 回主页刷新

## 4. 进度回调机制（Rust→Kotlin）
- 新增 `nativeInstallModpackPro(input, callback)`：JNI 拿 Java 对象方法 ID，`onProgress(stage, cur, total)`
- stage: CLEAR_CACHE / EXTRACT / DETECT / LOADER / DOWNLOAD / FINALIZE / DONE / ERROR
- Kotlin 前台 Dialog：进度条 + 阶段文字 + 加载器名 + mod 计数；UI 线程只更新进度，安装在后台线程
- Activity 销毁 → WeakReference 清引用，不泄漏

## 5. 失败与重试（用户强调的重点）
- 任何阶段失败 → 返回结构化错误 `ERROR|<stage>|<msg>`，Kotlin 弹"安装失败（阶段）+ 重试/取消"
- 点重试 → 清 `cacheDir/modpack_install/` 重走阶段 0（源文件还在 → 不用重新分享）
- 部分成功的实例：装了一半的 `versions/<name>` 目录 → 重试前先删它（避免残留污染），但删前校验路径在 versions 下且名字匹配
- Cleanroom 下载失败：ghproxy 等镜像重试 ≥2 次，仍失败明确报"Cleanroom 下载失败，请检查网络"，不静默跳过

## 6. 内存/储存/性能/兼容性
- 大文件下载不占 UI 线程；进度回调节流（每 100ms 最多一次），防 JNI 频繁跨线程
- 列表/进度用 WeakReference；Dialog dismiss 后清 callback
- 临时文件全部放 `cacheDir/modpack_install/`，装完/失败/重试用完即清
- 版本 JSON 按标准写（省略 mainClass 空值、补 jar），保证 HMCL/PCL 能识别
- 网络全部走现有 net.rs（ureq + 超时 + Range 续传）

## 7. 执行顺序（开工时）
0. UI 先做应付版：进度 Dialog（进度条+阶段文字+重试/取消按钮）、完成弹窗（勾选删源文件）、失败重试弹窗，能用即可，排版后精修
1. Rust：detect_kind 加内容判别 + MultiMC + Cleanroom 标记 + 进度回调 JNI + 版本 JSON 修复 + 失败重试结构
2. Kotlin：前台进度 Dialog + 三入口归一 + 完成弹窗 + 重试按钮
3. 自检两遍：cargo test / JNI 符号 / Kotlin 编译 / 签名 / 逻辑走查（每个阶段失败路径都走一遍）
4. 打包（版本号递增）

## 8. 许可与代码复用（用户已明确）
- **HMCL 代码可以直接搬**（用户 2026-11-27 明确授权；HMCL 是 GPL，与我们 GPLv3 分发兼容）
  - `org.jackhuang.hmcl.modpack.*` 下的 5 个 provider（curse/modrinth/multimc/mcbbs/server）、清单解析、安装任务逻辑可直接移植
  - 移植后适配：路径改我们的 gameRoot、进度接 JNI 回调、去掉 HMCL 的依赖（kala/gson 换成 serde_json）、Kotlin 风格按我们的来
- ZL2 代码**禁止照搬**（只参考行为）——这条仍然有效
- 红线白名单外的路径不碰
- 联网用 curl 或已装联网插件，不用 DS 的 web_search/web_fetch（key 失效）
- UI 排版：**先做一个应付版**（功能优先，先出能用的界面，不求精致）；后续再精修。不是不做。

## 9. 下载源策略调研（2026-11-27，HMCL/ZL2 源码实测）
- HMCL：`FetchTask` 多候选 URL **按顺序试**，每个候选独立 retry（默认 3 次），失败换下一个；支持 Range 断点续传；速度只 `downloadSpeed.addAndGet` 统计显示，**没有"慢了自动切换"**
- ZL2：`mapBMCLMirrorUrls` 把官方 URL 映射成 BMCLAPI 镜像，按用户设置的 MirrorPriority 排序（官方优先/镜像优先），`DownloadStats` 逐秒测速**只用于 UI 显示**，不触发切源
- 结论：**HMCL/ZL2 都没有"速度掉到几KB自动换源"**，用户想要的是比它们更激进的策略
- 我们的下载源现状：net.rs `SOURCE: AtomicU8` 0=BMCLAPI 1=Mojang 2=Mojang备用 3=BMCLAPI备用，`set_source` 全局切换，下载失败不自动换源、无速度检测
- 用户要求：源要随时可切换、不能只指定一个、某个源慢（几KB/s）要自动换、全慢要重连重试

## 10. 下载源优化方案（待用户同意，未实现）
（见对话中的方案说明，同意后写回此处并开工）

## 11. 网络卡顿处理调研补充（2026-11-27）
- HMCL `FetchTask`：失败后 `Thread.sleep(200)` 短暂等待 → **同一个 URL 重试**（配合 Range 续传），retry+1 次；不在慢时换源。readTimeout 由 NetworkUtils.TIMEOUT 控制
- ZL2 `Fetcher.kt`：while 循环 retry，`delay(RETRY_BACKOFF_MILLIS)` 退避重试；**续传失效/416 时 retryLimit++ 且从头重来（不消耗重试次数）**；400..499 直接放弃（不重试）；成功=AttemptResult.DONE 返回。并记录 CandidateState.resume 续传偏移
- 关键共识：**卡住 = 短暂等待 + 同一个源退避重试 + 断点续传**，不是换源从头下
- 用户真实诉求：网络卡（几KB/s）时像其它启动器——暂停/退避等待（用户可能切网/充电）→ 从 `.part` 断点续传 → 不从头下；全失败才重连一轮

## 12. 网络卡顿恢复方案（待用户同意，未实现）
见对话方案。核心：stall 检测 + 退避等待 + 同 URL Range 续传 + 用户可暂停/恢复，绝不因慢就从头下。

## 13. 下载卡顿恢复 —— 最终工作流（用户已同意开工，2026-11-27）
数值照搬 HMCL/ZL2：**DEFAULT_RETRY=5，失败 sleep 200ms，同 URL + Range 续传，不换源、不从头下**。无暂停/继续按钮。

### 改动点（src/net.rs）
现有 `download_to(url, dest)`：单次下载，失败直接 Err，已有 .part + Range 基础。
新增 `download_to_resilient(url, dest)`：
```
for attempt in 0..=5 {                       // DEFAULT_RETRY=5 → 共 6 次尝试
    let existing = metadata(dest.part).len();
    match download_attempt(url, dest, existing) {  // 带 Range，从 existing 续
        Ok => return Ok,                      // 成功直接返回，.part 已 rename 成 dest
        Err(e) => {
            if e is 4xx (客户端错误) => return Err  // 不重试（ZL2：400..499 放弃）
            if attempt < 5 {
                sleep(200ms);                 // HMCL/ZL2 退避
                continue;                     // 同一 URL 重试，重开连接（网络可能已恢复）
            }
        }
    }
}
Err
```
关键点：
- 每次 attempt **重新建立连接**（DROP 旧连接）→ 相当于"断网重连"，用户切网后自动接上
- `.part` 全程保留，Range 从断点接 → **不从头下**
- 新连接若不支持 Range（返回 200 而非 206）→ 从头写（仅此情况重下，和现有 download_to 一致）
- 4xx（如 404）直接失败不重试，避免浪费 6 次
- read timeout 用现有 120s；connect timeout 15s（ureq agent 已有）
- 特殊：416（Range 不满足，文件已下完）→ 校验 .part 完整则 rename 成功

### 调用点
- `download_to` 保留（给不需要重试的场景）
- 所有 mod 下载 / forge installer / cleanroom installer / 游戏文件下载 → 改调 `download_to_resilient`
- 进度回调（modpack 的 write_progress）在每次 attempt 继续写，UI 显示"重试 N/5"文本

### 不做的
- 不换下载源（单一源，失败只重试同源）
- 不做暂停/继续按钮
- 不做启动预热探测（用户这轮只要卡顿恢复）

### 自检
- cargo test（含新增 resilient 单测：模拟失败重试/4xx 不重试）
- 交叉编译 + JNI 符号 + Kotlin 编译 + 签名
- 逻辑走查：.part 保留、Range 续传、重连、4xx 短路、重试次数

## 14. 待办：版本复用（用户明确要求，2026-11-27，还没做！）
用户说：ZL2 下载过一次 1.20.1 后，再装其它版本/整合包时，已经下过的公共文件（libraries/assets/客户端 jar）**不用重下**，进度条只显示没下过的几十 MB。我们要实现同样的复用。

调研结论（ZL2 源码）：
- `GameLibDownloader.scheduleDownload`：按 targetFile 绝对路径去重（同一批内）
- `BaseMinecraftDownloader.loadLibraryDownloads`：遍历版本 JSON 的 libraries，targetFile = libraries/<group path>/<artifact>/<version>/<file>
- **复用靠两点**：① 目标文件路径对所有版本是同一份（公共 libraries 目录，不按版本分目录）→ 文件已存在就跳过；② 下载引擎 `verifyIntegrity=true` + sha1 校验 → 已存在且 hash 匹配则跳过，不匹配则重下
- assets 同理：assets/objects/<hash前2>/<hash>，hash 命名天然去重，所有版本共享
- 客户端 jar：versions/<id>/<id>.jar 按版本独立（不共享），但同版本重复安装会检测存在跳过

我们的现状（要改）：
- `version.rs` 下载 library 应该按 GAV 路径落到公共 `libraries/`（需确认现有是否如此）
- assets 已按 hash 路径（version.rs:184），天然复用 ✓
- `download_verified(url, dest, sha)` 已实现"存在+sha1匹配则跳过"，但**没人调用**！需要用它替换裸 download_to
- 关键：**必须拿到每个文件的 sha1**（版本 JSON 的 libraries[].downloads.artifact.sha1、assetIndex.objects[].hash 就是 sha1），传给 download_verified

实施（下次开工）：
1. version.rs 安装流程：libraries 用 `download_verified(url, dest, Some(sha1))` 替代裸 download_to
2. assets 用 hash 作为 sha1 传入 download_verified
3. 确认 libraries 目标路径是公共路径（不含版本名），保证跨版本共享
4. 已有文件 sha1 匹配 → 直接跳过（进度条不计入下载量）
5. 复用后 UI 显示"复用 N 个已下载文件 + 新下 M 个"

⚠️ 这件事用户特意提醒过"别忘记"，做完完整性修复后必须接着做。

## 15. 【重要纠错】ZL2 真实安装顺序（2026-11-27 源码实测，之前按用户口述做的是错的）
用户口述的"先原版→加载器→mods"是错的。ZL2 `ModPackInstaller.getTaskPhase()` 真实顺序：
1. `Download.ModPack.ClearTemp` — 清临时缓存
2. `Download.ModPack.Installer` — 下载整合包安装包（在线源时）+ icon
3. `Parse.ModPack` — **解析并解压整合包**（得到 ModPackInfo：name/summary/ram/files/loaders/gameVersion）
4. `Download.ModPack.WaitUserForVersionName` — **等用户输入版本名**（命名在解析之后！）
5. `Download.ModPack.Mods` — **先下载所有 mod 文件到临时目录**
6. `ModPack.Retrieve.Loader` — 分析匹配加载器，构造 GameDownloadInfo，然后 **GameInstaller 一次性装游戏**（原版+加载器+游戏文件）
7. `Download.ModPack.FinalMove` — 最后把临时目录的 mods/文件迁移到实例

关键差异（我们要改）：
- ❌ 我们当前：先装原版→装 Forge→下 mods→生成
- ✅ ZL2：清缓存→解析→**命名→下 mods→装游戏(原版+加载器一体)→迁移**
- mods 是下载到临时目录，游戏装完后才迁移（不是直接下到实例）
- 命名对话框在解析之后（我们已经改成安装前弹，位置接近，可保留）

用户反馈：① 安装很久没完成 ② 进度要像 ZL2 那样每项清楚 ③ "多做几个页面"（待澄清：可能是分阶段页面/卡片）
⚠️ 用户明确说"我说的顺序是错的，按 ZL2 的来" → 下次开工按上面 1-7 重排。

## 16. 待澄清：用户说的"多做几个页面"
可能含义：安装进度分成多个独立页面/步骤卡片（像 ZL2 的分阶段 dialog），而不是一个进度列表。开工前先问清楚。

## 17. 【确认稿】整合包安装重构工作流（用户已确认，2026-11-27 晚）
用户确认：① 按 ZL2 真实顺序重做（见第15节）② UI 改成"安装进度分成多步页面"（一次只看一个阶段）③ 不同格式安装流程不一样 ④ **Cleanroom 必须做自动安装**——用户有手机端自动安装需求

### 安装流程（按 ZL2 真实顺序，分格式）
统一 7 步页面，每步一个独立页面/卡片（切换显示）：
- 步骤1「清理缓存」：清 `cacheDir/modpack_install/`，显示✓
- 步骤2「导入解包」：复制整合包到临时目录 + 解压 + 识别格式
- 步骤3「解析整合包」：按格式解析出 ModPackInfo（MC版本/加载器/mods列表）
  - CurseForge: manifest.json → minecraft.version + modLoaders + files
  - Modrinth: modrinth.index.json → gameVersion + dependencies + files
  - MCBBS: mcbbs.packmeta → specs + files
  - MultiMC: mmc-pack.json + instance.cfg → components + .minecraft 内容
  - **Cleanroom 标记**: 识别到必须自动安装（纯 Rust 解析 installer.jar，见第13节方案），失败要能重试，绝不让用户手动装
- 步骤4「输入实例名」：弹命名框（解析后）
- 步骤5「下载模组文件」：所有 mod 下载到**临时目录** `cacheDir/modpack_install/mods/`
  - 每格式下载源不同：CF用CDN直链+MCIM；Modrinth用官方API；MCBBS用fileApi；MultiMC本身自带无需下载
  - 显示 i/N 进度 + 速度
- 步骤6「安装游戏」：GameInstaller 一次性装 原版+加载器+游戏文件
  - 原版：JSON+客户端jar+assets+libraries（按sha1复用）
  - 加载器：按 ModPackInfo 的 loaders 装 Forge/NeoForge/Fabric/Quilt
  - 老 Forge 用带 branch 的版本号 + BMCLAPI
  - **Cleanroom（1.12.2 且标记命中）**：下载 installer.jar（GitHub+镜像重试）→ 解包 install_profile.json/version.json/内嵌库 → 纯 Rust 写版本JSON+库，全程自动，失败可重试
- 步骤7「迁移完成」：临时目录的 mods/资源 → 实例目录，生成版本JSON，完成弹窗

### UI：多步页面（不是单弹窗列表）
- 一个全屏安装界面，顶部显示 7 步的步骤指示器（当前步高亮）
- 每步一个独立页面内容区：
  - 步骤1/2/3：阶段图标 + 文字 + 进度条
  - 步骤4：命名输入框
  - 步骤5：滚动的 mod 下载列表（每个 mod 一行，状态/进度）
  - 步骤6：游戏安装子进度（原版/加载器/游戏文件）
  - 步骤7：完成 + 勾选删源文件
- 步骤完成后自动切到下一步；失败停在当前步，显示重试/取消

### 失败重试
- 每步失败 → 当前页显示错误 + 重试按钮（重试当前步，不从头）
- 临时目录全程保留，断点续传

### 自检
- 每格式至少逻辑走查一遍（CF/MR/MCBBS/MMC）
- Rust测试 + JNI符号 + Kotlin编译 + 签名
- 真机：GTNH(CF) 全流程 + 一个 MR 包 + 一个 MMC 包

⚠️ 工作量较大，分步实施：先改 Rust 流程顺序（mods下到临时目录+最后迁移），再做多步页面UI。
