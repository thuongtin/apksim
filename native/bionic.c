// The Android C library as seen by loaded ELF code, on top of macOS libSystem. Most functions have the
// same ABI and are found by name. Everything here differs: struct layouts, constants, errno numbers,
// pthread object sizes, and variadic calling convention (Android passes varargs in registers; Apple
// on the stack).
#include <limits.h>
#include <arpa/inet.h>
#include <dirent.h>
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <locale.h>
#include <mach/mach.h>
#include <mach/mach_vm.h>
#include <mach-o/loader.h>
#include <malloc/malloc.h>
#include <math.h>
#include <netdb.h>
#include <poll.h>
#include <pthread.h>
#include <signal.h>
#include <stdarg.h>
#include <stdatomic.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/mman.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/time.h>
#include <sys/uio.h>
#include <sys/resource.h>
#include <time.h>
#include <unistd.h>
#include <xlocale.h>

#include "elfloader.h"
#include "native_census.h"

void *net_lookup(const char *name);
void *aaudio_lookup(const char *name);
void *events_lookup(const char *name);
int events_duplicated(int fd, int copy);  // bionic_events.c: [copy], a duplicate of [fd] (or -1), is its epoll instance too
ssize_t events_read(int fd, void *buf, size_t n);
ssize_t events_write(int fd, const void *buf, size_t n);
int net_ioctl(int fd, unsigned long req, void *arg);

// ---------------------------------------------------------------- variadics

// AAPCS64 va_list, as Android code builds it and hands to v*printf and JNI Call*MethodV.
typedef struct {
  char *stack;
  char *gr_top;
  char *vr_top;
  int gr_offs;
  int vr_offs;
} AVaList;

static inline uint64_t va_gr(AVaList *v) {
  if (v->gr_offs < 0) {
    uint64_t r = *(uint64_t *)(v->gr_top + v->gr_offs);
    v->gr_offs += 8;
    return r;
  }
  uint64_t r = *(uint64_t *)v->stack;
  v->stack += 8;
  return r;
}

static inline double va_fp(AVaList *v) {
  if (v->vr_offs < 0) {
    double r = *(double *)(v->vr_top + v->vr_offs);
    v->vr_offs += 16;
    return r;
  }
  double r = *(double *)v->stack;
  v->stack += 8;
  return r;
}

uint64_t aapcs_gr(void *v) { return va_gr(v); }
double aapcs_fp(void *v) { return va_fp(v); }

// The UTF-8 of one code point (bionic_wchar.c): its length, 0 when it is none.
int bionic_utf8(char *out, uint32_t c);

// The text of a %s, %ls, %c or %lc, padded to its width, in memory to free; *len is its bytes. The precision bounds
// what is read of the string. In a wide format (wide) width and precision count characters, else bytes.
static char *a_string(const void *p, int is_wide, int one, int width, int prec, int wide, size_t *len, size_t *pad) {
  if (!p) p = "(null)", is_wide = 0;
  size_t units = 0, bytes = 0;  // units: what width and precision count
  char *text;
  if (is_wide) {
    const wchar_t *w = p;
    size_t n = 0, max = one ? 1 : prec >= 0 ? (size_t)prec : SIZE_MAX;  // each character is at least a unit
    while (n < max && (one || w[n])) n++;
    text = malloc(n * 4 + 1);
    for (size_t i = 0; i < n; i++) {
      char c[4];
      size_t k = (size_t)bionic_utf8(c, (uint32_t)w[i]);
      if (!k) { c[0] = '?'; k = 1; }
      if (!wide && !one && prec >= 0 && bytes + k > (size_t)prec) break;
      memcpy(text + bytes, c, k);
      bytes += k;
      units += wide ? 1 : k;
    }
  } else {
    const char *s = p;
    if (one) {
      bytes = units = 1;
    } else if (wide) {  // whole characters: a byte that does not continue one starts the next
      while (s[bytes] && (prec < 0 || units < (size_t)prec || (s[bytes] & 0xc0) == 0x80)) units += (s[bytes++] & 0xc0) != 0x80;
    } else {
      bytes = units = prec >= 0 ? strnlen(s, (size_t)prec) : strlen(s);
    }
    text = malloc(bytes + 1);
    memcpy(text, s, bytes);
  }
  *pad = width > 0 && (size_t)width > units ? (size_t)width - units : 0;  // the caller's: it may be INT_MAX of them
  *len = bytes;
  return text;
}

/** The next argument as a long double: 16 bytes, from a vector register or an aligned place on the stack. */
static void va_quad(AVaList *v, uint64_t q[2]) {
  if (v->vr_offs < 0) {
    memcpy(q, v->vr_top + v->vr_offs, 16);
    v->vr_offs += 16;
  } else {
    char *at = (char *)(((uintptr_t)v->stack + 15) & ~15ULL);
    memcpy(q, at, 16);
    v->stack = at + 16;
  }
}

// bionic's words for errno (libc/private/bionic_errdefs.h, the table of runtime's Errnos), from 0 by Android's numbers:
// the Mac's strerror has other words ("Undefined error: 0" for bionic's "Success") and other numbers.
static const char *const bionic_errors[] = {
  "Success", "Operation not permitted", "No such file or directory", "No such process", "Interrupted system call",
  "I/O error", "No such device or address", "Argument list too long", "Exec format error", "Bad file descriptor",
  "No child processes", "Try again", "Out of memory", "Permission denied", "Bad address", "Block device required",
  "Device or resource busy", "File exists", "Cross-device link", "No such device", "Not a directory",
  "Is a directory", "Invalid argument", "File table overflow", "Too many open files",
  "Inappropriate ioctl for device", "Text file busy", "File too large", "No space left on device", "Illegal seek",
  "Read-only file system", "Too many links", "Broken pipe", "Math argument out of domain of func",
  "Math result not representable", "Resource deadlock would occur", "File name too long", "No record locks available",
  "Function not implemented", "Directory not empty", "Too many symbolic links encountered", NULL,
  "No message of desired type", "Identifier removed", "Channel number out of range", "Level 2 not synchronized",
  "Level 3 halted", "Level 3 reset", "Link number out of range", "Protocol driver not attached",
  "No CSI structure available", "Level 2 halted", "Invalid exchange", "Invalid request descriptor", "Exchange full",
  "No anode", "Invalid request code", "Invalid slot", NULL, "Bad font file format", "Device not a stream",
  "No data available", "Timer expired", "Out of streams resources", "Machine is not on the network",
  "Package not installed", "Object is remote", "Link has been severed", "Advertise error", "Srmount error",
  "Communication error on send", "Protocol error", "Multihop attempted", "RFS specific error", "Not a data message",
  "Value too large for defined data type", "Name not unique on network", "File descriptor in bad state",
  "Remote address changed", "Can not access a needed shared library", "Accessing a corrupted shared library",
  ".lib section in a.out corrupted", "Attempting to link in too many shared libraries",
  "Cannot exec a shared library directly", "Illegal byte sequence", "Interrupted system call should be restarted",
  "Streams pipe error", "Too many users", "Socket operation on non-socket", "Destination address required",
  "Message too long", "Protocol wrong type for socket", "Protocol not available", "Protocol not supported",
  "Socket type not supported", "Operation not supported on transport endpoint", "Protocol family not supported",
  "Address family not supported by protocol", "Address already in use", "Cannot assign requested address",
  "Network is down", "Network is unreachable", "Network dropped connection because of reset",
  "Software caused connection abort", "Connection reset by peer", "No buffer space available",
  "Transport endpoint is already connected", "Transport endpoint is not connected",
  "Cannot send after transport endpoint shutdown", "Too many references: cannot splice", "Connection timed out",
  "Connection refused", "Host is down", "No route to host", "Operation already in progress",
  "Operation now in progress", "Stale NFS file handle", "Structure needs cleaning", "Not a XENIX named type file",
  "No XENIX semaphores available", "Is a named type file", "Remote I/O error", "Quota exceeded", "No medium found",
  "Wrong medium type", "Operation Canceled", "Required key not available", "Key has expired", "Key has been revoked",
  "Key was rejected by service", "Owner died", "State not recoverable", "Operation not possible due to RF-kill",
  "Memory page has hardware error",
};
// bionic's strerror_r (libc/bionic/strerror.cpp, android-17.0.0_r1), which every other errno text here is made with:
// Android's number in, "Unknown error N" for one it has no words for, ERANGE and what fits for a short buffer.
int bionic_strerror_r(int code, char *buf, size_t n) {
  int saved = errno, length;
  int count = (int)(sizeof bionic_errors / sizeof *bionic_errors);
  if (code >= 0 && code < count && bionic_errors[code]) length = snprintf(buf, n, "%s", bionic_errors[code]);
  else length = snprintf(buf, n, "Unknown error %d", code);
  errno = saved;
  return (size_t)length >= n ? ERANGE : 0;  // ERANGE is 34 on both
}
// bionic's __sys_error_names (the same bionic_errdefs.h): strerrorname_np and %#m.
static const char *const bionic_error_names[] = {
  "0", "EPERM", "ENOENT", "ESRCH", "EINTR", "EIO", "ENXIO", "E2BIG", "ENOEXEC", "EBADF", "ECHILD", "EAGAIN", "ENOMEM",
  "EACCES", "EFAULT", "ENOTBLK", "EBUSY", "EEXIST", "EXDEV", "ENODEV", "ENOTDIR", "EISDIR", "EINVAL", "ENFILE",
  "EMFILE", "ENOTTY", "ETXTBSY", "EFBIG", "ENOSPC", "ESPIPE", "EROFS", "EMLINK", "EPIPE", "EDOM", "ERANGE", "EDEADLK",
  "ENAMETOOLONG", "ENOLCK", "ENOSYS", "ENOTEMPTY", "ELOOP", NULL, "ENOMSG", "EIDRM", "ECHRNG", "EL2NSYNC", "EL3HLT",
  "EL3RST", "ELNRNG", "EUNATCH", "ENOCSI", "EL2HLT", "EBADE", "EBADR", "EXFULL", "ENOANO", "EBADRQC", "EBADSLT", NULL,
  "EBFONT", "ENOSTR", "ENODATA", "ETIME", "ENOSR", "ENONET", "ENOPKG", "EREMOTE", "ENOLINK", "EADV", "ESRMNT",
  "ECOMM", "EPROTO", "EMULTIHOP", "EDOTDOT", "EBADMSG", "EOVERFLOW", "ENOTUNIQ", "EBADFD", "EREMCHG", "ELIBACC",
  "ELIBBAD", "ELIBSCN", "ELIBMAX", "ELIBEXEC", "EILSEQ", "ERESTART", "ESTRPIPE", "EUSERS", "ENOTSOCK", "EDESTADDRREQ",
  "EMSGSIZE", "EPROTOTYPE", "ENOPROTOOPT", "EPROTONOSUPPORT", "ESOCKTNOSUPPORT", "EOPNOTSUPP", "EPFNOSUPPORT",
  "EAFNOSUPPORT", "EADDRINUSE", "EADDRNOTAVAIL", "ENETDOWN", "ENETUNREACH", "ENETRESET", "ECONNABORTED", "ECONNRESET",
  "ENOBUFS", "EISCONN", "ENOTCONN", "ESHUTDOWN", "ETOOMANYREFS", "ETIMEDOUT", "ECONNREFUSED", "EHOSTDOWN",
  "EHOSTUNREACH", "EALREADY", "EINPROGRESS", "ESTALE", "EUCLEAN", "ENOTNAM", "ENAVAIL", "EISNAM", "EREMOTEIO",
  "EDQUOT", "ENOMEDIUM", "EMEDIUMTYPE", "ECANCELED", "ENOKEY", "EKEYEXPIRED", "EKEYREVOKED", "EKEYREJECTED",
  "EOWNERDEAD", "ENOTRECOVERABLE", "ERFKILL", "EHWPOISON",
};
static const char *bionic_strerrorname_np(int code) {
  return code >= 0 && code < (int)(sizeof bionic_error_names / sizeof *bionic_error_names) ? bionic_error_names[code] : NULL;
}
static int app_errno(void);  // the errno the library has, by Android's number
static void fortify_refuse(const char *what);

// One conversion of a printf format, parsed as bionic's vfprintf does: flags, "*", "n$" and lengths in the order given.
typedef struct {
  char flags[8], length[8], conv;
  int width, prec;      // as written; prec is -1 for none
  int wstar, pstar;     // the width or the precision is an argument
  int past;             // a number in it is past an int's
  int warg, parg, arg;  // 1-based argument indexes: of the "*"s, and of the value
} Conversion;

enum { ARG_GR, ARG_FP, ARG_QUAD, ARG_NONE };
enum { MAX_ARGS = 65536 };  // a position past this fails the call

static int arg_kind(const Conversion *c) {
  if (c->conv && strchr("diuxXopcCsSn", c->conv)) return ARG_GR;
  if (c->conv && strchr("fFeEgGaA", c->conv)) return strchr(c->length, 'L') ? ARG_QUAD : ARG_FP;
  return ARG_NONE;
}

// Digits at *f, held at INT_MAX; *past (when given) is set for a number beyond it, which bionic refuses.
static int format_number(const char **f, int *past) {
  int n = 0;
  for (; **f >= '0' && **f <= '9'; (*f)++) {
    int digit = **f - '0';
    if (n > (INT_MAX - digit) / 10) {
      n = INT_MAX;
      if (past) *past = 1;
    } else {
      n = n * 10 + digit;
    }
  }
  return n;
}

// Parses what follows a '%' at f. next is the argument the following one takes; positional is set for an "n$".
static const char *parse_conversion(const char *f, Conversion *c, int *next, int *positional) {
  memset(c, 0, sizeof *c);
  c->prec = -1;
  size_t flags = 0, length = 0;
  for (;;) {
    char ch = *f;
    if (ch && strchr("-+ #0'", ch)) {
      if (!strchr(c->flags, ch)) c->flags[flags++] = ch;
      f++;
    } else if (ch >= '1' && ch <= '9') {
      int n = format_number(&f, &c->past);
      if (*f == '$') *next = n, *positional = 1, f++;
      else c->width = n, c->wstar = 0;
    } else if (ch == '*' || (ch == '.' && f[1] == '*')) {
      int precision = ch == '.';
      f += precision ? 2 : 1;
      const char *after = f;
      int n = format_number(&after, NULL), index;
      if (after != f && *after == '$') index = n, *positional = 1, f = after + 1;
      else index = (*next)++;
      if (precision) c->pstar = 1, c->parg = index;
      else c->wstar = 1, c->warg = index;
    } else if (ch == '.') {
      f++;
      int n = format_number(&f, &c->past);
      if (*f == '$') *next = n, *positional = 1, f++;
      else c->prec = n, c->pstar = 0;
    } else if (ch && strchr("hlqjztL", ch)) {
      if (length < sizeof c->length - 1) c->length[length++] = ch;
      f++;
    } else {
      break;
    }
  }
  c->conv = *f;
  if (*f) f++;
  if (arg_kind(c) != ARG_NONE) c->arg = (*next)++;
  return f;
}

// The arguments: taken from the list in order, or, for a format with "n$", all read first by the types the whole format
// gives each position (a position nothing names counts as an int, as in bionic).
typedef union { uint64_t q[2]; double d; } Argument;

// -1: a position out of range, or no memory. *table stays NULL for a format without "n$".
static int read_positional(const char *fmt, AVaList *v, Argument **table, int *count) {
  Conversion c;
  int next = 1, positional = 0, most = 0;
  for (const char *f = strchr(fmt, '%'); f; f = strchr(f, '%')) {
    f = parse_conversion(f + 1, &c, &next, &positional);
    int used[3] = {c.wstar ? c.warg : 1, c.pstar ? c.parg : 1, arg_kind(&c) != ARG_NONE ? c.arg : 1};
    for (int i = 0; i < 3; i++) {
      if (used[i] < 1 || used[i] > MAX_ARGS) return positional ? -1 : 0;
    }
    if (c.wstar && c.warg > most) most = c.warg;
    if (c.pstar && c.parg > most) most = c.parg;
    if (arg_kind(&c) != ARG_NONE && c.arg > most) most = c.arg;
  }
  if (!positional || !most) return 0;
  unsigned char *kinds = calloc((size_t)most, 1);  // ARG_GR
  *table = calloc((size_t)most, sizeof **table);
  if (!kinds || !*table) {
    free(kinds);
    free(*table);
    *table = NULL;
    return -1;
  }
  next = 1;
  for (const char *f = strchr(fmt, '%'); f; f = strchr(f, '%')) {
    f = parse_conversion(f + 1, &c, &next, &positional);
    if (arg_kind(&c) != ARG_NONE) kinds[c.arg - 1] = (unsigned char)arg_kind(&c);
  }
  for (int i = 0; i < most; i++) {
    if (kinds[i] == ARG_QUAD) va_quad(v, (*table)[i].q);
    else if (kinds[i] == ARG_FP) (*table)[i].d = va_fp(v);
    else (*table)[i].q[0] = va_gr(v);
  }
  free(kinds);
  *count = most;
  return 0;
}

// A printf field of any size, without ever holding its padding or its run of zeros in memory: a width of INT_MAX or a
// precision of INT_MAX costs no more than the bytes the caller's buffer takes.
static void fill(char *out, size_t cap, size_t *n, char c, size_t count) {
  if (out && *n < cap) memset(out + *n, c, count < cap - *n ? count : cap - *n);
  *n += count;
}
static void append(char *out, size_t cap, size_t *n, const char *s, size_t len) {
  if (out && *n < cap) memcpy(out + *n, s, len < cap - *n ? len : cap - *n);
  *n += len;
}

// Past these no conversion has digits other than 0: a double's decimals end within 1074, a quad's within 16494.
enum { SHORT_FIELD = 128, INT_DIGITS = 128, DOUBLE_DIGITS = 1100, QUAD_DIGITS = 17000 };

// One numeric conversion with a long width or precision, or a long double: the digits are made with the precision held
// at what has any, and the zeros and the padding are written here. -1: more than an int counts, or no memory.
static int put_number(char *out, size_t cap, size_t *n, const Conversion *c, char conv, int width, int prec, int left,
                      const uint64_t *word, double d, const uint64_t *quad) {
  int floating = strchr("fFeEgGaA", conv) != NULL, alt = strchr(c->flags, '#') != NULL;
  int limit = quad ? QUAD_DIGITS : floating ? DOUBLE_DIGITS : INT_DIGITS;
  int held = prec > limit ? limit : prec;
  size_t zeros = prec > limit ? (size_t)(prec - limit) : 0, len;
  char spec[48], fixed[2048], *body = fixed, *made = NULL;
  int si = snprintf(spec, sizeof spec, "%%%s", c->flags);
  if (held >= 0) si += snprintf(spec + si, sizeof spec - si, ".%d", held);
  snprintf(spec + si, sizeof spec - si, "%s%c", c->length, conv);
  if (quad) {
    int length;
    body = made = quad_print(quad, c->flags, held, conv, &length);
    if (!made) return -1;
    len = (size_t)length;
  } else if (floating) {
    len = (size_t)snprintf(fixed, sizeof fixed, spec, d);
  } else if (conv == 'p' || strpbrk(c->length, "lqjzt")) {
    len = (size_t)snprintf(fixed, sizeof fixed, spec, (long)*word);
  } else {
    len = (size_t)snprintf(fixed, sizeof fixed, spec, (int)*word);
  }
  size_t head = len && strchr("+- ", body[0]) ? 1 : 0;
  int finite = !floating || !strchr("iInN", body[head]);
  if (finite && body[head] == '0' && (body[head + 1] | 32) == 'x') head += 2;
  // Where the zeros the precision still asks for go: before a number's digits, before a float's exponent or at its end.
  size_t at = head;
  if (floating) {
    const char *marks = (conv | 32) == 'a' ? "pP" : (conv | 32) == 'f' ? "" : "eE";
    while (at < len && !strchr(marks, body[at])) at++;  // never past len
    if (!finite || ((conv | 32) == 'g' && !alt)) zeros = 0;
  }
  size_t total = len + zeros, pad = width > 0 && (size_t)width > total ? (size_t)width - total : 0;
  if (*n + total + pad > INT_MAX) {
    free(made);
    return -1;
  }
  int zero_pad = !left && finite && strchr(c->flags, '0') && (floating || prec < 0);
  if (!left && !zero_pad) fill(out, cap, n, ' ', pad);
  append(out, cap, n, body, head);
  if (zero_pad) fill(out, cap, n, '0', pad);
  append(out, cap, n, body + head, at - head);
  fill(out, cap, n, '0', zeros);
  append(out, cap, n, body + at, len - at);
  if (left) fill(out, cap, n, ' ', pad);
  free(made);
  return 0;
}

