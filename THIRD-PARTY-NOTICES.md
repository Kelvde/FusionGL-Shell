# 第三方组件致谢 / Third-Party Notices

FusionGL Shell 基于大量优秀的开源项目构建。本文件列出所有第三方组件、其许可证与版权归属，感谢每一位作者的贡献。

> 本项目整体以 **GNU GPL v3.0** 发布（见 `LICENSE`）。
> 其中部分组件使用其他兼容许可证，下列各条已注明。

---

## 一、核心引擎上游（GPL-3.0）

### linux-wallpaperengine
- **用途**：Wallpaper Engine 场景渲染引擎的 Linux 原生实现，本项目的 Wallpaper Engine 移植基础
- **作者**：Almamu 及贡献者
- **仓库**：https://github.com/Almamu/linux-wallpaperengine
- **许可证**：GNU GPL v3.0
- **说明**：本项目在其基础上增加了 Android 平台适配（EGL/GLES3 驱动、触摸输入、JNI 层）、
  ETC1/ETC2 纹理支持、骨骼动画（Puppet）解析与蒙皮实现等。

### Fold Craft Launcher (FCL)
- **用途**：Minecraft 启动核心（`com.tungsten.fclcore` 包），包括账号体系、版本解析、资源下载、Launch 参数构建
- **作者**：huangyuhui 及贡献者
- **仓库**：https://github.com/FCL-Team/FoldCraftLauncher
- **许可证**：GNU GPL v3.0

### PojavLauncher
- **用途**：Android 上运行 Minecraft Java 版的运行时方案（JRE 集成、GL 桥接思路）
- **作者**：PojavLauncherTeam 及贡献者
- **仓库**：https://github.com/PojavLauncherTeam/PojavLauncher
- **许可证**：GNU GPL v3.0

---

## 二、C++ 第三方库

| 组件 | 用途 | 许可证 | 版权 |
|---|---|---|---|
| **glm** | OpenGL 数学库（向量/矩阵） | MIT | G-Truc Creation |
| **glslang** | GLSL/HLSL → SPIR-V 编译 | Apache-2.0 / BSD-3-Clause / MIT | The Khronos Group |
| **SPIRV-Cross** | SPIR-V → GLSL ES 转译 | Apache-2.0 | The Khronos Group |
| **nlohmann/json** | JSON 解析（场景/材质/配置） | MIT | Niels Lohmann |
| **FreeType** | 字体渲染（文字图层） | FTL / GPLv2（二选一） | The FreeType Project |
| **stb** | 图像解码（stb_image 等） | Public Domain / MIT | Sean Barrett |
| **kissfft** | 快速傅里叶变换（音频频谱） | BSD-3-Clause | Mark Borgerding |
| **LZ4** | 数据解压 | BSD-2-Clause | Yann Collet |
| **QuickJS** | JavaScript 脚本引擎（壁纸脚本） | MIT | Fabrice Bellard |
| **argparse** | 命令行参数解析 | MIT | Pranav Srinivas Kumar |
| **MimeTypes** | MIME 类型映射 | MIT | 见库内 LICENSE |
| **Catch2** | C++ 单元测试框架 | BSL-1.0 | Catch2 Authors |

---

## 三、Rust 依赖

| Crate | 用途 | 许可证 |
|---|---|---|
| **jni** | JNI 绑定 | MIT / Apache-2.0 |
| **serde** | 序列化框架 | MIT / Apache-2.0 |
| **serde_json** | JSON 序列化 | MIT / Apache-2.0 |
| **ureq** | HTTP 客户端（微软登录、下载） | MIT / Apache-2.0 |
| **flate2** | gzip/deflate 解压 | MIT / Apache-2.0 |

---

## 四、Android / Kotlin 依赖

| 组件 | 用途 | 许可证 |
|---|---|---|
| **AndroidX**（appcompat / annotation / constraintlayout / recyclerview / viewpager2） | 基础 UI 与兼容层 | Apache-2.0 |
| **Material Components** | Material 控件与对话框样式 | Apache-2.0 |
| **Kotlin Coroutines** | 异步任务 | Apache-2.0 |
| **Apache Commons IO** | 文件操作工具 | Apache-2.0 |
| **Apache Commons Compress** | 压缩包解析（zip/tar） | Apache-2.0 |
| **XZ for Java** | xz 解压 | Public Domain |
| **lz4-java** | LZ4 解压 | Apache-2.0 |
| **tomlj** | TOML 解析（mod 元数据） | Apache-2.0 |
| **constant-pool-scanner** | Java class 常量池扫描 | MIT |
| **jsoup** | HTML 解析（资源站抓取） | MIT |
| **chardet** | 字符集检测 | Apache-2.0 / MPL-1.1 |
| **junrar** | RAR 解压 | UnRAR License |
| **NanoHTTPD** | 内嵌 HTTP 服务（联机/资源代理） | BSD-3-Clause |
| **ByteHook** | Native hook（渲染器注入） | Apache-2.0 |
| **Gson** | JSON 解析 | Apache-2.0 |

---

## 五、图形与着色器

| 组件 | 用途 | 许可证 |
|---|---|---|
| **VirglRenderer / Zink / Freedreno** | 可选软件渲染与 Mesa GL 实现 | MIT |
| **OpenJDK / JRE 运行时** | Minecraft Java 版运行环境 | GPL-2.0 + Classpath Exception |

---

## 六、字体与图标

| 组件 | 用途 | 许可证 |
|---|---|---|
| **思源黑体 / Noto Sans** | UI 中文字体 | SIL Open Font License 1.1 |

---

## 七、特别说明：Wallpaper Engine 资源文件

本项目中 **不包含** 任何来自 Wallpaper Engine 官方的资源文件（`shaders/`、`materials/`、`effects/` 等）。

Wallpaper Engine 的着色器与材质资源版权归 **Reallusion / Wallpaper Engine 作者** 所有，
仅在用户 **合法拥有并安装了 Steam 版 Wallpaper Engine** 的前提下，从自己的安装目录
导入使用。详见 `docs/WALLPAPER-ENGINE-ASSETS.md`。

---

## 八、致谢

感谢以上所有开源项目的作者与贡献者。没有这些工作，本项目不可能存在。

同时感谢：
- 所有提交 issue、反馈问题、帮助测试的用户
- Minecraft 社区与启动器开发者们

---

*本文件由项目维护者维护。若发现遗漏或归属有误，欢迎提 issue 指正。*
