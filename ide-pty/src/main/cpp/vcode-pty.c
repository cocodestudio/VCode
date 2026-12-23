#define _GNU_SOURCE
#include <jni.h>
#include <stdlib.h>
#include <stdio.h>
#include <string.h>
#include <unistd.h>
#include <fcntl.h>
#include <termios.h>
#include <pty.h>
#include <dirent.h>
#include <sys/ioctl.h>
#include <sys/types.h>
#include <sys/wait.h>
#include <sys/syscall.h>
#include <signal.h>
#include <errno.h>
#include <pthread.h>
#include <stdint.h>
#include <android/log.h>

#define TAG "VCodePty"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)

struct vcode_linux_dirent64 {
    uint64_t d_ino;
    int64_t d_off;
    unsigned short d_reclen;
    unsigned char d_type;
    char d_name[1];
};

static size_t safe_strlen(const char *s) {
    size_t len = 0;
    if (!s) return 0;
    while (s[len] != '\0') len++;
    return len;
}

static void write_all(int fd, const char *buf, size_t len) {
    size_t written = 0;
    while (written < len) {
        ssize_t n = write(fd, buf + written, len - written);
        if (n > 0) {
            written += (size_t) n;
        } else if (n < 0 && errno == EINTR) {
            continue;
        } else {
            break;
        }
    }
}

static void write_int_to_fd(int fd, int val) {
    char num[16];
    int idx = 0;
    unsigned int uval;
    if (val < 0) {
        write_all(fd, "-", 1);
        uval = (unsigned int) (-(long long) val);
    } else {
        uval = (unsigned int) val;
    }
    if (uval == 0) {
        num[idx++] = '0';
    } else {
        while (uval > 0 && idx < (int) sizeof(num)) {
            num[idx++] = (char) ('0' + (uval % 10U));
            uval /= 10U;
        }
    }
    char out[16];
    for (int i = 0; i < idx; i++) {
        out[i] = num[idx - 1 - i];
    }
    write_all(fd, out, (size_t) idx);
}

// Moves a newly opened PTY fd above STDERR_FILENO so host stderr (e.g. linker warnings
// from WebView dlopen) can never collide with a PTY master/slave descriptor.
static int ensure_fd_above_stdio(int fd) {
    if (fd < 0 || fd > STDERR_FILENO) {
        return fd;
    }
    int moved = fcntl(fd, F_DUPFD_CLOEXEC, STDERR_FILENO + 1);
    if (moved < 0) {
        return fd;
    }
    // Plug the vacated stdio slot with /dev/null atomically instead of leaving it dangling.
    int devnull = open("/dev/null", O_RDWR | O_NOCTTY);
    if (devnull >= 0) {
        dup2(devnull, fd);
        if (devnull != fd) {
            close(devnull);
        }
    } else {
        close(fd);
    }
    return moved;
}

static char *resolve_executable_in_parent(const char *cmd, char *const *envp) {
    if (!cmd || cmd[0] == '\0') {
        return NULL;
    }
    if (strchr(cmd, '/') != NULL) {
        return strdup(cmd);
    }
    const char *path_env = NULL;
    if (envp) {
        for (size_t i = 0; envp[i] != NULL; i++) {
            if (strncmp(envp[i], "PATH=", 5) == 0) {
                path_env = envp[i] + 5;
                break;
            }
        }
    }
    if (!path_env || path_env[0] == '\0') {
        path_env = getenv("PATH");
    }
    if (!path_env || path_env[0] == '\0') {
        path_env = "/system/bin:/bin";
    }
    char *path_copy = strdup(path_env);
    if (!path_copy) {
        return strdup(cmd);
    }
    size_t cmd_len = strlen(cmd);
    char *saveptr = NULL;
    for (char *dir = strtok_r(path_copy, ":", &saveptr); dir != NULL; dir = strtok_r(NULL, ":", &saveptr)) {
        if (dir[0] == '\0') {
            dir = ".";
        }
        size_t dir_len = strlen(dir);
        int need_slash = (dir[dir_len - 1] != '/') ? 1 : 0;
        char *candidate = (char *) malloc(dir_len + (size_t) need_slash + cmd_len + 1);
        if (!candidate) {
            continue;
        }
        memcpy(candidate, dir, dir_len);
        if (need_slash) {
            candidate[dir_len] = '/';
        }
        memcpy(candidate + dir_len + (size_t) need_slash, cmd, cmd_len + 1);
        if (access(candidate, X_OK) == 0) {
            free(path_copy);
            return candidate;
        }
        free(candidate);
    }
    free(path_copy);
    return strdup(cmd);
}