/** Host vsnprintf over an AAPCS argument list: formats one conversion at a time. wide: for a wide format (as UTF-8). */
static int a_format(char *out, size_t cap, const char *fmt, AVaList *v, int wide) {
  size_t n = 0;
  int caller_errno = app_errno();  // %m's, before anything here can change it
  char tmp[512];
#define EMIT(s, l) append(out, cap, &n, (s), (l))
  Argument *table = NULL;
  int count = 0, next = 1, positional = 0;
  if (strchr(fmt, '$') && read_positional(fmt, v, &table, &count)) {
    if (out && cap) out[0] = 0;
    bionic_set_errno(ENOMEM);
    return -1;
  }
#define ARG_WORD(index) (table ? table[(index) - 1].q[0] : va_gr(v))
  while (*fmt) {
    if (*fmt != '%') {
      const char *e = strchr(fmt, '%');
      size_t l = e ? (size_t)(e - fmt) : strlen(fmt);
      EMIT(fmt, l);
      fmt += l;
      continue;
    }
    const char *start = fmt;
    Conversion c;
    fmt = parse_conversion(fmt + 1, &c, &next, &positional);
    char conv = c.conv;
    if (!conv) break;
    if (c.past) goto too_long;
    int width = 0, prec = 0, left = strchr(c.flags, '-') != NULL;
    int text_width = c.width, text_prec = c.prec;  // for a_string
    if (c.wstar) {
      width = (int)ARG_WORD(c.warg);
      if (width == INT_MIN) goto too_long;
      text_width = width;
      if (width < 0) left = 1, text_width = -width;
    }
    if (c.pstar) {
      prec = (int)ARG_WORD(c.parg);
      text_prec = prec;
    }
    int precision = text_prec < 0 ? -1 : text_prec;
    // A short field goes through the host's conversion whole (tmp holds any of them); a long one is put together here.
    int longer = text_width > SHORT_FIELD || precision > SHORT_FIELD;
    // The host's conversion: the app's as written, which costs next to nothing (every log line comes through here).
    // Rebuilt where the host would not take it: with positions, too long, a number past an int's, or a '*' that takes
    // no argument here ("%*5d"), for which the host would read one nobody passed.
    char spec[48];
    size_t written = (size_t)(fmt - start);
    int stars = 0;
    for (size_t i = 1; i < written; i++) stars += start[i] == '*';
    if (written < sizeof spec && stars == c.wstar + c.pstar && c.width != INT_MAX && c.prec != INT_MAX && !(positional && memchr(start, '$', written))) {
      memcpy(spec, start, written);
      spec[written] = 0;
    } else {
      int si = snprintf(spec, sizeof spec, "%%%s", c.flags);
      if (c.wstar) spec[si++] = '*';
      else if (c.width) si += snprintf(spec + si, sizeof spec - si, "%d", c.width);
      if (c.pstar) si += snprintf(spec + si, sizeof spec - si, ".*");
      else if (c.prec >= 0) si += snprintf(spec + si, sizeof spec - si, ".%d", c.prec);
      snprintf(spec + si, sizeof spec - si, "%s%c", c.length, conv);
    }
    int lng = strpbrk(c.length, "lqjzt") != NULL, isl = strchr(c.length, 'l') != NULL, w;
#define CALL(val)                                                                            \
  (c.wstar && c.pstar ? snprintf(tmp, sizeof tmp, spec, width, prec, val)                    \
   : c.wstar          ? snprintf(tmp, sizeof tmp, spec, width, val)                          \
   : c.pstar          ? snprintf(tmp, sizeof tmp, spec, prec, val)                           \
                      : snprintf(tmp, sizeof tmp, spec, val))
    switch (conv) {
      case '%':
        EMIT("%", 1);
        break;
      case 'm': {  // bionic's: errno's words, or with '#' its name, no argument, as a string; a number with no name as %d
        char words[256];
        const char *said = words;
        if (strchr(c.flags, '#')) {
          said = bionic_strerrorname_np(caller_errno);
          if (!said && longer) {
            uint64_t number = (uint64_t)caller_errno;
            Conversion d = c;
            d.length[0] = 0;
            char *hash = strchr(d.flags, '#');
            memmove(hash, hash + 1, strlen(hash));
            if (put_number(out, cap, &n, &d, 'd', text_width, precision, left, &number, 0, NULL)) goto too_long;
            break;
          }
          if (!said) {
            char *hash = strchr(spec, '#');
            memmove(hash, hash + 1, strlen(hash));
            spec[strlen(spec) - strlen(c.length) - 1] = 0;
            strcat(spec, "d");
            w = CALL(caller_errno);
            EMIT(tmp, w);
            break;
          }
        } else {
          bionic_strerror_r(caller_errno, words, sizeof words);
        }
        size_t len, pad;
        char *text = a_string(said, 0, 0, text_width, text_prec, wide, &len, &pad);
        if (n + len + pad > INT_MAX) {
          free(text);
          goto too_long;
        }
        if (!left) fill(out, cap, &n, ' ', pad);
        EMIT(text, len);
        if (left) fill(out, cap, &n, ' ', pad);
        free(text);
        break;
      }
      case 'd': case 'i': case 'u': case 'x': case 'X': case 'o': case 'p': {
        uint64_t x = ARG_WORD(c.arg);
        if (longer) {
          if (put_number(out, cap, &n, &c, conv, text_width, precision, left, &x, 0, NULL)) goto too_long;
          break;
        }
        if (conv == 'p' || lng) w = CALL((long)x);
        else w = CALL((int)x);
        EMIT(tmp, w);
        break;
      }
      case 'f': case 'F': case 'e': case 'E': case 'g': case 'G': case 'a': case 'A': {
        if (strchr(c.length, 'L')) {
          uint64_t q[2];
          if (table) memcpy(q, table[c.arg - 1].q, sizeof q);
          else va_quad(v, q);
          if (put_number(out, cap, &n, &c, conv, text_width, precision, left, NULL, 0, q)) goto too_long;
          break;
        }
        double d = table ? table[c.arg - 1].d : va_fp(v);
        if (longer) {
          if (put_number(out, cap, &n, &c, conv, text_width, precision, left, NULL, d, NULL)) goto too_long;
          break;
        }
        w = CALL(d);
        EMIT(tmp, w);
        break;
      }
      case 'c': case 'C': case 's': case 'S': {
        // Formatted here: the host would read wide text with its own locale, and a %.*s up to its NUL.
        int one = conv == 'c' || conv == 'C';
        uint64_t x = ARG_WORD(c.arg);
        wchar_t wc = (wchar_t)x;
        char nc = (char)x;
        int is_wide = isl || conv == 'C' || conv == 'S';
        if (!one && !is_wide && x && !text_width && text_prec < 0) {  // the plain %s of most log lines
          const char *s = (const char *)x;
          EMIT(s, strlen(s));
          break;
        }
        size_t len, pad;
        char *text = a_string(!one ? (const void *)x : is_wide ? (void *)&wc : &nc, is_wide, one, text_width, text_prec, wide, &len, &pad);
        if (n + len + pad > INT_MAX) {
          free(text);
          goto too_long;
        }
        if (!left) fill(out, cap, &n, ' ', pad);
        EMIT(text, len);
        if (left) fill(out, cap, &n, ' ', pad);
        free(text);
        break;
      }
      case 'n':
        fortify_refuse("%n not allowed on Android");
        break;
      default:
        EMIT(start, (size_t)(fmt - start));
        break;
    }
    if (n > INT_MAX) goto too_long;
  }
#undef ARG_WORD
  if (n > INT_MAX) goto too_long;
  free(table);
  if (out && cap) out[n < cap ? n : cap - 1] = 0;
  return (int)n;
too_long:  // bionic's answer to more than an int counts
  free(table);
  if (out && cap) out[n < cap ? n : cap - 1] = 0;
  bionic_set_errno(ENOMEM);
  return -1;
}
static int a_vsnprintf(char *out, size_t cap, const char *fmt, AVaList *v) { return a_format(out, cap, fmt, v, 0); }

/** The whole formatted text, in memory to free (NULL when there is none), and its length. */
static char *a_text(const char *fmt, AVaList *v, int wide, int *len) {
  AVaList count = *v;
  *len = a_format(NULL, 0, fmt, &count, wide);
  if (*len < 0) return NULL;
  char *text = malloc((size_t)*len + 1);
  if (text) a_format(text, (size_t)*len + 1, fmt, v, wide);
  return text;
}

// Thunks for variadic functions: spill the argument registers into an AAPCS va_list, then call the C
// implementation with the fixed arguments and that list. Saved layout from sp: x0-x7, q0-q7, list.
#define FRAME 256
#define THUNK(sym, nfixed, impl)                                                                 \
  __asm__(".text\n.p2align 2\n_" #sym ":\n"                                                       \
          "  sub sp, sp, #" "288" "\n"                                                            \
          "  stp x29, x30, [sp, #256]\n  add x29, sp, #256\n"                                     \
          "  stp x0, x1, [sp, #0]\n  stp x2, x3, [sp, #16]\n  stp x4, x5, [sp, #32]\n  stp x6, x7, [sp, #48]\n" \
          "  stp q0, q1, [sp, #64]\n  stp q2, q3, [sp, #96]\n  stp q4, q5, [sp, #128]\n  stp q6, q7, [sp, #160]\n" \
          "  add x9, sp, #288\n  str x9, [sp, #192]\n"                     /* stack */            \
          "  add x9, sp, #64\n  str x9, [sp, #200]\n"                      /* gr_top */           \
          "  add x9, sp, #192\n  str x9, [sp, #208]\n"                     /* vr_top */           \
          "  mov w9, #-(8-" #nfixed ")*8\n  str w9, [sp, #216]\n"          /* gr_offs */          \
          "  mov w9, #-128\n  str w9, [sp, #220]\n"                        /* vr_offs */          \
          "  add x" #nfixed ", sp, #192\n"                                                        \
          "  bl _" #impl "\n"                                                                     \
          "  ldp x29, x30, [sp, #256]\n  add sp, sp, #288\n  ret\n");                             \
  extern void sym(void);


int impl_snprintf(char *b, size_t n, const char *f, AVaList *v) { return a_vsnprintf(b, n, f, v); }
int impl_sprintf(char *b, const char *f, AVaList *v) { return a_vsnprintf(b, (size_t)-1 >> 1, f, v); }
static int write_text(FILE *o, int fd, char *text, int n) {
  if (!text) return -1;
  size_t left = (size_t)n, done = 0;
  if (o) {
    if (fwrite(text, 1, left, bionic_file(o)) != left) n = -1;
  } else {
    while (done < left) {
      ssize_t w = write(fd, text + done, left - done);
      if (w < 0 && errno == EINTR) continue;
      if (w < 0) { n = -1; bionic_set_errno(errno); break; }
      done += (size_t)w;
    }
  }
  free(text);
  return n;
}
int impl_fprintf(FILE *o, const char *f, AVaList *v) {
  int n;
  char *text = a_text(f, v, 0, &n);
  return write_text(o, -1, text, n);
}
int impl_dprintf(int fd, const char *f, AVaList *v) {
  int n;
  char *text = a_text(f, v, 0, &n);
  return write_text(NULL, fd, text, n);
}
int impl_asprintf(char **out, const char *f, AVaList *v) {
  int n;
  *out = a_text(f, v, 0, &n);
  return *out ? n : -1;
}
int impl_printf(const char *f, AVaList *v) { return impl_fprintf(stdout, f, v); }
int impl_log_print(int prio, const char *tag, const char *f, AVaList *v) {
  char buf[4096];
  a_vsnprintf(buf, sizeof buf, f, v);
  return bionic_log(prio, tag, buf);
}
void impl_log_assert(const char *cond, const char *tag, const char *f, AVaList *v) {
  char buf[4096];
  if (f) a_vsnprintf(buf, sizeof buf, f, v);
  else strcpy(buf, "assertion failed");
  bionic_log(7, tag, buf);
  abort();
}
int impl_snprintf_chk(char *b, size_t n, int flag, size_t dst, const char *f, AVaList *v) { return a_vsnprintf(b, n, f, v); }
int impl_sprintf_chk(char *b, int flag, size_t dst, const char *f, AVaList *v) { return a_vsnprintf(b, dst, f, v); }

__asm__(".globl _snprintf_thunk\n");
THUNK(snprintf_thunk, 3, impl_snprintf)
THUNK(sprintf_thunk, 2, impl_sprintf)
THUNK(fprintf_thunk, 2, impl_fprintf)
THUNK(printf_thunk, 1, impl_printf)
THUNK(dprintf_thunk, 2, impl_dprintf)
THUNK(asprintf_thunk, 2, impl_asprintf)
THUNK(log_print_thunk, 3, impl_log_print)
THUNK(log_assert_thunk, 3, impl_log_assert)
THUNK(snprintf_chk_thunk, 5, impl_snprintf_chk)
THUNK(sprintf_chk_thunk, 4, impl_sprintf_chk)

static int s_vsnprintf(char *b, size_t n, const char *f, AVaList *v) { AVaList c = *v; return a_vsnprintf(b, n, f, &c); }
static int s_vsprintf(char *b, const char *f, AVaList *v) { AVaList c = *v; return a_vsnprintf(b, (size_t)-1 >> 1, f, &c); }
static int s_vfprintf(FILE *o, const char *f, AVaList *v) { AVaList c = *v; return impl_fprintf(o, f, &c); }
static int s_vprintf(const char *f, AVaList *v) { return s_vfprintf(stdout, f, v); }
static int s_vdprintf(int fd, const char *f, AVaList *v) { AVaList c = *v; return impl_dprintf(fd, f, &c); }
static int s_vasprintf(char **out, const char *f, AVaList *v) { AVaList c = *v; return impl_asprintf(out, f, &c); }
static int s_vsprintf_chk(char *b, int flag, size_t dst, const char *f, AVaList *v) { return s_vsnprintf(b, dst, f, v); }
static int s_vsnprintf_chk(char *b, size_t n, int flag, size_t dst, const char *f, AVaList *v) { return s_vsnprintf(b, n, f, v); }
static int s_log_vprint(int prio, const char *tag, const char *f, AVaList *v) {
  AVaList c = *v;
  return impl_log_print(prio, tag, f, &c);
}
static int s_log_write(int prio, const char *tag, const char *msg) { return bionic_log(prio, tag, msg); }
// How many pointers a call with the scanf format [f] has: one for each conversion but %% and %*. A Mac also takes a position
// (%2$d), and what has none goes on after the last one given: the highest, and one for each without a position, is enough.
// -1 for a position past 99. *longs: which of the first 64 are for a long double (%Lf and its like).
static int scan_pointers(const char *f, uint64_t *longs) {
  int n = 0, most = 0;
  *longs = 0;
  while ((f = strchr(f, '%'))) {
    int number = 0, position = 0, skipped = 0, large = 0;
    for (f++; *f && strchr("0123456789$*'hlLqjtzm", *f); f++) {
      if (*f >= '0' && *f <= '9') number = number > 99 ? number : number * 10 + *f - '0';
      else if (*f == '$') position = number, number = 0;
      else if (*f == '*') skipped = 1;
      else if (*f == 'L') large = 1;
    }
    if (!*f) break;
    if (*f == '[') {  // up to its ], which as the first of the set is one of it
      f += f[1] == '^' ? 2 : 1;
      if (*f) f = strchr(f + 1, ']');
      if (!f || !*f) f = "";
    } else if (*f == '%') {
      skipped = 1;
    }
    if (position > 99) return -1;
    if (position > most) most = position;
    int slot = position ? position - 1 : n;  // the pointer this conversion stores through
    if (large && !skipped && slot < 64 && strchr("fFeEgGaA", *f)) *longs |= 1ull << slot;
    if (!skipped && !position) n++;
    if (*f) f++;
  }
  return most ? most + n : n;
}
/** Scans [s], or [in], over an AAPCS argument list: Apple's va_list is the address of the arguments, 8 bytes each. */
static int a_scan(const char *s, FILE *in, const char *f, AVaList *v) {
  uint64_t longs;
  int n = scan_pointers(f, &longs);
  void *few[32], **p = n > 32 ? malloc((size_t)n * sizeof *p) : few;
  if (n < 0 || !p) {
    bionic_set_errno(n < 0 ? EINVAL : ENOMEM);
    return EOF;
  }
  for (int i = 0; i < n; i++) p[i] = (void *)va_gr(v);
  // macOS's long double is a double: it is read into one, and goes to the app as a quad (of a double's 53 bits: reading all
  // 113 would take scanning the text here). A NaN no text gives tells the ones it did not get to.
  uint64_t held[64], none = 0x7ff4a9b1c3d5e7f9;
  void *asked[64];
  for (int i = 0; i < n && i < 64; i++) if (longs >> i & 1) asked[i] = p[i], held[i] = none, p[i] = &held[i];
  int r = in ? vfscanf(in, f, (va_list)(void *)p) : vsscanf(s, f, (va_list)(void *)p);
  for (int i = 0; i < n && i < 64; i++) {
    if (!(longs >> i & 1) || held[i] == none) continue;
    double x;
    memcpy(&x, &held[i], 8);
    Quad q = quad_of_double(x);
    memcpy(asked[i], &q, 16);
  }
  if (p != few) free(p);
  return r;
}
int impl_sscanf(const char *s, const char *f, AVaList *v) { return a_scan(s, NULL, f, v); }
THUNK(sscanf_thunk, 2, impl_sscanf)
int s_vsscanf(const char *s, const char *f, AVaList *v) { AVaList c = *v; return impl_sscanf(s, f, &c); }
int impl_fscanf(FILE *in, const char *f, AVaList *v) { return a_scan(NULL, bionic_file(in), f, v); }
THUNK(fscanf_thunk, 2, impl_fscanf)
// Android's syslog goes to the log, like __android_log_print. libSystem's would read the arguments
// the Apple way and crash (libwebrtc logs through it).
void impl_syslog(int prio, const char *f, AVaList *v) {
  char buf[4096];
  a_vsnprintf(buf, sizeof buf, f, v);
  static const char android_prio[8] = {7, 7, 7, 6, 5, 4, 4, 3};  // LOG_EMERG..LOG_DEBUG -> F F F E W I I D
  bionic_log(android_prio[prio & 7], "syslog", buf);
}
THUNK(syslog_thunk, 2, impl_syslog)
static void s_vsyslog(int prio, const char *f, AVaList *v) {
  AVaList c = *v;
  impl_syslog(prio, f, &c);
}

// Android's log buffers (main, crash, ...) are all one here.
int impl_log_buf_print(int buf, int prio, const char *tag, const char *f, AVaList *v) { return impl_log_print(prio, tag, f, v); }
THUNK(log_buf_print_thunk, 4, impl_log_buf_print)
static int s_log_buf_write(int buf, int prio, const char *tag, const char *msg) { return s_log_write(prio, tag, msg); }
static int s_log_buf_vprint(int buf, int prio, const char *tag, const char *f, AVaList *v) { return s_log_vprint(prio, tag, f, v); }

int impl_fscanf(FILE *in, const char *f, AVaList *v);
static int s_vfscanf(FILE *in, const char *f, AVaList *v) { AVaList c = *v; return impl_fscanf(in, f, &c); }
int impl_scanf(const char *f, AVaList *v) { return impl_fscanf(stdin, f, v); }
THUNK(scanf_thunk, 1, impl_scanf)
static int s_vscanf(const char *f, AVaList *v) { AVaList c = *v; return impl_scanf(f, &c); }

// The wide functions, through UTF-8: %s is still a char * in a wide format, %ls a wchar_t *, as in a narrow one.
char *bionic_narrow(const wchar_t *w);                // bionic_wchar.c: in memory to free
size_t bionic_widen(wchar_t *out, const char *s);     // characters, without the NUL; out may be NULL
int impl_swprintf(wchar_t *out, size_t cap, const wchar_t *f, AVaList *v) {
  char *format = bionic_narrow(f);
  AVaList count = *v;
  int n = a_format(NULL, 0, format, &count, 1);
  if (n < 0) {
    free(format);
    return -1;
  }
  // No more of it than cap characters can take: a width can ask for gigabytes to fill a few.
  size_t most = cap < (size_t)n / 4 ? cap * 4 : (size_t)n;
  char *text = malloc(most + 1);
  if (text) a_format(text, most + 1, format, v, 1);
  free(format);
  if (!text) return -1;
  size_t chars = bionic_widen(NULL, text);
  wchar_t *all = malloc((chars + 1) * sizeof *all);
  bionic_widen(all, text);
  free(text);
  if (cap) {
    size_t k = chars < cap ? chars : cap - 1;
    memcpy(out, all, k * sizeof *out);
    out[k] = 0;
  }
  free(all);
  if (chars < cap) return (int)chars;
  bionic_set_errno(EOVERFLOW);
  return -1;
}
int impl_fwprintf(FILE *o, const wchar_t *f, AVaList *v) {
  int n;
  char *format = bionic_narrow(f), *text = a_text(format, v, 1, &n);
  free(format);
  int chars = text ? (int)bionic_widen(NULL, text) : -1;
  return write_text(o, -1, text, n) < 0 ? -1 : chars;
}
int impl_wprintf(const wchar_t *f, AVaList *v) { return impl_fwprintf(stdout, f, v); }
int impl_swscanf(const wchar_t *s, const wchar_t *f, AVaList *v) {
  char *text = bionic_narrow(s), *format = bionic_narrow(f);
  int r = impl_sscanf(text, format, v);
  free(text);
  free(format);
  return r;
}
int impl_fwscanf(FILE *in, const wchar_t *f, AVaList *v) {
  char *format = bionic_narrow(f);
  int r = impl_fscanf(in, format, v);
  free(format);
  return r;
}
int impl_wscanf(const wchar_t *f, AVaList *v) { return impl_fwscanf(stdin, f, v); }
THUNK(swprintf_thunk, 3, impl_swprintf)
THUNK(fwprintf_thunk, 2, impl_fwprintf)
THUNK(wprintf_thunk, 1, impl_wprintf)
THUNK(swscanf_thunk, 2, impl_swscanf)
THUNK(fwscanf_thunk, 2, impl_fwscanf)
THUNK(wscanf_thunk, 1, impl_wscanf)
static int s_vswprintf(wchar_t *b, size_t n, const wchar_t *f, AVaList *v) { AVaList c = *v; return impl_swprintf(b, n, f, &c); }
static int s_vfwprintf(FILE *o, const wchar_t *f, AVaList *v) { AVaList c = *v; return impl_fwprintf(o, f, &c); }
static int s_vwprintf(const wchar_t *f, AVaList *v) { return s_vfwprintf(stdout, f, v); }
static int s_vswscanf(const wchar_t *s, const wchar_t *f, AVaList *v) { AVaList c = *v; return impl_swscanf(s, f, &c); }
static int s_vfwscanf(FILE *in, const wchar_t *f, AVaList *v) { AVaList c = *v; return impl_fwscanf(in, f, &c); }
static int s_vwscanf(const wchar_t *f, AVaList *v) { return s_vfwscanf(stdin, f, v); }

// zlib's printf (the host's libz reads its arguments the Apple way).
int impl_gzprintf(void *file, const char *f, AVaList *v) {
  static int (*gzwrite_)(void *, const void *, unsigned);
  if (!gzwrite_) gzwrite_ = dlsym(RTLD_DEFAULT, "gzwrite");
  int n;
  char *text = a_text(f, v, 0, &n);
  int r = text && gzwrite_ ? (n ? gzwrite_(file, text, (unsigned)n) : 0) : -2;  // Z_STREAM_ERROR
  free(text);
  return r;
}
THUNK(gzprintf_thunk, 2, impl_gzprintf)
static int s_gzvprintf(void *file, const char *f, AVaList *v) { AVaList c = *v; return impl_gzprintf(file, f, &c); }

// <err.h>: "app_process64: message: strerror", then exit for the err ones, as bionic's.
static void warn_text(int with_errno, const char *f, AVaList *v) {
  int saved = errno, n = 0;
  char words[256];
  bionic_strerror_r(app_errno(), words, sizeof words);
  char *text = f ? a_text(f, v, 0, &n) : NULL;
  fprintf(stderr, "app_process64: %s%s%s\n", text ? text : "", with_errno && text ? ": " : "", with_errno ? words : "");
  free(text);
  errno = saved;
}
static void s_exit(int status);
void impl_warn(const char *f, AVaList *v) { warn_text(1, f, v); }
void impl_warnx(const char *f, AVaList *v) { warn_text(0, f, v); }
void impl_err(int status, const char *f, AVaList *v) { impl_warn(f, v); s_exit(status); }
void impl_errx(int status, const char *f, AVaList *v) { impl_warnx(f, v); s_exit(status); }
THUNK(warn_thunk, 1, impl_warn)
THUNK(warnx_thunk, 1, impl_warnx)
THUNK(err_thunk, 2, impl_err)
THUNK(errx_thunk, 2, impl_errx)
static void s_vwarn(const char *f, AVaList *v) { AVaList c = *v; impl_warn(f, &c); }
static void s_vwarnx(const char *f, AVaList *v) { AVaList c = *v; impl_warnx(f, &c); }
static void s_verr(int status, const char *f, AVaList *v) { AVaList c = *v; impl_err(status, f, &c); }
static void s_verrx(int status, const char *f, AVaList *v) { AVaList c = *v; impl_errx(status, f, &c); }

