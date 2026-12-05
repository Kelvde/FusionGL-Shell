//
// Created by maks on 15.01.2025.
//
#include "native_hooks.h"
#include "fcl/fcl_internal.h"

#include <jni.h>
#include <stdbool.h>
#include <bytehook.h>
#include <dlfcn.h>
#include <stdlib.h>
#include <unistd.h>
#include <limits.h>
#include <stdatomic.h>
#include <sys/prctl.h>
#include <sys/syscall.h>
#include <pthread.h>
#include <stdio.h>
#include <string.h>
#include <dlfcn.h>
#include <fcntl.h>
#include <unwind.h>

#define TAG __FILE_NAME__

static _Atomic bool exit_tripped = false;

// 安装 hook 时的进程号。fork 出来的子进程 pid 会变。
// bytehook 的 CALL_PREV 依赖每个线程的 trampoline 栈，而 fork 后子进程只剩
// 一个线程、内部锁可能被已消失的线程持有，继续走 hook 链会让 execve 假失败，
// 于是 JDK 的 forkAndExec 在子进程里 _exit(-1)（实测世界生成时 oshi 探测
// uname 触发）。子进程里改用裸系统调用直接 exec。
static pid_t g_hook_pid = 0;

// 轻量记录：只写调用者地址（__builtin_return_address），不做 unwinding。
// 在 _exit 路径上做 _Unwind_Backtrace 会导致 hook 自身崩溃、连日志都写不出。
static void dump_backtrace(const char *why, int code) {
    int fd = open("/sdcard/Download/FusionGL-Launcher/exit-trace.txt",
                  O_WRONLY | O_CREAT | O_APPEND, 0666);
    if (fd < 0) return;
    void *ras[6] = {
        __builtin_return_address(0), __builtin_return_address(1),
        __builtin_return_address(2), __builtin_return_address(3),
        __builtin_return_address(4), __builtin_return_address(5),
    };
    dprintf(fd, "--- %s code=%d ---\n", why, code);
    for (int i = 0; i < 6; i++) {
        if (!ras[i]) break;
        Dl_info info;
        if (dladdr(ras[i], &info) && info.dli_fname) {
            const char *m = strrchr(info.dli_fname, '/');
            dprintf(fd, "  #%d %s!%s %p\n", i,
                    m ? m + 1 : info.dli_fname,
                    info.dli_sname ? info.dli_sname : "?", ras[i]);
        } else {
            dprintf(fd, "  #%d ? %p\n", i, ras[i]);
        }
    }
    close(fd);
}

typedef void (*abort_func_t)(void);

// abort()：很多库（含 FORTIFY、Vulkan 校验层）走这条路。记录后转交原实现。
static void custom_abort(void) {
    if (g_hook_pid != 0 && getpid() != g_hook_pid) {
        // 子进程里直接返回，不分配
        BYTEHOOK_CALL_PREV(custom_abort, abort_func_t);
        return;
    }
    {
        char tname[64] = {0};
        prctl(PR_GET_NAME, tname, 0, 0, 0);
        FILE *f = fopen("/sdcard/Download/FusionGL-Launcher/exit-trace.txt", "a");
        if (f) { fprintf(f, "=== abort() from thread '%s' ===\n", tname); fclose(f); }
        dump_backtrace("abort", -1);
    }
    BYTEHOOK_CALL_PREV(custom_abort, abort_func_t);
    BYTEHOOK_POP_STACK();
}

typedef void (*exit_func_t)(int);