static void configure_pty_termios(int slave_fd) {
    if (slave_fd < 0) return;
    struct termios tio;
    if (tcgetattr(slave_fd, &tio) == 0) {
        // Ensure canonical job-control signals (Ctrl+C/Ctrl+Z) and UTF-8 erase work out of the box
        tio.c_lflag |= (ISIG | ICANON | ECHO | ECHOE | ECHOK | IEXTEN);
        tio.c_iflag |= ICRNL;
#ifdef IUTF8
        tio.c_iflag |= IUTF8;
#endif
        tio.c_oflag |= (OPOST | ONLCR);
        tcsetattr(slave_fd, TCSANOW, &tio);
    }
}

static int pt_open(int *amaster, int *aslave, char *name, struct winsize *winp) {
    if (!amaster || !aslave) return -1;

    // 1. Try standard openpty first
    if (openpty(amaster, aslave, name, NULL, winp) == 0) {
        *amaster = ensure_fd_above_stdio(*amaster);
        *aslave = ensure_fd_above_stdio(*aslave);
        if (*amaster >= 0) {
            fcntl(*amaster, F_SETFD, FD_CLOEXEC);
            if (name && name[0] == '\0') {
                ptsname_r(*amaster, name, 64);
            }
        }
        if (*aslave >= 0) {
            fcntl(*aslave, F_SETFD, FD_CLOEXEC);
            configure_pty_termios(*aslave);
        }
        return 0;
    }

    // 2. Fallback to opening /dev/ptmx manually
    int ptm = open("/dev/ptmx", O_RDWR | O_CLOEXEC | O_NOCTTY);
    if (ptm < 0) {
        ptm = open("/dev/pts/ptmx", O_RDWR | O_CLOEXEC | O_NOCTTY);
    }
    if (ptm < 0) {
        LOGE("Failed to open /dev/ptmx: %s", strerror(errno));
        return -1;
    }
    ptm = ensure_fd_above_stdio(ptm);

    if (grantpt(ptm) != 0 || unlockpt(ptm) != 0) {
        LOGE("grantpt or unlockpt failed: %s", strerror(errno));
        close(ptm);
        return -1;
    }

    char devname[64];
    if (ptsname_r(ptm, devname, sizeof(devname)) != 0) {
        LOGE("ptsname_r failed: %s", strerror(errno));
        close(ptm);
        return -1;
    }

    if (name) {
        strncpy(name, devname, 63);
        name[63] = '\0';
    }

    int pts = open(devname, O_RDWR | O_CLOEXEC | O_NOCTTY);
    if (pts < 0) {
        LOGE("Failed to open slave %s: %s", devname, strerror(errno));
        close(ptm);
        return -1;
    }
    pts = ensure_fd_above_stdio(pts);

    if (winp) {
        ioctl(ptm, TIOCSWINSZ, winp);
    }

    fcntl(ptm, F_SETFD, FD_CLOEXEC);
    fcntl(pts, F_SETFD, FD_CLOEXEC);
    configure_pty_termios(pts);
    *amaster = ptm;
    *aslave = pts;
    return 0;
}

static int parse_decimal_fd(const char *name) {
    if (!name || name[0] == '\0') return -1;
    int fd = 0;
    for (size_t i = 0; name[i] != '\0'; i++) {
        char c = name[i];
        if (c < '0' || c > '9') return -1;
        if (fd > 100000000) return -1;
        fd = fd * 10 + (c - '0');
    }
    return fd;
}

static void close_all_inherited_fds(int max_fd) {
    // Do not call close_range() here: NDK 28 defines __NR_close_range (Linux 5.9+),
    // which Android 11 and older seccomp-bpf policies trap with SIGSYS (exit 159)
    // instead of returning ENOSYS. Walk /proc/self/fd with raw getdents64 (zero malloc).
#if defined(__NR_getdents64)
    int dir_fd = open("/proc/self/fd", O_RDONLY | O_DIRECTORY | O_CLOEXEC);
    if (dir_fd >= 0) {
        char buf[4096] __attribute__((aligned(8)));
        for (;;) {
            long nread = syscall(__NR_getdents64, dir_fd, buf, sizeof(buf));
            if (nread <= 0) {
                break;
            }
            size_t pos = 0;
            while (pos + offsetof(struct vcode_linux_dirent64, d_name) < (size_t) nread) {
                unsigned short reclen = 0;
                memcpy(&reclen, buf + pos + offsetof(struct vcode_linux_dirent64, d_reclen), sizeof(reclen));
                if (reclen == 0 || pos + reclen > (size_t) nread) {
                    break;
                }
                const char *d_name = buf + pos + offsetof(struct vcode_linux_dirent64, d_name);
                int fd = parse_decimal_fd(d_name);
                if (fd > STDERR_FILENO && fd != dir_fd) {
                    close(fd);
                }
                pos += reclen;
            }
        }
        close(dir_fd);
        return;
    }
#endif

    // Fallback B: Loop up to the max_fd pre-computed in the parent before fork().
    int limit = max_fd;
    if (limit < 256) limit = 256;
    if (limit > 4096) limit = 4096;
    for (int fd = STDERR_FILENO + 1; fd < limit; fd++) {
        close(fd);
    }
}

