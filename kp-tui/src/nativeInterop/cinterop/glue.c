/* What kp-tui needs of the system that Kotlin/Native cannot do safely or alike on both targets (KB S0.1, S1.2). */
#include <errno.h>
#include <fcntl.h>
#include <poll.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/stat.h>
#include <sys/wait.h>
#include <time.h>
#include <unistd.h>
#ifdef __linux__
#include <sys/prctl.h>
#else
#include <mach-o/dyld.h>
#endif

static int kp_wake = -1;

/* The signals this program is woken by: to leave, the terminal's hangup and new size, a child that ended. */
static const int kp_heard[] = {SIGINT, SIGTERM, SIGHUP, SIGWINCH, SIGCHLD};
enum { KP_HEARD = sizeof kp_heard / sizeof kp_heard[0] };

/* A handler may do almost nothing: it writes the signal's number into the pipe, and poll wakes. */
static void kp_on_signal(int number) {
    int kept = errno;
    unsigned char byte = (unsigned char) number;
    ssize_t written = write(kp_wake, &byte, 1);
    (void) written;
    errno = kept;
}

/* A pipe that no program started from here on inherits. */
static int kp_pipe(int *ends) {
    if (pipe(ends) != 0) return -1;
    for (int i = 0; i < 2; i++) fcntl(ends[i], F_SETFD, FD_CLOEXEC);
    return 0;
}

/* From here on the signals of kp_heard are bytes on a pipe, and a reader that went away is a failed write. Returns the end
   to read, or -1. */
static int kp_signals(void) {
    int ends[2];
    if (kp_pipe(ends) != 0) return -1;
    for (int i = 0; i < 2; i++) fcntl(ends[i], F_SETFL, O_NONBLOCK);
    kp_wake = ends[1];
    struct sigaction action;
    action.sa_handler = kp_on_signal;
    sigemptyset(&action.sa_mask);
    action.sa_flags = SA_RESTART;
    for (int i = 0; i < KP_HEARD; i++) if (sigaction(kp_heard[i], &action, 0) != 0) return -1;
    signal(SIGPIPE, SIG_IGN);
    return ends[0];
}

/* Waits until one of the descriptors has something to read or has ended, at most so many milliseconds, and says which. A
   signal's EINTR is no error: nothing is ready then, and its byte is in the pipe at the next call. Returns -1 on any other
   failure. */
static int kp_poll(const int *descriptors, unsigned char *ready, int count, int milliseconds) {
    struct pollfd watched[256];
    if (count < 1 || count > 256) return -1;
    for (int i = 0; i < count; i++) {
        watched[i].fd = descriptors[i];
        watched[i].events = POLLIN;
        watched[i].revents = 0;
    }
    int woken = poll(watched, (nfds_t) count, milliseconds);
    if (woken < 0 && errno != EINTR) return -1;
    for (int i = 0; i < count; i++) ready[i] = woken > 0 && watched[i].revents != 0;
    return 0;
}

/* How many bytes there are to read; 0 or -1 when poll says that something is there and it is the end. */
static int kp_waiting(int descriptor) {
    int bytes = 0;
    return ioctl(descriptor, FIONREAD, &bytes) == 0 ? bytes : -1;
}

/* In the new process, before the program: its signals are the system's again. */
static void kp_unheard(void) {
    for (int i = 0; i < KP_HEARD; i++) signal(kp_heard[i], SIG_DFL);
    signal(SIGPIPE, SIG_DFL);
}

/* The program does not start: said on its error stream. Only what may be called after a fork is called here. */
static void kp_unstarted(const char *name) {
    const char *why = errno == ENOENT ? ": there is no such program\n" : errno == EACCES ? ": it may not be run\n" : ": it cannot be started\n";
    ssize_t written = write(2, "kp-tui: ", 8);
    written = write(2, name, strlen(name));
    written = write(2, why, strlen(why));
    (void) written;
    _exit(127);
}

/* Starts the program of these words with a pipe on each of its three streams and one on descriptor 3, in a session of its
   own: it has no terminal. The ends that stay here are, in this order: its input, its output, its errors, descriptor 3; the
   two to read never wait. Returns its number, or -1. */
static int kp_start(char **words, int *ends) {
    int pipes[4][2];
    for (int i = 0; i < 4; i++) {
        if (kp_pipe(pipes[i]) == 0) continue;
        while (i-- > 0) { close(pipes[i][0]); close(pipes[i][1]); }
        return -1;
    }
    const int its[4] = {pipes[0][0], pipes[1][1], pipes[2][1], pipes[3][0]};
    const int ours[4] = {pipes[0][1], pipes[1][0], pipes[2][0], pipes[3][1]};
    int number = fork();
    if (number == 0) {
        kp_unheard();
        setsid();
        /* The pipes were made in this order, the lowest descriptors first: none is written over before it is used. */
        for (int i = 0; i < 4; i++) if (its[i] == i) fcntl(i, F_SETFD, 0); else dup2(its[i], i);
        execvp(words[0], words);
        kp_unstarted(words[0]);
    }
    for (int i = 0; i < 4; i++) {
        close(its[i]);
        if (number < 0) close(ours[i]); else ends[i] = ours[i];
    }
    if (number > 0) for (int i = 1; i < 3; i++) fcntl(ours[i], F_SETFL, O_NONBLOCK);
    return number;
}