// exit() 的 hook：记录调用者与线程名，然后正常放行（不拦截，
// 拦截会让 JVM shutdown 卡住或死循环，排查阶段先保持真实行为）。
static void custom_exit(int code) {
    // fork/vfork 出来的子进程：这里绝不能做 fopen / unwind 之类会分配内存的操作。
    // vfork 子进程与父进程共享地址空间，子进程分配会污染父进程的堆，
    // 导致父进程随后静默死亡（实测：世界生成时 oshi 探测命令 → 父进程消失）。
    if (g_hook_pid != 0 && getpid() != g_hook_pid) {
        BYTEHOOK_CALL_PREV(custom_exit, exit_func_t, code);
        BYTEHOOK_POP_STACK();
        return;
    }
    char tname[64] = {0};
    prctl(PR_GET_NAME, tname, 0, 0, 0);
    FILE *f = fopen("/sdcard/Download/FusionGL-Launcher/exit-trace.txt", "a");
    if (f) { fprintf(f, "=== exit(%d) from thread '%s' ===\n", code, tname); fclose(f); }
    dump_backtrace("exit", code);
    atomic_store(&exit_tripped, true);
    BYTEHOOK_CALL_PREV(custom_exit, exit_func_t, code);
    BYTEHOOK_POP_STACK();
}

// 由 initializeHooks 注册到 atexit，仅用于捕获退出时机
static void custom_atexit(void) {
    // 同上：子进程里直接返回，不做任何分配
    if (g_hook_pid != 0 && getpid() != g_hook_pid) return;
    char tname[64] = {0};
    prctl(PR_GET_NAME, tname, 0, 0, 0);
    FILE *f = fopen("/sdcard/Download/FusionGL-Launcher/exit-trace.txt", "a");
    if (f) { fprintf(f, "atexit from thread '%s'\n", tname); fclose(f); }
}

// _exit() 走的是不同符号，exit() 的 hook 拦不到（GTNH :game 进程 EXIT_SELF 就是这个路径）。
typedef void (*_exit_func_t)(int);
static void custom_underscore_exit(int code) {
    // fork/vfork 出来的子进程：这里绝不能做 fopen / unwind 之类会分配内存的操作。
    // vfork 子进程与父进程共享地址空间，子进程分配会污染父进程的堆，
    // 导致父进程随后静默死亡（实测：世界生成时 oshi 探测命令 → 父进程消失）。
    if (g_hook_pid != 0 && getpid() != g_hook_pid) {
        BYTEHOOK_CALL_PREV(custom_underscore_exit, _exit_func_t, code);
        BYTEHOOK_POP_STACK();
        return;
    }
    char tname[64] = {0};
    prctl(PR_GET_NAME, tname, 0, 0, 0);
    FILE *f = fopen("/sdcard/Download/FusionGL-Launcher/exit-trace.txt", "a");
    if (f) { fprintf(f, "_exit(%d) from thread '%s'\n", code, tname); fclose(f); }
    dump_backtrace("_exit", code);
    // 拦截 RFB-Main 的 _exit(-1)：这是 JLI_Launch 的错误退出路径，
    // 会让 :game 进程在 GameActivity 启动几秒后消失、SDL_Init 永远拿不到 surface。
    // 拦下后让线程继续，观察 JVM/SDL 是否能推进（最多拦 3 次）。
    if (code == -1 && strcmp(tname, "RFB-Main") == 0) {
        static _Atomic int n = 0;
        if (atomic_fetch_add(&n, 1) < 3) {
            FILE *f2 = fopen("/sdcard/Download/FusionGL-Launcher/exit-trace.txt", "a");
            if (f2) { fprintf(f2, "BLOCKED _exit(-1) from RFB-Main #%d\n", (int) n + 1); fclose(f2); }
            BYTEHOOK_POP_STACK();
            return;
        }
    }
    BYTEHOOK_CALL_PREV(custom_underscore_exit, _exit_func_t, code);
    BYTEHOOK_POP_STACK();
}

