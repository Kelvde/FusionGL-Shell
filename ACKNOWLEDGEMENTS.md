# 致谢 (Acknowledgements)

FusionGL Shell 是由 FGL 项目作者独立开发的 Android Minecraft Java 版启动器。
JVM 启动、兼容层、渲染与壁纸解析部分使用了下列开源工作，按各自许可证保留致谢。

## 启动栈

| 项目 | 许可证 | 链接 |
|---|---|---|
| PojavLauncher | GPLv3 | https://github.com/PojavLauncherTeam/PojavLauncher |
| Fold Craft Launcher (FCL) | GPLv3 | https://github.com/FCL-Team/FoldCraftLauncher |
| Hello Minecraft! Launcher (HMCL) | GPLv3 | https://github.com/HMCL-dev/HMCL |
| Zalith Launcher 2（行为对齐参考，未复制代码） | GPLv3 | https://github.com/ZalithLauncher/ZalithLauncher2 |
| Amethyst-Android（SDL 集成参考） | GPLv3 | https://github.com/AngelAuraMC/Amethyst-Android |
| SDL (Simple DirectMedia Layer) | zlib | https://github.com/libsdl-org/SDL |

## Java 运行时

| 项目 | 许可证 | 链接 |
|---|---|---|
| OpenJDK 8u (8u512-b09) | GPLv2+CE | https://github.com/openjdk/jdk8u |
| HomuHomu833/jdk-custom（Android aarch64 补丁集） | GPLv2 | https://github.com/HomuHomu833/jdk-custom |
| Caciocavallo（Android AWT 替代） | GPLv2 | https://github.com/openjdk/caciocavallo |
| authlib-injector（外置登录） | AGPLv3 | https://github.com/yushijinhun/authlib-injector |

## 图形

| 项目 | 许可证 | 链接 |
|---|---|---|
| LWJGL 3 | BSD-3 | https://github.com/LWJGL/lwjgl3 |
| LWJGLX（LWJGL2 → 3 兼容层） | BSD-3 | https://github.com/LWJGLX/LWJGLX |
| lwjgl3ify（GTNH 现代 LWJGL） | LGPL-2.1 | https://github.com/GTNewHorizons/lwjgl3ify |
| MobileGL | LGPL-2.1 | https://github.com/MobileGL-Dev/MobileGL |
| gl4es（NG-GL4ES 上游） | MIT | https://github.com/ptitSeb/gl4es |

## 动态壁纸（.mpkg）

| 项目 | 许可证 | 链接 |
|---|---|---|
| linux-wallpaperengine（tex 格式与场景结构参考） | GPLv3 | https://github.com/Almamu/linux-wallpaperengine |
| mpkg-convert（ETC2_EAC 格式判定参考） | MIT | https://github.com/piaomiaozhishang/mpkg-convert |
| RePKG（.tex 格式枚举参考） | MIT | https://github.com/notscuffed/repkg |
| mpkg_unpack_rs（mpkg 容器结构参考） | MIT | https://github.com/attcai-cn/mpkg_unpack_rs |

## Rust 核心

| 库 | 许可证 | 链接 |
|---|---|---|
| jni-rs | MIT/Apache-2.0 | https://github.com/jni-rs/jni-rs |
| serde / serde_json | MIT/Apache-2.0 | https://github.com/serde-rs/serde |
| ureq | MIT/Apache-2.0 | https://github.com/algesten/ureq |
| rustls | Apache-2.0/ISC | https://github.com/rustls/rustls |

## 其他

| 项目 | 许可证 | 链接 |
|---|---|---|
| ByteHook | MIT | https://github.com/bytedance/bytehook |
| Terracotta（联机，含 libterracotta.so） | GPLv3 | https://github.com/burningtnt/Terracotta |
| Material Components for Android | Apache-2.0 | https://github.com/material-components/material-components-android |
| Gson | Apache-2.0 | https://github.com/google/gson |
| Apache Commons (io / compress) | Apache-2.0 | https://commons.apache.org |
| lz4-java | Apache-2.0 | https://github.com/lz4/lz4-java |
| NanoHTTPD | BSD-3 | https://github.com/NanoHttpd/nanohttpd |
| jsoup | MIT | https://github.com/jhy/jsoup |
| BMCLAPI（下载镜像） | 服务 | https://bmclapi2.bangbang93.com |

本项目源码以 **GNU General Public License v3** 发布；上述组件的版权声明与许可证文本随源码保留。
