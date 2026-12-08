/* Manual PTYs only. Both guest aliases and the host supervisor use this static ELF. */
#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <poll.h>
#include <signal.h>
#include <stddef.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/prctl.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <sys/wait.h>
#include <termios.h>
#include <unistd.h>

extern char **environ;
static volatile sig_atomic_t closing;
static void stop(int sig) { (void)sig; closing = 1; }

/* Two abstract sockets, no shared FIFO or capability files. A name locates, never authorizes. */
static int endpoint(const char *name, int serve) {
    struct sockaddr_un addr = {.sun_family = AF_UNIX};
    /* Use the terminal identity shared by supervisor and guest. PRoot virtualizes getuid(). */
    int n = snprintf(addr.sun_path + 1, sizeof(addr.sun_path) - 1, "helix.pty.%s.%s",
                     getenv("HELIX_TERMINAL_ID"), name);
    if (n <= 0 || (size_t)n >= sizeof(addr.sun_path) - 1) return -1;
    socklen_t len = (socklen_t)(offsetof(struct sockaddr_un, sun_path) + 1 + n);
    int fd = socket(AF_UNIX, SOCK_SEQPACKET | SOCK_CLOEXEC | (serve ? SOCK_NONBLOCK : 0), 0);
    if (fd < 0) return -1;
    if (serve ? (bind(fd, (struct sockaddr *)&addr, len) || listen(fd, 4)) :
                connect(fd, (struct sockaddr *)&addr, len)) {
        close(fd); return -1;
    }
    return fd;
}

static int client(const char *name, int argc) {
    if (argc != 1) { fprintf(stderr, "%s: only a bare interactive shell is supported\n", name); return 2; }
    if (!isatty(0) || !isatty(1) || !isatty(2) || !getenv("HELIX_TERMINAL_ID")) goto failed;
    /* The real host child shares our foreground group and receives terminal signals directly. */
    signal(SIGINT, SIG_IGN); signal(SIGQUIT, SIG_IGN);
    int fd = endpoint(name, 0);
    if (fd >= 0) {
        unsigned char code;
        ssize_t n;
        do { n = recv(fd, &code, 1, 0); } while (n < 0 && errno == EINTR);
        close(fd);
        if (n == 1) {
            if (code == 255 && strcmp(name, "rish") == 0) {
                fputs("\nrish exited with status 255. Check the Shizuku service and verify any pending command.\n", stderr);
            }
            return code;
        }
    }
failed:
    fprintf(stderr, "%s: foreground manual terminal unavailable\n", name);
    return 126;
}

static int guard_parent(pid_t parent) {
    return prctl(PR_SET_PDEATHSIG, SIGKILL) == 0 && getppid() == parent;
}

static int status_code(int status) {
    return WIFEXITED(status) ? WEXITSTATUS(status) : 128 + WTERMSIG(status);
}

static void finish(pid_t pid) {
    if (pid <= 0) return;
    kill(pid, SIGKILL);
    while (waitpid(pid, NULL, 0) < 0 && errno == EINTR) {}
}

/* Preserve the existing PTY closing handshake: deliver SIGQUIT only to a ready tracer. */
static int quit_ready(pid_t pid) {
    char path[64], line[256];
    snprintf(path, sizeof(path), "/proc/%d/status", pid);
    FILE *f = fopen(path, "re");
    if (!f) return 0;
    unsigned long long bits = 0;
    while (fgets(line, sizeof(line), f) && sscanf(line, "SigCgt: %llx", &bits) != 1) {}
    fclose(f);
    return (bits & (1ULL << (SIGQUIT - 1))) != 0;
}

static pid_t launch(int peer, char **argv, char **host_env, pid_t parent) {
    struct ucred cred;
    socklen_t len = sizeof(cred);
    if (getsockopt(peer, SOL_SOCKET, SO_PEERCRED, &cred, &len) || len != sizeof(cred) ||
        cred.uid != getuid() || getsid(cred.pid) != parent) return -1;
    pid_t group = getpgid(cred.pid);
    if (group <= 0 || group != tcgetpgrp(STDIN_FILENO)) return -1;
    pid_t pid = fork();
    if (pid != 0) return pid;
    if (!guard_parent(parent) || setpgid(0, group) || tcgetpgrp(0) != group || chdir("/")) _exit(126);
    signal(SIGQUIT, SIG_DFL); signal(SIGHUP, SIG_DFL); signal(SIGTERM, SIG_DFL);
    signal(SIGINT, SIG_DFL); signal(SIGTTOU, SIG_DFL);
    execve(argv[0], argv, host_env);
    perror("Android terminal command"); _exit(127);
}