// execve hook：定位 fork 后 exec 的目标（Android 10+ 禁止 exec 私有目录文件，
// exec 失败会让 fork 出的子进程继承 JVM 状态变成僵尸，CPU 100% 且父进程 do_wait 卡死）。
typedef int (*execve_func_t)(const char *pathname, char *const argv[], char *const envp[]);
static int custom_execve(const char *pathname, char *const argv[], char *const envp[]) {
    // 【必须放在最前面】fork/vfork 出来的子进程里：bytehook 状态已失效，
    // 且 vfork 子进程与父进程共享地址空间 —— 这里绝不能做 fopen/malloc 等
    // 任何分配，否则会污染父进程堆，导致父进程随后静默死亡。
    // 直接走内核系统调用 exec。
    if (g_hook_pid != 0 && getpid() != g_hook_pid) {
        return (int) syscall(__NR_execve, pathname, argv, envp);
    }

    // 关键修复：Android 没有 /usr/bin、/bin，只有 /system/bin。
    // oshi（GTNH 用）会 exec "/usr/bin/id" 探测用户信息，exec 失败后 fork 出的
    // 子进程会继承 JVM 状态变成僵尸（CPU 100%、父进程 do_wait 永久阻塞、
    // GameActivity 失去渲染）。这里把标准 Linux 路径重定向到 /system/bin。
    static __thread char redirected[PATH_MAX];
    const char *use = pathname;
    if (pathname != NULL) {
        const char *base = NULL;
        if (strncmp(pathname, "/usr/bin/", 9) == 0) base = pathname + 9;
        else if (strncmp(pathname, "/bin/", 5) == 0) base = pathname + 5;
        else if (strncmp(pathname, "/usr/sbin/", 10) == 0) base = pathname + 10;
        else if (strncmp(pathname, "/sbin/", 6) == 0) base = pathname + 6;
        if (base != NULL && base[0] != '\0' && strchr(base, '/') == NULL) {
            snprintf(redirected, sizeof(redirected), "/system/bin/%s", base);
            if (access(redirected, X_OK) == 0) use = redirected;
        }
    }
    FILE *f = fopen("/sdcard/Download/FusionGL-Launcher/exec-trace.txt", "a");
    if (f) {
        char tname[64] = {0};
        prctl(PR_GET_NAME, tname, 0, 0, 0);
        fprintf(f, "execve(%s -> %s) from '%s'\n",
                pathname ? pathname : "(null)", use ? use : "(null)", tname);
        fclose(f);
    }
    int r = BYTEHOOK_CALL_PREV(custom_execve, execve_func_t, use, argv, envp);
    BYTEHOOK_POP_STACK();
    return r;
}

#include <signal.h>
#include <ucontext.h>

static struct sigaction g_prev_sa[4];
/* SIGILL 不安装我们自己的 handler：
 * HotSpot 用 SIGILL 实现 uncommon trap/deopt，必须让 JVM 的 handler 独占，
 * 任何中间层（包括透明转发）都可能破坏 trap 的 ucontext 语义。
 * 进程真因 SIGILL 而死时，由 ExitReason 从系统侧取证即可。 */
static const int g_tracked_sigs[4] = {SIGSEGV, SIGABRT, SIGBUS, SIGILL};
static const int g_sigill_passthrough = 1;

// 在 /proc/self/maps 里查出某地址属于哪个模块 + 文件偏移
// 这是判断"非法指令来自 JIT 代码缓存还是某个 .so"的唯一可靠办法。
static void fgl_lookup_maps(int fd, unsigned long addr) {
    FILE *m = fopen("/proc/self/maps", "r");
    if (!m) { dprintf(fd, "    maps: <unavailable>\n"); return; }
    char line[512];
    int found = 0;
    while (fgets(line, sizeof line, m)) {
        unsigned long lo = 0, hi = 0, off = 0;
        char perms[8] = {0};
        // 格式: start-end perms offset dev inode path
        if (sscanf(line, "%lx-%lx %7s %lx", &lo, &hi, perms, &off) != 4) continue;
        if (addr >= lo && addr < hi) {
            char *nl = strchr(line, '\n');
            if (nl) *nl = 0;
            dprintf(fd, "    maps: %s  (addr+0x%lx)\n", line, addr - lo);
            found = 1;
            break;
        }
    }
    fclose(m);
    if (!found) dprintf(fd, "    maps: <0x%lx not mapped>\n", addr);
}

