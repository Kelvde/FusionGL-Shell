/*
 * Copyright (c) 2013, Oracle and/or its affiliates. All rights reserved.
 * DO NOT ALTER OR REMOVE COPYRIGHT NOTICES OR THIS FILE HEADER.
 *
 * This code is free software; you can redistribute it and/or modify it
 * under the terms of the GNU General Public License version 2 only, as
 * published by the Free Software Foundation.  Oracle designates this
 * particular file as subject to the "Classpath" exception as provided
 * by Oracle in the LICENSE file that accompanied this code.
 *
 * This code is distributed in the hope that it will be useful, but WITHOUT
 * ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or
 * FITNESS FOR A PARTICULAR PURPOSE.  See the GNU General Public License
 * version 2 for more details (a copy is included in the LICENSE file that
 * accompanied this code).
 *
 * You should have received a copy of the GNU General Public License version
 * 2 along with this work; if not, write to the Free Software Foundation,
 * Inc., 51 Franklin St, Fifth Floor, Boston, MA 02110-1301 USA.
 *
 * Please contact Oracle, 500 Oracle Parkway, Redwood Shores, CA 94065 USA
 * or visit www.oracle.com if you need additional information or have any
 * questions.
 */
#include <android/log.h>
#include <dlfcn.h>
#include <errno.h>
#include <jni.h>
#include <stdio.h>
#include <stdlib.h>
#include <limits.h>
#include <stdarg.h>
#include <fcntl.h>
#include <stdint.h>
#include <bytehook.h>
#include <pthread.h>
#include <unistd.h>
// Boardwalk: missing include
#include <string.h>
#include <dirent.h>
#include <sys/stat.h>

#include "fcl/fcl_internal.h"
#include "utils.h"


// Uncomment to try redirect signal handling to JVM
// #define TRY_SIG2JVM

// PojavLancher: fixme: are these wrong?
#define FULL_VERSION "1.8.0-internal"
#define DOT_VERSION "1.8"


static void fgl_diag(const char *fmt, ...);

/* 递归 dlopen 目录下所有 .so，对齐 ZL2 的 locateLibs()。提前映射 JRE 全部
 * native 库到低位地址，避免 JVM 初始化时再把 heap/klass 挤到高位触发 adrp 溢出。 */
static void fgl_preload_dir_so(const char *dir) {
    DIR *d = opendir(dir);
    if (d == NULL) return;
    struct dirent *e;
    while ((e = readdir(d)) != NULL) {
        if (e->d_name[0] == '.') continue;
        char path[PATH_MAX + 128];
        snprintf(path, sizeof(path), "%s/%s", dir, e->d_name);
        struct stat st;
        if (stat(path, &st) != 0) continue;
        if (S_ISDIR(st.st_mode)) {
            fgl_preload_dir_so(path);
        } else if (S_ISREG(st.st_mode) && strstr(e->d_name, ".so") != NULL) {
            void *h = dlopen(path, RTLD_LAZY | RTLD_GLOBAL);
            fgl_diag("preload(all) %s -> %s", e->d_name, h ? "OK" : "FAIL");
        }
    }
    closedir(d);
}
static void fgl_preload_all_so(const char *jreRoot) {
    char libdir[PATH_MAX + 128];
    // java8: lib/aarch64/ 及其子目录；统一从 lib/ 递归即可覆盖
    snprintf(libdir, sizeof(libdir), "%s/lib", jreRoot);
    fgl_preload_dir_so(libdir);
    // JDK8 布局 jre/lib
    snprintf(libdir, sizeof(libdir), "%s/jre/lib", jreRoot);
    fgl_preload_dir_so(libdir);
}

/* free 探针：bionic 的 free() 在指针 tag 被抹掉时会 abort。
 * 这里把 tag==0 的调用点和调用栈记下来，定位是 HotSpot 哪条路径递进来的。 */