static void free_string_array(char **arr, jsize len) {
    if (!arr) return;
    for (jsize i = 0; i < len; i++) {
        if (arr[i]) {
            free(arr[i]);
            arr[i] = NULL;
        }
    }
    free(arr);
}

#define MAX_TRACKED_PIDS 64

typedef struct {
    volatile sig_atomic_t active;
    volatile sig_atomic_t pid;
    volatile sig_atomic_t master_fd;
    volatile sig_atomic_t reaped;
} TrackedPtySession;

static TrackedPtySession g_tracked_sessions[MAX_TRACKED_PIDS];
static pthread_mutex_t g_pids_mutex = PTHREAD_MUTEX_INITIALIZER;

static pthread_once_t g_signal_init_once = PTHREAD_ONCE_INIT;
static struct sigaction g_prev_sigwinch;
static volatile sig_atomic_t g_has_prev_sigwinch = 0;
static volatile sig_atomic_t g_pending_sigwinch = 0;

static void reset_child_signals(void) {
    sigset_t sigs;
    sigemptyset(&sigs);
    sigprocmask(SIG_SETMASK, &sigs, NULL);

    struct sigaction sa;
    memset(&sa, 0, sizeof(sa));
    sa.sa_handler = SIG_DFL;
    sigemptyset(&sa.sa_mask);
    sa.sa_flags = 0;

    static const int signals_to_reset[] = {
        SIGINT, SIGQUIT, SIGTERM, SIGWINCH, SIGTSTP, SIGPIPE,
        SIGCHLD, SIGHUP, SIGTTIN, SIGTTOU, SIGALRM, SIGUSR1, SIGUSR2
    };
    size_t count = sizeof(signals_to_reset) / sizeof(signals_to_reset[0]);
    for (size_t i = 0; i < count; i++) {
        sigaction(signals_to_reset[i], &sa, NULL);
    }
}

static int find_master_fd_for_pid(pid_t pid);

static void deliver_signal_to_pty_locked_or_known(pid_t child_pid, int master_fd, int sig) {
    pid_t host_pgid = getpgrp();
    pid_t fg_pgrp = -1;
    if (master_fd >= 0) {
        // Forward signal to foreground process group inside PTY, never signaling host JVM group
        if (ioctl(master_fd, TIOCGPGRP, &fg_pgrp) == 0 && fg_pgrp > 1 && fg_pgrp != host_pgid) {
            kill(-fg_pgrp, sig);
        }
    }
    if (child_pid > 1) {
        pid_t child_pgid = getpgid(child_pid);
        if (child_pgid > 1 && child_pgid != host_pgid) {
            if (fg_pgrp <= 1 || fg_pgrp != child_pgid) {
                kill(-child_pgid, sig);
            }
        } else {
            kill(child_pid, sig);
        }
        if (sig != SIGWINCH) {
            kill(child_pid, sig);
        }
    }
}

static void deliver_signal_to_pty(pid_t child_pid, int master_fd, int sig) {
    if (master_fd < 0 && child_pid > 1) {
        master_fd = find_master_fd_for_pid(child_pid);
    }
    deliver_signal_to_pty_locked_or_known(child_pid, master_fd, sig);
}