// 捕获致命信号：记录信号号、故障地址、PC、指令字、所属模块、maps、寄存器
static void fgl_crash_handler(int sig, siginfo_t *si, void *uc) {
    /* ===== 关键：SIGILL 对 JVM 是「正常机制」=====
     * HotSpot 用 SIGILL 实现 uncommon trap / deopt，运行时会高频触发。
     * 对 SIGILL 做任何诊断（open/dprintf/dladdr/getcontext）都会：
     *   1) 在信号处理器里执行非 async-signal-safe 操作
     *   2) 破坏 trap 的 ucontext，导致 JVM 处理失败而真崩溃
     * 因此 SIGILL 一律透明转发，不记录、不干预。
     * 只有其它信号（SIGSEGV/ABRT/BUS）才走下面的取证逻辑。 */
    if (sig == SIGILL) goto deliver;

    int fd = open("/sdcard/Download/FusionGL-Launcher/crash-signal.txt",
                  O_WRONLY | O_CREAT | O_APPEND, 0666);
    if (fd < 0) goto deliver;

    unsigned long pc = 0;
    unsigned long far_addr = 0;
    unsigned long sp = 0;
    unsigned long x0 = 0, x1 = 0, x8 = 0, x29 = 0, x30 = 0;
    unsigned long cpsr = 0;
    if (uc) {
        ucontext_t *ctx = (ucontext_t *) uc;
        pc  = (unsigned long) ctx->uc_mcontext.pc;
        sp  = (unsigned long) ctx->uc_mcontext.sp;
        x0  = (unsigned long) ctx->uc_mcontext.regs[0];
        x1  = (unsigned long) ctx->uc_mcontext.regs[1];
        x8  = (unsigned long) ctx->uc_mcontext.regs[8];
        x29 = (unsigned long) ctx->uc_mcontext.regs[29];
        x30 = (unsigned long) ctx->uc_mcontext.regs[30];
        cpsr = (unsigned long) ctx->uc_mcontext.pstate;
    }
    // SIGILL/SIGSEGV 的 si_addr 语义不同：SIGILL 是出错指令地址，SIGSEGV 是访问地址
    far_addr = si ? (unsigned long) si->si_addr : 0;
    // 对 SIGILL，若 ucontext 的 pc 拿不到，就用 si_addr 顶上
    if (pc == 0 && sig == SIGILL) pc = far_addr;

    dprintf(fd, "\n========== SIGNAL %d (%s) ==========\n", sig,
            sig == SIGSEGV ? "SIGSEGV" : sig == SIGABRT ? "SIGABRT" :
            sig == SIGBUS  ? "SIGBUS"  : sig == SIGILL  ? "SIGILL"  : "other");
    dprintf(fd, "  si_addr = 0x%lx   (SIGILL: 出错指令地址 / SIGSEGV: 访问地址)\n", far_addr);
    dprintf(fd, "  pc      = 0x%lx\n  sp      = 0x%lx\n  cpsr    = 0x%lx\n", pc, sp, cpsr);
    dprintf(fd, "  x0=0x%lx x1=0x%lx x8=0x%lx x29=0x%lx x30(lr)=0x%lx\n", x0, x1, x8, x29, x30);

    // 模块归属
    if (pc) {
        Dl_info info;
        if (dladdr((void *) pc, &info) && info.dli_fname) {
            const char *b = strrchr(info.dli_fname, '/');
            dprintf(fd, "  module  = %s\n  symbol  = %s\n  modbase = %p\n",
                    b ? b + 1 : info.dli_fname,
                    info.dli_sname ? info.dli_sname : "?",
                    info.dli_fbase);
            dprintf(fd, "  offset  = 0x%lx\n", pc - (unsigned long) info.dli_fbase);
        } else {
            dprintf(fd, "  module  = <dladdr failed — 很可能是 JIT 生成的代码>\n");
        }
        fgl_lookup_maps(fd, pc);
    }

    // 指令字 + 分类
    unsigned int insn = 0;
    int have = 0;
    if (pc) {
        // 代码段可读；用 volatile 防止被优化掉
        insn = *(const volatile unsigned int *) pc;
        have = 1;
    }
    const char *kind = "unknown";
    if (have) {
        unsigned int top = (insn >> 24) & 0xFF;
        if ((top & 0x1F) == 0x04 || (top & 0x1F) == 0x05)      kind = "SVE/SVE2";
        else if ((insn & 0xFFFFFC1F) == 0xD503201F)             kind = "NOP";
        else if ((insn & 0xFFFFF01F) == 0xD503201F)             kind = "HINT";
        else if ((insn & 0xFFFFFC00) == 0xD503305F)             kind = "BTI";
        else if ((insn & 0xFFFFF9FF) == 0xD503233F)             kind = "PAC";
        else if ((insn & 0xFFE00000) == 0x1F800000)             kind = "LSE-atomic";
        else if ((insn & 0xFFFFF000) == 0xD53B4200)             kind = "MRS-ID-reg";
    }
    dprintf(fd, "  insn    = 0x%08x   kind = %s\n", insn, kind);
    if (have) {
        // 邻近 3 条指令，便于判断是否落在某个向量循环里
        const volatile unsigned int *q = (const volatile unsigned int *) pc;
        dprintf(fd, "  context: %08x | %08x [%08x] %08x | %08x\n",
                (unsigned) q[-2], (unsigned) q[-1], insn, (unsigned) q[1], (unsigned) q[2]);
    }

    // 当前线程名，能判断是哪个游戏线程崩的
    char tname[32] = {0};
    FILE *tf = fopen("/proc/self/comm", "r");
    if (tf) { if (fgets(tname, sizeof tname, tf)) { char *nl = strchr(tname, '\n'); if (nl) *nl = 0; } fclose(tf); }
    dprintf(fd, "  thread  = %s\n========== END ==========\n", tname);
    close(fd);

deliver:
    // ===== 关键修正：直接调用 JVM 原来的 handler，绝不能用 raise() =====
    // HotSpot 的 uncommon trap（去优化）正是靠 SIGILL 触发的，
    // libjvm 里有 "UNCOMMON TRAP method=%s" / "trap: %s: (SIGILL)"。
    // 若在此 sigaction(恢复)+raise(sig)：新信号的 si_addr/ucontext 指向 raise
    // 调用点，原始 trap 地址丢失，JVM 找不到对应 nmethod，走到
    // "uncommon trap returned which should never happen" 然后崩溃。
    // 正确做法：把原始 si / uc 原样交给它自己的 handler。
    for (int i = 0; i < 4; i++) {
        if (g_tracked_sigs[i] != sig) continue;
        struct sigaction *prev = &g_prev_sa[i];
        if (prev->sa_flags & SA_SIGINFO) {
            if (prev->sa_sigaction != NULL && prev->sa_sigaction != fgl_crash_handler) {
                prev->sa_sigaction(sig, si, uc);
                return;
            }
        } else {
            if (prev->sa_handler != NULL &&
                prev->sa_handler != SIG_DFL && prev->sa_handler != SIG_IGN) {
                prev->sa_handler(sig);
                return;
            }
        }
    }
    signal(sig, SIG_DFL);
    raise(sig);
}