static void free_probe(void *p) {
    /* bionic 的 free() 遇到 tag 被抹掉的指针（top byte == 0，本该带 tag）会
     * async_safe_fatal_no_abort() + abort()。跳过释放（泄漏单个块）换取 JIT 继续跑。
     * 关键：这里绝不能做任何文件 I/O（之前每次 free 都 open/write/close 一个 15MB
     * 日志，上百万次 syscall 直接把 JVM 卡死在黑屏），也不能 dladdr 回溯。 */
    if (p != NULL && (((uintptr_t) p) >> 56) == 0) {
        BYTEHOOK_POP_STACK();
        return;
    }
    BYTEHOOK_CALL_PREV(free_probe, void(*)(void *), p);
    BYTEHOOK_POP_STACK();
}

/* ART 的 libsigchain 会拦走 JVM 安装的 SIGSEGV 处理器，
 * 导致 JIT 代码里的段错误变成无 tombstone、无 hs_err 的静默死亡。
 * 这里把 libjvm 对 sigaction 的调用重定向到 libc 的真实现，绕开 sigchain。 */
static int (*real_sigaction)(int, const struct sigaction *, struct sigaction *);

static int sigaction_probe(int sig, const struct sigaction *act, struct sigaction *old) {
    if (real_sigaction == NULL) {
        void *h = dlopen("libc.so", RTLD_NOLOAD | RTLD_NOW);
        if (h == NULL) h = dlopen("libc.so", RTLD_NOW);
        if (h != NULL) real_sigaction = (int (*)(int, const struct sigaction *, struct sigaction *))
                dlsym(h, "sigaction");
    }
    if (real_sigaction == NULL) {
        BYTEHOOK_CALL_PREV(sigaction_probe, int(*)(int, const struct sigaction *, struct sigaction *),
                           sig, act, old);
        BYTEHOOK_POP_STACK();
        return 0;
    }
    int r = real_sigaction(sig, act, old);
    fgl_diag("sigaction(%d) -> libc direct, rc=%d", sig, r);
    BYTEHOOK_POP_STACK();
    return r;
}

static void install_sigaction_probe(void) {
    /* 只拦 libjvm 的调用，ART 自己的 sigaction 保持原样 */
    bytehook_stub_t st = bytehook_hook_single("libjvm.so", NULL, "sigaction",
                                              (void *) sigaction_probe, NULL, NULL);
    fgl_diag("hook libjvm sigaction stub=%p", (void *) st);
}

static void install_free_probe(void) {
    int rc = bytehook_init(BYTEHOOK_MODE_AUTOMATIC, false);
    fgl_diag("bytehook_init rc=%d", rc);
    bytehook_stub_t st = bytehook_hook_all(NULL, "free", (void *) free_probe, NULL, NULL);
    fgl_diag("hook free stub=%p", (void *) st);
}

/* exit() 探针：atexit 触发 => 是 exit()；不触发 => _exit()/halt()/SIGKILL */
static void fgl_atexit(void) {
    int fd = open("/sdcard/Download/FusionGL-Launcher/exit-trace.txt",
                  O_WRONLY | O_CREAT | O_APPEND, 0666);
    if (fd < 0) return;
    const char *msg = "=== atexit fired (所以是 exit(), 不是 _exit) ===\n";
    write(fd, msg, strlen(msg));
    close(fd);
}

/* 直接落盘诊断：不依赖 stdout 重定向，进程被杀也不丢 */
static void fgl_diag(const char *fmt, ...) {
    /* jli-diag 也按实例隔离，避免多实例日志混淆（之前误判 JRE 不一致就是因为它） */
    char diagpath[512];
    const char *din = getenv("FGL_INSTANCE");
    if (din && din[0])
        snprintf(diagpath, sizeof(diagpath), "/sdcard/Download/FusionGL-Launcher/jli-diag-%s.txt", din);
    else
        snprintf(diagpath, sizeof(diagpath), "/sdcard/Download/FusionGL-Launcher/jli-diag.txt");
    FILE *f = fopen(diagpath, "a");
    if (f == NULL) return;
    va_list ap;
    va_start(ap, fmt);
    vfprintf(f, fmt, ap);
    va_end(ap);
    fputc('\n', f);
    fflush(f);
    fclose(f);
}

static const char *const_progname = "java";
static const char *const_launcher = "openjdk";
static const char **const_jargs = NULL;
static const char **const_appclasspath = NULL;
static const jboolean const_javaw = JNI_FALSE;
static const jboolean const_cpwildcard = JNI_TRUE;
static const jint const_ergo_class = 0; // DEFAULT_POLICY