static void forward_signal_to_tracked_ptys_async(int sig) {
    // Lock-free scan over atomic slots so SIGWINCH never deadlocks on g_pids_mutex.
    for (int i = 0; i < MAX_TRACKED_PIDS; i++) {
        if (__atomic_load_n(&g_tracked_sessions[i].active, __ATOMIC_ACQUIRE)
                && !__atomic_load_n(&g_tracked_sessions[i].reaped, __ATOMIC_ACQUIRE)) {
            pid_t p = (pid_t) __atomic_load_n(&g_tracked_sessions[i].pid, __ATOMIC_ACQUIRE);
            int mfd = (int) __atomic_load_n(&g_tracked_sessions[i].master_fd, __ATOMIC_ACQUIRE);
            if (p > 1 && mfd >= 0) {
                deliver_signal_to_pty_locked_or_known(p, mfd, sig);
            }
        }
    }
}

static void master_signal_handler(int sig, siginfo_t *info, void *ucontext) {
    int saved_errno = errno;

    if (sig == SIGWINCH) {
        g_pending_sigwinch = 1;
        forward_signal_to_tracked_ptys_async(SIGWINCH);
    }

    const struct sigaction *prev = NULL;
    int has_prev = 0;
    if (sig == SIGWINCH && g_has_prev_sigwinch) {
        prev = &g_prev_sigwinch;
        has_prev = 1;
    }

    if (has_prev && prev != NULL) {
        if ((prev->sa_flags & SA_SIGINFO) && prev->sa_sigaction != NULL
                && prev->sa_sigaction != master_signal_handler) {
            prev->sa_sigaction(sig, info, ucontext);
        } else if (prev->sa_handler != SIG_DFL && prev->sa_handler != SIG_IGN
                && prev->sa_handler != NULL) {
            prev->sa_handler(sig);
        }
    }

    errno = saved_errno;
}

static void install_signal_with_chain(int sig, struct sigaction *prev_out, volatile sig_atomic_t *has_prev_out) {
    struct sigaction current;
    memset(&current, 0, sizeof(current));
    if (sigaction(sig, NULL, &current) == 0) {
        if ((current.sa_flags & SA_SIGINFO) && current.sa_sigaction == master_signal_handler) {
            return;
        }
        *prev_out = current;
        *has_prev_out = 1;
    }

    struct sigaction sa;
    memset(&sa, 0, sizeof(sa));
    sa.sa_sigaction = master_signal_handler;
    sigemptyset(&sa.sa_mask);
    sa.sa_flags = SA_SIGINFO | SA_RESTART;
    sigaction(sig, &sa, NULL);
}

static void init_master_signals_once(void) {
    // Process-wide SIGINT and SIGTERM handlers are NEVER installed in the host Android
    // JVM process. Re-raising SIGINT/SIGTERM with SIG_DFL terminates the Android application.
    // Instead, terminal signals (SIGINT, SIGTERM, SIGHUP, SIGWINCH) are forwarded explicitly
    // to the child PTY foreground process group from Java JNI calls.
    install_signal_with_chain(SIGWINCH, &g_prev_sigwinch, &g_has_prev_sigwinch);
}

static void ensure_master_signal_handlers(void) {
    pthread_once(&g_signal_init_once, init_master_signals_once);
}

static void track_child_session(pid_t pid, int master_fd) {
    if (pid <= 1) return;
    pthread_mutex_lock(&g_pids_mutex);
    for (int i = 0; i < MAX_TRACKED_PIDS; i++) {
        if (!__atomic_load_n(&g_tracked_sessions[i].active, __ATOMIC_RELAXED)) {
            __atomic_store_n(&g_tracked_sessions[i].pid, (sig_atomic_t) pid, __ATOMIC_RELEASE);
            __atomic_store_n(&g_tracked_sessions[i].master_fd, (sig_atomic_t) master_fd, __ATOMIC_RELEASE);
            __atomic_store_n(&g_tracked_sessions[i].reaped, 0, __ATOMIC_RELEASE);
            __atomic_store_n(&g_tracked_sessions[i].active, 1, __ATOMIC_RELEASE);
            break;
        }
    }
    pthread_mutex_unlock(&g_pids_mutex);
}

static int is_session_active_and_not_reaped(pid_t pid) {
    if (pid <= 1) return 0;
    int ok = 0;
    pthread_mutex_lock(&g_pids_mutex);
    for (int i = 0; i < MAX_TRACKED_PIDS; i++) {
        if (g_tracked_sessions[i].active && (pid_t) g_tracked_sessions[i].pid == pid) {
            if (!g_tracked_sessions[i].reaped) {
                ok = 1;
            }
            break;
        }
    }
    pthread_mutex_unlock(&g_pids_mutex);
    return ok;
}