// 旧处理器（JVM 装的），我们记录崩溃后再转交给它，保证 hs_err 仍然生成

static void install_crash_handler(void) {
    struct sigaction sa;
    memset(&sa, 0, sizeof(sa));
    sa.sa_sigaction = fgl_crash_handler;
    sa.sa_flags = SA_SIGINFO | SA_ONSTACK;
    sigemptyset(&sa.sa_mask);
    for (int i = 0; i < 4; i++) {
        if (g_tracked_sigs[i] == SIGILL) continue;   // 不接管 SIGILL，交给 JVM
        // 只保存第一次的原始处理器；重装时不覆盖（否则会存成我们自己）
        struct sigaction old;
        memset(&old, 0, sizeof(old));
        sigaction(g_tracked_sigs[i], &sa, &old);
        if (old.sa_sigaction != fgl_crash_handler) g_prev_sa[i] = old;
    }
}


// ===== 内存看门狗 =====
// 进程被 SIGKILL 时没有任何 trace 可查，只能靠它死前最后一帧的 RSS 判断
// 是不是内存压力。每 5 秒把 自身 RSS / 系统可用内存 追加到 mem-watch.txt。
static void *fgl_mem_watchdog(void *arg) {
    (void) arg;
    for (;;) {
        sleep(5);
        long rss_kb = -1;
        FILE *st = fopen("/proc/self/status", "r");
        if (st) {
            char line[256];
            while (fgets(line, sizeof line, st)) {
                if (strncmp(line, "VmRSS:", 6) == 0) { sscanf(line + 6, "%ld", &rss_kb); break; }
            }
            fclose(st);
        }
        long avail_kb = -1;
        FILE *mi = fopen("/proc/meminfo", "r");
        if (mi) {
            char line[256];
            while (fgets(line, sizeof line, mi)) {
                if (strncmp(line, "MemAvailable:", 13) == 0) { sscanf(line + 13, "%ld", &avail_kb); break; }
            }
            fclose(mi);
        }
        // 线程数 + 线程上限：某些机型会因线程过多杀进程
        int threads = -1;
        FILE *ts = fopen("/proc/self/status", "r");
        if (ts) {
            char line[256];
            while (fgets(line, sizeof line, ts)) {
                if (strncmp(line, "Threads:", 8) == 0) { sscanf(line + 8, "%d", &threads); break; }
            }
            fclose(ts);
        }
        // oom_score_adj：LMK 优先杀谁（900=最优先被杀，0=正常）
        int oom_adj = -999;
        FILE *of = fopen("/proc/self/oom_score_adj", "r");
        if (of) { if (fscanf(of, "%d", &oom_adj) != 1) oom_adj = -998; fclose(of); }
        int fd = open("/sdcard/Download/FusionGL-Launcher/mem-watch.txt",
                      O_WRONLY | O_CREAT | O_APPEND, 0666);
        if (fd >= 0) {
            char buf[224];
            int n = snprintf(buf, sizeof buf, "rss=%ldMB avail=%ldMB thr=%d oom=%d pid=%d\n",
                             rss_kb / 1024, avail_kb / 1024, threads, oom_adj, (int) getpid());
            if (n > 0) (void)! write(fd, buf, (size_t) n);
            close(fd);
        }
    }
    return NULL;
}

