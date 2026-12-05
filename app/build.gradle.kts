plugins { id("com.android.application") }
android {
    namespace = "com.fusiongl.shell"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.fusiongl.shell"
        minSdk = 26
        targetSdk = 34
        // 版本规则（用户定）：从 0.0.1 起，每版 +1；全部目标达标后为 0.1.0
        versionCode = 608
        versionName = "0.9.251"
    }
    buildTypes {
        debug { isMinifyEnabled = false }
        // release 包非 debuggable：ART 不会自动开 -Xcheck:jni。
        // debug 包会 Late-enabling -Xcheck:jni，任何 JNI 指针不规范都直接 FATAL abort。
        release {
            isMinifyEnabled = false
            isShrinkResources = false
        }
    }
    buildFeatures { prefab = true; buildConfig = true }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }

    ndkVersion = "27.3.13750724"
    defaultConfig {
        ndk { abiFilters += listOf("arm64-v8a") }
    }

    // extractNativeLibs=true（旧式打包）。
    // 默认的 false 会把 .so 留在 APK 里不解压，导致 nativeLibraryDir 是空目录，
    // 于是游戏 JVM 里的 System.loadLibrary("pojavexec")（GLFW stub 的 <clinit>）
    // 直接抛 UnsatisfiedLinkError: no pojavexec in java.library.path，
    // 连带 JreVm.register 也失败，runtimeJavaVMPtr 一直是 NULL。
    packaging {
        jniLibs {
            useLegacyPackaging = true
            // 关闭 Gradle 的二次 strip：libwengine.so 已用 llvm-strip --strip-debug 处理过，
            // 再 strip 一次会让「APK 内 so 与 jniLibs 一致」这条校验失效（曾因此装到旧 so）。
            keepDebugSymbols += "**/libwengine.so"
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/jni/CMakeLists.txt")
            version = "3.28.3"
        }
    }
}

configurations.matching { it.name.endsWith("RuntimeClasspath") }.configureEach {
    // org.jetbrains:annotations 与工程内副本重复，dex 合并报 NotNull defined multiple times。
    // 只从运行期类路径剔除，保留编译期（Kotlin 编译器需要它）。
    exclude(group = "org.jetbrains", module = "annotations")
}

dependencies {
    // 纯 Java jar（Gson 用于 GameManifest 模型反序列化，与标准启动器一致）
    implementation(fileTree(mapOf("dir" to "libs", "include" to listOf("*.jar"))))
    // bytehook（prefab 提供 native 依赖，exithook 需要）
    implementation(files("libs/bytehook-1.0.10.aar"))

    // ===== FCL 启动栈（com.tungsten.fclcore）所需依赖，版本与 FCL 上游一致 =====
    implementation("commons-io:commons-io:2.15.1")
    implementation("org.apache.commons:commons-compress:1.26.0")
    implementation("org.tukaani:xz:1.9")
    implementation("org.glavo:lz4-java:1.10.4.1")
    implementation("org.tomlj:tomlj:1.1.1")
    implementation("org.jenkins-ci:constant-pool-scanner:1.2")
    implementation("org.jsoup:jsoup:1.18.3")
    implementation("org.glavo:chardet:2.5.0")
    implementation("com.github.junrar:junrar:7.5.5")
    implementation("org.nanohttpd:nanohttpd:2.3.1")
    // SDL 启动器集成（SdlBridge）需要
    implementation("androidx.annotation:annotation-jvm:1.9.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    // Material 弹窗（登录/预检/账号）—— 走本地缓存，可离线编译
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    // material 传递依赖要求老版本，离线缓存里没有；钉到已缓存的高版本
    implementation("androidx.constraintlayout:constraintlayout:2.2.1")
    implementation("androidx.recyclerview:recyclerview:1.3.1")
    implementation("androidx.constraintlayout:constraintlayout-core:1.1.2")
    implementation("androidx.viewpager2:viewpager2:1.1.0")
}
