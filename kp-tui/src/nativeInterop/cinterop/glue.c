/* What kp-tui needs of the system that Kotlin/Native cannot do safely or alike on both targets (KB S0.1). */
#include <errno.h>
#include <fcntl.h>
#include <poll.h>
#include <signal.h>
#include <time.h>
#include <unistd.h>
#ifdef __linux__
#include <sys/prctl.h>
#endif

static int kp_wake = -1;

/* A handler may do almost nothing: it writes the signal's number into the pipe, and poll wakes. */
static void kp_on_signal(int number) {
    int kept = errno;
    unsigned char byte = (unsigned char) number;
    ssize_t written = write(kp_wake, &byte, 1);
    (void) written;
    errno = kept;
}

/* From here on SIGINT and SIGTERM are bytes on a pipe. Returns the end to read, or -1. */
static int kp_signals(void) {
    int ends[2];
    if (pipe(ends) != 0) return -1;
    for (int i = 0; i < 2; i++) {
        fcntl(ends[i], F_SETFD, FD_CLOEXEC);
        fcntl(ends[i], F_SETFL, O_NONBLOCK);
    }
    kp_wake = ends[1];
    struct sigaction action;
    action.sa_handler = kp_on_signal;
    sigemptyset(&action.sa_mask);
    action.sa_flags = SA_RESTART;
    if (sigaction(SIGINT, &action, 0) != 0 || sigaction(SIGTERM, &action, 0) != 0) return -1;
    return ends[0];
}

/* Waits until one of the descriptors has something to read or has ended, and says which. A signal's EINTR is no error:
   nothing is ready then, and its byte is in the pipe at the next call. Returns -1 on any other failure. */
static int kp_poll(const int *descriptors, unsigned char *ready, int count) {
    struct pollfd watched[16];
    if (count < 1 || count > 16) return -1;
    for (int i = 0; i < count; i++) {
        watched[i].fd = descriptors[i];
        watched[i].events = POLLIN;
        watched[i].revents = 0;
    }
    int woken = poll(watched, (nfds_t) count, -1);
    if (woken < 0 && errno != EINTR) return -1;
    for (int i = 0; i < count; i++) ready[i] = woken > 0 && watched[i].revents != 0;
    return 0;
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