// execl and its kin: the arguments up to the NULL as an argv (then, for execle, the environment).
static int exec_list(const char *path, const char *arg0, AVaList *v, int with_env, int search) {
  size_t n = 1;
  AVaList count = *v;
  if (arg0) while (va_gr(&count)) n++;
  char **argv = calloc(n + 1, sizeof *argv);
  if (!argv) { bionic_set_errno(ENOMEM); return -1; }
  argv[0] = (char *)arg0;
  if (arg0) for (size_t i = 1; (argv[i] = (char *)va_gr(v)); i++) {}
  extern char ***_NSGetEnviron(void);
  char **env = with_env ? (char **)va_gr(v) : *_NSGetEnviron();
  if (search) execvp(path, argv);
  else execve(path, argv, env);
  int e = errno;
  free(argv);
  bionic_set_errno(e);
  return -1;
}
int impl_execl(const char *p, const char *arg0, AVaList *v) { return exec_list(p, arg0, v, 0, 0); }
int impl_execle(const char *p, const char *arg0, AVaList *v) { return exec_list(p, arg0, v, 1, 0); }
int impl_execlp(const char *p, const char *arg0, AVaList *v) { return exec_list(p, arg0, v, 0, 1); }
THUNK(execl_thunk, 2, impl_execl)
THUNK(execle_thunk, 2, impl_execle)
THUNK(execlp_thunk, 2, impl_execlp)

// ---------------------------------------------------------------- errno

static const short errno_a2d[134] = {
    [1] = EPERM, [2] = ENOENT, [3] = ESRCH, [4] = EINTR, [5] = EIO, [6] = ENXIO, [7] = E2BIG, [8] = ENOEXEC, [9] = EBADF,
    [10] = ECHILD, [11] = EAGAIN, [12] = ENOMEM, [13] = EACCES, [14] = EFAULT, [15] = ENOTBLK, [16] = EBUSY, [17] = EEXIST,
    [18] = EXDEV, [19] = ENODEV, [20] = ENOTDIR, [21] = EISDIR, [22] = EINVAL, [23] = ENFILE, [24] = EMFILE, [25] = ENOTTY,
    [26] = ETXTBSY, [27] = EFBIG, [28] = ENOSPC, [29] = ESPIPE, [30] = EROFS, [31] = EMLINK, [32] = EPIPE, [33] = EDOM,
    [34] = ERANGE, [35] = EDEADLK, [36] = ENAMETOOLONG, [37] = ENOLCK, [38] = ENOSYS, [39] = ENOTEMPTY, [40] = ELOOP,
    [42] = ENOMSG, [43] = EIDRM, [60] = ENOSTR, [61] = ENODATA, [62] = ETIME, [63] = ENOSR, [66] = EREMOTE, [67] = ENOLINK,
    [71] = EPROTO, [72] = EMULTIHOP, [74] = EBADMSG, [75] = EOVERFLOW, [84] = EILSEQ, [87] = EUSERS, [88] = ENOTSOCK,
    [89] = EDESTADDRREQ, [90] = EMSGSIZE, [91] = EPROTOTYPE, [92] = ENOPROTOOPT, [93] = EPROTONOSUPPORT,
    [94] = ESOCKTNOSUPPORT, [95] = EOPNOTSUPP, [96] = EPFNOSUPPORT, [97] = EAFNOSUPPORT, [98] = EADDRINUSE,
    [99] = EADDRNOTAVAIL, [100] = ENETDOWN, [101] = ENETUNREACH, [102] = ENETRESET, [103] = ECONNABORTED,
    [104] = ECONNRESET, [105] = ENOBUFS, [106] = EISCONN, [107] = ENOTCONN, [108] = ESHUTDOWN, [109] = ETOOMANYREFS,
    [110] = ETIMEDOUT, [111] = ECONNREFUSED, [112] = EHOSTDOWN, [113] = EHOSTUNREACH, [114] = EALREADY,
    [115] = EINPROGRESS, [116] = ESTALE, [122] = EDQUOT, [125] = ECANCELED, [130] = EOWNERDEAD, [131] = ENOTRECOVERABLE,
};

// The Mac's errnos Android has no number for, as the nearest one it has: none may reach the app as it stands, where its
// value is another error. They go one way only (errno_a2d keeps the number's own Mac errno).
// ENOTCAPABLE, the Mac's 107: macOS 15's SDK, which CI and releases build with, ends at 106 and has no name for it.
enum { HOST_ENOTCAPABLE = 107, HOST_ELAST = ELAST > HOST_ENOTCAPABLE ? ELAST : HOST_ENOTCAPABLE };

static const struct { int host, android; } errno_nearest[] = {
    {ENOTSUP, 95 /* EOPNOTSUPP, which Android's ENOTSUP is */}, {EPROCLIM, 11}, {EBADRPC, 71}, {ERPCMISMATCH, 71},
    {EPROGUNAVAIL, 93}, {EPROGMISMATCH, 93}, {EPROCUNAVAIL, 38}, {EFTYPE, 22}, {EAUTH, 13}, {ENEEDAUTH, 13},
    {EPWROFF, 5}, {EDEVERR, 5}, {EBADEXEC, 8}, {EBADARCH, 8}, {ESHLIBVERS, 80}, {EBADMACHO, 8}, {ENOATTR, 61},
    {ENOPOLICY, 22}, {EQFULL, 105}, {HOST_ENOTCAPABLE, 1},
};

// The reverse of errno_a2d, by host errno (lowest Android value wins, as a scan from 1 would): every errno read by
// native code goes through it.
static unsigned char errno_d2a[HOST_ELAST + 1];

__attribute__((constructor)) static void init_errno_d2a(void) {
  for (int a = 133; a > 0; a--) {
    if (errno_a2d[a] > 0 && errno_a2d[a] <= HOST_ELAST) errno_d2a[errno_a2d[a]] = (unsigned char)a;
  }
  for (size_t i = 0; i < sizeof errno_nearest / sizeof *errno_nearest; i++) {
    int host = errno_nearest[i].host;
    if (!errno_d2a[host]) errno_d2a[host] = (unsigned char)errno_nearest[i].android;
  }
}

// An Android number the table has no host errno for, but whose value is one of the host's that means something else
// (the Mac's 62 is ELOOP, Android's is ETIME), is kept in the host's errno out of the host's range: as it stands, it
// would come back as the other number, and a host call failing with that one would look like no change.
enum { ERRNO_KEPT = 0x10000 };

static int a2d_errno(int a) {
  if (a > 0 && a < 134 && errno_a2d[a]) return errno_a2d[a];
  return a > 0 && a <= HOST_ELAST && errno_d2a[a] ? ERRNO_KEPT + a : a;
}

static int d2a_errno(int d) {
  if (d > ERRNO_KEPT && d <= ERRNO_KEPT + HOST_ELAST) return d - ERRNO_KEPT;
  return d > 0 && d <= HOST_ELAST && errno_d2a[d] ? errno_d2a[d] : d;
}

static __thread int t_errno, t_last;

int bionic_errno_to_android(int host) { return d2a_errno(host); }

// Without s_errno's sync, which would turn a number the library stored and the Mac has no errno for into another.
static int app_errno(void) { return t_errno != t_last ? t_errno : d2a_errno(errno); }

static int *s_errno(void) {
  // Android code both reads and assigns errno through this pointer, so sync in both directions.
  if (t_errno != t_last) errno = a2d_errno(t_errno);
  t_errno = t_last = d2a_errno(errno);
  return &t_errno;
}
// For shims that fail with an errno: also the Android-side copy, which code compiled against bionic reads through
// a pointer it got from __errno earlier (the function is const, so the compiler keeps the pointer).
static void set_errno(int e) {
  errno = e;
  t_errno = t_last = d2a_errno(e);
}
void bionic_set_errno(int host) { set_errno(host); }
int *bionic_errno_location(void) { return s_errno(); }
void bionic_errno_restore(int host, int android) {
  errno = host;
  t_errno = t_last = android;
}
int bionic_errno_to_host(int android) { return a2d_errno(android); }

// ---------------------------------------------------------------- pthread

// Android's pthread objects are smaller than Apple's. Each holds a pointer to a real host object made
// on first use, which also handles Android's all-zero static initialisers.
typedef struct { _Atomic(void *) host; } Shell;

// Android's objects are only int-aligned, while an atomic pointer must be 8-byte aligned. They are all
// at least 40 bytes, so there is always an aligned slot inside.
static inline Shell *shell_of(void *object) { return (Shell *)(((uintptr_t)object + 7) & ~7UL); }

static inline int is_static_init(void *p) { return (uintptr_t)p < 0x100000; }

static pthread_mutex_t *host_mutex(void *m) {
  Shell *s = shell_of(m);
  void *h = atomic_load(&s->host);
  if (!is_static_init(h)) return h;
  pthread_mutex_t *n = malloc(sizeof *n);
  pthread_mutexattr_t a;
  pthread_mutexattr_init(&a);
  // Android's static initialisers put the mutex type in the first word, in bits 14-15.
  int kind = (*(int *)m >> 14) & 3;
  pthread_mutexattr_settype(&a, kind == 1 ? PTHREAD_MUTEX_RECURSIVE : kind == 2 ? PTHREAD_MUTEX_ERRORCHECK : PTHREAD_MUTEX_NORMAL);
  pthread_mutex_init(n, &a);
  pthread_mutexattr_destroy(&a);
  if (atomic_compare_exchange_strong(&s->host, &h, n)) return n;
  pthread_mutex_destroy(n);
  free(n);
  return atomic_load(&s->host);
}

// Bionic's three attribute objects that are one long keep what was set: the process-shared flag in this bit, with the
// type, protocol or clock below it. There is one process here, so a shared object (LMDB's lock file is a mapping with a
// mutex in it) is an ordinary one: everything that maps the memory reads the same host object's address from it.
#define ATTR_SHARED (1L << 16)
static int s_attr_setpshared(long *a, int shared) {
  if (shared != 0 && shared != 1) return EINVAL;  // 22 on both; macOS's own numbers are 1 and 2
  *a = shared ? *a | ATTR_SHARED : *a & ~ATTR_SHARED;
  return 0;
}
static int s_attr_getpshared(const long *a, int *shared) { *shared = (*a & ATTR_SHARED) != 0; return 0; }

static int s_mutexattr_init(long *a) { *a = 0; return 0; }
static int s_mutexattr_destroy(long *a) { return 0; }
// The type in the low byte, as bionic's; the protocol (0 PTHREAD_PRIO_NONE, 1 INHERIT) is remembered only.
static int s_mutexattr_settype(long *a, int t) { *a = (*a & ~0xffL) | t; return 0; }
static int s_mutexattr_gettype(long *a, int *t) { *t = (int)(*a & 0xff); return 0; }
static int s_mutexattr_setprotocol(long *a, int p) {
  if (p < 0 || p > 1) return EINVAL;  // 22 on both
  *a = (*a & ~0xff00L) | (long)p << 8;
  return 0;
}
static int s_mutexattr_getprotocol(long *a, int *p) { *p = (int)(*a >> 8 & 0xff); return 0; }
static int s_mutex_init(void *m, long *attr) {
  pthread_mutex_t *n = malloc(sizeof *n);
  pthread_mutexattr_t a;
  pthread_mutexattr_init(&a);
  int t = attr ? (int)(*attr & 0xff) : 0;
  pthread_mutexattr_settype(&a, t == 1 ? PTHREAD_MUTEX_RECURSIVE : t == 2 ? PTHREAD_MUTEX_ERRORCHECK : PTHREAD_MUTEX_NORMAL);
  int r = pthread_mutex_init(n, &a);
  pthread_mutexattr_destroy(&a);
  atomic_store(&shell_of(m)->host, n);
  return r;
}
static int s_mutex_destroy(void *m) {
  void *h = atomic_exchange(&shell_of(m)->host, NULL);
  if (!is_static_init(h)) {
    pthread_mutex_destroy(h);
    free(h);
  }
  return 0;
}
static int s_mutex_lock(void *m) { return d2a_errno(pthread_mutex_lock(host_mutex(m))); }
static int s_mutex_trylock(void *m) { return d2a_errno(pthread_mutex_trylock(host_mutex(m))); }
static int s_mutex_unlock(void *m) { return d2a_errno(pthread_mutex_unlock(host_mutex(m))); }

typedef struct { _Atomic(void *) host; _Atomic int clock; } CondShell;
static inline CondShell *cond_shell(void *c) { return (CondShell *)shell_of(c); }

// Android's static initialisers: PTHREAD_COND_INITIALIZER is all zeros, PTHREAD_COND_INITIALIZER_MONOTONIC_NP has 2
// in its first int. That int is the host slot's low half when the object is 8-aligned (read from h, the slot's value
// already loaded atomically), else the int just before the slot, which nothing else writes.
static int static_cond_monotonic(void *c, void *h) {
  uintptr_t first = (void *)shell_of(c) == c ? (uintptr_t)h : (uint32_t)*(int *)c;
  return (first & 2) != 0;
}

static pthread_cond_t *host_cond(void *c) {
  Shell *s = shell_of(c);
  void *h = atomic_load(&s->host);
  if (!is_static_init(h)) return h;
  if (static_cond_monotonic(c, h)) cond_shell(c)->clock = 1;  // every thread racing here stores the same
  pthread_cond_t *n = malloc(sizeof *n);
  pthread_cond_init(n, NULL);
  if (atomic_compare_exchange_strong(&s->host, &h, n)) return n;
  pthread_cond_destroy(n);
  free(n);
  return atomic_load(&s->host);
}
// CondShell.clock: the clock a condition variable's timed waits measure their deadline on, kept beside its host
// pointer (Android's pthread_cond_t is 48 bytes): 0 is CLOCK_REALTIME, 1 CLOCK_MONOTONIC (pthread_condattr_setclock,
// or the monotonic static initialiser, read by host_cond).

// Boxed at once, so host_cond never reads a static initialiser's flag left in the object (a 4 mod 8 one keeps its
// first int outside the shell) over the clock asked for here.
static int s_cond_init(void *c, void *a) {
  pthread_cond_t *n = malloc(sizeof *n);
  pthread_cond_init(n, NULL);
  // Android's pthread_condattr_t is a long; ours holds the clock pthread_condattr_setclock set (see s_condattr_init).
  cond_shell(c)->clock = a ? (int)(*(long *)a & 0xff) : 0;
  atomic_store(&shell_of(c)->host, n);
  return 0;
}
static int s_cond_destroy(void *c) {
  void *h = atomic_exchange(&shell_of(c)->host, NULL);
  if (!is_static_init(h)) {
    pthread_cond_destroy(h);
    free(h);
  }
  return 0;
}
static int s_cond_signal(void *c) { return pthread_cond_signal(host_cond(c)); }
static int s_cond_broadcast(void *c) { return pthread_cond_broadcast(host_cond(c)); }
static int s_cond_wait(void *c, void *m) { return d2a_errno(pthread_cond_wait(host_cond(c), host_mutex(m))); }
static int s_clock_gettime(int id, struct timespec *t);
// A deadline on Android's clock [clk] (0 realtime, 1 monotonic). Apple's pthread_cond_timedwait takes realtime
// deadlines only: a monotonic one (seconds since boot) read as realtime is long past, so every wait returned at
// once and callers that wait in a loop spun a core each (WebRTC's threads: two cores for as long as an app ran).
// So a monotonic deadline becomes a relative wait, measured from the same clock clock_gettime gives the app.
static int cond_wait_until(void *c, void *m, int clk, const struct timespec *t) {
  if (clk == 0) return d2a_errno(pthread_cond_timedwait(host_cond(c), host_mutex(m), t));
  struct timespec now, rel;
  s_clock_gettime(clk, &now);
  rel.tv_sec = t->tv_sec - now.tv_sec;
  rel.tv_nsec = t->tv_nsec - now.tv_nsec;
  if (rel.tv_nsec < 0) { rel.tv_nsec += 1000000000L; rel.tv_sec--; }
  if (rel.tv_sec < 0) return d2a_errno(ETIMEDOUT);
  return d2a_errno(pthread_cond_timedwait_relative_np(host_cond(c), host_mutex(m), &rel));
}
static int s_cond_timedwait(void *c, void *m, const struct timespec *t) {
  host_cond(c);  // a static initialiser's clock is known once it is boxed
  return cond_wait_until(c, m, cond_shell(c)->clock, t);
}
static int s_cond_timedwait_monotonic(void *c, void *m, const struct timespec *t) { return cond_wait_until(c, m, 1, t); }
static int s_cond_clockwait(void *c, void *m, int clk, const struct timespec *t) {
  if (clk != 0 && clk != 1) return 22;  // EINVAL: bionic takes CLOCK_REALTIME and CLOCK_MONOTONIC only
  return cond_wait_until(c, m, clk, t);
}
static int s_condattr_init(void *a) { *(long *)a = 0; return 0; }
static int s_condattr_noop(void *a) { return 0; }
static int s_condattr_setclock(void *a, int clk) {
  if (clk != 0 && clk != 1) return 22;
  *(long *)a = (*(long *)a & ~0xffL) | clk;
  return 0;
}
static int s_condattr_getclock(const void *a, int *clk) { *clk = (int)(*(const long *)a & 0xff); return 0; }

// Barriers: macOS has none. Android's pthread_barrier_t is 32 bytes, 8-aligned; it holds a pointer to this.
// `leaving` counts released threads that have not yet let go of the mutex: destroy waits for them, so a thread
// that returns from a round and destroys the barrier cannot free it under its peers.
typedef struct { pthread_mutex_t m; pthread_cond_t c; unsigned count, waiting, cycle, leaving; } Barrier;
static int s_barrier_init(void *b, const void *attr, unsigned count) {
  if (count == 0) return 22;  // EINVAL
  Barrier *h = malloc(sizeof *h);
  pthread_mutex_init(&h->m, NULL);
  pthread_cond_init(&h->c, NULL);
  h->count = count;
  h->waiting = h->cycle = h->leaving = 0;
  atomic_store(&shell_of(b)->host, h);
  return 0;
}
static int s_barrier_destroy(void *b) {
  Barrier *h = atomic_load(&shell_of(b)->host);
  if (!h) return 22;
  pthread_mutex_lock(&h->m);
  if (h->waiting) {
    pthread_mutex_unlock(&h->m);
    return 16;  // EBUSY: threads are waiting in it, as bionic answers
  }
  while (h->leaving) pthread_cond_wait(&h->c, &h->m);
  atomic_store(&shell_of(b)->host, NULL);
  pthread_mutex_unlock(&h->m);
  pthread_cond_destroy(&h->c);
  pthread_mutex_destroy(&h->m);
  free(h);
  return 0;
}
// The last thread to arrive releases the others and gets PTHREAD_BARRIER_SERIAL_THREAD (-1), as on Android.
static int s_barrier_wait(void *b) {
  Barrier *h = atomic_load(&shell_of(b)->host);
  if (!h) return 22;
  pthread_mutex_lock(&h->m);
  unsigned cycle = h->cycle;
  if (++h->waiting == h->count) {
    h->waiting = 0;
    h->cycle++;
    h->leaving += h->count - 1;
    pthread_cond_broadcast(&h->c);
    pthread_mutex_unlock(&h->m);
    return -1;
  }
  while (cycle == h->cycle) pthread_cond_wait(&h->c, &h->m);
  if (--h->leaving == 0) pthread_cond_broadcast(&h->c);  // a destroy may be waiting for the last one out
  pthread_mutex_unlock(&h->m);
  return 0;
}
// Unnamed semaphores: macOS's sem_init fails with ENOSYS, so a library that takes it as infallible (as it is on
// Android) found every sem_wait returning at once (issue 848: a thread handed a pointer to its stack to another and
// returned before that one read it). Android's sem_t is 16 bytes, int-aligned; it holds a pointer to this, made by
// sem_init or, for one left all zeros, on first use (a count of 0, as bionic reads it).
// No lock, so sem_post stays async-signal-safe as POSIX requires (a handler that posts while its thread is inside
// another call on the same semaphore). [count] is the available count, or minus the number of waiters; a post that
// finds waiters wakes one through a Mach semaphore (semaphore_signal is safe in a handler). A post touches nothing
// after its signal, and a waiter returns only after it, so destroying the semaphore right after a wait is safe.
// Waits are relative waits measured on the deadline's clock; none returns EINTR (bionic's may, for apps targeting
// API 24 and up, so callers already retry).
typedef struct { _Atomic int count; semaphore_t wake; } Sem;
#define A_SEM_VALUE_MAX 0x3fffffff  // bionic's SEM_VALUE_MAX
static Sem *sem_new(int value) {
  Sem *n = malloc(sizeof *n);
  atomic_init(&n->count, value);
  semaphore_create(mach_task_self(), &n->wake, SYNC_POLICY_FIFO, 0);
  return n;
}
static void sem_free(Sem *h) {
  semaphore_destroy(mach_task_self(), h->wake);
  free(h);
}
static Sem *host_sem(void *s) {
  Shell *sh = shell_of(s);
  void *h = atomic_load(&sh->host);
  if (h) return h;
  Sem *n = sem_new(0);
  if (atomic_compare_exchange_strong(&sh->host, &h, n)) return n;
  sem_free(n);
  return atomic_load(&sh->host);
}
static int s_sem_init(void *s, int pshared, unsigned value) {
  if (value > A_SEM_VALUE_MAX) { set_errno(EINVAL); return -1; }
  atomic_store(&shell_of(s)->host, sem_new((int)value));
  return 0;
}
static int s_sem_destroy(void *s) {
  Sem *h = atomic_exchange(&shell_of(s)->host, NULL);
  if (h) sem_free(h);
  return 0;
}
static int s_sem_post(void *s) {
  Sem *h = host_sem(s);
  int c = atomic_load(&h->count);
  do {
    if (c >= A_SEM_VALUE_MAX) { set_errno(EOVERFLOW); return -1; }
  } while (!atomic_compare_exchange_weak(&h->count, &c, c + 1));
  if (c < 0) semaphore_signal(h->wake);  // a waiter had taken this count in advance: wake one
  return 0;
}
static int s_sem_trywait(void *s) {
  Sem *h = host_sem(s);
  int c = atomic_load(&h->count);
  do {
    if (c <= 0) { set_errno(EAGAIN); return -1; }
  } while (!atomic_compare_exchange_weak(&h->count, &c, c - 1));
  return 0;
}
static int s_sem_wait(void *s) {
  Sem *h = host_sem(s);
  if (atomic_fetch_sub(&h->count, 1) > 0) return 0;
  while (semaphore_wait(h->wake) != KERN_SUCCESS) {}  // KERN_ABORTED: a signal; wait again
  return 0;
}
// Until an absolute deadline [t] on Android's clock [clk] (0 realtime, 1 monotonic). As bionic, an available count
// is taken even when the deadline is invalid or past; an invalid one is EINVAL only when the call would block.
static int sem_wait_until(void *s, int clk, const struct timespec *t) {
  if (s_sem_trywait(s) == 0) return 0;
  if (!t || t->tv_nsec < 0 || t->tv_nsec >= 1000000000L) { set_errno(EINVAL); return -1; }
  Sem *h = host_sem(s);
  if (atomic_fetch_sub(&h->count, 1) > 0) return 0;  // a post came in between
  for (;;) {
    struct timespec now;
    s_clock_gettime(clk, &now);
    long long ns = (long long)(t->tv_sec - now.tv_sec) * 1000000000LL + (t->tv_nsec - now.tv_nsec);
    if (ns > 0) {
      mach_timespec_t rel = {(unsigned)(ns / 1000000000LL), (clock_res_t)(ns % 1000000000LL)};
      kern_return_t k = semaphore_timedwait(h->wake, rel);
      if (k == KERN_SUCCESS) return 0;
      if (k != KERN_OPERATION_TIMED_OUT) continue;  // KERN_ABORTED: a signal; wait out the rest
    }
    // Past the deadline: give the count taken in advance back, unless a post has already claimed it for this
    // waiter (count no longer negative), whose signal is then on its way.
    int c = atomic_load(&h->count);
    while (c < 0) {
      if (atomic_compare_exchange_weak(&h->count, &c, c + 1)) { set_errno(ETIMEDOUT); return -1; }
    }
    while (semaphore_wait(h->wake) != KERN_SUCCESS) {}
    return 0;
  }
}
static int s_sem_timedwait(void *s, const struct timespec *t) { return sem_wait_until(s, 0, t); }
static int s_sem_timedwait_monotonic(void *s, const struct timespec *t) { return sem_wait_until(s, 1, t); }
static int s_sem_clockwait(void *s, int clk, const struct timespec *t) {
  if (clk != 0 && clk != 1) { set_errno(EINVAL); return -1; }
  return sem_wait_until(s, clk, t);
}
static int s_sem_getvalue(void *s, int *v) {
  int c = atomic_load(&host_sem(s)->count);
  *v = c < 0 ? 0 : c;  // bionic gives 0, not minus the waiters
  return 0;
}
// Named semaphores: bionic has none (sem_open fails with ENOSYS). macOS's would hand back its own sem_t, which the
// calls above cannot take, so they fail here as on Android.
static void *s_sem_open(const char *name, int flags, ...) { set_errno(ENOSYS); return NULL; }
static int s_sem_close(void *s) { set_errno(EINVAL); return -1; }
static int s_sem_unlink(const char *name) { set_errno(ENOENT); return -1; }