/* The exit of a child, 128 and the signal's number when one ended it; -1 while it runs. */
static int kp_ended(int number, int wait) {
    int status = 0, found;
    do found = waitpid(number, &status, wait ? 0 : WNOHANG); while (found < 0 && errno == EINTR);
    if (found == 0) return -1;
    if (found < 0) return 127;
    return WIFEXITED(status) ? WEXITSTATUS(status) : 128 + WTERMSIG(status);
}

/* Whether descriptor 3 is open: the guard's form is this program's own and nobody types it. */
static int kp_is_guard(void) { return fcntl(3, F_GETFD) >= 0; }

/* The guard: runs the program of these words on its own three streams, and gives its exit. When the other end of descriptor 3
   closes, whoever started the guard is gone, however it ended: the program is ended then, with all it has started in its
   process group. It has half a second to go by itself. */
static int kp_guard(char **words) {
    fcntl(3, F_SETFD, FD_CLOEXEC);
    int watched[2] = {3, kp_signals()};
    if (watched[1] < 0) return 127;
    int number = fork();
    if (number < 0) return 127;
    if (number == 0) {
        kp_unheard();
        setpgid(0, 0);
        execvp(words[0], words);
        kp_unstarted(words[0]);
    }
    setpgid(number, number);
    while (1) {
        unsigned char ready[2], bytes[64];
        if (kp_poll(watched, ready, 2, -1) != 0) break;
        ssize_t count = ready[1] ? read(watched[1], bytes, sizeof bytes) : 0;
        int code = kp_ended(number, 0);
        if (code >= 0) return code;
        int leave = ready[0];
        for (ssize_t i = 0; i < count; i++) if (bytes[i] == SIGTERM || bytes[i] == SIGHUP || bytes[i] == SIGINT) leave = 1;
        if (leave) break;
    }
    kill(-number, SIGTERM);
    int code = -1;
    for (int tenths = 0; tenths < 5 && (code = kp_ended(number, 0)) < 0; tenths++) usleep(100000);
    kill(-number, SIGKILL);
    return code >= 0 ? code : kp_ended(number, 1);
}

/* The path of this program's own file. */
static int kp_self(char *path, int size) {
#ifdef __linux__
    return snprintf(path, (size_t) size, "/proc/self/exe") < size ? 0 : -1;
#else
    uint32_t room = (uint32_t) size;
    return _NSGetExecutablePath(path, &room);
#endif
}

/* The user's own folder for what lives as long as he is signed in, without its last slash: macOS's temporary folder of the
   user, Linux's runtime folder. -1 when there is none that is his and closed to everybody else. */
static int kp_folder(char *path, int size) {
#ifdef __linux__
    const char *given = getenv("XDG_RUNTIME_DIR");
    int length = given && *given ? snprintf(path, (size_t) size, "%s", given) : snprintf(path, (size_t) size, "/run/user/%u", (unsigned) getuid());
#else
    int length = (int) confstr(_CS_DARWIN_USER_TEMP_DIR, path, (size_t) size) - 1;
#endif
    if (length < 1 || length >= size || path[0] != '/') return -1;
    while (length > 1 && path[length - 1] == '/') path[--length] = 0;
    struct stat folder;
    return stat(path, &folder) == 0 && S_ISDIR(folder.st_mode) && folder.st_uid == getuid() && (folder.st_mode & 077) == 0 ? 0 : -1;
}

/* Milliseconds from some moment in the past. The clock runs on while the machine sleeps: what was heard before it slept is old
   when it wakes. */
static long long kp_clock(void) {
    struct timespec now;
#ifdef __linux__
    clock_gettime(CLOCK_BOOTTIME, &now);
#else
    clock_gettime(CLOCK_MONOTONIC_RAW, &now);
#endif
    return (long long) now.tv_sec * 1000 + now.tv_nsec / 1000000;
}

/* Linux: no other process of the same user reads this one's memory or its descriptors through /proc. macOS has no call of
   that meaning, and no /proc. */
static void kp_not_dumpable(void) {
#ifdef __linux__
    prctl(PR_SET_DUMPABLE, 0, 0, 0, 0);
#endif
}

/* The seconds local time is ahead of UTC at an instant, by the machine's time zone or TZ; 0 when it has none for it. */
static int kp_offset(long long at) {
    time_t instant = (time_t) at;
    struct tm local;
    return localtime_r(&instant, &local) ? (int) local.tm_gmtoff : 0;
}