static pid_t find_active_unreaped_pid_for_master_fd(int master_fd) {
    if (master_fd < 0) return -1;
    pid_t pid = -1;
    pthread_mutex_lock(&g_pids_mutex);
    for (int i = 0; i < MAX_TRACKED_PIDS; i++) {
        if (g_tracked_sessions[i].active && (int) g_tracked_sessions[i].master_fd == master_fd) {
            if (!g_tracked_sessions[i].reaped) {
                pid = (pid_t) g_tracked_sessions[i].pid;
            }
            break;
        }
    }
    pthread_mutex_unlock(&g_pids_mutex);
    return pid;
}

static int find_master_fd_for_pid(pid_t pid) {
    if (pid <= 1) return -1;
    int fd = -1;
    pthread_mutex_lock(&g_pids_mutex);
    for (int i = 0; i < MAX_TRACKED_PIDS; i++) {
        if (g_tracked_sessions[i].active && (pid_t) g_tracked_sessions[i].pid == pid) {
            fd = (int) g_tracked_sessions[i].master_fd;
            break;
        }
    }
    pthread_mutex_unlock(&g_pids_mutex);
    return fd;
}

static void clear_master_fd_references(int master_fd) {
    if (master_fd < 0) return;
    pthread_mutex_lock(&g_pids_mutex);
    for (int i = 0; i < MAX_TRACKED_PIDS; i++) {
        if (g_tracked_sessions[i].active && (int) g_tracked_sessions[i].master_fd == master_fd) {
            g_tracked_sessions[i].master_fd = -1;
        }
    }
    pthread_mutex_unlock(&g_pids_mutex);
}

static void untrack_child_pid(pid_t pid) {
    if (pid <= 1) return;
    pthread_mutex_lock(&g_pids_mutex);
    for (int i = 0; i < MAX_TRACKED_PIDS; i++) {
        if (g_tracked_sessions[i].active && (pid_t) g_tracked_sessions[i].pid == pid) {
            __atomic_store_n(&g_tracked_sessions[i].active, 0, __ATOMIC_RELEASE);
            __atomic_store_n(&g_tracked_sessions[i].reaped, 1, __ATOMIC_RELEASE);
            __atomic_store_n(&g_tracked_sessions[i].master_fd, -1, __ATOMIC_RELEASE);
            __atomic_store_n(&g_tracked_sessions[i].pid, 0, __ATOMIC_RELEASE);
            break;
        }
    }
    pthread_mutex_unlock(&g_pids_mutex);
}

static void reap_tracked_zombies(void) {
    pthread_mutex_lock(&g_pids_mutex);
    for (int i = 0; i < MAX_TRACKED_PIDS; i++) {
        if (g_tracked_sessions[i].active) {
            pid_t p = (pid_t) g_tracked_sessions[i].pid;
            if (p > 1) {
                int status = 0;
                pid_t res = waitpid(p, &status, WNOHANG);
                if (res > 0 || (res < 0 && errno == ECHILD)) {
                    g_tracked_sessions[i].active = 0;
                    g_tracked_sessions[i].pid = 0;
                    g_tracked_sessions[i].master_fd = -1;
                    g_tracked_sessions[i].reaped = 1;
                }
            }
        }
    }
    pthread_mutex_unlock(&g_pids_mutex);
}

static void service_pending_master_signals(pid_t child_pid, int master_fd) {
    if (g_pending_sigwinch) {
        g_pending_sigwinch = 0;
        if (master_fd >= 0) {
            struct winsize ws;
            memset(&ws, 0, sizeof(ws));
            if (ioctl(master_fd, TIOCGWINSZ, &ws) == 0) {
                ioctl(master_fd, TIOCSWINSZ, &ws);
            }
        }
        deliver_signal_to_pty(child_pid, master_fd, SIGWINCH);
    }
}