static int s_barrierattr_init(int *a) { *a = 0; return 0; }
static int s_barrierattr_destroy(int *a) { return 0; }
static int s_barrierattr_setpshared(int *a, int v) { *a = v; return 0; }
static int s_barrierattr_getpshared(const int *a, int *v) { *v = *a; return 0; }

static pthread_rwlock_t *host_rwlock(void *l) {
  Shell *s = shell_of(l);
  void *h = atomic_load(&s->host);
  if (h) return h;
  pthread_rwlock_t *n = malloc(sizeof *n);
  pthread_rwlock_init(n, NULL);
  if (atomic_compare_exchange_strong(&s->host, &h, n)) return n;
  pthread_rwlock_destroy(n);
  free(n);
  return atomic_load(&s->host);
}
static int s_rwlock_init(void *l, void *a) { atomic_store(&shell_of(l)->host, NULL); return 0; }
static int s_rwlock_destroy(void *l) {
  void *h = atomic_exchange(&shell_of(l)->host, NULL);
  if (h) {
    pthread_rwlock_destroy(h);
    free(h);
  }
  return 0;
}
static int s_rwlock_rdlock(void *l) { return d2a_errno(pthread_rwlock_rdlock(host_rwlock(l))); }
static int s_rwlock_wrlock(void *l) { return d2a_errno(pthread_rwlock_wrlock(host_rwlock(l))); }
static int s_rwlock_tryrdlock(void *l) { return d2a_errno(pthread_rwlock_tryrdlock(host_rwlock(l))); }
static int s_rwlock_trywrlock(void *l) { return d2a_errno(pthread_rwlock_trywrlock(host_rwlock(l))); }
static int s_rwlock_unlock(void *l) { return d2a_errno(pthread_rwlock_unlock(host_rwlock(l))); }

static int s_once(_Atomic int *once, void (*fn)(void)) {
  int expect = 0;
  if (atomic_compare_exchange_strong(once, &expect, 1)) {
    fn();
    atomic_store(once, 2);
    return 0;
  }
  while (atomic_load(once) != 2) sched_yield();
  return 0;
}

// The destructors of the app's pthread keys, by the key (a small number on a Mac), and whether this thread is in exit().
enum { APP_KEYS = 1024, DESTRUCTOR_ROUNDS = 4 };  // Android's PTHREAD_DESTRUCTOR_ITERATIONS
typedef void (*Destructor)(void *);
static _Atomic(Destructor) app_destructors[APP_KEYS];
static __thread int in_exit;

// What pthread does for the app's keys as a thread ends, done earlier: on a Mac a key's destructor comes after HotSpot's
// thread-local storage is gone, so one that calls into Java crashed, and one that detaches the thread, as Android's
// guide to JNI has it, did nothing. s_setspecific has this run while that storage is there; javathread.h also runs it
// before apksim detaches a thread. Not under exit(), which runs no destructor of a key.
void bionic_run_key_destructors(void) {
  if (in_exit) return;
  for (int round = 0; round <= DESTRUCTOR_ROUNDS; round++) {
    int any = 0;
    for (int k = 0; k < APP_KEYS; k++) {
      Destructor d = atomic_load(&app_destructors[k]);
      void *value = d ? pthread_getspecific((pthread_key_t)k) : NULL;
      if (!value) continue;
      pthread_setspecific((pthread_key_t)k, NULL);
      // What the last round left is dropped, as on a device: pthread would run it after the detach.
      if (round < DESTRUCTOR_ROUNDS) d(value), any = 1;
    }
    if (!any) return;
  }
}

static void s_exit(int status) {
  in_exit = 1;
  exit(status);
}

// Android pthread_key_t is int; Apple's is unsigned long.
static int s_key_create(int *k, void (*d)(void *)) {
  pthread_key_t key;
  Destructor entry = (Destructor)DBT_ENTRY(d);  // signals are off in a thread that ends: no fault to go by
  int r = pthread_key_create(&key, entry);
  if (!r && key < APP_KEYS) atomic_store(&app_destructors[key], entry);
  *k = (int)key;
  return d2a_errno(r);  // out of keys is EAGAIN, another number on a Mac
}
static int s_key_delete(int k) {
  if ((unsigned)k < APP_KEYS) atomic_store(&app_destructors[k], NULL);
  return pthread_key_delete((pthread_key_t)(unsigned)k);
}
static void *s_getspecific(int k) { return pthread_getspecific((pthread_key_t)(unsigned)k); }
// The first value a thread gives a key with a destructor registers the run above, once for good: whichever way the app got
// its JavaVM, and whether it attaches the thread before this, after it, again and again, or only in the destructor.
extern void _tlv_atexit(void (*fn)(void *), void *arg);
static __thread int keys_end;
static void keys_before_storage(void *unused) {
  (void)unused;
  bionic_run_key_destructors();
}
static int s_setspecific(int k, const void *v) {
  int r = pthread_setspecific((pthread_key_t)(unsigned)k, v);
  if (v && !keys_end && !r && (unsigned)k < APP_KEYS && atomic_load(&app_destructors[k])) {
    keys_end = 1;
    _tlv_atexit(keys_before_storage, NULL);
  }
  return r;
}

// pthread_attr_t: holds the settings until pthread_create (Android's is 56 bytes on arm64). Android's constants:
// PTHREAD_CREATE_DETACHED is 1 (Apple's 2), SCHED_OTHER 0, PTHREAD_SCOPE_SYSTEM 0.
typedef struct { int detach; size_t stack; void *base; size_t guard; int policy, priority, inherit, scope; } AAttr;
static int s_attr_init(AAttr *a) { memset(a, 0, sizeof *a); a->guard = 16384; return 0; }
static int s_attr_destroy(AAttr *a) { return 0; }
static int s_attr_setdetachstate(AAttr *a, int d) { a->detach = d; return 0; }
static int s_attr_getdetachstate(AAttr *a, int *d) { *d = a->detach; return 0; }
static int s_attr_setstacksize(AAttr *a, size_t s) { a->stack = s; return 0; }
static int s_attr_getstacksize(AAttr *a, size_t *s) { *s = a->stack ? a->stack : 1 << 20; return 0; }
static int s_attr_setstack(AAttr *a, void *base, size_t size) { a->base = base; a->stack = size; return 0; }
static int s_attr_getstack(AAttr *a, void **base, size_t *size) {
  *base = a->base;
  return s_attr_getstacksize(a, size);
}
static int s_attr_setguardsize(AAttr *a, size_t s) { a->guard = s; return 0; }
static int s_attr_getguardsize(AAttr *a, size_t *s) { *s = a->guard; return 0; }
static int s_attr_setschedparam(AAttr *a, const int *p) { a->priority = *p; return 0; }
static int s_attr_getschedparam(AAttr *a, int *p) { *p = a->priority; return 0; }
static int s_attr_setschedpolicy(AAttr *a, int p) { a->policy = p; return 0; }
static int s_attr_getschedpolicy(AAttr *a, int *p) { *p = a->policy; return 0; }
static int s_attr_setinheritsched(AAttr *a, int p) { a->inherit = p; return 0; }
static int s_attr_getinheritsched(AAttr *a, int *p) { *p = a->inherit; return 0; }
static int s_attr_setscope(AAttr *a, int p) { a->scope = p; return 0; }
static int s_attr_getscope(AAttr *a, int *p) { *p = a->scope; return 0; }

// Which threads are detached, for pthread_getattr_np: macOS cannot report it (a list that grows as needed). pthread_create records a new thread's
// state while holding the lock (clearing any left by an exited thread with the same pthread_t), so neither the
// thread's exit, which drops it, nor a pthread_detach right after create, which records it, can come first.
static pthread_mutex_t detached_lock = PTHREAD_MUTEX_INITIALIZER;
static pthread_t *detached;
static int detached_n, detached_cap;
static pthread_key_t exit_key;
static pthread_once_t exit_once = PTHREAD_ONCE_INIT;

static void set_detached_locked(pthread_t t, int on) {
  int i = 0;
  while (i < detached_n && !pthread_equal(detached[i], t)) i++;
  if (on && i == detached_n) {
    if (detached_n == detached_cap) {
      int cap = detached_cap ? detached_cap * 2 : 64;
      pthread_t *grown = realloc(detached, cap * sizeof *grown);
      if (!grown) return;  // out of memory: this thread reads as joinable
      detached = grown;
      detached_cap = cap;
    }
    detached[detached_n++] = t;
  }
  if (!on && i < detached_n) detached[i] = detached[--detached_n];
}
static void set_detached(pthread_t t, int on) {
  pthread_mutex_lock(&detached_lock);
  set_detached_locked(t, on);
  pthread_mutex_unlock(&detached_lock);
}
static int is_detached(pthread_t t) {
  pthread_mutex_lock(&detached_lock);
  int found = 0;
  for (int i = 0; i < detached_n && !found; i++) found = pthread_equal(detached[i], t);
  pthread_mutex_unlock(&detached_lock);
  return found;
}
static void thread_exiting(void *unused) { set_detached(pthread_self(), 0); }
static void make_exit_key(void) { pthread_key_create(&exit_key, thread_exiting); }

typedef struct { void *(*fn)(void *); void *arg, *signals; char *base; size_t size; } ThreadStart;
#ifdef APKSIM_ART_BRIDGE
// Java's part of a thread's stack, more than what the app asks for: the engine answers its calls there.
enum { JAVA_STACK = 512 * 1024 };
void *art_run_on(void *(*fn)(void *), void *argument, uintptr_t sp);
static __thread char *own_base;  // the stack the app gave this thread
static __thread size_t own_size;
#endif
void jt_alt_install(void);  // jnibridge.c: an alternate signal stack, so a stack overflow is reported (issue 876)
static void *thread_start(void *p) {
  ThreadStart s = *(ThreadStart *)p;
  free(p);
  jt_alt_install();
  signals_begin(s.signals);
  pthread_setspecific(exit_key, (void *)1);  // so thread_exiting runs
#ifdef APKSIM_ART_BRIDGE
  if (s.base) return own_base = s.base, own_size = s.size, art_run_on(s.fn, s.arg, (uintptr_t)s.base + s.size);
#endif
  return s.fn(s.arg);
}
// Under the lock: once detached, the thread may exit (its record dropped under the lock) and its pthread_t go to a new
// thread (recorded under the lock), neither of which can then come between the detach and this record.
static int s_pthread_detach(pthread_t t) {
  pthread_mutex_lock(&detached_lock);
  int r = pthread_detach(t);
  if (!r) set_detached_locked(t, 1);
  pthread_mutex_unlock(&detached_lock);
  return d2a_errno(r);
}

// A running thread's attributes, as engines read their stack bounds (Hermes, V8): macOS gives the stack's top and
// size; Android's attribute has its lowest address.
static int s_getattr_np(pthread_t t, AAttr *a) {
  s_attr_init(a);
  a->stack = pthread_get_stacksize_np(t);
  a->base = (char *)pthread_get_stackaddr_np(t) - a->stack;
#ifdef APKSIM_ART_BRIDGE
  if (own_base && pthread_equal(t, pthread_self())) a->base = own_base, a->stack = own_size;
#endif
  a->detach = is_detached(t);  // Android's PTHREAD_CREATE_DETACHED is 1
  return 0;
}

static int s_pthread_create(pthread_t *t, const AAttr *a, void *(*fn)(void *), void *arg) {
  pthread_once(&exit_once, make_exit_key);
  pthread_attr_t h;
  pthread_attr_init(&h);
  size_t stack = a && a->stack ? a->stack : 1 << 20;
  size_t page = 16384;
#ifdef APKSIM_ART_BRIDGE
  int r = pthread_attr_setstacksize(&h, ((a && a->base ? 0 : stack) + JAVA_STACK + page - 1) & ~(page - 1));
  if (r || (a && a->base && stack < page)) {
    pthread_attr_destroy(&h);
    return d2a_errno(EINVAL);
  }
#else
  if (a && a->base) {
    // The app's own stack: if macOS refuses it (alignment, size), say so rather than run on another one.
    int r = pthread_attr_setstack(&h, a->base, stack);
    if (r) {
      pthread_attr_destroy(&h);
      return d2a_errno(r);
    }
  } else {
    pthread_attr_setstacksize(&h, (stack + page - 1) & ~(page - 1));
  }
#endif
  int detach = a && a->detach;
  if (detach) pthread_attr_setdetachstate(&h, PTHREAD_CREATE_DETACHED);
  ThreadStart *s = malloc(sizeof *s);
  pthread_mutex_lock(&detached_lock);
  void *signals = signals_new_thread();
  *s = (ThreadStart){(void *(*)(void *))DBT_ENTRY(fn), arg, signals, a ? a->base : NULL, stack};
#ifndef APKSIM_ART_BRIDGE
  int
#endif
  r = pthread_create(t, &h, thread_start, s);
  signals_made(signals, r ? NULL : *t, r);
  if (r) free(s);
  else set_detached_locked(*t, detach);
  pthread_mutex_unlock(&detached_lock);
  pthread_attr_destroy(&h);
  return d2a_errno(r);
}
static int s_pthread_join(pthread_t t, void **result) {
  return d2a_errno(pthread_equal(t, pthread_self()) ? EDEADLK : pthread_join(t, result));
}
// Threads' names, as /proc has them (devicepaths.c, which is in the process from its start): a thread may name another.
static int (*name_thread)(pthread_t, const char *);
static int (*thread_name)(pthread_t, char *);
static int s_pthread_setname(pthread_t t, const char *name) {
  if (strlen(name) >= 16) return d2a_errno(ERANGE);
  if (name_thread) return d2a_errno(name_thread(t, name));
  if (pthread_equal(t, pthread_self())) pthread_setname_np(name);
  return 0;
}
static int s_pthread_getname(pthread_t t, char *out, size_t size) {
  if (size < 16) return d2a_errno(ERANGE);
  return d2a_errno(thread_name ? thread_name(t, out) : pthread_getname_np(t, out, size));
}
static int s_setschedparam(pthread_t t, int p, void *x) { return 0; }
// An app may set the priority of its own threads on Android; macOS refuses a Linux tid (ESRCH). Nothing changes: the
// caller (Flutter's engine logs a failure) gets success.
static int s_setpriority(int which, unsigned id, int prio) { return 0; }
static int s_getpriority(int which, unsigned id) { return 0; }
// Likewise its threads' CPU affinity (the engine pins its UI and raster threads to the faster cores): macOS has no
// such call, so every CPU is the set, and setting one changes nothing. A thread reads SCHED_OTHER (Linux's 0) at
// priority 0, as pthread_setschedparam above changes nothing either.
static long s_sysconf(int name);
static int s_sched_setaffinity(int pid, size_t size, const void *set) { return 0; }
static int s_sched_getaffinity(int pid, size_t size, unsigned char *set) {
  if (!set || size == 0) { set_errno(EINVAL); return -1; }
  memset(set, 0, size);
  long n = s_sysconf(0x61);
  for (long i = 0; i < n && i < (long)size * 8; i++) set[i / 8] |= (unsigned char)(1u << (i % 8));
  return 0;
}
// CPU_COUNT.
static int s_sched_cpucount(size_t size, const unsigned char *set) {
  int n = 0;
  for (size_t i = 0; i < size; i++) n += __builtin_popcount(set[i]);
  return n;
}
// The processor this thread runs on, below the number sysconf gives. getcpu's node is the only one there is.
static int s_sched_getcpu(void) {
  size_t cpu = 0;
  long n = s_sysconf(0x60);
  return pthread_cpu_number_np(&cpu) ? 0 : (int)(n > 0 ? cpu % (size_t)n : cpu);
}
static int s_getschedparam(pthread_t t, int *policy, int *param) {
  if (policy) *policy = 0;
  if (param) *param = 0;
  return 0;
}
static int s_atfork(void (*a)(void), void (*b)(void), void (*c)(void), void *d) { return 0; }
// As Process.myTid and /proc/self/task have it (devicepaths.c): the main thread's is the process's id.
static long (*thread_number)(void), (*thread_number_of)(pthread_t);
static int (*thread_cpu)(long, uint64_t *, uint64_t *);
#ifdef APKSIM_ART_BRIDGE
long art_gettid(void), art_gettid_of(pthread_t t);
int art_name_thread(pthread_t t, const char *name), art_thread_name(pthread_t t, char *name);
#endif
__attribute__((constructor)) static void find_thread_number(void) {
#ifdef APKSIM_ART_BRIDGE
  thread_number = art_gettid, thread_number_of = art_gettid_of, name_thread = art_name_thread, thread_name = art_thread_name;
  return;
#endif
  thread_number = (long (*)(void))dlsym(RTLD_DEFAULT, "apksim_thread_id");  // that library is in the process from its start
  thread_number_of = (long (*)(pthread_t))dlsym(RTLD_DEFAULT, "apksim_thread_id_of");
  thread_cpu = (int (*)(long, uint64_t *, uint64_t *))dlsym(RTLD_DEFAULT, "apksim_thread_cpu");
  name_thread = (int (*)(pthread_t, const char *))dlsym(RTLD_DEFAULT, "apksim_name_thread");
  thread_name = (int (*)(pthread_t, char *))dlsym(RTLD_DEFAULT, "apksim_thread_name");
}
long bionic_gettid(void) {
  if (thread_number) return thread_number();
  uint64_t id;
  pthread_threadid_np(NULL, &id);
  return (long)id;
}
long bionic_gettid_of(pthread_t t) {
  if (thread_number_of) return thread_number_of(t);
  uint64_t id;
  return pthread_threadid_np(t, &id) ? -1 : (long)id;
}

// ---------------------------------------------------------------- files

typedef struct {
  uint64_t st_dev, st_ino;
  uint32_t st_mode, st_nlink, st_uid, st_gid;
  uint64_t st_rdev, pad1;
  int64_t st_size;
  int32_t st_blksize, pad2;
  int64_t st_blocks;
  struct timespec st_atim, st_mtim, st_ctim;
  uint32_t unused4, unused5;
} AStat;

static void to_astat(const struct stat *s, AStat *a) {
  memset(a, 0, sizeof *a);
  a->st_dev = s->st_dev;
  a->st_ino = s->st_ino;
  a->st_mode = s->st_mode;
  a->st_nlink = s->st_nlink;
  a->st_uid = s->st_uid;
  a->st_gid = s->st_gid;
  a->st_rdev = s->st_rdev;
  a->st_size = s->st_size;
  a->st_blksize = s->st_blksize;
  a->st_blocks = s->st_blocks;
  a->st_atim = s->st_atimespec;
  a->st_mtim = s->st_mtimespec;
  a->st_ctim = s->st_ctimespec;
}

_Static_assert(sizeof(AStat) == 128, "bionic's struct stat on arm64");
void bionic_stat_to_android(const struct stat *s, void *a) { to_astat(s, a); }

static int s_stat(const char *p, AStat *a) {
  struct stat s;
  int r = stat(p, &s);
  if (!r) to_astat(&s, a);
  return r;
}
static int s_lstat(const char *p, AStat *a) {
  struct stat s;
  int r = lstat(p, &s);
  if (!r) to_astat(&s, a);
  return r;
}
static int s_fstat(int fd, AStat *a) {
  struct stat s;
  int r = fstat(fd, &s);
  if (!r) to_astat(&s, a);
  return r;
}
static int s_fstatat(int d, const char *p, AStat *a, int flags) {
  struct stat s;
  if (d == -100) d = AT_FDCWD;
  int r = fstatat(d, p, &s, flags & 0x100 ? AT_SYMLINK_NOFOLLOW : 0);
  if (!r) to_astat(&s, a);
  return r;
}

