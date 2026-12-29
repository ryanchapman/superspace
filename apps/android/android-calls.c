// Loaded into the runtime's programs ahead of musl (build-runtime.ts). Android ends an app's
// process at any system call its filter doesn't list:
//
//   io_uring    Node's libuv sets it up as it starts, whatever UV_USE_IO_URING says. It hears that
//               the kernel has none, which it is ready for: it uses epoll.
//   faccessat2  musl uses it when Bash asks what the effective user may do with a file. For an app
//               that is always the real user, so the older call answers the same. Android 17 on the
//               phone this was tested on allows it; older versions may not.

#include <stdarg.h>

#define IO_URING_SETUP 425
#define IO_URING_REGISTER 427
#define FACCESSAT 48
#define AT_FDCWD -100
#define AT_EACCESS 0x200
#define EINVAL 22
#define ENOSYS 38

int *__errno_location(void);

long syscall(long n, ...) {
  long result = -ENOSYS;
  if (n < IO_URING_SETUP || n > IO_URING_REGISTER) {
    va_list args;
    va_start(args, n);
    register long x0 __asm__("x0") = va_arg(args, long);
    register long x1 __asm__("x1") = va_arg(args, long);
    register long x2 __asm__("x2") = va_arg(args, long);
    register long x3 __asm__("x3") = va_arg(args, long);
    register long x4 __asm__("x4") = va_arg(args, long);
    register long x5 __asm__("x5") = va_arg(args, long);
    register long x8 __asm__("x8") = n;
    va_end(args);
    __asm__ volatile("svc 0" : "+r"(x0) : "r"(x1), "r"(x2), "r"(x3), "r"(x4), "r"(x5), "r"(x8) : "memory", "cc");
    result = x0;
  }
  if ((unsigned long)result > -4096UL) {
    *__errno_location() = (int)-result;
    return -1;
  }
  return result;
}

int faccessat(int dir, const char *path, int mode, int flags) {
  if (flags & ~AT_EACCESS) {
    *__errno_location() = EINVAL;
    return -1;
  }
  return (int)syscall(FACCESSAT, (long)dir, path, (long)mode);
}

int eaccess(const char *path, int mode) { return faccessat(AT_FDCWD, path, mode, 0); }
int euidaccess(const char *path, int mode) { return faccessat(AT_FDCWD, path, mode, 0); }