JNIEXPORT jintArray JNICALL
Java_com_cocode_vcode_ide_core_terminal_pty_PtyBridge_createSubprocessNative(
    JNIEnv *env, jclass clazz,
    jobjectArray cmd, jstring cwd, jobjectArray envArr,
    jint rows, jint cols) {
    (void) clazz;

    if (!cmd) {
        LOGE("createSubprocessNative: cmd is null");
        return NULL;
    }

    jsize cmdLen = (*env)->GetArrayLength(env, cmd);
    if (cmdLen <= 0) {
        LOGE("createSubprocessNative: cmd is empty");
        return NULL;
    }

    char **argv = (char **) malloc(sizeof(char *) * (cmdLen + 1));
    if (!argv) return NULL;

    for (jsize i = 0; i < cmdLen; i++) {
        jstring str = (jstring) (*env)->GetObjectArrayElement(env, cmd, i);
        if (str) {
            const char *utf = (*env)->GetStringUTFChars(env, str, NULL);
            argv[i] = utf ? strdup(utf) : NULL;
            if (utf) (*env)->ReleaseStringUTFChars(env, str, utf);
            (*env)->DeleteLocalRef(env, str);
        } else {
            argv[i] = NULL;
        }
    }
    argv[cmdLen] = NULL;

    if (!argv[0]) {
        LOGE("createSubprocessNative: argv[0] is null");
        free_string_array(argv, cmdLen);
        return NULL;
    }

    char *cwdStr = NULL;
    if (cwd) {
        const char *utf = (*env)->GetStringUTFChars(env, cwd, NULL);
        if (utf) {
            cwdStr = strdup(utf);
            (*env)->ReleaseStringUTFChars(env, cwd, utf);
        }
    }

    char **envp = NULL;
    jsize envLen = 0;
    jsize envAllocLen = 0;
    if (envArr) {
        envLen = (*env)->GetArrayLength(env, envArr);
        envAllocLen = envLen;
        envp = (char **) calloc((size_t) (envLen + 1), sizeof(char *));
        if (envp) {
            jsize outIdx = 0;
            for (jsize i = 0; i < envLen; i++) {
                jstring str = (jstring) (*env)->GetObjectArrayElement(env, envArr, i);
                if (str) {
                    const char *utf = (*env)->GetStringUTFChars(env, str, NULL);
                    if (utf && strncmp(utf, "LD_PRELOAD=", 11) != 0) {
                        envp[outIdx++] = strdup(utf);
                    }
                    if (utf) (*env)->ReleaseStringUTFChars(env, str, utf);
                    (*env)->DeleteLocalRef(env, str);
                }
            }
            envp[outIdx] = NULL;
        } else {
            free_string_array(argv, cmdLen);
            if (cwdStr) free(cwdStr);
            return NULL;
        }
    } else {
        envp = (char **) malloc(sizeof(char *));
        if (envp) {
            envp[0] = NULL;
        } else {
            free_string_array(argv, cmdLen);
            if (cwdStr) free(cwdStr);
            return NULL;
        }
    }

    char *resolved_path = resolve_executable_in_parent(argv[0], envp);
    if (!resolved_path) {
        free_string_array(argv, cmdLen);
        if (cwdStr) free(cwdStr);
        if (envp) free_string_array(envp, envAllocLen);
        return NULL;
    }

    int max_fd = (int) sysconf(_SC_OPEN_MAX);
    if (max_fd < 256) max_fd = 256;
    if (max_fd > 4096) max_fd = 4096;

    struct winsize ws;
    memset(&ws, 0, sizeof(ws));
    ws.ws_row = (unsigned short) (rows > 0 ? rows : 24);
    ws.ws_col = (unsigned short) (cols > 0 ? cols : 80);

    int master = -1;
    int slave_fd = -1;
    char pts_name[64];
    memset(pts_name, 0, sizeof(pts_name));

    if (pt_open(&master, &slave_fd, pts_name, &ws) != 0) {
        LOGE("Failed to allocate PTY");
        free(resolved_path);
        free_string_array(argv, cmdLen);
        if (cwdStr) free(cwdStr);
        if (envp) free_string_array(envp, envAllocLen);
        return NULL;
    }

    // Configure PTY master signal handlers before forking so master loop catches SIGWINCH
    ensure_master_signal_handlers();

    pid_t pid = fork();
    if (pid < 0) {
        LOGE("fork() failed: %s", strerror(errno));
        close(master);
        if (slave_fd >= 0) {
            close(slave_fd);
            slave_fd = -1;
        }
        free(resolved_path);
        free_string_array(argv, cmdLen);
        if (cwdStr) free(cwdStr);
        if (envp) free_string_array(envp, envAllocLen);
        return NULL;
    }

    if (pid == 0) {
        // Child process
        // 1. Establish new session and become process group leader
        pid_t sid = setsid();

        if (ioctl(slave_fd, TIOCSCTTY, 0) < 0) {
            // Handle control terminal assignment: force-steal first, or reopen without O_NOCTTY
            if (ioctl(slave_fd, TIOCSCTTY, 1) < 0) {
                int recovered = 0;
                if (pts_name[0] != '\0') {
                    int reopened = open(pts_name, O_RDWR);
                    if (reopened >= 0) {
                        if (ioctl(reopened, TIOCSCTTY, 0) == 0 || ioctl(reopened, TIOCSCTTY, 1) == 0) {
                            if (reopened != slave_fd) {
                                dup2(reopened, slave_fd);
                                close(reopened);
                            }
                            recovered = 1;
                        } else {
                            close(reopened);
                        }
                    }
                }
                if (!recovered) {
                    const char warn[] = "\r\n[VCode Terminal] Warning: failed to attach controlling terminal (TIOCSCTTY)\r\n";
                    if (write(slave_fd, warn, sizeof(warn) - 1) < 0) {
                        // Ignore diagnostic write failures during child setup
                    }
                }
            }
        }

        // 2. Clear FD_CLOEXEC on slave and configure window dimensions + foreground process group
        fcntl(slave_fd, F_SETFD, 0);
        ioctl(slave_fd, TIOCSWINSZ, &ws);
        if (sid > 0) {
            struct sigaction ign_ttou;
            memset(&ign_ttou, 0, sizeof(ign_ttou));
            ign_ttou.sa_handler = SIG_IGN;
            sigaction(SIGTTOU, &ign_ttou, NULL);
            tcsetpgrp(slave_fd, sid);
        }

        // 3. Connect standard I/O to PTY slave
        dup2(slave_fd, STDIN_FILENO);
        dup2(slave_fd, STDOUT_FILENO);
        dup2(slave_fd, STDERR_FILENO);

        if (slave_fd > STDERR_FILENO) close(slave_fd);
        if (master > STDERR_FILENO) close(master);

        // 4. Close all inherited open file descriptors >= 3 without malloc
        close_all_inherited_fds(max_fd);

        // 5. Reset signal mask and signal handlers inherited from ART JVM
        reset_child_signals();

        // 6. Set working directory
        if (cwdStr && cwdStr[0] != '\0') {
            if (chdir(cwdStr) != 0) {
                // Ignore error if chdir fails, process will start in inherited dir
            }
        }

        // 7. Execute target program directly with pre-resolved path and clean envp
        // (zero unsetenv/putenv/execvp calls after fork).
        execve(resolved_path, argv, envp);

        // If execve fails, report using only async-signal-safe write() and exit immediately.
        int exec_errno = errno;
        const char prefix[] = "\r\n[VCode Terminal] Failed to execute ";
        const char mid[] = " (errno=";
        const char suffix[] = ")\r\n";
        write_all(STDERR_FILENO, prefix, sizeof(prefix) - 1);
        write_all(STDERR_FILENO, argv[0], safe_strlen(argv[0]));
        write_all(STDERR_FILENO, mid, sizeof(mid) - 1);
        write_int_to_fd(STDERR_FILENO, exec_errno);
        write_all(STDERR_FILENO, suffix, sizeof(suffix) - 1);
        _exit(127);
    }

    // Parent process: immediately close slave PTY and release temporary strings
    if (slave_fd >= 0) {
        close(slave_fd);
        slave_fd = -1;
    }
    free(resolved_path);
    free_string_array(argv, cmdLen);
    if (cwdStr) free(cwdStr);
    if (envp) free_string_array(envp, envAllocLen);

    jintArray result = (*env)->NewIntArray(env, 2);
    if (!result) {
        close(master);
        deliver_signal_to_pty((pid_t) pid, -1, SIGKILL);
        waitpid(pid, NULL, 0);
        return NULL;
    }

    track_child_session((pid_t) pid, master);

    jint data[2] = { (jint) pid, (jint) master };
    (*env)->SetIntArrayRegion(env, result, 0, 2, data);
    return result;
}