static int map_open_flags(int a) {
  int d = a & 3;
  if (a & 0100) d |= O_CREAT;
  if (a & 0200) d |= O_EXCL;
  if (a & 0400) d |= O_NOCTTY;
  if (a & 01000) d |= O_TRUNC;
  if (a & 02000) d |= O_APPEND;
  if (a & 04000) d |= O_NONBLOCK;
  if (a & 010000) d |= O_DSYNC;
  if (a & 040000) d |= O_DIRECTORY;
  if (a & 0100000) d |= O_NOFOLLOW;
  if (a & 02000000) d |= O_CLOEXEC;
  return d;
}
static int unmap_open_flags(int d) {
  int a = d & 3;
  if (d & O_APPEND) a |= 02000;
  if (d & O_NONBLOCK) a |= 04000;
  return a;
}
// Variadic in C, but the mode is simply in the next register under Android's ABI.
// /proc/self/auxv, which Go's runtime reads for the page size and the CPU's features (its cpu package reads the ID
// registers when there is none, which EL0 cannot here). HWCAP is every Apple Silicon Mac's: FP ASIMD AES PMULL SHA1 SHA2
// CRC32 ATOMICS FPHP ASIMDHP JSCVT FCMA LRCPC SHA3 ASIMDDP SHA512 ASIMDFHM DIT; not CPUID, for the reason above.
// A pipe with the bytes in it: read once from start to end, as everyone does.
static int open_auxv(void) {
  const uint64_t aux[][2] = {{6 /* AT_PAGESZ */, 16384}, {16 /* AT_HWCAP */, 0x1b2e7fb}, {17 /* AT_CLKTCK */, 100},
                             {23 /* AT_SECURE */, 0}, {26 /* AT_HWCAP2 */, 0}, {0, 0}};
  int fds[2];
  if (pipe(fds)) return -1;
  ssize_t n = write(fds[1], aux, sizeof aux);
  close(fds[1]);
  if (n != sizeof aux) return close(fds[0]), errno = EIO, -1;
  fcntl(fds[0], F_SETFD, FD_CLOEXEC);
  return fds[0];
}
static int s_openat(int d, const char *p, int flags, int mode) {
  if (p && p[0] == '/' && p[1] == 'p' && !strcmp(p, "/proc/self/auxv") && !(flags & 3)) return open_auxv();
  return openat(d == -100 ? AT_FDCWD : d, p, map_open_flags(flags), mode);
}
// The host's own, but for errno: compilers ask __errno for its address before the call and read it there after it.
static int s_access(const char *p, int mode) {
  int r = access(p, mode);
  if (r) set_errno(errno);
  return r;
}
static int s_open(const char *p, int flags, int mode) { return s_openat(-100, p, flags, mode); }
static int s_open_2(const char *p, int flags) { return s_openat(-100, p, flags, 0); }
// bionic's names macOS lacks: openat without a mode, as _FORTIFY_SOURCE compiles it; lseek64 (off_t is 64 bits on
// both); malloc_usable_size.
static int s_openat_2(int d, const char *p, int flags) { return s_openat(d, p, flags, 0); }
static off_t s_lseek64(int fd, off_t off, int whence) {
  return lseek(fd, off, whence == 3 ? SEEK_DATA : whence == 4 ? SEEK_HOLE : whence);  // 4 and 3 on macOS
}
static int s_mkostemps(char *path, int suffix, int flags) {
  int fd = mkostemps(path, suffix, map_open_flags(flags) & (O_APPEND | O_CLOEXEC));
  if (fd < 0) set_errno(errno);
  return fd;
}
static int s_mkstemps(char *path, int suffix) { return s_mkostemps(path, suffix, 0); }
static int s_mkstemp(char *path) { return s_mkostemps(path, 0, 0); }
static int s_mkostemp(char *path, int flags) { return s_mkostemps(path, 0, flags); }
static size_t s_malloc_usable_size(const void *p) { return p ? malloc_size(p) : 0; }

typedef struct { short l_type, l_whence; int64_t l_start, l_len; int l_pid; } AFlock;

static int s_fcntl(int fd, int cmd, long arg) {
  switch (cmd) {
    case 0: return events_duplicated(fd, fcntl(fd, F_DUPFD, (int)arg));
    case 1: return fcntl(fd, F_GETFD);
    case 2: return fcntl(fd, F_SETFD, (int)arg);
    case 3: {
      int f = fcntl(fd, F_GETFL);
      return f < 0 ? f : unmap_open_flags(f);
    }
    case 4: return fcntl(fd, F_SETFL, map_open_flags((int)arg));
    case 5: case 6: case 7: {
      AFlock *a = (AFlock *)arg;
      struct flock f = {0};
      f.l_start = a->l_start;
      f.l_len = a->l_len;
      f.l_pid = a->l_pid;
      // F_RDLCK/F_WRLCK/F_UNLCK are 0/1/2 on Android, 1/3/2 on macOS.
      f.l_type = a->l_type == 0 ? F_RDLCK : a->l_type == 1 ? F_WRLCK : F_UNLCK;
      f.l_whence = a->l_whence;
      int r = fcntl(fd, cmd == 5 ? F_GETLK : cmd == 6 ? F_SETLK : F_SETLKW, &f);
      if (cmd == 5 && !r) {
        a->l_start = f.l_start;
        a->l_len = f.l_len;
        a->l_pid = f.l_pid;
        a->l_whence = f.l_whence;
        a->l_type = f.l_type == F_RDLCK ? 0 : f.l_type == F_WRLCK ? 1 : 2;
      }
      return r;
    }
    case 1030: return events_duplicated(fd, fcntl(fd, F_DUPFD_CLOEXEC, (int)arg));
    case 1034: {
      int r = sharedmem_seals(fd);
      if (r < 0) set_errno(errno);
      return r;
    }
    default:
      errno = EINVAL;
      return -1;
  }
}
// Bionic's ioctl(int, int, ...) with Linux request numbers. FIOCLEX and FIONCLEX take no argument, so the third
// register holds whatever an earlier call left there (libuv's uv__cloexec; issue 829: net_ioctl read through it as an
// interface name and crashed): only the requests that take an argument may touch it. The request is an int, so the
// upper half of its register is not the caller's to set.
static int s_ioctl(int fd, int request, void *arg) {
  unsigned req = (unsigned)request;
  switch (req) {
    case 0x5411: {  // TIOCOUTQ / SIOCOUTQ: unsent bytes in a socket's or terminal's send queue
      if (!arg) { set_errno(EFAULT); return -1; }
      // Let the kernel copy out the int so an unwritable destination returns EFAULT.
      socklen_t len = sizeof(int);
      if (getsockopt(fd, SOL_SOCKET, SO_NWRITE, arg, &len) == 0) return 0;
      if (errno == ENOTSOCK && ioctl(fd, TIOCOUTQ, arg) == 0) return 0;
      set_errno(errno);
      return -1;
    }
    case 0x5421: return ioctl(fd, FIONBIO, arg);
    case 0x541B: return ioctl(fd, FIONREAD, arg);
    case 0x5452: return ioctl(fd, FIOASYNC, arg);
    case 0x5450:    // FIONCLEX
    case 0x5451: {  // FIOCLEX
      int f = fcntl(fd, F_GETFD);
      if (f < 0) return -1;
      return fcntl(fd, F_SETFD, req == 0x5451 ? f | FD_CLOEXEC : f & ~FD_CLOEXEC);
    }
  }
  return net_ioctl(fd, req, arg);
}

typedef struct { uint64_t d_ino; int64_t d_off; unsigned short d_reclen; unsigned char d_type; char d_name[256]; } ADirent;
static __thread ADirent t_dirent;
static ADirent *s_readdir(DIR *d) {
  struct dirent *e = readdir(d);
  if (!e) return NULL;
  t_dirent.d_ino = e->d_ino;
  t_dirent.d_type = e->d_type;
  t_dirent.d_reclen = sizeof t_dirent;
  strlcpy(t_dirent.d_name, e->d_name, sizeof t_dirent.d_name);
  return &t_dirent;
}
static int s_readdir_r(DIR *d, ADirent *into, ADirent **result) {
  int before = errno;
  errno = 0;
  ADirent *e = s_readdir(d);
  int why = errno;
  errno = before;
  if (e) *into = *e;
  *result = e ? into : NULL;
  return e ? 0 : d2a_errno(why);
}
// The caller frees each entry and the list, so each is an allocation of its own.
static int scan(DIR *d, ADirent ***out, int (*keep)(const ADirent *), int (*order)(const ADirent **, const ADirent **)) {
  if (!d) {
    set_errno(errno);
    return -1;
  }
  ADirent **list = NULL;
  size_t n = 0, room = 0;
  for (ADirent *e; (e = s_readdir(d));) {
    ADirent one = *e;  // keep may read a folder itself
    if (keep && !keep(&one)) continue;
    if (n == room) {
      ADirent **more = realloc(list, (room = room ? 2 * room : 32) * sizeof *list);
      if (!more) goto none;
      list = more;
    }
    if (!(list[n] = malloc(sizeof one))) goto none;
    *list[n++] = one;
  }
  closedir(d);
  if (n && order) qsort(list, n, sizeof *list, (int (*)(const void *, const void *))order);
  *out = list;
  return (int)n;
none:
  while (n) free(list[--n]);
  free(list);
  closedir(d);
  set_errno(ENOMEM);
  return -1;
}
static int s_scandir(const char *path, ADirent ***out, int (*keep)(const ADirent *), int (*order)(const ADirent **, const ADirent **)) {
  return scan(opendir(path), out, keep, order);
}
static int s_scandirat(int in, const char *path, ADirent ***out, int (*keep)(const ADirent *), int (*order)(const ADirent **, const ADirent **)) {
  int fd = openat(in == -100 ? AT_FDCWD : in, path, O_RDONLY | O_DIRECTORY | O_CLOEXEC);
  DIR *d = fd < 0 ? NULL : fdopendir(fd);
  if (fd >= 0 && !d) {
    int why = errno;
    close(fd);
    errno = why;
  }
  return scan(d, out, keep, order);
}
static int s_alphasort(const ADirent **a, const ADirent **b) { return strcmp((*a)->d_name, (*b)->d_name); }  // bionic's strcoll

static FILE *a_stdin, *a_stdout, *a_stderr;
static size_t s_fwrite(const void *p, size_t a, size_t b, FILE *f) { return fwrite(p, a, b, bionic_file(f)); }
// FORTIFY's fwrite (React Native's glog writes through it): bionic aborts when the write would read past the buffer.
static size_t s_fwrite_chk(const void *p, size_t a, size_t b, FILE *f, size_t buf_size) {
  if (b && a > buf_size / b) {
    fprintf(stderr, "[apksim] __fwrite_chk: %zu * %zu bytes read past a %zu-byte buffer\n", a, b, buf_size);
    abort();
  }
  return s_fwrite(p, a, b, f);
}
static int s_fputs(const char *s, FILE *f) { return fputs(s, bionic_file(f)); }
static int s_fputc(int c, FILE *f) { return fputc(c, bionic_file(f)); }
static int s_fflush(FILE *f) { return fflush(f ? bionic_file(f) : NULL); }

// Dual-mapped W^X closures (libffi/JNA dlmmap): on macOS Apple Silicon, mmap(PROT_READ|PROT_EXEC, MAP_SHARED, fd) on an
// unlinked temp file fails with EACCES. Back the RX mapping with an anonymous RW region aliased via mach_vm_remap and
// hand out the RW backing when the paired MAP_SHARED PROT_READ|PROT_WRITE mmap arrives for the same (fd, off, len).
typedef struct {
  int fd;
  off_t off;
  size_t len;
  void *rw;
} DualMap;
static pthread_mutex_t g_dual_mu = PTHREAD_MUTEX_INITIALIZER;
static DualMap g_dual[64];

// The return address ra of a shim as library code sees it: behind the errno trampoline (esync_*) ra is esync_ret.
static const void *behind_esync(const void *ra);

static uintptr_t strip_pac(uintptr_t a) { return a & 0x0000ffffffffffffULL; }

// Nearest active ELF code address on this thread (handles direct calls, syscall(), and raw svc #0).
static const void *elf_caller(const void *caller) {
  uintptr_t pc = strip_pac((uintptr_t)caller);
  if (elf_module_for((const void *)pc)) return (const void *)pc;
#ifdef __aarch64__
  uintptr_t raw_lr = 0, raw_pc = raw_caller_pc(&raw_lr);
  if (raw_pc && elf_module_for((const void *)raw_pc)) return (const void *)raw_pc;
  if (raw_lr && elf_module_for((const void *)raw_lr)) return (const void *)raw_lr;
#endif
  pthread_t self = pthread_self();
  uintptr_t hi = (uintptr_t)pthread_get_stackaddr_np(self);
  size_t sz = pthread_get_stacksize_np(self);
  uintptr_t lo = hi > sz ? hi - sz : 0;
  uintptr_t fp = (uintptr_t)__builtin_frame_address(0);
  for (int i = 0; i < 16 && fp >= lo && fp + 16 <= hi && !(fp & 7); i++) {
    uintptr_t next = ((const uintptr_t *)fp)[0];
    uintptr_t lr = strip_pac(((const uintptr_t *)fp)[1]);
#ifdef DBT
    lr = (uintptr_t)dbt_guest((const void *)lr);  // a translated library's frames return into its copy
#endif
    if (lr && elf_module_for((const void *)lr)) return (const void *)lr;
    if (next <= fp) break;
    fp = next;
  }
  return NULL;
}

// Where the calling thread goes on after this call, if that is inside [start, end), else 0: without PROT_EXEC there, the
// return itself is a SIGBUS (issue 1289: a page rounded to 16 KB takes in the caller). Only that one address is certain.
// Code further up the stack may be made executable again before anything returns to it: a helper that unlocks its
// caller's page, writes to it and locks it again.
static uintptr_t resumes_in(const void *caller, uintptr_t start, uintptr_t end) {
  uintptr_t pc = strip_pac((uintptr_t)caller);
  if (pc >= start && pc < end) return pc;
  if (elf_module_for((const void *)pc)) return 0;
  // From apksim's own syscall() or a library's svc: the library code that made it. Not from code written at run time.
  uintptr_t from = (uintptr_t)elf_caller(caller);
  if (from < start || from >= end) return 0;
  Dl_info asks, here;
  if (!dladdr((const void *)pc, &asks) || !dladdr((const void *)resumes_in, &here) || asks.dli_fbase != here.dli_fbase) return 0;
  return from;
}

static void warn_rwx_refused_once(const char *call, _Atomic unsigned char *flag, int err, const void *caller) {
  const void *from = elf_caller(caller);
  crash_note_wx_rwx(call, from);
  if (!atomic_exchange(flag, 1)) {
    const Module *m = from ? elf_module_for(from) : NULL;
    if (m) {
      const char *slash = strrchr(m->name, '/');
      fprintf(stderr,
          "[apksim] %s(PROT_WRITE|PROT_EXEC) refused in lib/arm64-v8a/%s+0x%lx (%s): macOS Apple Silicon enforces W^X and "
          "does not allow memory to be writable and executable at once\n",
          call, slash ? slash + 1 : m->name, (unsigned long)((uintptr_t)from - m->base), strerror(err));
    } else {
      fprintf(stderr,
          "[apksim] %s(PROT_WRITE|PROT_EXEC) refused (%s): macOS Apple Silicon enforces W^X and "
          "does not allow memory to be writable and executable at once\n",
          call, strerror(err));
    }
  }
}

static void *map_file(void *addr, size_t len, int prot, int flags, int fd, off_t off, const void *caller) {
  int d = flags & 3;
  if (flags & 0x10) d |= MAP_FIXED;
  if (flags & 0x20) d |= MAP_ANON;
  if (flags & 0x4000) d |= MAP_NORESERVE;
  if (!(flags & 0x20) && (d & MAP_SHARED) && fd >= 0 && (prot & PROT_WRITE) && !(prot & PROT_EXEC)) {
    pthread_mutex_lock(&g_dual_mu);
    for (int i = 0; i < 64; i++) {
      if (g_dual[i].rw && g_dual[i].fd == fd && g_dual[i].off == off && g_dual[i].len == len) {
        void *rw = g_dual[i].rw;
        g_dual[i].rw = NULL;
        pthread_mutex_unlock(&g_dual_mu);
        return rw;
      }
    }
    pthread_mutex_unlock(&g_dual_mu);
  }
  void *p = mmap(addr, len, prot, d, flags & 0x20 ? -1 : fd, off);
  if (p == MAP_FAILED && (flags & 0x20) && (prot & PROT_WRITE) && (prot & PROT_EXEC)) {
    // macOS refuses RWX anonymous mmap with EINVAL/ENOMEM; Linux/SELinux returns EACCES, which libffi checks before
    // falling back to dual-mapped (RX + RW) closures.
    static _Atomic unsigned char warned_mmap;
    warn_rwx_refused_once("mmap", &warned_mmap, EACCES, caller);
    set_errno(EACCES);
    return MAP_FAILED;
  }
  if (p == MAP_FAILED && !(flags & 0x20) && (d & MAP_SHARED) && fd >= 0
      && (prot & PROT_EXEC) && !(prot & PROT_WRITE) && len > 0) {
    void *rw = mmap(NULL, len, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANON, -1, 0);
    if (rw != MAP_FAILED) {
      mach_vm_address_t rx = 0;
      vm_prot_t cur = 0, max = 0;
      kern_return_t kr = mach_vm_remap(mach_task_self(), &rx, len, 0, VM_FLAGS_ANYWHERE,
          mach_task_self(), (mach_vm_address_t)rw, FALSE, &cur, &max, VM_INHERIT_NONE);
      if (kr == KERN_SUCCESS && mprotect((void *)rx, len, PROT_READ | PROT_EXEC) == 0) {
        pthread_mutex_lock(&g_dual_mu);
        int slot = -1;
        for (int i = 0; i < 64; i++) {
          if (!g_dual[i].rw) { slot = i; break; }
        }
        if (slot >= 0) {
          g_dual[slot] = (DualMap){fd, off, len, rw};
          pthread_mutex_unlock(&g_dual_mu);
          return (void *)rx;
        }
        pthread_mutex_unlock(&g_dual_mu);
        munmap((void *)rx, len);
      } else if (kr == KERN_SUCCESS) {
        munmap((void *)rx, len);
      }
      munmap(rw, len);
    }
  }
  return p;
}
static void *s_mmap(void *addr, size_t len, int prot, int flags, int fd, off_t off) {
  int all = PROT_READ | PROT_WRITE | PROT_EXEC, may = flags & 0x20 || fd < 0 ? all : sharedmem_limit(fd, len, prot);
  if (may < 0) { set_errno(-may); return MAP_FAILED; }
  const void *caller = behind_esync(__builtin_return_address(0));
#ifdef DBT
  // A translated library's code calls from its copy: the warnings below name the library.
  int translated = dbt_on && prot & PROT_EXEC && dbt_guest(caller) != caller;
  caller = dbt_guest(caller);
#endif
  void *p = map_file(addr, len, prot, flags, fd, off, caller);
#ifdef DBT
  if (translated && p != MAP_FAILED)
    dprintf(2, "[dbt] a translated library maps %p+0x%zx executable: it runs as it is\n", p, len);
#endif
  // Nor may mprotect give the map what the region has lost: EACCES, as on a device.
  if (p != MAP_FAILED && may != all) mach_vm_protect(mach_task_self(), (mach_vm_address_t)p, len, TRUE, may);
  return p;
}
#ifdef DBT
// To the host a translated library's code is data, whatever the guest may do with it: each part of the range that is
// such code is changed without PROT_EXEC, the rest as asked.
static int protect_guest(uintptr_t lo, size_t len, int prot) {
  uintptr_t hi = (lo + len + 16383) & ~16383ull, from, to;
  if (lo & 16383 || hi < lo) return mprotect((void *)lo, len, prot);  // the kernel's refusal
  while (lo < hi) {
    int code = dbt_next_guest(lo, hi, &from, &to);
    if (!code) from = to = hi;
    if (from > lo && mprotect((void *)lo, from - lo, prot)) return -1;
    if (code && mprotect((void *)from, to - from, prot & ~PROT_EXEC)) return -1;
    lo = to;
  }
  return 0;
}
#endif
static int s_mprotect(void *addr, size_t len, int prot) {
  const void *caller = behind_esync(__builtin_return_address(0));
  size_t page = 16384;
  uintptr_t start = (uintptr_t)addr, end = 0;
  int aligned = len > 0 && !(start & (page - 1)) && start + len >= start;
  if (aligned) {
    end = (start + len + page - 1) & ~(page - 1);
    if (end <= start) aligned = 0;
  }
  if (aligned && !(prot & PROT_EXEC)) {
    uintptr_t hit = resumes_in(caller, start, end);
#ifdef DBT
    if (hit && dbt_is_guest(hit)) hit = 0;  // translated code runs from its copy: its guest pages are never executed
#endif
    if (hit) {
      const Module *m = elf_module_for((const void *)hit);
      crash_note_wx_self(m, start, end, hit);
      static _Atomic unsigned char warned_self;
      if (!atomic_exchange(&warned_self, 1)) {
        if (m) {
          const char *slash = strrchr(m->name, '/');
          fprintf(stderr,
              "[apksim] mprotect(prot=0x%x) refused for active code page of lib/arm64-v8a/%s "
              "(0x%lx-0x%lx, caller +0x%lx): removing PROT_EXEC from the calling thread's 16 KB page would SIGBUS on return\n",
              prot, slash ? slash + 1 : m->name,
              (unsigned long)(start >= m->base ? start - m->base : 0),
              (unsigned long)(end >= m->base ? end - m->base : end - start),
              (unsigned long)(hit - m->base));
        } else {
          fprintf(stderr,
              "[apksim] mprotect(prot=0x%x) refused for active code page (0x%lx-0x%lx): "
              "removing PROT_EXEC from the calling thread's 16 KB page would SIGBUS on return\n",
              prot, (unsigned long)start, (unsigned long)end);
        }
      }
      set_errno(EACCES);
      return -1;
    }
  }
#ifdef DBT
  uintptr_t from, to;
  int code = dbt_next_guest((uintptr_t)addr, (uintptr_t)addr + (len ? len : 1), &from, &to);
  if (dbt_on && prot & PROT_EXEC && !code && dbt_guest(caller) != caller)
    dprintf(2, "[dbt] a translated library makes %p+0x%zx executable: it runs as it is\n", addr, len);
  if (code) dprintf(2, "[dbt] mprotect of translated code %p+0x%zx: %d\n", addr, len, prot);
  int r = code ? protect_guest((uintptr_t)addr, len, prot) : mprotect(addr, len, prot);
  caller = dbt_guest(caller);
#else
  int code = 0;
  int r = mprotect(addr, len, prot);
#endif
  if (r) {
    int err = errno;
    if ((prot & PROT_WRITE) && (prot & PROT_EXEC) && (err == EACCES || err == EINVAL || err == ENOTSUP)) {
      static _Atomic unsigned char warned_mprotect;
      warn_rwx_refused_once("mprotect", &warned_mprotect, err, caller);
    }
    set_errno(err);
  } else if (aligned && !code) {  // a translated library's code is never executed where it is: no W^X note
    const Module *target = elf_module_for(addr);
    if (target && elf_is_code_range(target, start, end)) {
      if (!(prot & PROT_EXEC)) crash_note_wx_strip(target, start, end, prot, elf_caller(caller));
      else crash_note_wx_restore(target, start, end);
    }
  }
  return r;
}
static void *s_mremap(void *a, size_t o, size_t n, int f, ...) {
  errno = ENOMEM;
  return MAP_FAILED;
}
static int s_madvise(void *a, size_t l, int advice) {
  if (advice == 4) return madvise(a, l, MADV_DONTNEED);
  return 0;
}
// Linux refuses an address inside a page, which is how Go's runtime finds the page size without AT_PAGESZ: macOS
// answers for the page it is in, so every size was the first one tried (4 KB).
static int s_mincore(void *a, size_t n, unsigned char *vec) {
  if ((uintptr_t)a & 16383) { set_errno(EINVAL); return -1; }
  return mincore(a, n, (char *)vec);
}
static long s_sysconf(int name) {
  int cpus = bionic_device.cpus;  // the device's (DeviceFigures), else the host's
  unsigned long memory, unused;
  switch (name) {
    case 0x27: case 0x28: return 16384;             // _SC_PAGESIZE, _SC_PAGE_SIZE
    case 0x60: return cpus ? cpus : sysconf(_SC_NPROCESSORS_CONF);
    case 0x61: return cpus ? cpus : sysconf(_SC_NPROCESSORS_ONLN);
    case 0x62: return bionic_memory(&memory, &unused), (long)(memory / 16384);
    case 0x63: return bionic_memory(&memory, &unused), (long)(unused / 16384);
    case 0x06: return 100;                          // _SC_CLK_TCK
    case 0x00: return sysconf(_SC_ARG_MAX);
    case 0x05: return sysconf(_SC_CHILD_MAX);
    case 0x0b: return sysconf(_SC_OPEN_MAX);
    default:
      set_errno(EINVAL);
      return -1;
  }
}
// The same figures under the names of <sys/sysinfo.h>.
static int s_get_nprocs(void) { return (int)s_sysconf(0x61); }
static int s_get_nprocs_conf(void) { return (int)s_sysconf(0x60); }
static long s_get_phys_pages(void) { return s_sysconf(0x62); }
static long s_get_avphys_pages(void) { return s_sysconf(0x63); }
static unsigned long s_getauxval(unsigned long t) { return t == 6 ? 16384 : 0; }
static clockid_t clock_a2d(int id) {
  switch (id) {
    case 0: case 5: return CLOCK_REALTIME;
    case 2: return CLOCK_PROCESS_CPUTIME_ID;
    case 3: return CLOCK_THREAD_CPUTIME_ID;
    case 4: return CLOCK_MONOTONIC_RAW;
#ifdef APKSIM_ART_BRIDGE
    default: return CLOCK_UPTIME_RAW;  // System.nanoTime's, from which the engine's own deadlines and event times come
#else
    default: return CLOCK_MONOTONIC;
#endif
  }
}
// Linux's CPU-time clocks of a process or thread by its number, which pthread_getcpuclockid and clock_getcpuclockid make
// and some libraries work out themselves: ~number << 3, 4 for a thread's, and 0 (user and system time), 1 (user time) or
// 2 (the scheduler's). Number 0 is the caller. Another process's are not known here: there is none, as for an app.
enum { CPU_THREAD = 4, CPU_USER = 1, CPU_SCHED = 2, CPU_FD = 3 };

