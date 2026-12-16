#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <poll.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/prctl.h>
#include <sys/types.h>
#include <sys/wait.h>
#include <termios.h>
#include <time.h>
#include <unistd.h>

extern char **environ;

enum {
    EXIT_PTY_USAGE = 64,
    EXIT_PTY_PROTOCOL_ERROR = 65,
    EXIT_PTY_INTERNAL_FAILURE = 71,
    EXIT_PTY_EXEC_FAILURE = 127
};

static volatile sig_atomic_t stop_signal;

static void signal_received(int signal_number) {
    if (signal_number != SIGCHLD) stop_signal = signal_number;
}

/*
 * 子进程只保留运行终端所必需的最小环境。调用链（su/sh）可能带着 LD_PRELOAD、
 * LD_LIBRARY_PATH 等注入变量，原样带入 exec 会污染目标程序；ETA_PROCESS_OWNER
 * 是 Kotlin 侧追踪进程归属的令牌，必须保留。
 */
static const char *const ETA_PTY_ENV_ALLOWLIST[] = {
    "PATH", "HOME", "TERM", "LANG", "TMPDIR", "USER", "SHELL", "ETA_PROCESS_OWNER",
    /* Android 运行时定位系统组件所需，非注入面，保留以免终端内的 am/cmd 等命令失效。 */
    "ANDROID_ROOT", "ANDROID_DATA", "ANDROID_ART_ROOT", "ANDROID_I18N_ROOT",
    "ANDROID_TZDATA_ROOT", "ANDROID_RUNTIME_ROOT", "ANDROID_STORAGE", "EXTERNAL_STORAGE"
};

#define ETA_PTY_ENV_ALLOWLIST_SIZE (sizeof(ETA_PTY_ENV_ALLOWLIST) / sizeof(ETA_PTY_ENV_ALLOWLIST[0]))

static int environment_name_allowed(const char *entry, size_t name_length) {
    for (size_t index = 0; index < ETA_PTY_ENV_ALLOWLIST_SIZE; ++index) {
        const char *allowed = ETA_PTY_ENV_ALLOWLIST[index];
        if (strlen(allowed) == name_length && !memcmp(allowed, entry, name_length)) return 1;
    }
    return 0;
}

/*
 * 仅保留白名单变量：原地压缩 environ 指针数组（target <= source，不会越界），
 * 无需 malloc，适合 fork 后的子进程。
 */
static void sanitize_environment(void) {
    if (!environ) return;
    size_t source = 0;
    size_t target = 0;
    while (environ[source]) {
        const char *entry = environ[source];
        const char *equals = strchr(entry, '=');
        if (equals && environment_name_allowed(entry, (size_t)(equals - entry)))
            environ[target++] = environ[source];
        ++source;
    }
    environ[target] = NULL;
}

/* 阻塞写：仅用于 stdout 等本地输出；master 必须走 write_master_all 以免挂住输入线程。 */
static int write_all(int descriptor, const void *data, size_t size) {
    const unsigned char *bytes = data;
    while (size && !stop_signal) {
        ssize_t written = write(descriptor, bytes, size);
        if (written < 0) {
            if (errno == EINTR) continue;
            return -1;
        }
        if (!written) return -1;
        bytes += written;
        size -= (size_t)written;
    }
    return size ? -1 : 0;
}

#define ETA_PTY_WRITE_CHUNK 1024
#define ETA_PTY_WRITE_POLL_TIMEOUT_MS 50

/*
 * master 写入：非阻塞 + 分块 + POLLOUT 短超时轮询。子进程不读 stdin 时写端会长期
 * 不可写，阻塞式 write 会卡死 frame_reader，导致退出信号无法被及时响应；这里每次
 * 最多等 50ms 就回到循环顶部检查 stop_signal。子进程退出后内核以 EIO 结束写入。
 */