typedef jint JLI_Launch_func(int argc, char **argv, /* main argc, argc */
                             int jargc, const char **jargv,          /* java args */
                             int appclassc, const char **appclassv,  /* app classpath */
                             const char *fullversion,                /* full version defined */
                             const char *dotversion,                 /* dot version defined */
                             const char *pname,                      /* program name */
                             const char *lname,                      /* launcher name */
                             jboolean javaargs,                      /* JAVA_ARGS */
                             jboolean cpwildcard,                    /* classpath wildcard*/
                             jboolean javaw,                         /* windows-only javaw */
                             jint ergo                               /* ergonomics class policy */
);

struct {
    sigset_t tracked_sigset;
    int pipe[2];
} abort_waiter_data;

_Noreturn static void *abort_waiter_thread(void *extraArg) {
    // Don't allow this thread to receive signals this thread is tracking.
    // We should only receive them externally.
    pthread_sigmask(SIG_BLOCK, &abort_waiter_data.tracked_sigset, NULL);
    int signal;
    // Block for reading the signal ID until it arrives
    read(abort_waiter_data.pipe[0], &signal, sizeof(int));
    // Die
    nominal_exit(signal);
}

_Noreturn static void abort_waiter_handler(int signal) {
    // Write the final signal into the pipe and block forever.
    write(abort_waiter_data.pipe[1], &signal, sizeof(int));
    while (1) {}
}

static void abort_waiter_setup() {
    // Only abort on SIGABRT as the JVM either emits SIGABRT or SIGKILL (which we can't catch)
    // when a fatal crash occurs. Still, keep expandability if we would want to add more
    // user-friendly fatal signals in the future.
    const static int tracked_signals[] = {SIGABRT};
    const static int ntracked = (sizeof(tracked_signals) / sizeof(tracked_signals[0]));
    struct sigaction sigactions[ntracked];
    sigemptyset(&abort_waiter_data.tracked_sigset);
    for (size_t i = 0; i < ntracked; i++) {
        sigaddset(&abort_waiter_data.tracked_sigset, tracked_signals[i]);
        sigactions[i].sa_handler = abort_waiter_handler;
    }
    if (pipe(abort_waiter_data.pipe) != 0) {
        printf("Failed to set up aborter pipe: %s\n", strerror(errno));
        return;
    }
    pthread_t waiter_thread;
    int result;
    if ((result = pthread_create(&waiter_thread, NULL, abort_waiter_thread, NULL)) != 0) {
        printf("Failed to start up waiter thread: %s", strerror(result));
        for (int i = 0; i < 2; i++) close(abort_waiter_data.pipe[i]);
        return;
    }
    // Only set the sigactions *after* we have already set up the pipe and the thread.
    for (size_t i = 0; i < ntracked; i++) {
        if (sigaction(tracked_signals[i], &sigactions[i], NULL) != 0) {
            // Not returning here because we may have set some handlers successfully.
            // Some handling is better than no handling.
            printf("Failed to set signal hander for signal %i: %s", i, strerror(errno));
        }
    }
}

/*
 * 从 argv[0] = "<jre>/bin/java" 反推 JRE 根目录。
 * JLI 的 GetApplicationHome 被 Pojav 补丁改成依赖 execname（兜底
 * /data/data/<pkg>/storage/jvm/bin/java），所以必须保证：
 *   1) libjli 用【绝对路径】加载，dladdr 才能拿到真实位置；
 *   2) 调用方同时把 JAVA_HOME 设成同一个 JRE 根。
 */
static void deriveJreRoot(int margc, char **margv, char *out, size_t outsz) {
    out[0] = '\0';
    if (margc <= 0 || margv[0] == NULL) return;
    snprintf(out, outsz, "%s", margv[0]);
    char *slash = strrchr(out, '/');
    if (slash == NULL) { out[0] = '\0'; return; }
    *slash = '\0';                       // 去掉 /java
    slash = strrchr(out, '/');
    if (slash == NULL) { out[0] = '\0'; return; }
    *slash = '\0';                       // 去掉 /bin
}