JNIEXPORT void JNICALL
Java_com_cocode_vcode_ide_core_terminal_pty_PtyBridge_setWindowSizeNative(
    JNIEnv *env, jclass clazz, jint fd, jint rows, jint cols) {
    (void) env;
    (void) clazz;
    if (fd >= 0 && rows > 0 && cols > 0) {
        struct winsize ws;
        memset(&ws, 0, sizeof(ws));
        ws.ws_row = (unsigned short) rows;
        ws.ws_col = (unsigned short) cols;
        if (ioctl(fd, TIOCSWINSZ, &ws) == 0) {
            pid_t child_pid = find_active_unreaped_pid_for_master_fd((int) fd);
            if (child_pid > 1) {
                deliver_signal_to_pty(child_pid, (int) fd, SIGWINCH);
            }
        }
    }
}

JNIEXPORT void JNICALL
Java_com_cocode_vcode_ide_core_terminal_pty_PtyBridge_sendSignalNative(
    JNIEnv *env, jclass clazz, jint pid, jint sig) {
    (void) env;
    (void) clazz;
    if (pid > 1) {
        if (!is_session_active_and_not_reaped((pid_t) pid)) {
            return;
        }
        int master_fd = find_master_fd_for_pid((pid_t) pid);
        deliver_signal_to_pty((pid_t) pid, master_fd, sig);

        if (sig == SIGKILL || sig == SIGTERM || sig == SIGHUP) {
            int status = 0;
            pid_t res = waitpid((pid_t) pid, &status, WNOHANG);
            if (res > 0 || (res < 0 && errno == ECHILD)) {
                untrack_child_pid((pid_t) pid);
            }
        }
    }
}

