# 红线（FusionGL Shell 项目专用）

> 用户 2026-11-23 明确授权 adb 类权限，同时要求设立本红线：
> **只准碰本项目，项目以外的东西一律不准碰。**
> 每一轮开工前先读本文件。与本文件冲突的操作 = 不做，先问。

---

## 一、任务范围（本项目的唯一目标）

让 `com.fusiongl.shell` 成功启动以下两个实例，**看到加载动画即算成功**：

1. `/sdcard/MC实例/versions/GTNH 2.9.0`
2. `/sdcard/MC实例/versions/GregTech Leisure`

与这个目标无关的任何操作，都不做。

---

## 二、白名单：允许读写的路径

| 路径 | 权限 |
|---|---|
| `/root/workspace/FGL-Shell/` | 读写（工程源码） |
| `/root/workspace/FGL-RustProto/` | 读写（Rust 核心） |
| `/root/workspace/FusionGL-build/` | 读写（签名、构建脚本） |
| `/root/workspace/FCL-source/` | **只读**（参考实现） |
| `/root/workspace/FGL-source/` | **只读**（参考实现） |
| `/sdcard/Download/FusionGL-Launcher/` | 读写（APK 与日志输出） |
| `/sdcard/Download/FusionGL-Source-Export/` | 只读 |
| `/sdcard/MC实例/versions/GTNH 2.9.0/` | **只读**：读配置、读日志；不写、不改、不删 |
| `/sdcard/MC实例/versions/GregTech Leisure/` | **只读**：同上 |
| `com.fusiongl.shell`（仅此一个应用） | 安装 / 启动 / 强停 / 读日志 |

## 三、黑名单：绝对不碰

1. **其他任何应用**：不安装、不卸载、不清数据（`pm uninstall`、`pm clear` 一律禁用）
2. **系统设置**：不用 `settings put`、不用 `cmd` 开头的系统服务命令、不改开发者选项、不改省电/网络配置
3. **`/sdcard` 下项目目录以外的一切**：相册（DCIM）、文档、微信/QQ、其他下载文件、其他游戏
4. **`/sdcard/MC实例/` 下其他实例目录**（只认上面两个）
5. **隐私数据**：账号、密码、验证码、剪贴板、通讯录、短信、通话记录
6. **`rm -rf` / `mv` 覆盖**：除非目标明确位于白名单内，且我事先说明了改哪个文件

## 四、操作纪律

1. **破坏性操作前先备份**，并在回复里说一句「改哪个文件、为什么」
2. `find` / `rm` / `mv` 只在白名单路径下执行；路径变量必须用 `${VAR:?}` 保护
3. 不因为「顺手」「顺便优化」去动无关的配置、不装额外软件、不改壁纸/主题
4. `adb install -r` 只装 `com.fusiongl.shell` 一个包，**永远带 `-r`**（保留用户数据）
5. 不用 `adb shell` 去做任何超出本文件第二条白名单的事
6. 不用 `mcp__phone__android_shell` 绕开本红线；需要 adb 时用 proot 里的 `adb`（无逐条弹窗）
7. 屏幕点按只用于「启动游戏」这条链路；不点支付、不点登录、不点删除

## 五、装机通道

- 首选：proot 里的 `adb`（无线调试配对后 `adb connect 127.0.0.1:<port>`）
- 掉线自动重连，不打断循环
- **不用** `mcp__phone__android_shell`（每条命令都要用户点确认，且属于绕过式通道）

---

## 六、当前技术结论（供每轮自查，勿重复踩坑）

- `libjli.so` **有** `DT_SONAME`，交接提示词里「补 SONAME」那条是错的，别再试
- `libjli.so` 的 `SetExecName` 补丁把 JRE home 兜底到 `/data/data/<包名>/storage/jvm`
  → 需要创建 `<dataDir>/storage/jvm → JRE 根` 软链（一层，不嵌套）
- `jre_launcher.c` 用裸名 `dlopen("libjli.so")`，必须改成从 `argv[0]` 反推绝对路径
- JRE 选择应读 `ZalithLauncher/version.config` 的 `javaRuntime`（两实例均为 `Internal-21`），
  不能只按 version json 的 `javaVersion` 推
- GTNH 走 RFB：需要 `-Djava.system.class.loader=com.gtnewhorizons.retrofuturabootstrap.RfbSystemClassLoader`、
  `--enable-native-access ALL-UNNAMED`、`lwjgl3ify-3.0.42-forgePatches.jar` 进 classpath、LWJGL 3.4.1