static void fgl_start_mem_watchdog(void) {
    pthread_t th;
    if (pthread_create(&th, NULL, fgl_mem_watchdog, NULL) == 0) {
        pthread_detach(th);
    }
}

static bytehook_hook_all_t g_bytehook_hook_all = NULL;

static void create_hooks(bytehook_hook_all_t bytehook_hook_all_p) {
    g_bytehook_hook_all = bytehook_hook_all_p;
    g_hook_pid = getpid();
    fgl_start_mem_watchdog();
    bytehook_stub_t stub_exit = bytehook_hook_all_p(NULL, "exit", &custom_exit, NULL, NULL);
    bytehook_stub_t stub_execve = bytehook_hook_all_p(NULL, "execve", &custom_execve, NULL, NULL);
    {
        FILE *f = fopen("/sdcard/Download/FusionGL-Launcher/exec-trace.txt", "a");
        if (f) { fprintf(f, "execve hook stub=%p\n", stub_execve); fclose(f); }
    }
    bytehook_stub_t stub_uexit = bytehook_hook_all_p(NULL, "_exit", &custom_underscore_exit, NULL, NULL);
    bytehook_hook_all_p(NULL, "abort", &custom_abort, NULL, NULL);
    {
        FILE *f = fopen("/sdcard/Download/FusionGL-Launcher/exit-trace.txt", "a");
        if (f) { fprintf(f, "hooks installed: exit=%p _exit=%p\n", stub_exit, stub_uexit); fclose(f); }
    }
    printf("Successfully initialized exit hook, stub: %p", stub_exit);
    // Only apply chmod hooks on devices where the game directory is in games/PojavLauncher
    // which is below API 29
    if(android_get_device_api_level() < 29) {
        create_chmod_hooks(bytehook_hook_all_p);
    }
    // SDL3 集成：hook SDL_Init 通知启动器初始化、窗口复用、EGL 兼容等
    create_sdl_hooks(bytehook_hook_all_p);
    // 隔离游戏 JVM 加载 libSDL3.so 时的 JNI_OnLoad，避免双 VM 边界被破坏
    create_sdl_dlopen_hooks(bytehook_hook_all_p);
}