JNIEXPORT void JNICALL
Java_com_cocode_vcode_ide_core_terminal_pty_PtyBridge_destroyProcessNative(
    JNIEnv *env, jclass clazz, jint pid) {
    (void) env;
    (void) clazz;
    if (pid <= 1) return;

    if (!is_session_active_and_not_reaped((pid_t) pid)) {
        return;
    }

    int master_fd = find_master_fd_for_pid((pid_t) pid);

    // 1. Explicitly forward SIGHUP and SIGTERM to foreground process group and child process
    deliver_signal_to_pty((pid_t) pid, master_fd, SIGHUP);
    deliver_signal_to_pty((pid_t) pid, master_fd, SIGTERM);

    // 2. Poll up to 10ms (5 iterations * 2ms) to give it a chance to terminate gracefully
    int reaped = 0;
    int status = 0;
    for (int i = 0; i < 5; i++) {
        pid_t res = waitpid((pid_t) pid, &status, WNOHANG);
        if (res == (pid_t) pid || (res < 0 && errno == ECHILD)) {
            reaped = 1;
            break;
        }
        usleep(2000); // 2ms
    }

    // 3. If process hasn't exited, escalate to SIGKILL to guarantee termination
    if (!reaped) {
        if (is_session_active_and_not_reaped((pid_t) pid)) {
            deliver_signal_to_pty((pid_t) pid, master_fd, SIGKILL);
            waitpid((pid_t) pid, &status, WNOHANG);
        }
    }

    // Untrack specifically without touching global process table
    untrack_child_pid((pid_t) pid);
}

JNIEXPORT jint JNICALL
Java_com_cocode_vcode_ide_core_terminal_pty_PtyBridge_waitForNative(
    JNIEnv *env, jclass clazz, jint pid) {
    (void) env;
    (void) clazz;
    if (pid <= 1) return -1;

    ensure_master_signal_handlers();

    int status = 0;
    int master_fd = find_master_fd_for_pid((pid_t) pid);
    for (;;) {
        service_pending_master_signals((pid_t) pid, master_fd);
        if (waitpid((pid_t) pid, &status, 0) >= 0) {
            pthread_mutex_lock(&g_pids_mutex);
            for (int i = 0; i < MAX_TRACKED_PIDS; i++) {
                if (g_tracked_sessions[i].active && (pid_t) g_tracked_sessions[i].pid == (pid_t) pid) {
                    g_tracked_sessions[i].reaped = 1;
                    break;
                }
            }
            pthread_mutex_unlock(&g_pids_mutex);
            break;
        }
        if (errno == EINTR) {
            master_fd = find_master_fd_for_pid((pid_t) pid);
            service_pending_master_signals((pid_t) pid, master_fd);
            continue;
        }
        untrack_child_pid((pid_t) pid);
        return -1;
    }

    untrack_child_pid((pid_t) pid);

    if (WIFEXITED(status)) {
        return WEXITSTATUS(status);
    } else if (WIFSIGNALED(status)) {
        return 128 + WTERMSIG(status);
    }
    return status;
}

JNIEXPORT void JNICALL
Java_com_cocode_vcode_ide_core_terminal_pty_PtyBridge_closeFdNative(
    JNIEnv *env, jclass clazz, jint fd) {
    (void) env;
    (void) clazz;
    if (fd > STDERR_FILENO) {
        clear_master_fd_references((int) fd);
        close(fd);
    }
}

JNIEXPORT void JNICALL
Java_com_cocode_vcode_ide_core_terminal_pty_PtyBridge_reapZombiesNative(
    JNIEnv *env, jclass clazz) {
    (void) env;
    (void) clazz;
    reap_tracked_zombies();
}