// macOS counts thread ids up from its start, and after some days they pass the 28 bits a clock's number has for them.
// Such a thread gets a number of this table instead. A number is below the id of the thread that loaded this library
// (no thread made since has it) and is nobody's who lives. A place's next number is another one, so the old clock of a
// thread that ended stays EINVAL until the place has been taken (limit - CLOCK_LOW) / CLOCK_SLOTS times.
enum { CLOCK_SLOTS = 4096, CLOCK_LOW = 100000, CLOCK_ROOM = 1 << 28 };  // CLOCK_LOW: past macOS's pids, the main thread's number
static struct clock_slot { _Atomic int number; _Atomic long tid; unsigned turn; } clock_slots[CLOCK_SLOTS];
static pthread_mutex_t clock_lock = PTHREAD_MUTEX_INITIALIZER;  // for taking a place; reading takes none (signal handlers)
static int clock_used, clock_next;
static long clock_limit = CLOCK_ROOM;

static void clock_forked(void) { pthread_mutex_init(&clock_lock, NULL); }
__attribute__((constructor)) static void find_clock_limit(void) {
  uint64_t id = 0;
  pthread_threadid_np(NULL, &id);
  // A process started in the Mac's first minutes has too little room below its own ids: the whole range then.
  if (id >= CLOCK_LOW + 16 * CLOCK_SLOTS && id < CLOCK_ROOM) clock_limit = (long)id;
  pthread_atfork(NULL, NULL, clock_forked);
}
static int thread_lives(long tid) {
  uint64_t user, system;
  return thread_cpu(tid, &user, &system);
}
/** The number for thread [tid], which has none of its own: the same every time. 0 when every place has a live thread. */
static long clock_number(long tid) {
  if (!thread_cpu) return 0;
  long number = 0;
  pthread_mutex_lock(&clock_lock);
  for (int i = 0; i < clock_used && !number; i++)
    if (atomic_load(&clock_slots[i].tid) == tid) number = atomic_load(&clock_slots[i].number);  // macOS reuses no id
  int at = -1;
  if (!number && clock_used < CLOCK_SLOTS) at = clock_used++;
  for (int i = 0; !number && at < 0 && i < CLOCK_SLOTS; i++) {
    int k = (clock_next + i) % CLOCK_SLOTS;
    if (!thread_lives(atomic_load(&clock_slots[k].tid))) at = k, clock_next = k + 1;
  }
  if (at >= 0) {
    struct clock_slot *s = &clock_slots[at];
    long turns = (clock_limit - CLOCK_LOW) / CLOCK_SLOTS;
    do number = CLOCK_LOW + at + CLOCK_SLOTS * (long)(s->turn++ % (unsigned long)turns);
    while (thread_lives(number));
    atomic_store(&s->number, 0);
    atomic_store(&s->tid, tid);
    atomic_store(&s->number, (int)number);
  }
  pthread_mutex_unlock(&clock_lock);
  return number;
}
/** The thread a clock's number [n] stands for: the table's, else the one with that id. */
static long clock_thread(long n) {
  if (n < CLOCK_LOW || n >= CLOCK_ROOM) return n;
  struct clock_slot *s = &clock_slots[(n - CLOCK_LOW) % CLOCK_SLOTS];
  if (atomic_load(&s->number) != n) return n;
  long tid = atomic_load(&s->tid);
  return atomic_load(&s->number) == n ? tid : n;
}

static int cpu_clock(int id, struct timespec *t) {
  long n = ~(id >> 3);
  int thread = id & CPU_THREAD, kind = id & 3;
  uint64_t user = 0, system = 0;
  if (kind == CPU_FD) goto none;
  if (!thread) {
    struct rusage u;
    if ((n && n != getpid()) || getrusage(RUSAGE_SELF, &u)) goto none;
    if (kind == CPU_SCHED) return clock_gettime(CLOCK_PROCESS_CPUTIME_ID, t);
    user = (uint64_t)u.ru_utime.tv_sec * 1000000000 + (uint64_t)u.ru_utime.tv_usec * 1000;
    system = (uint64_t)u.ru_stime.tv_sec * 1000000000 + (uint64_t)u.ru_stime.tv_usec * 1000;
  } else {
    long tid = n ? clock_thread(n) : bionic_gettid();
    int self = tid == bionic_gettid();
    if (self && kind != CPU_USER) return clock_gettime(CLOCK_THREAD_CPUTIME_ID, t);
    if (!thread_cpu || !thread_cpu(tid, &user, &system)) goto none;
  }
  if (kind != CPU_USER) user += system;
  *t = (struct timespec){(time_t)(user / 1000000000), (long)(user % 1000000000)};
  return 0;
none:
  set_errno(EINVAL);
  return -1;
}
static int s_pthread_getcpuclockid(pthread_t t, int *id) {
  long n = bionic_gettid_of(t);
  if (n <= 0 || (n >= CLOCK_ROOM && !(n = clock_number(n)))) return ESRCH;
  *id = (int)(~(unsigned)n << 3) | CPU_THREAD | CPU_SCHED;
  return 0;
}
static int s_clock_getcpuclockid(int pid, int *id) {
  if (pid && pid != getpid()) return ESRCH;
  *id = (int)(~(unsigned)pid << 3) | CPU_SCHED;
  return 0;
}
static int s_clock_getres(int id, struct timespec *t) {
  struct timespec now;
  if (id < 0 && cpu_clock(id, &now)) return -1;
  return clock_getres(id < 0 ? CLOCK_THREAD_CPUTIME_ID : clock_a2d(id), t);
}
static int s_clock_gettime(int id, struct timespec *t) {
  if (id < 0) return cpu_clock(id, t);
  clockid_t c = clock_a2d(id);
  return clock_gettime(c, t);
}
// syscall() with AAPCS arguments: variadic ones travel in registers like named ones, so fixed parameters read them.
// libc++abi's guard for function-local statics records the initializing thread with SYS_gettid and sleeps with
// SYS_futex: when every thread got -1 from here, a second thread reaching a static another was initializing took it
// for recursion and aborted ("__cxa_guard_acquire detected recursive initialization"), now and then at WebRTC start.
// The same calls as a library's own `svc` (rawsyscalls.c).
static long s_syscall(long n, long a, long b, long c, long d, long e, long f) {
#ifdef APKSIM_ART_BRIDGE
  extern int art_syscall(long n, const long *arguments, long *answer);
  long r, arguments[6] = {a, b, c, d, e, f};
  if (!art_syscall(n, arguments, &r)) r = linux_syscall(n, a, b, c, d, e, f);
#else
  long r = linux_syscall(n, a, b, c, d, e, f);
#endif
  if (r >= 0 || r < -4095) return r;
  set_errno(a2d_errno((int)-r));
  return -1;
}
// Rust's thread::sleep panics on anything but 0 and EINTR from it. The error is the result, and
// errno stays as it was. A thread's CPU clock is bionic's own refusal.
static int s_clock_nanosleep(int id, int flags, const struct timespec *t, struct timespec *left) {
  if (id == 3) return 22;  // CLOCK_THREAD_CPUTIME_ID, EINVAL
  int before = errno;
  long r = linux_syscall(115, id, flags, (long)t, (long)left, 0, 0);
  errno = before;
  return (int)-r;
}
static int s_renameat2(int from_dir, const char *from, int to_dir, const char *to, unsigned flags) {
  return (int)s_syscall(276, from_dir, (long)from, to_dir, (long)to, flags, 0);
}
// prctl(PR_SET_VMA, PR_SET_VMA_ANON_NAME, start, length, name): the name a mapping has in /proc/self/maps. macOS keeps
// none, so what the kernel would take is taken and nothing is done; what it refuses is refused as there (mm/madvise.c),
// but for a range that is not mapped (ENOMEM) or is a file's (EBADF), which is not looked at.
static int name_memory(uintptr_t start, size_t length, const char *name) {
  if (name) {
    size_t n = strnlen(name, 80);
    if (n == 80) return set_errno(EINVAL), -1;
    for (size_t i = 0; i < n; i++) {
      if (name[i] < 0x20 || name[i] > 0x7e || strchr("\\`$[]", name[i])) return set_errno(EINVAL), -1;
    }
  }
  uintptr_t rounded = (length + 16383) & ~(uintptr_t)16383;
  if (start & 16383 || (length && !rounded) || start + rounded < start) return set_errno(EINVAL), -1;
  return 0;
}
static int s_prctl(int o, long a, long b, long c, long d) {
  if (o == 0x53564d41 /* PR_SET_VMA */ && a == 0 /* PR_SET_VMA_ANON_NAME */) return name_memory((uintptr_t)b, (size_t)c, (const char *)d);
  char name[16] = "";
  if (o == 16 /* PR_GET_NAME */ && a) {
    s_pthread_getname(pthread_self(), name, sizeof name);
    memcpy((void *)a, name, sizeof name);
    return 0;
  }
  if (o != 15 /* PR_SET_NAME */) return set_errno(EINVAL), -1;
  strlcpy(name, a ? (const char *)a : "", sizeof name);  // the kernel's 15 characters
  s_pthread_setname(pthread_self(), name);
  return 0;
}
static void s_stack_chk_fail(void) {
  // Name the call instruction, so even a stripped library can be symbolized against the same build.
  uintptr_t pc = (uintptr_t)__builtin_return_address(0) - 4;
  Module *m = elf_module_for((void *)pc);
  if (m) fprintf(stderr, "[apksim] stack corruption detected in native code in %s+0x%lx\n", m->name, pc - m->base);
  else fprintf(stderr, "[apksim] stack corruption detected in native code\n");
  abort();
}
// assert() in bionic: the message a device logs, then abort.
static void s_assert2(const char *file, int line, const char *fn, const char *msg) {
  fprintf(stderr, "F/libc: %s:%d: %s: assertion \"%s\" failed\n", file, line, fn, msg);
  abort();
}
// h_errno is a function call in bionic; macOS's netdb functions set its global h_errno.
static int *s_get_h_errno(void) { return &h_errno; }
static char abort_msg[512];
static void s_set_abort_message(const char *m) {
  fprintf(stderr, "F/libc: %s\n", m ? m : "(null)");
  if (m) strlcpy(abort_msg, m, sizeof abort_msg);
}
// A native abort (std::terminate from an uncaught C++ exception, abort(), a failed assert) ends the process with
// nothing in the log after the library's own line: say why, as Exits does for every other way (issue 477).
static char reported_marker[1100];  // the crash summary's note that a JVM fatal error was already explained
static void abort_handler(int sig) {
  // The JVM ends a fatal error (which apksim --crash-summary has explained) with abort(): not a native library's abort.
  if (reported_marker[0] && access(reported_marker, F_OK) == 0) {
    signal(SIGABRT, SIG_DFL);
    raise(SIGABRT);
    return;
  }
  static const char a[] = "[apksim] exit 134: native abort";
  write(2, a, sizeof a - 1);
  if (abort_msg[0]) {
    write(2, ": ", 2);
    write(2, abort_msg, strlen(abort_msg));
  }
  write(2, "\n", 1);
  crash_note_engine();
  signal(SIGABRT, SIG_DFL);
  raise(SIGABRT);
}
static pthread_once_t abort_once = PTHREAD_ONCE_INIT;
static void install_abort_handler(void) {
  const char *dir = getenv("APKSIM_SCRATCH");
  if (dir) snprintf(reported_marker, sizeof reported_marker, "%s/crash-reported", dir);
  crash_note_engine_install();
  signal(SIGABRT, abort_handler);
}

// ---------------------------------------------------------------- timerfd (Linux's; macOS has none)
// A datagram socket pair the reader sees one 8-byte expiration count on, fed by a thread per timer. At each expiry
// the thread takes back a count not yet read (MSG_DONTWAIT, so it never blocks whatever the app's flags) and sends the
// sum, so a late reader gets every expiration in one read, as from Linux's counter. Keyed by the read end; freed when
// ELF code closes it (timerfd_closing).
typedef struct {
  int rd, wr, clock;
  pthread_mutex_t mu;
  pthread_cond_t cv;
  struct timespec deadline;  // on the timer's clock (realtime, or monotonic for the others)
  struct timespec interval;
  int armed, gen, dead;
} TimerFd;
#define TFDS 64
static TimerFd *tfds[TFDS];
static pthread_mutex_t tfd_mu = PTHREAD_MUTEX_INITIALIZER;
// The fds below TFD_MARKS that are timers: what a read that found nothing asks first, so that no other fd's takes tfd_mu.
#define TFD_MARKS 65536
static _Atomic unsigned char tfd_mark[TFD_MARKS];
static clockid_t tfd_clock(int c) { return c == 0 ? CLOCK_REALTIME : CLOCK_MONOTONIC; }
static int ts_cmp(struct timespec a, struct timespec b) {
  return a.tv_sec != b.tv_sec ? (a.tv_sec < b.tv_sec ? -1 : 1) : (a.tv_nsec < b.tv_nsec ? -1 : a.tv_nsec > b.tv_nsec);
}
static struct timespec ts_add(struct timespec a, struct timespec b) {
  a.tv_sec += b.tv_sec; a.tv_nsec += b.tv_nsec;
  if (a.tv_nsec >= 1000000000L) { a.tv_sec++; a.tv_nsec -= 1000000000L; }
  return a;
}
static void *tfd_thread(void *arg) {
  TimerFd *t = arg;
  pthread_mutex_lock(&t->mu);
  for (;;) {
    while (!t->armed && !t->dead) pthread_cond_wait(&t->cv, &t->mu);
    if (t->dead) { pthread_mutex_unlock(&t->mu); close(t->wr); free(t); return NULL; }
    int gen = t->gen;
    struct timespec now;
    clock_gettime(tfd_clock(t->clock), &now);
    if (ts_cmp(now, t->deadline) < 0) {
      struct timespec d = t->deadline;
      if (t->clock != 0) {  // relative wait on the monotonic clock
        struct timespec rem = {d.tv_sec - now.tv_sec, d.tv_nsec - now.tv_nsec};
        if (rem.tv_nsec < 0) { rem.tv_sec--; rem.tv_nsec += 1000000000L; }
        struct timespec abs;
        clock_gettime(CLOCK_REALTIME, &abs);
        d = ts_add(abs, rem);
      }
      pthread_cond_timedwait(&t->cv, &t->mu, &d);
      if (gen != t->gen || t->dead) continue;
      clock_gettime(tfd_clock(t->clock), &now);
      if (ts_cmp(now, t->deadline) < 0) continue;
    }
    uint64_t n = 1;
    if (t->interval.tv_sec || t->interval.tv_nsec) {
      int64_t iv = (int64_t)t->interval.tv_sec * 1000000000LL + t->interval.tv_nsec;
      int64_t late = (int64_t)(now.tv_sec - t->deadline.tv_sec) * 1000000000LL + (now.tv_nsec - t->deadline.tv_nsec);
      int64_t k = 1 + (late > 0 ? late / iv : 0);
      n = (uint64_t)k;
      int64_t add = k * iv;
      struct timespec d = {add / 1000000000LL, add % 1000000000LL};
      t->deadline = ts_add(t->deadline, d);
    } else t->armed = 0;
    uint64_t unread = 0;
    if (recv(t->rd, &unread, sizeof unread, MSG_DONTWAIT) == sizeof unread) n += unread;
    ssize_t w = send(t->wr, &n, sizeof n, MSG_DONTWAIT);
    (void)w;
  }
  return NULL;
}
static int s_timerfd_create(int clock, int flags) {
  int fds[2];
  if (socketpair(AF_UNIX, SOCK_DGRAM, 0, fds)) { set_errno(errno); return -1; }
  if (flags & 0x800) { fcntl(fds[0], F_SETFL, O_NONBLOCK); }
  fcntl(fds[0], F_SETFD, FD_CLOEXEC);
  fcntl(fds[1], F_SETFD, FD_CLOEXEC);
  TimerFd *t = calloc(1, sizeof *t);
  if (!t) { close(fds[0]); close(fds[1]); set_errno(ENOMEM); return -1; }
  t->rd = fds[0]; t->wr = fds[1]; t->clock = clock;
  pthread_mutex_init(&t->mu, NULL);
  pthread_cond_init(&t->cv, NULL);
  pthread_mutex_lock(&tfd_mu);
  int slot = -1;
  for (int i = 0; i < TFDS; i++) if (!tfds[i]) { slot = i; break; }
  if (slot < 0) { pthread_mutex_unlock(&tfd_mu); close(fds[0]); close(fds[1]); free(t); set_errno(EMFILE); return -1; }
  tfds[slot] = t;
  if (t->rd < TFD_MARKS) tfd_mark[t->rd] = 1;
  pthread_mutex_unlock(&tfd_mu);
  pthread_t th;
  pthread_attr_t at;
  pthread_attr_init(&at);
  pthread_attr_setdetachstate(&at, PTHREAD_CREATE_DETACHED);
  if (pthread_create(&th, &at, tfd_thread, t)) {
    pthread_mutex_lock(&tfd_mu);
    tfds[slot] = NULL;
    if (t->rd < TFD_MARKS) tfd_mark[t->rd] = 0;
    pthread_mutex_unlock(&tfd_mu);
    close(fds[0]); close(fds[1]); free(t);
    set_errno(EAGAIN);
    return -1;
  }
  return t->rd;
}
// From the read shim (bionic_events.c), after a read that found nothing: 1 when FD is a timer, once its thread is not
// between taking back the unread count and sending the sum. Without it a read at the moment of an expiry said EAGAIN
// with counts pending.
int timerfd_settled(int fd) {
  if ((unsigned)fd < TFD_MARKS && !tfd_mark[fd]) return 0;
  TimerFd *t = NULL;
  pthread_mutex_lock(&tfd_mu);
  for (int i = 0; i < TFDS; i++) if (tfds[i] && tfds[i]->rd == fd) t = tfds[i];
  if (t) { pthread_mutex_lock(&t->mu); pthread_mutex_unlock(&t->mu); }
  pthread_mutex_unlock(&tfd_mu);
  return t != NULL;
}
// From the close shim (bionic_net.c's net_close, which every close of ELF code goes through).
void timerfd_closing(int fd) {
  TimerFd *t = NULL;
  pthread_mutex_lock(&tfd_mu);
  for (int i = 0; i < TFDS; i++) if (tfds[i] && tfds[i]->rd == fd) { t = tfds[i]; tfds[i] = NULL; }
  if (t && fd < TFD_MARKS) tfd_mark[fd] = 0;
  pthread_mutex_unlock(&tfd_mu);
  if (t) {
    pthread_mutex_lock(&t->mu);
    t->dead = 1;
    pthread_cond_broadcast(&t->cv);
    pthread_mutex_unlock(&t->mu);
  }
}
// new_value is Linux's struct itimerspec: it_interval then it_value, two 16-byte timespecs.
static int s_timerfd_settime(int fd, int flags, const struct timespec *nv, struct timespec *old) {
  TimerFd *t = NULL;
  pthread_mutex_lock(&tfd_mu);
  for (int i = 0; i < TFDS; i++) if (tfds[i] && tfds[i]->rd == fd) t = tfds[i];
  pthread_mutex_unlock(&tfd_mu);
  if (!t || !nv || (flags & ~1)) { set_errno(EINVAL); return -1; }
  for (int i = 0; i < 2; i++)
    if (nv[i].tv_sec < 0 || nv[i].tv_nsec < 0 || nv[i].tv_nsec >= 1000000000L) { set_errno(EINVAL); return -1; }
  if (old) memset(old, 0, 2 * sizeof *old);
  pthread_mutex_lock(&t->mu);
  t->interval = nv[0];
  uint64_t unread;  // Linux zeroes the count
  while (recv(t->rd, &unread, sizeof unread, MSG_DONTWAIT) > 0) {
  }
  if (nv[1].tv_sec == 0 && nv[1].tv_nsec == 0) t->armed = 0;
  else {
    struct timespec v = nv[1];
    if (!(flags & 1)) { struct timespec now; clock_gettime(tfd_clock(t->clock), &now); v = ts_add(now, v); }
    t->deadline = v;
    t->armed = 1;
  }
  t->gen++;
  pthread_cond_broadcast(&t->cv);
  pthread_mutex_unlock(&t->mu);
  return 0;
}