static bool init_hooks() {
    void* bytehook_handle = dlopen("libbytehook.so", RTLD_NOW);
    if(bytehook_handle == NULL) {
        goto dlerror;
    }

    bytehook_hook_all_t bytehook_hook_all_p;
    int (*bytehook_init_p)(int mode, bool debug);

    bytehook_hook_all_p = dlsym(bytehook_handle, "bytehook_hook_all");
    bytehook_init_p = dlsym(bytehook_handle, "bytehook_init");

    if(bytehook_hook_all_p == NULL || bytehook_init_p == NULL) {
        goto dlerror;
    }
    install_crash_handler();
    int bhook_status = bytehook_init_p(BYTEHOOK_MODE_AUTOMATIC, false);
    if(bhook_status == BYTEHOOK_STATUS_CODE_OK) {
        create_hooks(bytehook_hook_all_p);
        return true;
    } else {
        printf("bytehook_init failed (%i)", bhook_status);
        dlclose(bytehook_handle);
        return false;
    }

    dlerror:
    if(bytehook_handle != NULL) dlclose(bytehook_handle);
    printf("Failed to load hook library: %s", dlerror());
    return false;
}

/**
 * 重新挂载 hook 与信号处理器。
 *
 * 场景：libng_gl4es.so（渲染器）、libjvm.so 等都是**后加载**的，
 * bytehook 在 init 时只覆盖当时已加载的库，后加载库里的 exit/_exit 调用
 * 会绕过我们的 hook，进程静默消失且没有任何 trace。
 * 在渲染器初始化完成后调一次，把新库也覆盖上。
 */
__attribute__((used)) void fglReinstallHooks(void) {
    if (g_bytehook_hook_all != NULL) {
        g_bytehook_hook_all(NULL, "exit", &custom_exit, NULL, NULL);
        g_bytehook_hook_all(NULL, "_exit", &custom_underscore_exit, NULL, NULL);
        g_bytehook_hook_all(NULL, "execve", &custom_execve, NULL, NULL);
        g_bytehook_hook_all(NULL, "abort", &custom_abort, NULL, NULL);
    }
    install_crash_handler();
    {
        FILE *f = fopen("/sdcard/Download/FusionGL-Launcher/exit-trace.txt", "a");
        if (f) { fprintf(f, "hooks reinstalled (late libs covered)\n"); fclose(f); }
    }
}

JNIEXPORT void JNICALL
Java_com_fusiongl_shell_bridge_FglBridge_initializeHooks(JNIEnv *env, jclass clazz) {
    bool hooks_ready = init_hooks();
    if(!hooks_ready) {
        printf("Failed to initialize native hooks!");
    }
    // Always register atexit, because that's what we will call our exit from.
    // We only use the hook to capture the exit code.
    atexit(custom_atexit);
}