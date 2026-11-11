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
#include <android/log.h>

#define TAG "VCodePty"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)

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

static void close_all_inherited_fds(void) {
#if defined(__NR_close_range)
    if (syscall(__NR_close_range, STDERR_FILENO + 1, ~0U, 0) == 0) {
        return;
    }
#endif

    // Fallback A: Iterate /proc/self/fd for fast, exact descriptor closing
    DIR *dir = opendir("/proc/self/fd");
    if (dir) {
        int dir_fd = dirfd(dir);
        struct dirent *de;
        while ((de = readdir(dir)) != NULL) {
            if (de->d_name[0] == '.') continue;
            char *endptr = NULL;
            long fd = strtol(de->d_name, &endptr, 10);
            if (endptr && *endptr == '\0') {
                if (fd > STDERR_FILENO && fd != dir_fd) {
                    close((int) fd);
                }
            }
        }
        closedir(dir);
        return;
    }

    // Fallback B: Loop through system open file limits
    int max_fd = (int) sysconf(_SC_OPEN_MAX);
    if (max_fd < 32) max_fd = 1024;
    if (max_fd > 2048) max_fd = 2048;
    for (int fd = STDERR_FILENO + 1; fd < max_fd; fd++) {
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
} TrackedPtySession;

static TrackedPtySession g_tracked_sessions[MAX_TRACKED_PIDS];
static pthread_mutex_t g_pids_mutex = PTHREAD_MUTEX_INITIALIZER;

static pthread_once_t g_signal_init_once = PTHREAD_ONCE_INIT;
static struct sigaction g_prev_sigint;
static struct sigaction g_prev_sigterm;
static struct sigaction g_prev_sigwinch;
static volatile sig_atomic_t g_has_prev_sigint = 0;
static volatile sig_atomic_t g_has_prev_sigterm = 0;
static volatile sig_atomic_t g_has_prev_sigwinch = 0;
static volatile sig_atomic_t g_pending_sigint = 0;
static volatile sig_atomic_t g_pending_sigterm = 0;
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

static void deliver_signal_to_pty(pid_t child_pid, int master_fd, int sig) {
    if (master_fd >= 0) {
        pid_t fg_pgrp = -1;
        if (ioctl(master_fd, TIOCGPGRP, &fg_pgrp) == 0 && fg_pgrp > 1) {
            kill(-fg_pgrp, sig);
        }
    }
    if (child_pid > 1) {
        kill(-child_pid, sig);
        if (sig != SIGWINCH) {
            kill(child_pid, sig);
        }
    }
}

static void forward_signal_to_tracked_ptys_async(int sig) {
    for (int i = 0; i < MAX_TRACKED_PIDS; i++) {
        if (g_tracked_sessions[i].active) {
            pid_t p = (pid_t) g_tracked_sessions[i].pid;
            int mfd = (int) g_tracked_sessions[i].master_fd;
            if (p > 1) {
                deliver_signal_to_pty(p, mfd, sig);
            }
        }
    }
}

static void master_signal_handler(int sig, siginfo_t *info, void *ucontext) {
    int saved_errno = errno;

    if (sig == SIGINT) {
        g_pending_sigint = 1;
        forward_signal_to_tracked_ptys_async(SIGINT);
    } else if (sig == SIGTERM) {
        g_pending_sigterm = 1;
        forward_signal_to_tracked_ptys_async(SIGTERM);
    } else if (sig == SIGWINCH) {
        g_pending_sigwinch = 1;
        forward_signal_to_tracked_ptys_async(SIGWINCH);
    }

    const struct sigaction *prev = NULL;
    int has_prev = 0;
    if (sig == SIGINT && g_has_prev_sigint) {
        prev = &g_prev_sigint;
        has_prev = 1;
    } else if (sig == SIGTERM && g_has_prev_sigterm) {
        prev = &g_prev_sigterm;
        has_prev = 1;
    } else if (sig == SIGWINCH && g_has_prev_sigwinch) {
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
        } else if ((sig == SIGINT || sig == SIGTERM) && prev->sa_handler == SIG_DFL) {
            sigaction(sig, prev, NULL);
            kill(getpid(), sig);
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
    install_signal_with_chain(SIGINT, &g_prev_sigint, &g_has_prev_sigint);
    install_signal_with_chain(SIGTERM, &g_prev_sigterm, &g_has_prev_sigterm);
    install_signal_with_chain(SIGWINCH, &g_prev_sigwinch, &g_has_prev_sigwinch);
}

static void ensure_master_signal_handlers(void) {
    pthread_once(&g_signal_init_once, init_master_signals_once);
}

static void track_child_session(pid_t pid, int master_fd) {
    if (pid <= 1) return;
    pthread_mutex_lock(&g_pids_mutex);
    for (int i = 0; i < MAX_TRACKED_PIDS; i++) {
        if (!g_tracked_sessions[i].active) {
            g_tracked_sessions[i].pid = (sig_atomic_t) pid;
            g_tracked_sessions[i].master_fd = (sig_atomic_t) master_fd;
            g_tracked_sessions[i].active = 1;
            break;
        }
    }
    pthread_mutex_unlock(&g_pids_mutex);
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

static pid_t find_pid_for_master_fd(int master_fd) {
    if (master_fd < 0) return -1;
    pid_t pid = -1;
    pthread_mutex_lock(&g_pids_mutex);
    for (int i = 0; i < MAX_TRACKED_PIDS; i++) {
        if (g_tracked_sessions[i].active && (int) g_tracked_sessions[i].master_fd == master_fd) {
            pid = (pid_t) g_tracked_sessions[i].pid;
            break;
        }
    }
    pthread_mutex_unlock(&g_pids_mutex);
    return pid;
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
            g_tracked_sessions[i].active = 0;
            g_tracked_sessions[i].pid = 0;
            g_tracked_sessions[i].master_fd = -1;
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
    if (g_pending_sigint) {
        g_pending_sigint = 0;
        deliver_signal_to_pty(child_pid, master_fd, SIGINT);
    }
    if (g_pending_sigterm) {
        g_pending_sigterm = 0;
        deliver_signal_to_pty(child_pid, master_fd, SIGTERM);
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
    if (envArr) {
        envLen = (*env)->GetArrayLength(env, envArr);
        envp = (char **) malloc(sizeof(char *) * (envLen + 1));
        if (envp) {
            for (jsize i = 0; i < envLen; i++) {
                jstring str = (jstring) (*env)->GetObjectArrayElement(env, envArr, i);
                if (str) {
                    const char *utf = (*env)->GetStringUTFChars(env, str, NULL);
                    envp[i] = utf ? strdup(utf) : NULL;
                    if (utf) (*env)->ReleaseStringUTFChars(env, str, utf);
                    (*env)->DeleteLocalRef(env, str);
                } else {
                    envp[i] = NULL;
                }
            }
            envp[envLen] = NULL;
        } else {
            free_string_array(argv, cmdLen);
            if (cwdStr) free(cwdStr);
            return NULL;
        }
    }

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
        free_string_array(argv, cmdLen);
        if (cwdStr) free(cwdStr);
        if (envp) free_string_array(envp, envLen);
        return NULL;
    }

    // Configure PTY master signal handlers before forking so master loop catches SIGINT/SIGTERM/SIGWINCH
    ensure_master_signal_handlers();

    pid_t pid = fork();
    if (pid < 0) {
        LOGE("fork() failed: %s", strerror(errno));
        close(master);
        close(slave_fd);
        free_string_array(argv, cmdLen);
        if (cwdStr) free(cwdStr);
        if (envp) free_string_array(envp, envLen);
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

        // 4. Close all inherited open file descriptors >= 3
        close_all_inherited_fds();

        // 5. Reset signal mask and signal handlers inherited from ART JVM
        reset_child_signals();

        // 6. Set working directory
        if (cwdStr && strlen(cwdStr) > 0) {
            if (chdir(cwdStr) != 0) {
                // Ignore error if chdir fails, process will start in inherited dir
            }
        }

        // 7. Clear host LD_PRELOAD injection
        unsetenv("LD_PRELOAD");

        // 8. Apply environment variables
        if (envp) {
            for (jsize i = 0; i < envLen; i++) {
                if (envp[i]) {
                    putenv(envp[i]);
                }
            }
        }

        // 9. Execute target program
        execvp(argv[0], argv);

        // If execvp fails:
        const char *err = strerror(errno);
        fprintf(stderr, "\r\n[VCode Terminal] Failed to execute %s: %s\r\n", argv[0], err);
        _exit(127);
    }

    // Parent process: immediately close slave PTY and release temporary strings
    close(slave_fd);
    free_string_array(argv, cmdLen);
    if (cwdStr) free(cwdStr);
    if (envp) free_string_array(envp, envLen);

    jintArray result = (*env)->NewIntArray(env, 2);
    if (!result) {
        close(master);
        kill(-pid, SIGKILL);
        kill(pid, SIGKILL);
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
            pid_t fg_pgrp = -1;
            if (ioctl(fd, TIOCGPGRP, &fg_pgrp) == 0 && fg_pgrp > 1) {
                kill(-fg_pgrp, SIGWINCH);
            } else {
                pid_t child_pid = find_pid_for_master_fd((int) fd);
                if (child_pid > 1) {
                    kill(-child_pid, SIGWINCH);
                }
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
        int master_fd = find_master_fd_for_pid((pid_t) pid);
        deliver_signal_to_pty((pid_t) pid, master_fd, sig);

        if (sig == SIGKILL || sig == SIGTERM) {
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

    int master_fd = find_master_fd_for_pid((pid_t) pid);

    // 1. Send SIGTERM to active foreground process group, session process group, and process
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
        deliver_signal_to_pty((pid_t) pid, master_fd, SIGKILL);
        waitpid((pid_t) pid, &status, WNOHANG);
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
    if (fd >= 0) {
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