/* Arguments: counted clean environment, counted su argv, counted rish argv, PRoot argv. */
static char **take_vector(int *argc, char ***argv) {
    if (*argc < 2) return NULL;
    char *end;
    long n = strtol(**argv, &end, 10);
    if (*end || n < 1 || n >= *argc - 1) return NULL;
    char **out = calloc((size_t)n + 1, sizeof(*out));
    if (!out) return NULL;
    memcpy(out, *argv + 1, (size_t)n * sizeof(*out));
    *argv += 1 + n; *argc -= 1 + (int)n;
    return out;
}

static int serve(int argc, char **argv) {
    char **host_env = take_vector(&argc, &argv);
    char **commands[] = {NULL, NULL};
    commands[0] = take_vector(&argc, &argv);
    commands[1] = take_vector(&argc, &argv);
    if (!host_env || !commands[0] || !commands[1] || argc < 1 || !getenv("HELIX_TERMINAL_ID")) return 126;
    struct pollfd fds[] = {{endpoint("su", 1), POLLIN, 0}, {endpoint("rish", 1), POLLIN, 0}, {-1, 0, 0}};
    if (fds[0].fd < 0 || fds[1].fd < 0) { perror("manual terminal endpoint"); return 126; }
    pid_t parent = getpid();
    signal(SIGQUIT, stop); signal(SIGTERM, stop); signal(SIGHUP, stop); signal(SIGINT, SIG_IGN);
    signal(SIGTTOU, SIG_IGN); /* supervisor restores foreground job's termios */
    pid_t tracer = fork();
    if (tracer == 0) {
        if (!guard_parent(parent)) _exit(126);
        signal(SIGQUIT, SIG_DFL); signal(SIGTERM, SIG_DFL); signal(SIGHUP, SIG_DFL); signal(SIGINT, SIG_DFL); signal(SIGTTOU, SIG_DFL);
        execve(argv[0], argv, environ); perror("PRoot"); _exit(127);
    }
    if (tracer < 0) return 126;
    pid_t host = -1;
    int quit_sent = 0, uncertain = 0, status = 0;
    struct termios saved;
    for (;;) {
        pid_t result = waitpid(tracer, &status, WNOHANG);
        if (result == tracer) break;
        if (result < 0 && errno != EINTR) goto lost;
        if (closing && !quit_sent && quit_ready(tracer)) quit_sent = kill(tracer, SIGQUIT) == 0;
        if (host > 0) {
            int hs;
            result = waitpid(host, &hs, WNOHANG);
            if (result == host) {
                unsigned char code = (unsigned char)status_code(hs);
                if (!WIFEXITED(hs)) uncertain = 1;
                host = -1;
                tcsetattr(0, TCSANOW, &saved);
                send(fds[2].fd, &code, 1, MSG_NOSIGNAL);
                close(fds[2].fd); fds[2].fd = -1;
            } else if (result < 0 && errno != EINTR) goto lost;
        }
        int count = poll(fds, 3, 50);
        if (count < 0 && errno != EINTR) goto lost;
        if (count <= 0) continue;
        if (fds[2].revents) {
            uncertain = 1; /* Lost guest before a normal host completion. */
            finish(host); host = -1; tcsetattr(0, TCSANOW, &saved);
            close(fds[2].fd); fds[2].fd = -1;
        }
        for (int i = 0; i < 2; i++) {
            if (!(fds[i].revents & POLLIN)) continue;
            int fd = accept4(fds[i].fd, NULL, NULL, SOCK_CLOEXEC | SOCK_NONBLOCK);
            if (fd < 0) continue;
            if (host < 0 && !closing && tcgetattr(0, &saved) == 0) {
                host = launch(fd, commands[i], host_env, parent);
                if (host > 0) { fds[2].fd = fd; continue; }
            }
            close(fd);
        }
    }
    finish(host);
    if (!uncertain && host < 0 && WIFEXITED(status)) return WEXITSTATUS(status);
    /* Forced local client termination cannot attest remote root/Shizuku completion.
     * Signal exit uses the existing PTY UNKNOWN path, not a normal stopped-tree receipt. */
    kill(parent, SIGKILL); return 126;
lost:
    finish(host); finish(tracer); kill(parent, SIGKILL); return 126;
}

int main(int argc, char **argv) {
    const char *base = strrchr(argv[0], '/'); base = base ? base + 1 : argv[0];
    if (strcmp(base, "su") == 0 || strcmp(base, "rish") == 0) return client(base, argc);
    if (argc < 2 || strcmp(argv[1], "--manual-pty") != 0) return 2;
    return serve(argc - 2, argv + 2);
}