// fortify variants
static void *s_memcpy_chk(void *d, const void *s, size_t n, size_t c) { return memcpy(d, s, n); }
static void *s_memmove_chk(void *d, const void *s, size_t n, size_t c) { return memmove(d, s, n); }
static void *s_memset_chk(void *d, int v, size_t n, size_t c) { return memset(d, v, n); }
static size_t s_strlen_chk(const char *s, size_t c) { return strlen(s); }
static char *s_strchr_chk(const char *s, int ch, size_t c) { return strchr(s, ch); }
static char *s_strrchr_chk(const char *s, int ch, size_t c) { return strrchr(s, ch); }
static char *s_strcpy_chk(char *d, const char *s, size_t c) { return strcpy(d, s); }
static char *s_strcat_chk(char *d, const char *s, size_t c) { return strcat(d, s); }
static char *s_strncat_chk(char *d, const char *s, size_t n, size_t c) { return strncat(d, s, n); }
static char *s_strncpy_chk(char *d, const char *s, size_t n, size_t c) { return strncpy(d, s, n); }
static size_t s_strlcpy_chk(char *d, const char *s, size_t n, size_t c) { return strlcpy(d, s, n); }
static size_t s_strlcat_chk(char *d, const char *s, size_t n, size_t c) { return strlcat(d, s, n); }
static ssize_t s_read_chk(int f, void *b, size_t n, size_t c) { return events_read(f, b, n); }
static ssize_t s_write_chk(int f, const void *b, size_t n, size_t c) { return events_write(f, b, n); }
// Fortify checks a large libuv-based library imports (issue 829). Bionic aborts when the call would go past the
// buffer the compiler saw, so these do too; then they do the call (the stdio ones on the mapped __sF streams).
static void fortify_fatal(const char *fn, size_t n, size_t c) {
  fprintf(stderr, "F/libc: FORTIFY: %s: prevented %zu-byte access past a %zu-byte buffer\n", fn, n, c);
  abort();
}
static void fortify_refuse(const char *what) {
  fprintf(stderr, "F/libc: FORTIFY: %s\n", what);
  abort();
}
static void *s_memchr_chk(const void *s, int ch, size_t n, size_t c) {
  if (n > c) fortify_fatal("memchr", n, c);
  return memchr(s, ch, n);
}
static char *s_strncpy_chk2(char *d, const char *s, size_t n, size_t dst_len, size_t src_len) {
  if (n > dst_len) fortify_fatal("strncpy", n, dst_len);
  if (n > src_len && strnlen(s, src_len) == src_len) fortify_fatal("strncpy (read)", n, src_len);
  return strncpy(d, s, n);
}
static char *s_fgets_chk(char *d, int n, FILE *f, size_t c) {
  if (n < 0 || (size_t)n > c) fortify_fatal("fgets", (size_t)n, c);
  return fgets(d, n, bionic_file(f));
}
static size_t s_fread_chk(void *b, size_t size, size_t count, FILE *f, size_t c) {
  size_t total;
  if (__builtin_mul_overflow(size, count, &total) || total > c) fortify_fatal("fread", total, c);
  return fread(b, size, count, bionic_file(f));
}
// A failure reaches the app's errno at once: an app that set its own to 0 before the call reads that otherwise.
static ssize_t told(ssize_t r) {
  if (r < 0) set_errno(errno);
  return r;
}
// Vector and positional I/O must update the Android errno even when the caller cached __errno().
static ssize_t s_readv(int fd, const struct iovec *iov, int count) { return told(readv(fd, iov, count)); }
static ssize_t s_writev(int fd, const struct iovec *iov, int count) { return told(writev(fd, iov, count)); }
static ssize_t s_pread(int fd, void *buf, size_t n, off_t off) { return told(pread(fd, buf, n, off)); }
static ssize_t s_pwrite(int fd, const void *buf, size_t n, off_t off) { return told(pwrite(fd, buf, n, off)); }
static ssize_t s_preadv(int fd, const struct iovec *iov, int count, off_t off) { return told(preadv(fd, iov, count, off)); }
static ssize_t s_pwritev(int fd, const struct iovec *iov, int count, off_t off) { return told(pwritev(fd, iov, count, off)); }

static ssize_t s_pread_chk(int fd, void *b, size_t n, off_t off, size_t c) {
  if (n > c) fortify_fatal("pread", n, c);
  return told(pread(fd, b, n, off));
}
static ssize_t s_pwrite_chk(int fd, const void *b, size_t n, off_t off, size_t c) {
  if (n > c) fortify_fatal("pwrite", n, c);
  return told(pwrite(fd, b, n, off));
}
static ssize_t s_readlink_chk(const char *p, char *b, size_t n, size_t c) {
  if (n > c) fortify_fatal("readlink", n, c);
  return told(readlink(p, b, n));
}
static ssize_t s_readlinkat_chk(int fd, const char *p, char *b, size_t n, size_t c) {
  if (n > c) fortify_fatal("readlinkat", n, c);
  ssize_t (*real)(int, const char *, char *, size_t) = bionic_lookup("readlinkat");
  return told(real(fd, p, b, n));
}
static void *s_mempcpy_chk(void *d, const void *s, size_t n, size_t c) {
  if (n > c) fortify_fatal("mempcpy", n, c);
  return (char *)memcpy(d, s, n) + n;
}
static void *s_memrchr_chk(const void *s, int ch, size_t n, size_t c) {
  if (n > c) fortify_fatal("memrchr", n, c);
  for (const unsigned char *p = (const unsigned char *)s + n; p-- > (const unsigned char *)s;) if (*p == (unsigned char)ch) return (void *)p;
  return NULL;
}
static char *s_getcwd_chk(char *b, size_t n, size_t c) {
  if (b && n > c) fortify_fatal("getcwd", n, c);
  char *r = getcwd(b, n);
  if (!r) set_errno(errno);
  return r;
}
static mode_t s_umask_chk(mode_t m) {
  if (m & ~0777) fortify_fatal("umask", m, 0777);
  return umask(m);
}
static void s_fd_set_chk(int fd, fd_set *s, size_t c) { FD_SET(fd, s); }
static void s_fd_clr_chk(int fd, fd_set *s, size_t c) { FD_CLR(fd, s); }
static int s_fd_isset_chk(int fd, const fd_set *s, size_t c) { return FD_ISSET(fd, s); }

// Host equivalents with different names, and things macOS has no notion of.
static void s_sincos(double x, double *sn, double *cs) { *sn = sin(x); *cs = cos(x); }
static void s_sincosf(float x, float *sn, float *cs) { *sn = sinf(x); *cs = cosf(x); }
static int s_enosys(void) { set_errno(ENOSYS); return -1; }
// macOS's ptrace has other request numbers behind the same name, and its 0 (PT_TRACE_ME, Linux's PTRACE_TRACEME, which
// libraries call to keep debuggers off) would stop this process at every signal.
static long s_ptrace(int request, int pid, void *addr, void *data) {
  if (request == 0) return 0;
  set_errno(EPERM);
  return -1;
}
// CMSG_NXTHDR for Android's cmsghdr layout (64-bit length, 8-byte alignment).
typedef struct { void *n; unsigned nl; void *iov; size_t iovl; void *c; size_t cl; int f; } AMsg;
typedef struct { size_t len; int level, type; } ACmsg;
static ACmsg *s_cmsg_nxthdr(AMsg *m, ACmsg *c) {
  char *next = (char *)c + ((c->len + 7) & ~7UL);
  if (next + sizeof(ACmsg) > (char *)m->c + m->cl) return NULL;
  return (ACmsg *)next;
}
// locale
// Bionic's setlocale: Android has only "C" and "C.UTF-8", and setting one changes nothing else. Passing it on would
// change this process's locale under the JVM's threads (macOS's setlocale is not safe against a thread formatting a
// string: see the launcher's LC_NUMERIC), and would give native code the host's decimal point.
static int b_locale_utf8 = 1;
static char *s_setlocale(int category, const char *name) {
  if (category < 0 || category > 12) { errno = EINVAL; return NULL; }  // LC_CTYPE..LC_IDENTIFICATION, LC_ALL is 6
  if (name) {
    if (*name && strcmp(name, "C") && strcmp(name, "C.UTF-8") && strcmp(name, "en_US.UTF-8") && strcmp(name, "POSIX")) {
      errno = ENOENT;
      return NULL;
    }
    b_locale_utf8 = !*name || strstr(name, "UTF-8") != NULL;
  }
  return b_locale_utf8 ? "C.UTF-8" : "C";
}
static void *s_newlocale(int mask, const char *name, void *base) { return newlocale(LC_ALL_MASK, name, base); }
// Bionic's GNU strerror_r (__gnu_strerror_r): what fits in buf, and buf itself, whatever its size (issue 801).
static char *s_gnu_strerror_r(int errnum, char *buf, size_t len) {
  bionic_strerror_r(errnum, buf, len);
  return buf;
}
// Bionic's perror is fprintf(stderr, "%s%s%m\n"); the Mac's would read its own errno and say the Mac's words.
static void s_perror(const char *msg) {
  int saved = errno;
  char words[256];
  bionic_strerror_r(app_errno(), words, sizeof words);
  if (!msg) msg = "";
  fprintf(stderr, "%s%s%s\n", msg, *msg ? ": " : "", words);
  errno = saved;
}
static int s_cxa_finalize(void *d) { return 0; }
static int s_cxa_atexit(void (*f)(void *), void *a, void *d) { return 0; }
static int s_cxa_thread_atexit(void (*f)(void *), void *a, void *d) { return 0; }

// dynamic loader, for libraries that look things up themselves
typedef struct { const char *dli_fname; void *dli_fbase; const char *dli_sname; void *dli_saddr; } ADlInfo;
static int s_dladdr(const void *a, ADlInfo *i) {
  Module *m = elf_module_for(a);
  if (!m) return dladdr(a, (Dl_info *)i);
  i->dli_fname = m->name;
  i->dli_fbase = (void *)m->base;
  i->dli_sname = NULL;
  i->dli_saddr = NULL;
  return 1;
}
typedef struct { uint64_t addr; const char *name; const void *phdr; uint16_t phnum; } APhdrInfo;
static int s_dl_iterate_phdr(int (*cb)(APhdrInfo *, size_t, void *), void *data) {
  for (Module *m = elf_modules(); m; m = m->next) {
    APhdrInfo i = {m->base, m->name, m->phdr, (uint16_t)m->phnum};
    int r = cb(&i, sizeof i, data);
    if (r) return r;
  }
  return 0;
}

// ---------------------------------------------------------------- symbol table

typedef struct { const char *name; void *fn; } Entry;
#define E(a, b) {a, (void *)b}
static const Entry table[] = {
    E("sincos", s_sincos), E("sincosf", s_sincosf),
    E("__cmsg_nxthdr", s_cmsg_nxthdr), 
    E("timerfd_create", s_timerfd_create), E("timerfd_settime", s_timerfd_settime), E("memfd_create", s_enosys),
    E("__errno", s_errno), E("__stack_chk_fail", s_stack_chk_fail),
    E("stdin", &a_stdin), E("stdout", &a_stdout), E("stderr", &a_stderr),
    E("snprintf", snprintf_thunk), E("sprintf", sprintf_thunk), E("fprintf", fprintf_thunk), E("printf", printf_thunk),
    E("__snprintf_chk", snprintf_chk_thunk), E("__sprintf_chk", sprintf_chk_thunk),
    E("vsnprintf", s_vsnprintf), E("vsprintf", s_vsprintf), E("vfprintf", s_vfprintf), E("vasprintf", s_vasprintf),
    E("vprintf", s_vprintf), E("vdprintf", s_vdprintf), E("dprintf", dprintf_thunk), E("asprintf", asprintf_thunk),
    E("swprintf", swprintf_thunk), E("fwprintf", fwprintf_thunk), E("wprintf", wprintf_thunk), E("vswprintf", s_vswprintf),
    E("vfwprintf", s_vfwprintf), E("vwprintf", s_vwprintf), E("swscanf", swscanf_thunk), E("fwscanf", fwscanf_thunk),
    E("wscanf", wscanf_thunk), E("vswscanf", s_vswscanf), E("vfwscanf", s_vfwscanf), E("vwscanf", s_vwscanf),
    E("scanf", scanf_thunk), E("vscanf", s_vscanf), E("vfscanf", s_vfscanf), E("gzprintf", gzprintf_thunk), E("gzvprintf", s_gzvprintf),
    E("warn", warn_thunk), E("warnx", warnx_thunk), E("err", err_thunk), E("errx", errx_thunk), E("vwarn", s_vwarn),
    E("vwarnx", s_vwarnx), E("verr", s_verr), E("verrx", s_verrx), E("execl", execl_thunk), E("execle", execle_thunk),
    E("execlp", execlp_thunk), E("ptrace", s_ptrace), E("semctl", s_enosys),
    E("__vsprintf_chk", s_vsprintf_chk), E("__android_log_buf_print", log_buf_print_thunk),
    E("__android_log_buf_write", s_log_buf_write), E("__android_log_buf_vprint", s_log_buf_vprint),
    E("__vsnprintf_chk", s_vsnprintf_chk), E("sscanf", sscanf_thunk), E("vsscanf", s_vsscanf),
    E("fscanf", fscanf_thunk), E("syslog", syslog_thunk), E("vsyslog", s_vsyslog),
    E("__android_log_print", log_print_thunk), E("__android_log_vprint", s_log_vprint), E("__android_log_write", s_log_write),
    E("__android_log_assert", log_assert_thunk),
    E("android_set_abort_message", s_set_abort_message), E("android_get_device_api_level", bionic_api_level),
    E("__system_property_get", bionic_property_get), E("__system_property_find", bionic_property_find),
    E("__system_property_read_callback", bionic_property_read_callback), E("__system_property_read", bionic_property_read),
    E("pthread_mutexattr_init", s_mutexattr_init), E("pthread_mutexattr_destroy", s_mutexattr_destroy),
    E("pthread_mutexattr_settype", s_mutexattr_settype), E("pthread_mutexattr_gettype", s_mutexattr_gettype),
    E("pthread_mutexattr_setprotocol", s_mutexattr_setprotocol), E("pthread_mutexattr_getprotocol", s_mutexattr_getprotocol),
    E("pthread_mutexattr_setpshared", s_attr_setpshared), E("pthread_mutexattr_getpshared", s_attr_getpshared),
    E("pthread_condattr_setpshared", s_attr_setpshared), E("pthread_condattr_getpshared", s_attr_getpshared),
    E("pthread_rwlockattr_init", s_mutexattr_init), E("pthread_rwlockattr_destroy", s_mutexattr_destroy),
    E("pthread_rwlockattr_setpshared", s_attr_setpshared), E("pthread_rwlockattr_getpshared", s_attr_getpshared),
    E("pthread_mutex_init", s_mutex_init), E("pthread_mutex_destroy", s_mutex_destroy), E("pthread_mutex_lock", s_mutex_lock),
    E("pthread_mutex_trylock", s_mutex_trylock), E("pthread_mutex_unlock", s_mutex_unlock),
    E("pthread_cond_init", s_cond_init), E("pthread_cond_destroy", s_cond_destroy), E("pthread_cond_signal", s_cond_signal),
    E("pthread_cond_broadcast", s_cond_broadcast), E("pthread_cond_wait", s_cond_wait), E("pthread_cond_timedwait", s_cond_timedwait),
    E("pthread_condattr_init", s_condattr_init), E("pthread_condattr_destroy", s_condattr_noop), E("pthread_condattr_setclock", s_condattr_setclock),
    E("pthread_condattr_getclock", s_condattr_getclock), E("pthread_cond_clockwait", s_cond_clockwait),
    E("pthread_cond_timedwait_monotonic_np", s_cond_timedwait_monotonic), E("pthread_cond_timedwait_monotonic", s_cond_timedwait_monotonic),
    E("pthread_rwlock_init", s_rwlock_init), E("pthread_rwlock_destroy", s_rwlock_destroy), E("pthread_rwlock_rdlock", s_rwlock_rdlock),
    E("pthread_rwlock_wrlock", s_rwlock_wrlock), E("pthread_rwlock_tryrdlock", s_rwlock_tryrdlock), E("pthread_rwlock_trywrlock", s_rwlock_trywrlock),
    E("pthread_rwlock_unlock", s_rwlock_unlock), E("pthread_once", s_once), E("pthread_key_create", s_key_create),
    E("pthread_key_delete", s_key_delete), E("pthread_getspecific", s_getspecific), E("pthread_setspecific", s_setspecific),
    E("pthread_attr_init", s_attr_init), E("pthread_attr_destroy", s_attr_destroy), E("pthread_attr_setdetachstate", s_attr_setdetachstate),
    E("pthread_attr_getdetachstate", s_attr_getdetachstate), E("pthread_attr_setstacksize", s_attr_setstacksize), E("pthread_attr_getstacksize", s_attr_getstacksize),
    E("pthread_attr_setguardsize", s_attr_setguardsize), E("pthread_attr_setschedparam", s_attr_setschedparam),
    E("pthread_attr_setschedpolicy", s_attr_setschedpolicy), E("pthread_attr_setinheritsched", s_attr_setinheritsched),
    E("pthread_attr_setstack", s_attr_setstack), E("pthread_attr_getstack", s_attr_getstack),
    E("pthread_attr_getguardsize", s_attr_getguardsize), E("pthread_attr_getschedparam", s_attr_getschedparam),
    E("pthread_attr_getschedpolicy", s_attr_getschedpolicy), E("pthread_attr_getinheritsched", s_attr_getinheritsched),
    E("pthread_attr_setscope", s_attr_setscope), E("pthread_attr_getscope", s_attr_getscope),
    E("pthread_getattr_np", s_getattr_np),
    E("pthread_barrier_init", s_barrier_init), E("pthread_barrier_destroy", s_barrier_destroy),
    E("pthread_barrier_wait", s_barrier_wait), E("pthread_barrierattr_init", s_barrierattr_init),
    E("pthread_barrierattr_destroy", s_barrierattr_destroy), E("pthread_barrierattr_setpshared", s_barrierattr_setpshared),
    E("pthread_barrierattr_getpshared", s_barrierattr_getpshared),
    E("sem_init", s_sem_init), E("sem_destroy", s_sem_destroy), E("sem_post", s_sem_post), E("sem_wait", s_sem_wait),
    E("sem_trywait", s_sem_trywait), E("sem_timedwait", s_sem_timedwait), E("sem_timedwait_monotonic_np", s_sem_timedwait_monotonic),
    E("sem_clockwait", s_sem_clockwait), E("sem_getvalue", s_sem_getvalue), E("sem_open", s_sem_open), E("sem_close", s_sem_close),
    E("sem_unlink", s_sem_unlink),
    E("pthread_create", s_pthread_create), E("pthread_detach", s_pthread_detach), E("pthread_join", s_pthread_join), E("pthread_setname_np", s_pthread_setname), E("pthread_getname_np", s_pthread_getname), E("pthread_setschedparam", s_setschedparam), E("setpriority", s_setpriority), E("getpriority", s_getpriority),
    E("pthread_getschedparam", s_getschedparam), E("sched_setaffinity", s_sched_setaffinity), E("sched_getaffinity", s_sched_getaffinity), E("__sched_cpucount", s_sched_cpucount), E("sched_getcpu", s_sched_getcpu),
    E("pthread_atfork", s_atfork), E("__register_atfork", s_atfork), E("gettid", bionic_gettid),
    E("funopen64", funopen),  // its offsets are 64-bit in both names, as funopen's are here
    E("stat", s_stat), E("lstat", s_lstat), E("fstat", s_fstat), E("fstatat", s_fstatat), E("fstatat64", s_fstatat), E("stat64", s_stat), E("lstat64", s_lstat), E("fstat64", s_fstat),
    E("access", s_access), E("open", s_open), E("__open_2", s_open_2), E("open64", s_open), E("openat", s_openat), E("openat64", s_openat), E("__openat_2", s_openat_2), E("lseek64", s_lseek64), E("lseek", s_lseek64), E("mkostemp", s_mkostemp), E("mkostemp64", s_mkostemp), E("mkostemps", s_mkostemps), E("mkostemps64", s_mkostemps), E("mkstemp", s_mkstemp), E("mkstemp64", s_mkstemp), E("mkstemps", s_mkstemps), E("mkstemps64", s_mkstemps), E("malloc_usable_size", s_malloc_usable_size), E("fcntl", s_fcntl), E("ioctl", s_ioctl),
    E("readv", s_readv), E("writev", s_writev),
    E("pread", s_pread), E("pread64", s_pread), E("pwrite", s_pwrite), E("pwrite64", s_pwrite),
    E("preadv", s_preadv), E("preadv64", s_preadv), E("pwritev", s_pwritev), E("pwritev64", s_pwritev),
    E("readdir", s_readdir), E("readdir64", s_readdir), E("readdir_r", s_readdir_r), E("readdir64_r", s_readdir_r),
    E("scandir", s_scandir), E("scandir64", s_scandir), E("scandirat", s_scandirat), E("scandirat64", s_scandirat), E("alphasort", s_alphasort), E("alphasort64", s_alphasort),
    E("fwrite", s_fwrite), E("__fwrite_chk", s_fwrite_chk), E("fputs", s_fputs), E("fputc", s_fputc), E("fflush", s_fflush),
    E("mmap", s_mmap), E("mmap64", s_mmap), E("mprotect", s_mprotect), E("mremap", s_mremap), E("madvise", s_madvise), E("mincore", s_mincore), E("sysconf", s_sysconf), E("get_nprocs", s_get_nprocs), E("get_nprocs_conf", s_get_nprocs_conf), E("get_phys_pages", s_get_phys_pages), E("get_avphys_pages", s_get_avphys_pages), E("getauxval", s_getauxval),
    E("clock_gettime", s_clock_gettime), E("clock_getres", s_clock_getres), E("clock_getcpuclockid", s_clock_getcpuclockid), E("pthread_getcpuclockid", s_pthread_getcpuclockid), E("clock_nanosleep", s_clock_nanosleep), E("renameat2", s_renameat2),
    E("syscall", s_syscall), E("prctl", s_prctl),
    E("__memcpy_chk", s_memcpy_chk), E("__memmove_chk", s_memmove_chk), E("__memset_chk", s_memset_chk), E("__strlen_chk", s_strlen_chk),
    E("__strchr_chk", s_strchr_chk), E("__strrchr_chk", s_strrchr_chk), E("__strcpy_chk", s_strcpy_chk), E("__strcat_chk", s_strcat_chk),
    E("__strncat_chk", s_strncat_chk), E("__strncpy_chk", s_strncpy_chk), E("__strlcpy_chk", s_strlcpy_chk), E("__strlcat_chk", s_strlcat_chk),
    E("__read_chk", s_read_chk), E("__write_chk", s_write_chk), E("__FD_SET_chk", s_fd_set_chk), E("__FD_CLR_chk", s_fd_clr_chk), E("__FD_ISSET_chk", s_fd_isset_chk),
    E("newlocale", s_newlocale), E("setlocale", s_setlocale),
    E("__memchr_chk", s_memchr_chk),
    E("__strncpy_chk2", s_strncpy_chk2), E("__fgets_chk", s_fgets_chk), E("__fread_chk", s_fread_chk), E("__pread_chk", s_pread_chk),
    E("__pwrite_chk", s_pwrite_chk), E("__readlink_chk", s_readlink_chk),
    E("__pread64_chk", s_pread_chk), E("__pwrite64_chk", s_pwrite_chk), E("__readlinkat_chk", s_readlinkat_chk), E("__mempcpy_chk", s_mempcpy_chk),
    E("__memrchr_chk", s_memrchr_chk), E("__getcwd_chk", s_getcwd_chk), E("__umask_chk", s_umask_chk),
    E("strerrorname_np", bionic_strerrorname_np), E("__gnu_strerror_r", s_gnu_strerror_r), E("perror", s_perror), E("__assert2", s_assert2), E("__get_h_errno", s_get_h_errno),
    E("__cxa_finalize", s_cxa_finalize), E("exit", s_exit), E("__cxa_atexit", s_cxa_atexit), E("__cxa_thread_atexit_impl", s_cxa_thread_atexit),
    E("dladdr", s_dladdr), E("dl_iterate_phdr", s_dl_iterate_phdr),
    E("__loader_dladdr", s_dladdr), E("__loader_dl_iterate_phdr", s_dl_iterate_phdr),
};