static int write_master_all(int master, const void *data, size_t size) {
    const unsigned char *bytes = data;
    while (size && !stop_signal) {
        size_t chunk = size < ETA_PTY_WRITE_CHUNK ? size : ETA_PTY_WRITE_CHUNK;
        ssize_t written = write(master, bytes, chunk);
        if (written > 0) {
            bytes += written;
            size -= (size_t)written;
            continue;
        }
        if (written < 0 && errno == EINTR) continue;
        if (written < 0 && (errno == EAGAIN || errno == EWOULDBLOCK)) {
            struct pollfd writable = {.fd = master, .events = POLLOUT};
            int ready = poll(&writable, 1, ETA_PTY_WRITE_POLL_TIMEOUT_MS);
            if (ready < 0) {
                if (errno == EINTR) continue;
                return -1;
            }
            /* 超时无事件：回到循环顶部检查 stop_signal 后再等。 */
            if (!ready) continue;
            if (writable.revents & (POLLERR | POLLHUP | POLLNVAL)) return -1;
            continue;
        }
        return -1;
    }
    return size ? -1 : 0;
}

static int set_nonblocking(int descriptor) {
    int flags = fcntl(descriptor, F_GETFL);
    if (flags < 0) return -1;
    if (flags & O_NONBLOCK) return 0;
    return fcntl(descriptor, F_SETFL, flags | O_NONBLOCK) < 0 ? -1 : 0;
}

/*
 * stdin 关闭时向终端补一个 EOF 字节属于尽力而为：子进程不读 stdin 时写端可能长期
 * 不可写，不能因此把收尾流程永久挂住，最多等几个短周期后放弃（master 稍后关闭）。
 */
static void write_master_eof(int master) {
    const unsigned char eof = 4;
    for (int attempt = 0; attempt < 5 && !stop_signal; ++attempt) {
        ssize_t written = write(master, &eof, 1);
        if (written == 1) return;
        if (written < 0 && errno == EINTR) continue;
        if (written < 0 && errno != EAGAIN && errno != EWOULDBLOCK) return;
        struct pollfd writable = {.fd = master, .events = POLLOUT};
        int ready = poll(&writable, 1, ETA_PTY_WRITE_POLL_TIMEOUT_MS);
        if (ready < 0 && errno != EINTR) return;
        if (ready > 0 && (writable.revents & (POLLERR | POLLHUP | POLLNVAL))) return;
    }
}

static int dimension_value(unsigned long value) {
    return value >= 1 && value <= 1000 ? (int)value : -1;
}

static int dimension(const char *value) {
    char *end;
    errno = 0;
    long parsed = strtol(value, &end, 10);
    if (errno || *end || end == value || parsed < 0) return -1;
    return dimension_value((unsigned long)parsed);
}

/*
 * 标准输入是调用方唯一的写入通道，按帧区分终端字节与控制消息：
 * 帧头为 1 字节类型 + 2 字节大端长度。数据帧原样写入 master；
 * 尺寸帧载荷为大端 rows、cols 各 2 字节，由内核向前台进程组发送 SIGWINCH。
 * 未知类型按长度跳过，保持协议可扩展。
 */
enum { FRAME_DATA = 0, FRAME_RESIZE = 1, FRAME_HEADER_SIZE = 3, RESIZE_PAYLOAD_SIZE = 4 };

/* 与 Kotlin 侧 PtyInputFrames.MAX_PAYLOAD 对齐，超过即视为损坏或恶意帧。 */
#define ETA_PTY_MAX_FRAME_PAYLOAD 4096

struct frame_reader {
    unsigned char header[FRAME_HEADER_SIZE];
    size_t header_size;
    unsigned char type;
    size_t remaining;
    unsigned char control[RESIZE_PAYLOAD_SIZE];
    size_t control_size;
};

/*
 * 返回值：0 成功；-1 帧内尺寸非法（协议违规，调用方必须终止会话）；
 * -2 内核 ioctl(TIOCSWINSZ) 失败（记录后保留旧尺寸，不升级为协议错误）。
 */
static int apply_resize(int master, const unsigned char *payload) {
    int rows = dimension_value(((unsigned)payload[0] << 8) | payload[1]);
    int columns = dimension_value(((unsigned)payload[2] << 8) | payload[3]);
    if (rows < 0 || columns < 0) {
        fprintf(stderr, "ETA_PTY_RESIZE_INVALID rows=%d columns=%d\n", rows, columns);
        return -1;
    }
    struct winsize size = {.ws_row = (unsigned short)rows, .ws_col = (unsigned short)columns};
    while (ioctl(master, TIOCSWINSZ, &size) < 0) {
        if (errno == EINTR) continue;
        fprintf(stderr, "ETA_PTY_RESIZE_FAILED errno=%d\n", errno);
        return -2;
    }
    return 0;
}