static void logCmdline(void) {
    char cl[512];
    memset(cl, 0, sizeof(cl));
    FILE *cf = fopen("/proc/self/cmdline", "r");
    if (cf) {
        size_t n = fread(cl, 1, sizeof(cl) - 1, cf);
        (void) n;
        fclose(cf);
        for (size_t i = 0; i < sizeof(cl); i++) if (cl[i] == '\0') cl[i] = ' ';
    }
    fgl_diag("proc/self/cmdline = [%s]", cl);
}

static jint launchJVM(int margc, char **margv) {
    // 关掉 stdout 缓冲：进程若在 JVM 初始化阶段被杀，缓冲里的诊断会全部丢失
    setvbuf(stdout, NULL, _IONBF, 0);
    setvbuf(stderr, NULL, _IONBF, 0);

    char jreRoot[PATH_MAX];
    deriveJreRoot(margc, margv, jreRoot, sizeof(jreRoot));

    const char *javaHome = getenv("JAVA_HOME");
    fgl_diag("JLI resolve: argv0=%s | jreRoot=%s | JAVA_HOME=%s",
                     (margc > 0 && margv[0]) ? margv[0] : "(null)",
                     jreRoot[0] ? jreRoot : "(empty)",
                     javaHome ? javaHome : "(null)");
    logCmdline();

    // 预检：JLI 要读的 jvm.cfg 到底能不能打开
    if (jreRoot[0]) {
        char cfg[PATH_MAX + 64];
        snprintf(cfg, sizeof(cfg), "%s/lib/jvm.cfg", jreRoot);
        FILE *f = fopen(cfg, "r");
        if (f) {
            char first[128];
            memset(first, 0, sizeof(first));
            if (fgets(first, sizeof(first), f) == NULL) first[0] = '\0';
            fclose(f);
            fgl_diag("jvm.cfg preflight OK: %s | first=[%s]", cfg, first);
        } else {
            fgl_diag("jvm.cfg preflight FAIL: %s | errno=%d(%s)", cfg, errno, strerror(errno));
        }
        // storage/jvm 兜底布局（Pojav 补丁的默认路径）是否已就位
        char sj[PATH_MAX + 64];
        snprintf(sj, sizeof(sj), "%s/lib/jvm.cfg", javaHome ? javaHome : "(none)");
        FILE *f2 = javaHome ? fopen(sj, "r") : NULL;
        fgl_diag("JAVA_HOME jvm.cfg: %s -> %s", sj, f2 ? "READABLE" : "MISSING");
        if (f2) fclose(f2);
    }

    // Java8 的补丁版 libjvm 依赖 bionic 缺失的符号（__clear_cache/emutls/LSE），
    // 必须先 RTLD_GLOBAL 加载兼容 shim，再递归预加载全部 JRE so，否则 libjli
    // 加载时会连带 libjvm 失败。必须在 libjli dlopen 之前完成。
    {
        const char *_maj = getenv("FGL_JAVA_MAJOR");
        int _is8 = (_maj && atoi(_maj) == 8);
        if (_is8 && jreRoot[0]) {
            char shim[PATH_MAX + 128];
            snprintf(shim, sizeof(shim), "%s/lib/aarch64/libemutls_shim.so", jreRoot);
            void *hs = dlopen(shim, RTLD_LAZY | RTLD_GLOBAL);
            fgl_diag("preload shim -> %s", hs ? "OK" : dlerror());
            fgl_preload_all_so(jreRoot);
        }
    }

/*
    /* 对齐 ZL2/FCL：先以 RTLD_GLOBAL 加载 libjvm.so。
     * 必须 GLOBAL，否则 libjava.so 加载时解析不到 JVM_GetClassName 等
     * JVM_* 符号 → "cannot locate symbol JVM_GetClassName" → VM 初始化失败。
     * ZL2 日志里明确有单独一步 "DLOPEN Java Runtime .../libjvm.so"。 */
    // 只用绝对路径 dlopen libjli（裸名依赖 LD_LIBRARY_PATH 缓存，不稳定）
    void *libjli = NULL;
    if (jreRoot[0]) {
        static const char *rel[] = {
                "/lib/libjli.so",
                "/lib/aarch64/jli/libjli.so",
                "/lib/jli/libjli.so",
                "/lib/aarch64/libjli.so",
                "/jre/lib/libjli.so",
                "/jre/lib/aarch64/jli/libjli.so",
        };
        char cand[PATH_MAX + 128];
        for (size_t i = 0; i < sizeof(rel) / sizeof(rel[0]); i++) {
            snprintf(cand, sizeof(cand), "%s%s", jreRoot, rel[i]);
            if (access(cand, R_OK) != 0) continue;
            libjli = dlopen(cand, RTLD_LAZY | RTLD_GLOBAL);
            fgl_diag("dlopen abs %s -> %s", cand, libjli ? "OK" : dlerror());
            if (libjli) break;
        }
    }
    if (libjli == NULL) {
        libjli = dlopen("libjli.so", RTLD_LAZY | RTLD_GLOBAL);
        fgl_diag("dlopen bare libjli.so -> %s", libjli ? "OK" : dlerror());
    }

    /* 关键修复（对齐 ZL2 金标准）：在 JLI_Launch 之前，按 ZL2 的顺序预加载 JRE 子库。
     * ZL2 日志 "DLOPEN Java Runtime" 明确先加载 libjvm.so，再依次加载
     * libfreetype/libverify/libjava/libnet/libnio/libawt/libawt_headless/
     * libfontmanager/libzip/libsctp/libjawt 等；Porpoise 里这些是 JVM 初始化时
     * 按需 dlopen 的，此时 :game 进程地址空间已被占满，heap/klass 被挤到 32GB+，
     * aarch64 adrp 溢出 → "Field too big for insn" 崩在 JNI_CreateJavaVM。
     * 提前以 RTLD_GLOBAL 加载它们，JVM 直接复用，地址落在低位。 */
    static const char *jre_libs[] = {
        "/lib/aarch64/server/libjvm.so", "/lib/server/libjvm.so",
        "/lib/aarch64/libfreetype.so", "/lib/aarch64/libverify.so",
        "/lib/aarch64/libjava.so", "/lib/aarch64/libnet.so", "/lib/aarch64/libnio.so",
        "/lib/aarch64/libawt.so", "/lib/aarch64/libawt_headless.so",
        "/lib/aarch64/libfontmanager.so", "/lib/aarch64/libzip.so",
        "/lib/aarch64/libsctp.so", "/lib/aarch64/libjawt.so", NULL
    };
    if (jreRoot[0]) {
        char cand2[PATH_MAX + 128];
        for (int li = 0; jre_libs[li]; li++) {
            snprintf(cand2, sizeof(cand2), "%s%s", jreRoot, jre_libs[li]);
            if (access(cand2, R_OK) != 0) continue;
            void *h = dlopen(cand2, RTLD_LAZY | RTLD_GLOBAL);
            fgl_diag("preload JRE %s -> %s", strrchr(jre_libs[li], '/') + 1, h ? "OK" : dlerror());
        }
    }

    /* 对齐 FCL 原版：重置信号处理器 + 建立 abort waiter 线程。
     * FCL/ZL2 用同样的 JRE 能启动，靠的就是这套信号链。
     * 之前删掉这段导致 JVM 信号处理异常 → "Field too big for insn"。 */
    struct sigaction clean_sa;
    memset(&clean_sa, 0, sizeof(struct sigaction));
    for (int sigid = SIGHUP; sigid < NSIG; sigid++) {
        if (sigid == SIGSEGV) clean_sa.sa_handler = SIG_IGN;
        else clean_sa.sa_handler = SIG_DFL;
        sigaction(sigid, &clean_sa, NULL);
    }
    abort_waiter_setup();
    fgl_diag("signal reset + abort_waiter_setup done (FCL baseline)");

    // Boardwalk: silence
    // LOGD("JLI lib = %x", (int)libjli);
    if (NULL == libjli) {
        fgl_diag("JLI lib = NULL: %s", dlerror());
        return -1;
    }
    FCL_LOG("Found JLI lib");

    JLI_Launch_func *pJLI_Launch =
            (JLI_Launch_func *) dlsym(libjli, "JLI_Launch");
    // Boardwalk: silence
    // LOGD("JLI_Launch = 0x%x", *(int*)&pJLI_Launch);

    if (NULL == pJLI_Launch) {
        fgl_diag("JLI_Launch = NULL");
        return -1;
    }

    atexit(fgl_atexit);
    /* Java 8 的 JVM 自带内存管理，bytehook 的 free probe 会与它冲突，
     * 触发 "Field too big for insn" / "cannot locate symbol JVM_GetClassName"。
     * ZL2 的原生层对 Java 8 也不装 free hook。Kotlin 通过 FGL_JAVA_MAJOR 传入版本。 */
    /* free hook 修 JIT 的 tagged pointer 截断（Pointer tag ... truncated），
     * Java 17/21 必需；Java 8 下它反而与 JVM 内存管理冲突。按版本决定。 */
    const char *jmaj = getenv("FGL_JAVA_MAJOR");
    int is_java8 = (jmaj && atoi(jmaj) == 8);
    if (is_java8) {
        fgl_diag("Java 8: skip all hooks (match ZL2 native layer)");
    } else {
        install_free_probe();
        install_sigaction_probe();
    }
    fgl_diag("== Calling JLI_Launch argc=%d", margc);
    fgl_diag("LD_LIBRARY_PATH=%s", getenv("LD_LIBRARY_PATH") ? getenv("LD_LIBRARY_PATH") : "(null)");
    {
        /* stderr 按实例隔离：Kotlin 在启动前 setenv("FGL_INSTANCE", 实例名)。
         * 同时写共享文件（兼容旧工具）和实例专属文件。 */
        const char *inst = getenv("FGL_INSTANCE");
        char path[512];
        if (inst != NULL && inst[0] != '\0') {
            snprintf(path, sizeof(path),
                     "/sdcard/Download/FusionGL-Launcher/jli-stderr-%s.txt", inst);
        } else {
            snprintf(path, sizeof(path),
                     "/sdcard/Download/FusionGL-Launcher/jli-stderr.txt");
        }
        int ffd = open(path, O_WRONLY | O_CREAT | O_TRUNC, 0666);
        if (ffd >= 0) {
            dup2(ffd, 1);
            dup2(ffd, 2);
            if (ffd > 2) close(ffd);
            fgl_diag("fd1/fd2 redirect -> %s OK", path);
        } else {
            fgl_diag("fd redirect FAILED errno=%d", errno);
        }
    }
    FCL_LOG("Calling JLI_Launch");

    return pJLI_Launch(margc, margv,
                       0, NULL, // sizeof(const_jargs) / sizeof(char *), const_jargs,
                       0, NULL, // sizeof(const_appclasspath) / sizeof(char *), const_appclasspath,
                       FULL_VERSION,
                       DOT_VERSION,
                       *margv, // (const_progname != NULL) ? const_progname : *margv,
                       *margv, // (const_launcher != NULL) ? const_launcher : *margv,
                       (const_jargs != NULL) ? JNI_TRUE : JNI_FALSE,
                       const_cpwildcard, const_javaw, const_ergo_class);
/* fgl_diag("== JLI_Launch returned") 不可达：JLI 失败时直接 exit() */
/*
   return pJLI_Launch(argc, argv,
       0, NULL, 0, NULL, FULL_VERSION,
       DOT_VERSION, *margv, *margv, // "java", "openjdk",
       JNI_FALSE, JNI_TRUE, JNI_FALSE, 0);
*/
}

/*
 * Class:     com_oracle_dalvik_VMLauncher
 * Method:    launchJVM
 * Signature: ([Ljava/lang/String;)I
 */

jint JNICALL
Java_com_oracle_dalvik_VMLauncher_launchJVM(JNIEnv *env, jclass clazz, jobjectArray argsArray) {
    jint res = 0;

    if (argsArray == NULL) {
        FCL_LOG("Args array null, returning");
        //handle error
        return 0;
    }

    int argc = (*env)->GetArrayLength(env, argsArray);
    char **argv = convert_to_char_array(env, argsArray);

    fgl_diag("== launchJVM JNI entry argc=%d", argc);
    FCL_LOG("Done processing args");

    res = launchJVM(argc, argv);

    FCL_LOG("Going to free args");
    free_char_array(env, argsArray, argv);

    FCL_LOG("Free done");

    return res;
}