#if defined(__APPLE__) && defined(__aarch64__)
// Bionic <errno.h> marks `int *__errno(void)` `__attribute__((__const__))`, so Clang caches the returned pointer across
// calls (`int *ep = __errno(); *ep = 0; strtol(...); if (*ep == ERANGE) ...`). Functions bound directly from macOS
// libSystem (`host-same` symbols) and shims that forward to them without bionic_set_errno read and write Darwin's errno
// without touching t_errno. Each libc/POSIX function bionic_lookup hands out gets an 8-byte trampoline that syncs
// t_errno -> errno on entry, jumps with sp intact so stack and variadic arguments stay in place, and translates any
// non-zero Darwin errno change back to t_errno on return.
enum { ESYNC_MAX = 4096, ESYNC_DEPTH = 64 };
typedef struct { uintptr_t lr; uintptr_t sp; int prev_errno; int prev_t_errno; } EsyncFrame;
typedef struct { void *fn; uint64_t pushed; } EsyncEnter;

static _Atomic(void *) esync_fns[ESYNC_MAX];
static int esync_count;
static pthread_mutex_t esync_mu = PTHREAD_MUTEX_INITIALIZER;
static __thread EsyncFrame t_esync_frames[ESYNC_DEPTH];
static __thread int t_esync_depth;
static __thread uintptr_t t_stack_low, t_stack_high;

extern char esync_table[];
extern char esync_ret[];

static void esync_init_stack(void) {
  if (t_stack_high) return;
  pthread_t self = pthread_self();
  uintptr_t top = (uintptr_t)pthread_get_stackaddr_np(self);
  size_t sz = pthread_get_stacksize_np(self);
  if (top > sz) {
    t_stack_low = top - sz;
    __asm__ volatile("" ::: "memory");
    t_stack_high = top;
  }
}

__attribute__((visibility("hidden"), used))
EsyncEnter esync_enter(int idx, uintptr_t caller_lr, uintptr_t caller_sp) {
  int want = a2d_errno(t_errno);
  if (errno != want) errno = want;
  t_last = t_errno;
  void *fn = atomic_load_explicit(&esync_fns[idx], memory_order_acquire);
  int d = t_esync_depth;
  // Prune frames abandoned by longjmp/siglongjmp or C++ unwinding on the thread's main stack without touching
  // sigaltstack frames or tail-calls (whose caller_lr is esync_ret at the same sp). Unallocated slots keep sp == 0
  // so a signal handler interrupting slot reservation never prunes the in-flight frame.
  if (d > 0) {
    esync_init_stack();
    if (t_stack_high && caller_sp >= t_stack_low && caller_sp < t_stack_high) {
      uintptr_t ret_addr = (uintptr_t)esync_ret;
      while (d > 0) {
        uintptr_t prev_sp = t_esync_frames[d - 1].sp;
        if (prev_sp >= t_stack_low && prev_sp < t_stack_high &&
            (prev_sp < caller_sp || (prev_sp == caller_sp && caller_lr != ret_addr))) {
          t_esync_frames[d - 1].sp = 0;
          __asm__ volatile("" ::: "memory");
          d--;
          t_esync_depth = d;
        } else {
          break;
        }
      }
    }
  }
  if (d < ESYNC_DEPTH) {
    // Reserve the slot before filling it so a signal handler invoking a wrapped function cannot overwrite it.
    t_esync_depth = d + 1;
    __asm__ volatile("" ::: "memory");
    t_esync_frames[d].lr = caller_lr;
    t_esync_frames[d].sp = caller_sp;
    t_esync_frames[d].prev_errno = errno;
    t_esync_frames[d].prev_t_errno = t_errno;
    return (EsyncEnter){fn, 1};
  }
  return (EsyncEnter){fn, 0};
}

__attribute__((visibility("hidden"), used))
uintptr_t esync_leave(uintptr_t caller_sp) {
  int d = t_esync_depth;
  // Drop frames abandoned by a longjmp/siglongjmp out of a nested wrapped call before returning from an outer one.
  if (d > 1) {
    esync_init_stack();
    if (t_stack_high && caller_sp >= t_stack_low && caller_sp < t_stack_high) {
      while (d > 1) {
        uintptr_t top_sp = t_esync_frames[d - 1].sp;
        if (top_sp >= t_stack_low && top_sp < t_stack_high && top_sp < caller_sp) {
          t_esync_frames[d - 1].sp = 0;
          __asm__ volatile("" ::: "memory");
          d--;
          t_esync_depth = d;
        } else {
          break;
        }
      }
    }
  }
  d = t_esync_depth - 1;
  EsyncFrame f = t_esync_frames[d];
  t_esync_frames[d].sp = 0;
  __asm__ volatile("" ::: "memory");
  t_esync_depth = d;
  int cur = errno;
  // POSIX forbids libc functions from setting errno to 0; if Darwin cleared errno internally, restore it so a later
  // uncached __errno() read does not overwrite t_errno with 0.
  if (t_errno == f.prev_t_errno) {
    if (cur == 0 && f.prev_errno != 0) {
      errno = f.prev_errno;
    } else if (cur != 0 && cur != f.prev_errno) {
      t_errno = t_last = d2a_errno(cur);
    }
  }
  return f.lr;
}

__asm__(
  ".text\n"
  ".p2align 2\n"
  "_esync_common:\n"
  "  sub sp, sp, #224\n"
  "  stp x0, x1, [sp, #0]\n"
  "  stp x2, x3, [sp, #16]\n"
  "  stp x4, x5, [sp, #32]\n"
  "  stp x6, x7, [sp, #48]\n"
  "  stp x8, x29, [sp, #64]\n"
  "  str x30, [sp, #80]\n"
  "  stp q0, q1, [sp, #96]\n"
  "  stp q2, q3, [sp, #128]\n"
  "  stp q4, q5, [sp, #160]\n"
  "  stp q6, q7, [sp, #192]\n"
  "  mov x0, x16\n"
  "  mov x1, x30\n"
  "  add x2, sp, #224\n"
  "  bl _esync_enter\n"
  "  mov x16, x0\n"
  "  mov x17, x1\n"
  "  ldp q0, q1, [sp, #96]\n"
  "  ldp q2, q3, [sp, #128]\n"
  "  ldp q4, q5, [sp, #160]\n"
  "  ldp q6, q7, [sp, #192]\n"
  "  ldr x30, [sp, #80]\n"
  "  ldp x8, x29, [sp, #64]\n"
  "  ldp x0, x1, [sp, #0]\n"
  "  ldp x2, x3, [sp, #16]\n"
  "  ldp x4, x5, [sp, #32]\n"
  "  ldp x6, x7, [sp, #48]\n"
  "  add sp, sp, #224\n"
  "  cbz x17, 1f\n"
  "  adr x30, 2f\n"
  "1:\n"
  "  br x16\n"
  ".p2align 2\n"
  ".private_extern _esync_ret\n"
  "2:\n"
  "_esync_ret:\n"
  "  sub sp, sp, #96\n"
  "  stp x0, x1, [sp, #0]\n"
  "  stp x8, x29, [sp, #16]\n"
  "  stp q0, q1, [sp, #32]\n"
  "  stp q2, q3, [sp, #64]\n"
  "  add x0, sp, #96\n"
  "  bl _esync_leave\n"
  "  mov x16, x0\n"
  "  ldp q0, q1, [sp, #32]\n"
  "  ldp q2, q3, [sp, #64]\n"
  "  ldp x8, x29, [sp, #16]\n"
  "  ldp x0, x1, [sp, #0]\n"
  "  add sp, sp, #96\n"
  "  mov x30, x16\n"
  "  ret\n"
  ".p2align 2\n"
  ".private_extern _esync_table\n"
  "_esync_table:\n"
  ".set i, 0\n"
  ".rept 4096\n"
  "  mov x16, #i\n"
  "  b _esync_common\n"
  ".set i, i+1\n"
  ".endr\n"
);

static const void *behind_esync(const void *ra) {
  // A tail call from one wrapped function to another has esync_ret for its own caller too.
  for (int d = t_esync_depth; d > 0 && ra == (const void *)esync_ret; d--) ra = (const void *)t_esync_frames[d - 1].lr;
  return ra;
}

// Only wrap addresses inside a Mach-O instruction section: on macOS __TEXT,__const (such as in6addr_loopback) sits in
// an executable __TEXT segment and would be misclassified by VM_PROT_EXECUTE alone. Exclude libsystem_m as well: math
// functions on macOS never set errno, so keep them off the trampoline in hot math loops.
static int esync_is_code(void *p) {
  Dl_info di;
  if (!dladdr(p, &di) || !di.dli_fbase) return 0;
  if (di.dli_fname) {
    const char *base = strrchr(di.dli_fname, '/');
    base = base ? base + 1 : di.dli_fname;
    if (!strncmp(base, "libsystem_m.", sizeof("libsystem_m.") - 1)) return 0;
  }
  const struct mach_header_64 *mh = (const struct mach_header_64 *)di.dli_fbase;
  if (mh->magic != MH_MAGIC_64) return 0;
  uintptr_t slide = 0;
  int found_text = 0;
  const uint8_t *cmd = (const uint8_t *)(mh + 1);
  for (uint32_t i = 0; i < mh->ncmds; i++) {
    const struct load_command *lc = (const struct load_command *)cmd;
    if (lc->cmd == LC_SEGMENT_64) {
      const struct segment_command_64 *seg = (const struct segment_command_64 *)cmd;
      if (!strcmp(seg->segname, "__TEXT")) {
        slide = (uintptr_t)mh - (uintptr_t)seg->vmaddr;
        found_text = 1;
        break;
      }
    }
    cmd += lc->cmdsize;
  }
  if (!found_text) return 0;
  uintptr_t addr = (uintptr_t)p;
  cmd = (const uint8_t *)(mh + 1);
  for (uint32_t i = 0; i < mh->ncmds; i++) {
    const struct load_command *lc = (const struct load_command *)cmd;
    if (lc->cmd == LC_SEGMENT_64) {
      const struct segment_command_64 *seg = (const struct segment_command_64 *)cmd;
      const struct section_64 *secs = (const struct section_64 *)(seg + 1);
      for (uint32_t j = 0; j < seg->nsects; j++) {
        uintptr_t start = (uintptr_t)secs[j].addr + slide;
        if (addr >= start && addr < start + secs[j].size) {
          return (secs[j].flags & (S_ATTR_PURE_INSTRUCTIONS | S_ATTR_SOME_INSTRUCTIONS)) != 0;
        }
      }
    }
    cmd += lc->cmdsize;
  }
  return 0;
}

// Canonical symbols skipped by both name and resolved target pointer so aliases (sigaction64, nftw64, ftw64,
// __register_atfork, llroundl, and any future aliases) pointing to the same function are automatically left unwrapped.
static const char *const esync_skip_names[] = {
    "__errno", "__get_h_errno", "syscall", "call_once",
    "gettid", "getpid", "getppid", "getuid", "geteuid", "getgid", "getegid",
    "stdin", "stdout", "stderr", "__sF", "environ", "optarg", "optind", "opterr", "optopt",
    "tzname", "timezone", "daylight",
    // android_dlopen_ext, like dlopen, finds the library that asks by its return address.
    "dlopen", "dlsym", "dlvsym", "dlclose", "dlerror", "dladdr", "dl_iterate_phdr", "android_dlopen_ext",
    "sigaction", "signal", "bsd_signal", "sysv_signal",
    "backtrace", "backtrace_symbols", "backtrace_symbols_fd",
    "setjmp", "_setjmp", "sigsetjmp", "longjmp", "_longjmp", "siglongjmp",
    "getcontext", "setcontext", "makecontext", "swapcontext",
    "fork", "_Fork", "vfork", "clone",
    "abort", "exit", "_exit", "_Exit", "quick_exit", "__stack_chk_fail", "__assert2",
    "atexit", "at_quick_exit", "on_exit",
    "pthread_atfork", "__pthread_cleanup_push", "__pthread_cleanup_pop",
    "err", "errx", "verr", "verrx",
    "qsort", "qsort_r", "bsearch", "heapsort", "mergesort", "nftw", "ftw", "glob", "scandir",
    "twalk", "tsearch", "tfind", "tdelete", "lsearch", "lfind",
    "__system_property_read_callback", "__system_property_foreach",
    "sincos", "sincosf", "fegetround", "fesetround", "ilogb", "ilogbf", "lroundl", "sqrtl",
    "memcpy", "memmove", "memset", "memcmp", "memchr", "memrchr", "memmem", "mempcpy",
    "strlen", "strnlen", "strcmp", "strncmp", "strcpy", "strncpy", "strcat", "strncat",
    "strchr", "strrchr", "strstr", "strcspn", "strspn", "strpbrk", "strlcpy", "strlcat",
    "__memcpy_chk", "__memmove_chk", "__memset_chk", "__memchr_chk", "__memrchr_chk", "__mempcpy_chk",
    "__strlen_chk", "__strcpy_chk", "__strncpy_chk", "__strncpy_chk2", "__strcat_chk", "__strncat_chk",
    "__strchr_chk", "__strrchr_chk", "__strlcpy_chk", "__strlcat_chk", "__stpcpy_chk", "__stpncpy_chk",
    "malloc", "free", "calloc", "realloc", "malloc_usable_size",
};

static void *bionic_libc_lookup(const char *name);
static void *esync_skip_ptrs[sizeof esync_skip_names / sizeof esync_skip_names[0]];
static size_t esync_skip_n;
static pthread_once_t esync_skip_once = PTHREAD_ONCE_INIT;

static void esync_skip_init(void) {
  for (size_t i = 0; i < sizeof esync_skip_names / sizeof esync_skip_names[0]; i++) {
    void *p = bionic_libc_lookup(esync_skip_names[i]);
    if (!p) continue;
    int dup = 0;
    for (size_t j = 0; j < esync_skip_n; j++) {
      if (esync_skip_ptrs[j] == p) { dup = 1; break; }
    }
    if (!dup) esync_skip_ptrs[esync_skip_n++] = p;
  }
}

static int esync_skip_ptr(void *p) {
  pthread_once(&esync_skip_once, esync_skip_init);
  for (size_t i = 0; i < esync_skip_n; i++) {
    if (esync_skip_ptrs[i] == p) return 1;
  }
  return 0;
}

static int esync_skip(const char *name) {
  if (!name || !*name) return 1;
  if (!strncmp(name, "_Z", 2) || !strncmp(name, "__cxa_", 6) || !strncmp(name, "_Unwind_", 8)) return 1;
  if (!strncmp(name, "pthread_", 8) || !strncmp(name, "__pthread_", 10) || !strncmp(name, "thrd_", 5) ||
      !strncmp(name, "mtx_", 4) || !strncmp(name, "cnd_", 4) || !strncmp(name, "tss_", 4) ||
      !strncmp(name, "inflate", 7) || !strncmp(name, "deflate", 7) || !strncmp(name, "crc32", 5) ||
      !strncmp(name, "adler32", 7) || !strncmp(name, "compress", 8) || !strncmp(name, "uncompress", 10)) return 1;
  for (size_t i = 0; i < sizeof esync_skip_names / sizeof esync_skip_names[0]; i++) {
    if (!strcmp(name, esync_skip_names[i])) return 1;
  }
  return 0;
}

static void *esync_wrap(const char *name, void *p) {
  if (!p || esync_skip(name) || esync_skip_ptr(p)) return p;
  pthread_mutex_lock(&esync_mu);
  for (int i = 0; i < esync_count; i++) {
    if (atomic_load_explicit(&esync_fns[i], memory_order_relaxed) == p) {
      pthread_mutex_unlock(&esync_mu);
      return esync_table + (size_t)i * 8;
    }
  }
  if (esync_count >= ESYNC_MAX) {
    pthread_mutex_unlock(&esync_mu);
    return p;
  }
  pthread_mutex_unlock(&esync_mu);
  if (!esync_is_code(p)) return p;
  pthread_mutex_lock(&esync_mu);
  for (int i = 0; i < esync_count; i++) {
    if (atomic_load_explicit(&esync_fns[i], memory_order_relaxed) == p) {
      pthread_mutex_unlock(&esync_mu);
      return esync_table + (size_t)i * 8;
    }
  }
  if (esync_count < ESYNC_MAX) {
    int idx = esync_count++;
    atomic_store_explicit(&esync_fns[idx], p, memory_order_release);
    pthread_mutex_unlock(&esync_mu);
    return esync_table + (size_t)idx * 8;
  }
  pthread_mutex_unlock(&esync_mu);
  return p;
}
#else
static const void *behind_esync(const void *ra) { return ra; }
#endif

static void *bionic_libc_lookup(const char *name) {
  void *net = net_lookup(name);
  if (net) return net;
  void *events = events_lookup(name);
  if (events) return events;
  void *common = common_lookup(name);
  if (common) return common;
  void *sys = sys_lookup(name);
  if (sys) return sys;
  void *wide = wchar_lookup(name);
  if (wide) return wide;
  void *quad = quad_lookup(name);  // before the functions libc.c has for every host
  if (quad) return quad;
  void *libc = libc_lookup(name);
  if (libc) return libc;
  void *fts = fts_lookup(name);
  if (fts) return fts;
  for (size_t i = 0; i < sizeof table / sizeof table[0]; i++) {
    if (!strcmp(table[i].name, name)) return table[i].fn;
  }
  void *icu = icu_lookup(name);
  if (icu) return icu;
  // Only what the census says is as Android's. Anything else macOS, the JVM or Robolectric's library has under this
  // name (sem_init, glGetString, ANativeWindow_fromSurface) is not bound: the import is a missing one.
  // From the system's own libraries, whatever else has one by that name (the JVM's and Robolectric's carry copies).
  if (census_host_same(name)) {
    static const char *const files[] = {"/usr/lib/libSystem.B.dylib", "/usr/lib/libz.1.dylib", "/usr/lib/libc++.1.dylib", "/usr/lib/libiconv.2.dylib"};
    static _Atomic(void *) libs[4];
    for (int i = 0; i < 4; i++) {
      void *lib = atomic_load(&libs[i]);
      if (!lib) atomic_store(&libs[i], lib = dlopen(files[i], RTLD_LAZY | RTLD_LOCAL));
      void *p = lib ? dlsym(lib, name) : NULL;
      if (p) return p;
    }
  }
  return native_fallthrough && bionic_host_has(name) ? dlsym(RTLD_DEFAULT, name) : NULL;
}

#ifdef APKSIM_ART_BRIDGE
// The ART engine's: artbridge.c has bionic_lookup, which asks the engine first. It keeps audio, graphics, assets, loopers
// and files for itself.
void *bionic_own_lookup(const char *name) {
  a_stdin = stdin;
  a_stdout = stdout;
  a_stderr = stderr;
  pthread_once(&abort_once, install_abort_handler);
  return esync_wrap(name, bionic_libc_lookup(name));
}
#else
void *bionic_lookup(const char *name) {
  a_stdin = stdin;
  a_stdout = stdout;
  a_stderr = stderr;
  pthread_once(&abort_once, install_abort_handler);
  // NDK handle/graphics/audio APIs never communicate through errno: return them directly without trampoline slots.
  void *audio = aaudio_lookup(name);
  if (audio) return audio;
  void *graphics = jnigraphics_lookup(name);
  if (graphics) return graphics;
  void *assets = assets_lookup(name);
  if (assets) return assets;
  void *sles = opensles_lookup(name);
  if (sles) return sles;
  void *sensor = sensors_lookup(name);
  if (sensor) return sensor;
  void *looper = alooper_lookup(name);
  if (looper) return looper;
  void *atrace = atrace_lookup(name);
  if (atrace) return atrace;
  void *gl = nativegl_lookup(name);
  if (gl) return gl;
  void *na = nativeactivity_lookup(name);
  if (na) return na;
  void *shared = sharedmem_lookup(name);
  if (shared) return shared;
  void *p = bionic_libc_lookup(name);
#if defined(__APPLE__) && defined(__aarch64__)
  return esync_wrap(name, p);
#else
  return p;
#endif
}
#endif