/* 帧长上限 + 尺寸帧必须是完整 4 字节载荷，避免半截尺寸被静默丢弃。 */
static int frame_length_allowed(unsigned char type, size_t length) {
    if (length > (size_t)ETA_PTY_MAX_FRAME_PAYLOAD) return 0;
    if (type == FRAME_RESIZE && length != RESIZE_PAYLOAD_SIZE) return 0;
    return 1;
}

/*
 * 返回值：0 正常；-1 帧协议违规（长度超限、尺寸帧载荷非法或尺寸越界），调用方应
 * 终止会话；-2 写入 master 失败。内核 ioctl 失败只记录并保留旧尺寸，不中断终端。
 */
static int consume_input(struct frame_reader *reader, int master, const unsigned char *bytes, size_t size) {
    while (size) {
        if (reader->header_size < FRAME_HEADER_SIZE) {
            reader->header[reader->header_size++] = *bytes++;
            size--;
            if (reader->header_size == FRAME_HEADER_SIZE) {
                reader->type = reader->header[0];
                size_t length = ((size_t)reader->header[1] << 8) | reader->header[2];
                if (!frame_length_allowed(reader->type, length)) {
                    fprintf(stderr,
                            "ETA_PTY_FRAME_REJECTED type=%u length=%zu limit=%d\n",
                            (unsigned)reader->type,
                            length,
                            ETA_PTY_MAX_FRAME_PAYLOAD);
                    return -1;
                }
                reader->remaining = length;
                reader->control_size = 0;
            }
        } else {
            size_t chunk = reader->remaining < size ? reader->remaining : size;
            if (reader->type == FRAME_DATA) {
                if (write_master_all(master, bytes, chunk)) return -2;
            } else if (reader->type == FRAME_RESIZE) {
                for (size_t index = 0; index < chunk; ++index) {
                    if (reader->control_size < RESIZE_PAYLOAD_SIZE)
                        reader->control[reader->control_size++] = bytes[index];
                }
            }
            bytes += chunk;
            size -= chunk;
            reader->remaining -= chunk;
        }
        if (reader->header_size == FRAME_HEADER_SIZE && !reader->remaining) {
            if (reader->type == FRAME_RESIZE && reader->control_size == RESIZE_PAYLOAD_SIZE &&
                apply_resize(master, reader->control) == -1)
                return -1;
            reader->header_size = 0;
        }
    }
    return 0;
}

/*
 * stdin 流中途 EOF 的半帧校验：帧头只读到一部分，或载荷未读满即断流，
 * 都是截断的协议帧，必须按协议违规终止，不能当作正常 EOF。
 */
static int frame_stream_truncated(const struct frame_reader *reader) {
    /* 部分帧头，或帧头已齐但载荷未读满（header_size==3 且 remaining==0 是完整的空帧）。 */
    if (reader->header_size > 0 && reader->header_size < FRAME_HEADER_SIZE) return 1;
    return reader->header_size == FRAME_HEADER_SIZE && reader->remaining > 0;
}

static void terminate_group(pid_t child) {
    /* 会话首进程退出后仍清理组内后台作业，避免关闭终端留下执行中的子进程。 */
    /* child == 1 时 kill(-1, ...) 会向系统内所有进程广播信号，必须严格排除。 */
    if (child <= 1) return;
    /* 先礼后兵：SIGTERM 给组内进程清理机会，短暂等待后再 SIGKILL 兜底。 */
    if (kill(-child, SIGTERM) < 0 && errno != ESRCH)
        fprintf(stderr, "ETA_PTY_KILL_TERM_FAILED errno=%d\n", errno);
    if (kill(child, SIGTERM) < 0 && errno != ESRCH)
        fprintf(stderr, "ETA_PTY_KILL_TERM_FAILED errno=%d\n", errno);
    struct timespec delay = {.tv_sec = 0, .tv_nsec = 100000000};
    while (nanosleep(&delay, &delay) < 0 && errno == EINTR) {}
    if (kill(-child, SIGKILL) < 0 && errno != ESRCH)
        fprintf(stderr, "ETA_PTY_KILL_KILL_FAILED errno=%d\n", errno);
    if (kill(child, SIGKILL) < 0 && errno != ESRCH)
        fprintf(stderr, "ETA_PTY_KILL_KILL_FAILED errno=%d\n", errno);
}

