/*
 * Blood 0.0.30's std links `copy_file_range` on every Linux-tagged target, including
 * Android, but bionic's NDK API 28 stub library predates the symbol. This shim gives the
 * aarch64-linux-android build a plain read/write implementation. Empty on other hosts.
 */
#if defined(__ANDROID__)
#include <stddef.h>
#include <stdint.h>
#include <sys/types.h>
#include <unistd.h>

long copy_file_range(int fd_in, int64_t *off_in, int fd_out, int64_t *off_out,
                     size_t len, unsigned int flags);

long copy_file_range(int fd_in, int64_t *off_in, int fd_out, int64_t *off_out,
                     size_t len, unsigned int flags) {
    char buf[65536];
    size_t want = len < sizeof(buf) ? len : sizeof(buf);
    ssize_t n = (off_in != 0) ? pread(fd_in, buf, want, (off_t)*off_in)
                              : read(fd_in, buf, want);
    if (n <= 0) return (long)n;
    size_t done = 0;
    while (done < (size_t)n) {
        ssize_t w = (off_out != 0)
                        ? pwrite(fd_out, buf + done, (size_t)n - done,
                                 (off_t)(*off_out + (int64_t)done))
                        : write(fd_out, buf + done, (size_t)n - done);
        if (w <= 0) return done > 0 ? (long)done : (long)w;
        done += (size_t)w;
    }
    if (off_in != 0) *off_in += (int64_t)done;
    if (off_out != 0) *off_out += (int64_t)done;
    (void)flags;
    return (long)done;
}
#endif