/*
 * 回收子进程：先有界轮询，SIGKILL 生效后通常几十毫秒内即可回收；若轮询用尽仍未
 * 退出，再做一次阻塞 waitpid（EINTR 重试）完成最终回收，确保退出前不遗留僵尸。
 */
static int reap_child(pid_t child, int *status) {
    if (child <= 1) return 0;
    for (int attempt = 0; attempt < 150; ++attempt) {
        pid_t waited = waitpid(child, status, WNOHANG);
        if (waited == child) return 1;
        if (waited < 0) {
            if (errno == EINTR) continue;
            return 0;
        }
        usleep(20000);
    }
    fprintf(stderr, "ETA_PTY_REAP_BLOCKING\n");
    pid_t waited;
    do {
        waited = waitpid(child, status, 0);
    } while (waited < 0 && errno == EINTR);
    return waited == child;
}

int main(int argc, char **argv) {
    if (argc < 5 || strcmp(argv[3], "--")) {
        fprintf(stderr, "ETA_PTY_INVALID_ARGUMENT\n");
        return EXIT_PTY_USAGE;
    }
    int rows = dimension(argv[1]);
    int columns = dimension(argv[2]);
    if (rows < 0 || columns < 0) {
        fprintf(stderr, "ETA_PTY_INVALID_SIZE\n");
        return EXIT_PTY_USAGE;
    }
    struct sigaction action = {0};
    action.sa_handler = signal_received;
    sigemptyset(&action.sa_mask);
    sigaction(SIGTERM, &action, NULL);
    sigaction(SIGHUP, &action, NULL);
    sigaction(SIGINT, &action, NULL);
    sigaction(SIGCHLD, &action, NULL);
    signal(SIGPIPE, SIG_IGN);

    /* 父进程可能在注册死亡信号前退出，注册后再核对一次以封闭竞态。 */
    pid_t parent = getppid();
    if (prctl(PR_SET_PDEATHSIG, SIGTERM) < 0 || parent == 1 || getppid() != parent)
        return EXIT_PTY_INTERNAL_FAILURE;
    int master = posix_openpt(O_RDWR | O_NOCTTY | O_CLOEXEC);
    if (master < 0 || grantpt(master) < 0 || unlockpt(master) < 0) {
        fprintf(stderr, "ETA_PTY_OPEN_FAILED\n");
        if (master >= 0) close(master);
        return EXIT_PTY_INTERNAL_FAILURE;
    }
    if (set_nonblocking(master) < 0) {
        fprintf(stderr, "ETA_PTY_NONBLOCK_FAILED errno=%d\n", errno);
        close(master);
        return EXIT_PTY_INTERNAL_FAILURE;
    }
    char slave_name[256];
    if (ptsname_r(master, slave_name, sizeof(slave_name))) {
        close(master);
        return EXIT_PTY_INTERNAL_FAILURE;
    }
    struct winsize size = {.ws_row = (unsigned short)rows, .ws_col = (unsigned short)columns};
    while (ioctl(master, TIOCSWINSZ, &size) < 0) {
        if (errno == EINTR) continue;
        fprintf(stderr, "ETA_PTY_RESIZE_FAILED errno=%d\n", errno);
        close(master);
        return EXIT_PTY_INTERNAL_FAILURE;
    }
    pid_t child = fork();
    if (child < 0) {
        close(master);
        return EXIT_PTY_INTERNAL_FAILURE;
    }
    if (!child) {
        pid_t wrapper = getppid();
        signal(SIGTERM, SIG_DFL);
        signal(SIGHUP, SIG_DFL);
        signal(SIGINT, SIG_DFL);
        signal(SIGCHLD, SIG_DFL);
        signal(SIGPIPE, SIG_DFL);
        if (prctl(PR_SET_PDEATHSIG, SIGHUP) < 0 || wrapper == 1 || getppid() != wrapper)
            _exit(EXIT_PTY_INTERNAL_FAILURE);
        if (setsid() < 0) _exit(EXIT_PTY_INTERNAL_FAILURE);
        int slave = open(slave_name, O_RDWR | O_NOCTTY);
        if (slave < 0) _exit(EXIT_PTY_INTERNAL_FAILURE);
        /* 会话首进程无控制终端，TIOCSCTTY 显式接管；失败即无法交付终端语义，必须退出。 */
        while (ioctl(slave, TIOCSCTTY, 0) < 0) {
            if (errno == EINTR) continue;
            fprintf(stderr, "ETA_PTY_CTTY_FAILED errno=%d\n", errno);
            _exit(EXIT_PTY_INTERNAL_FAILURE);
        }
        if (dup2(slave, STDIN_FILENO) < 0 || dup2(slave, STDOUT_FILENO) < 0 ||
            dup2(slave, STDERR_FILENO) < 0) _exit(EXIT_PTY_INTERNAL_FAILURE);
        if (slave > STDERR_FILENO) close(slave);
        close(master);
        sanitize_environment();
        execvp(argv[4], &argv[4]);
        fprintf(stderr, "ETA_PTY_EXEC_FAILED errno=%d\n", errno);
        _exit(EXIT_PTY_EXEC_FAILURE);
    }

    int status = 0;
    int child_exited = 0;
    int input_open = 1;
    int protocol_error = 0;
    struct frame_reader reader = {0};
    unsigned char buffer[8192];
    while (!stop_signal) {
        /* 先观察退出、最后再回收，清理进程组期间不会复用会话首进程的 PID。 */
        siginfo_t child_info = {0};
        if (!child_exited && !waitid(P_PID, child, &child_info, WEXITED | WNOHANG | WNOWAIT)
            && child_info.si_pid == child) child_exited = 1;
        struct pollfd descriptors[2] = {
            {.fd = master, .events = POLLIN},
            {.fd = input_open && !child_exited ? STDIN_FILENO : -1, .events = POLLIN}
        };
        int ready = poll(descriptors, 2, child_exited ? 0 : 250);
        if (ready < 0) {
            if (errno == EINTR) continue;
            break;
        }
        if (!ready && child_exited) break;
        if (descriptors[0].revents & (POLLIN | POLLHUP | POLLERR)) {
            ssize_t read_size = read(master, buffer, sizeof(buffer));
            if (read_size < 0 && (errno == EINTR || errno == EAGAIN || errno == EWOULDBLOCK))
                continue;
            if (read_size <= 0 || write_all(STDOUT_FILENO, buffer, (size_t)read_size)) break;
        }
        if (descriptors[1].revents & (POLLIN | POLLHUP | POLLERR)) {
            ssize_t read_size = read(STDIN_FILENO, buffer, sizeof(buffer));
            if (read_size < 0 && errno == EINTR) continue;
            if (read_size <= 0) {
                if (frame_stream_truncated(&reader)) {
                    fprintf(stderr,
                            "ETA_PTY_FRAME_TRUNCATED header=%zu remaining=%zu\n",
                            reader.header_size,
                            reader.remaining);
                    protocol_error = 1;
                    break;
                }
                /* 输入管道关闭按终端 EOF 处理，仍读取最后一批输出。 */
                write_master_eof(master);
                input_open = 0;
            } else {
                int consumed = consume_input(&reader, master, buffer, (size_t)read_size);
                if (consumed < 0) {
                    /* -1：帧超限/尺寸帧非法（协议违规）；-2：写 master 失败。 */
                    protocol_error = consumed == -1;
                    break;
                }
            }
        }
    }
    close(master);
    terminate_group(child);
    int reaped = reap_child(child, &status);
    if (stop_signal) return 128 + stop_signal;
    if (!reaped) return EXIT_PTY_INTERNAL_FAILURE;
    if (protocol_error) return EXIT_PTY_PROTOCOL_ERROR;
    if (WIFEXITED(status)) return WEXITSTATUS(status);
    if (WIFSIGNALED(status)) return 128 + WTERMSIG(status);
    if (WIFSTOPPED(status)) return 128 + WSTOPSIG(status);
    return EXIT_PTY_INTERNAL_FAILURE;
}
