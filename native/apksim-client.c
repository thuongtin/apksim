// The launcher's fast path: hands a launch to a standby JVM that has already booted the framework (Standby.java,
// native/standby.c), instead of starting a JVM.
//
//   apksim-client launch LAUNCHER ROOT FLAGS -- ARG...   hand ARG... (-D options, then the APK) to the standby for this
//                                                        folder; if there is none, run LAUNCHER again for a cold launch
//   apksim-client sock ROOT FLAGS [N]                    print the standby socket path for ROOT and FLAGS (N: the
//                                                        paths of pool slots 0 to N-1, a line each)
//   apksim-client detach LOG CMD ARG...                  run CMD in a session of its own, output to LOG
//   apksim-client shell DIR JAVA CMD...                  (macOS) run CMD with its JAVA inside an app shell of DIR
//   apksim-client launch-art LAUNCHER ROOT FLAGS -- ARG... [-- ORIG...]
//                                                        as launch, for `--engine art`: the last ARG is the APK, which
//                                                        goes along open, and the next standby is started from here
//   apksim-client listen SOCK CMD ARG...                 run CMD in this process with SOCK listening on descriptor 3
//   apksim-client offer LAUNCHER STATE N ORIG... CMD ARG...
//                                                        run CMD (a launch) and end as it does, but when it leaves a new
//                                                        crash record that is likely apksim's, run LAUNCHER --after-crash,
//                                                        which asks the person at the terminal. ORIG: the launch's N arguments
//
// The ART engine's standby runs in that engine's sandbox, whose profile is fixed before the APK is known and lets it
// neither write the socket's folder nor read an APK. So the name is bound here, outside the sandbox, the launch brings
// its APK as an open descriptor, and this process removes the names once the launch is taken. A connect succeeds as
// soon as the name exists, so that standby says it is ready with a first byte ('G').
//
// A standby is per apksim folder and sandbox flags (FLAGS: "", "n" no network, "s" no sandbox): those are fixed
// when its JVM starts. Several may wait for the same folder and flags (APKSIM_STANDBYS, a pool of up to POOL_MAX
// slots, so that several apps opened one after another all launch warm): slot 0 has the name a lone standby always
// had, and a launch takes whichever slot answers first. It changes to the launch's working directory when it takes the launch. While a launch runs, this process stands in for it: the instance writes to
// this process's terminal, and its exit code becomes this process's. If this process is killed, the instance quits.
#include <errno.h>
#include <limits.h>
#include <fcntl.h>
#include <poll.h>
#include <signal.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/time.h>
#include <sys/un.h>
#include <sys/wait.h>
#include <termios.h>
#include <unistd.h>

// Pool slots a launch looks in (APKSIM_STANDBYS is capped to this by the launcher). A connect to a name nobody
// listens on fails at once, so looking in empty slots costs microseconds.
#define POOL_MAX 8

// Sockets an instance hands the one that takes its place (`adb install` of a new build: the adb connection), at most.
#define HAND_MAX 8

static void sock_path(char *out, size_t n, const char *root, const char *flags, int slot) {
  // FNV-1a over everything a standby's JVM fixes at its start: the apksim folder and the sandbox flags, and the pool
  // slot past the first, so that slot 0 keeps the name a lone standby always had. (Not the working directory: the
  // standby moves to the launch's.)
  uint64_t h = 1469598103934665603ULL;
  char slotname[16];
  snprintf(slotname, sizeof slotname, "p%d", slot);
  const char *parts[3] = {root, flags, slotname};
  for (int i = 0; i < (slot > 0 ? 3 : 2); i++) {
    for (const char *p = parts[i]; *p; p++) h = (h ^ (unsigned char) *p) * 1099511628211ULL;
    h = (h ^ '|') * 1099511628211ULL;
  }
  const char *tmp = getenv("TMPDIR");
  if (!tmp || !*tmp) tmp = "/tmp/";
  snprintf(out, n, "%s%sapksim-standby-%016llx.sock", tmp, tmp[strlen(tmp) - 1] == '/' ? "" : "/", (unsigned long long) h);
}

static long long now_ms(void) {
  struct timeval tv;
  gettimeofday(&tv, NULL);
  return (long long) tv.tv_sec * 1000 + tv.tv_usec / 1000;
}

static long long written_ms(const struct stat *st) {
#ifdef __APPLE__
  return (long long) st->st_mtimespec.tv_sec * 1000 + st->st_mtimespec.tv_nsec / 1000000;
#else
  return (long long) st->st_mtim.tv_sec * 1000 + st->st_mtim.tv_nsec / 1000000;
#endif
}

// How long ago a standby started booting (its pid file's age), in ms, or -1.
static long long age_ms(const char *pidfile) {
  struct stat st;
  return stat(pidfile, &st) != 0 ? -1 : now_ms() - written_ms(&st);
}

static int pid_alive(const char *pidfile) {
  FILE *f = fopen(pidfile, "r");
  if (!f) return 0;
  long pid = 0;
  int ok = fscanf(f, "%ld", &pid) == 1;
  fclose(f);
  return ok && pid > 0 && (kill((pid_t) pid, 0) == 0 || errno == EPERM);
}

static int try_connect(const char *path) {
  struct sockaddr_un addr;
  memset(&addr, 0, sizeof addr);
  addr.sun_family = AF_UNIX;
  strncpy(addr.sun_path, path, sizeof addr.sun_path - 1);
  int fd = socket(AF_UNIX, SOCK_STREAM, 0);
  if (fd < 0) return -1;
  if (connect(fd, (struct sockaddr *) &addr, sizeof addr) != 0) {
    close(fd);
    return -1;
  }
  return fd;
}

static int read_full(int fd, void *buf, size_t n) {
  size_t got = 0;
  while (got < n) {
    ssize_t r = read(fd, (char *) buf + got, n - got);
    if (r < 0 && errno == EINTR) continue;
    if (r <= 0) return -1;
    got += (size_t) r;
  }
  return 0;
}

// The sockets the instance before this launch handed over, open in this process: "fds=N:N" in APKSIM_RESTART (below, or
// passed on by a launcher this process ran). Returns how many.
static int handed_fds(int *out) {
  const char *s = getenv("APKSIM_RESTART");
  if (!s || !(s = strstr(s, ";fds="))) return 0;
  int n = 0;
  for (s += 5; n < HAND_MAX && *s >= '0' && *s <= '9'; s++) {
    char *end;
    out[n] = (int) strtol(s, &end, 10);
    if (fcntl(out[n], F_GETFD) < 0) return 0;  // not a launch's own: nothing is handed over
    n++;
    s = end;
    if (*s != ':') break;
  }
  return n;
}

// Reads the instance's answer's first bytes, and the sockets that came with them. Returns -1 at the connection's end.
static int read_answer(int fd, unsigned char x[5], int *fds, int *n) {
  char control[CMSG_SPACE(HAND_MAX * sizeof(int))];
  struct iovec iov = {x, 5};
  struct msghdr msg;
  memset(&msg, 0, sizeof msg);
  msg.msg_iov = &iov;
  msg.msg_iovlen = 1;
  msg.msg_control = control;
  msg.msg_controllen = sizeof control;
  ssize_t r;
  do r = recvmsg(fd, &msg, 0); while (r < 0 && errno == EINTR);
  if (r <= 0) return -1;
  struct cmsghdr *cm = CMSG_FIRSTHDR(&msg);
  if (cm && cm->cmsg_level == SOL_SOCKET && cm->cmsg_type == SCM_RIGHTS) {
    *n = (int) ((cm->cmsg_len - CMSG_LEN(0)) / sizeof(int));
    memcpy(fds, CMSG_DATA(cm), (size_t) *n * sizeof(int));
  }
  return r < 5 ? read_full(fd, x + r, (size_t) (5 - r)) : 0;
}

#ifdef __APPLE__
#include <copyfile.h>
#include <dirent.h>
#include <libgen.h>
#include <mach-o/dyld.h>
#include <mach-o/loader.h>
#include <removefile.h>
#include <spawn.h>
#include <sys/wait.h>
#include <sys/xattr.h>
#include <utime.h>

// `shell DIR JAVA CMD...`: CMD (which is, or starts with sandbox-exec and env and reaches, `JAVA ARG...`) with JAVA run
// from inside a small .app of this process's own, DIR/N/NAME.app, so that macOS shows the process under that bundle's
// name and icon: the Dock takes the name from the folder's. Its executable is a copy of apksim-app (apksim-app.c),
// which loads JAVA's libjli.
// A lock on DIR/N.lock marks the shell as taken: a POSIX record lock stays across exec, is not inherited by children and
// goes with the process however it ends, so shells are reused and nothing has to clean up after a killed instance.
// Apps write nothing under DIR (the launcher's sandbox rules), so naming is done from outside the sandbox: the JVM sends
// what dev.apksim.MacIdentity read of its APK to `namer` (a cold launch) or to the client that handed the launch to a
// standby, and only the shell that JVM holds is changed.
#define SHELL_MAX 32
// Shells kept ready: inside the sandbox a standby or a restart can only take one that a launch from outside has made.
#define SHELL_POOL 16
#define NAME_MAX_BYTES 255  // of a file name
#define ICON_MAX (8 << 20)
#define GENERIC "apksim"

static int write_data(const char *path, const void *data, size_t len) {
  char tmp[PATH_MAX + 32];
  snprintf(tmp, sizeof tmp, "%s.%d", path, (int)getpid());
  // Never through a link someone left there.
  unlink(tmp);
  int fd = open(tmp, O_WRONLY | O_CREAT | O_EXCL | O_NOFOLLOW, 0644);
  if (fd < 0) return -1;
  int ok = write(fd, data, len) == (ssize_t)len;
  close(fd);
  if (ok && rename(tmp, path) == 0) return 0;
  unlink(tmp);
  return -1;
}

// 0 when the file already holds this, 1 when it was written, -1 when it could not be.
static int update_data(const char *path, const void *data, size_t len) {
  struct stat st;
  if (lstat(path, &st) == 0 && S_ISREG(st.st_mode) && (size_t)st.st_size == len) {
    FILE *f = fopen(path, "r");
    char *have = f ? malloc(len + 1) : NULL;
    int same = have && fread(have, 1, len, f) == len && !memcmp(have, data, len);
    free(have);
    if (f) fclose(f);
    if (same) return 0;
  }
  return write_data(path, data, len) == 0 ? 1 : -1;
}

static int same_file(const char *a, const char *b) {
  struct stat sa, sb;
  if (stat(a, &sa) != 0 || lstat(b, &sb) != 0 || !S_ISREG(sb.st_mode) || sa.st_size != sb.st_size ||
      !(sb.st_mode & S_IXUSR)) {
    return 0;
  }
  // By content, not by date.
  FILE *fa = fopen(a, "r"), *fb = fopen(b, "r");
  int same = fa && fb;
  char ba[16384], bb[16384];
  for (size_t n; same && (n = fread(ba, 1, sizeof ba, fa)) > 0;) same = fread(bb, 1, n, fb) == n && !memcmp(ba, bb, n);
  if (fa) fclose(fa);
  if (fb) fclose(fb);
  return same;
}

static int link_to(const char *path, const char *target) {
  char have[PATH_MAX], tmp[PATH_MAX + 32];
  ssize_t len = readlink(path, have, sizeof have - 1);
  if (len >= 0 && (have[len] = 0, strcmp(have, target) == 0)) return 0;
  snprintf(tmp, sizeof tmp, "%s.%d", path, (int)getpid());
  unlink(tmp);
  return symlink(target, tmp) == 0 && rename(tmp, path) == 0 ? 0 : -1;
}

// Holds DIR/N.lock and returns its descriptor; -1 when another process has it (errno EAGAIN) or it cannot be had.
static int lock_shell(const char *dir, int n) {
  char path[PATH_MAX];
  snprintf(path, sizeof path, "%s/%d.lock", dir, n);
  int low = open(path, O_RDWR | O_CREAT | O_NOFOLLOW, 0644);
  if (low < 0) return -1;
  // Out of the way of the descriptors a launcher hands on. Duplicated before locking: closing any descriptor of a
  // file drops the process's locks on it.
  int fd = fcntl(low, F_DUPFD, 200);
  close(low);
  struct flock lock = {.l_type = F_WRLCK, .l_whence = SEEK_SET};
  if (fd >= 0 && fcntl(fd, F_SETLK, &lock) != 0) {
    int why = errno == EACCES ? EAGAIN : errno;
    close(fd);
    errno = why;
    return -1;
  }
  return fd;
}

// Whether process PID holds DIR/N.lock. Not to be asked by the holder itself.
static int holds_shell(const char *dir, int n, pid_t pid) {
  char path[PATH_MAX];
  snprintf(path, sizeof path, "%s/%d.lock", dir, n);
  int fd = open(path, O_RDWR | O_NOFOLLOW);
  if (fd < 0) return 0;
  struct flock lock = {.l_type = F_WRLCK, .l_whence = SEEK_SET};
  int held = fcntl(fd, F_GETLK, &lock) == 0 && lock.l_type != F_UNLCK && lock.l_pid == pid;
  close(fd);
  return held;
}

// The one .app folder of DIR/N, its name into OUT (empty when there is none). Any other goes.
static void find_app(const char *folder, char *out, size_t size) {
  out[0] = 0;
  DIR *d = opendir(folder);
  if (!d) return;
  for (struct dirent *e; (e = readdir(d));) {
    size_t len = strlen(e->d_name);
    if (len <= 4 || strcmp(e->d_name + len - 4, ".app") != 0) continue;
    char path[PATH_MAX];
    snprintf(path, sizeof path, "%s/%s", folder, e->d_name);
    struct stat st;
    if (!out[0] && lstat(path, &st) == 0 && S_ISDIR(st.st_mode)) {
      snprintf(out, size, "%s", e->d_name);
    } else {
      removefile(path, NULL, REMOVEFILE_RECURSIVE);
    }
  }
  closedir(d);
}

// Why signed_stub failed, when errno does not say.
static const char *stub_error;

// Whether the Mach-O file in DATA has the signature the linker leaves, as a local build's does (CS_LINKER_SIGNED, in its
// code directory's flags). Anything else, or anything that cannot be read, is taken for a signature of somebody's.
static int linker_signed(const unsigned char *data, size_t len) {
  struct mach_header_64 head;
  if (len < sizeof head) return 0;
  memcpy(&head, data, sizeof head);
  if (head.magic != MH_MAGIC_64) return 0;
  size_t at = sizeof head;
  for (uint32_t i = 0; i < head.ncmds && at + sizeof(struct load_command) <= len; i++) {
    struct linkedit_data_command cmd = {0};
    memcpy(&cmd, data + at, sizeof(struct load_command));
    if (cmd.cmd == LC_CODE_SIGNATURE && at + sizeof cmd <= len) {
      memcpy(&cmd, data + at, sizeof cmd);
      // The signature is big-endian: a magic, its length, a count, then (type, offset) pairs; type 0 is the code
      // directory, whose flags are its fourth word.
      const unsigned char *sig = data + cmd.dataoff;
      if (cmd.dataoff > len || cmd.datasize > len - cmd.dataoff || cmd.datasize < 12) return 0;
#define BE(p) ((uint32_t)(p)[0] << 24 | (uint32_t)(p)[1] << 16 | (uint32_t)(p)[2] << 8 | (uint32_t)(p)[3])
      for (uint32_t j = 0; j < BE(sig + 8) && 12 + (size_t)j * 8 + 8 <= cmd.datasize; j++) {
        uint32_t type = BE(sig + 12 + j * 8), off = BE(sig + 16 + j * 8);
        if (type == 0 && (size_t)off + 16 <= cmd.datasize) return (BE(sig + off + 12) & 0x20000) != 0;
      }
#undef BE
      return 0;
    }
    if (cmd.cmdsize < sizeof(struct load_command)) return 0;
    at += cmd.cmdsize;
  }
  return 0;
}

// Signs PATH anew by nobody (ad hoc), with the hardened runtime and the entitlements it had. 0 when codesign did.
static int sign_ad_hoc(char *path) {
  char *const argv[] = {"codesign", "--force", "--sign", "-", "--identifier", "dev.apksim.shell",
                        "--preserve-metadata=entitlements,flags,runtime", path, NULL};
  char *const env[] = {NULL};
  posix_spawn_file_actions_t files;
  posix_spawn_file_actions_init(&files);
  posix_spawn_file_actions_addopen(&files, 0, "/dev/null", O_RDONLY, 0);
  posix_spawn_file_actions_addopen(&files, 1, "/dev/null", O_WRONLY, 0);
  posix_spawn_file_actions_addopen(&files, 2, "/dev/null", O_WRONLY, 0);
  // An ignored SIGCHLD, inherited, would lose the status. The JVM gets back what was there.
  struct sigaction dfl = {.sa_handler = SIG_DFL}, old;
  sigaction(SIGCHLD, &dfl, &old);
  pid_t pid;
  int status = -1, done = 0;
  if (posix_spawn(&pid, "/usr/bin/codesign", &files, NULL, argv, env) == 0) {
    // It takes tens of milliseconds. A launch must not hang on it.
    for (int i = 0; i < 2000 && !done; i++) {
      done = waitpid(pid, &status, WNOHANG) == pid;
      if (!done) usleep(5000);
    }
    if (!done) {
      kill(pid, SIGKILL);
      waitpid(pid, NULL, 0);
    }
  }
  sigaction(SIGCHLD, &old, NULL);
  posix_spawn_file_actions_destroy(&files);
  return done && WIFEXITED(status) && WEXITSTATUS(status) == 0 ? 0 : -1;
}

// The file the shells of DIR are to hold, into OUT: STUB itself for a local build. A release's STUB is signed by a
// certificate over a lone file, and macOS calls a bundle around such a file damaged: its Info.plist is not in the
// signature. It gets a copy signed by nobody instead, DIR/java-HASH, named by STUB's content, so that codesign runs
// once for each build of apksim-app, and every shell that holds anything else is made anew.
static int signed_stub(const char *dir, const char *stub, char *out, size_t size) {
  static unsigned char data[4 << 20];
  FILE *f = fopen(stub, "r");
  if (!f) return -1;
  size_t len = fread(data, 1, sizeof data, f);
  int bad = ferror(f) || !feof(f) || !len;
  fclose(f);
  if (bad) return errno = EIO, -1;
  if (linker_signed(data, len)) return snprintf(out, size, "%s", stub) < (int)size ? 0 : (errno = ENAMETOOLONG, -1);
  // A new signature would not make a downloaded file less downloaded: Gatekeeper takes no ad hoc one there.
  if (getxattr(stub, "com.apple.quarantine", NULL, 0, 0, 0) >= 0) {
    stub_error = "apksim-app is quarantined";
    return -1;
  }
  unsigned long long hash = 14695981039346656037ULL;  // FNV-1a
  for (size_t i = 0; i < len; i++) hash = (hash ^ data[i]) * 1099511628211ULL;
  if (snprintf(out, size, "%s/java-%016llx", dir, hash) >= (int)size) return errno = ENAMETOOLONG, -1;
  struct stat st;
  if (lstat(out, &st) == 0 && S_ISREG(st.st_mode) && st.st_size > 0) return 0;
  // Signed outside any bundle, or codesign would seal the bundle, and renamed into place only when whole.
  char tmp[PATH_MAX + 32];
  snprintf(tmp, sizeof tmp, "%s.%d", out, (int)getpid());
  unlink(tmp);
  if (copyfile(stub, tmp, NULL, COPYFILE_CLONE) != 0 || chmod(tmp, 0755) != 0) {
    int why = errno;
    unlink(tmp);
    return errno = why, -1;
  }
  if (sign_ad_hoc(tmp) != 0 || rename(tmp, out) != 0) {
    unlink(tmp);
    strlcat(tmp, ".cstemp", sizeof tmp);  // codesign's own, left when it is killed
    unlink(tmp);
    stub_error = "codesign could not sign apksim-app";
    return -1;
  }
  // Earlier builds' copies, and what a client that was killed while signing left (java-HASH.PID, .cstemp).
  DIR *d = opendir(dir);
  if (!d) return 0;
  const char *own = strrchr(out, '/') + 1;
  for (struct dirent *e; (e = readdir(d));) {
    if (strncmp(e->d_name, "java-", 5) || !strcmp(e->d_name, own)) continue;
    const char *dot = strchr(e->d_name, '.');
    // Not the unfinished one of a process that is still there.
    if (dot && (atoi(dot + 1) <= 0 || kill(atoi(dot + 1), 0) == 0 || errno != ESRCH)) continue;
    unlinkat(dirfd(d), e->d_name, 0);
  }
  closedir(d);
  return 0;
}

// Makes DIR/N's app run TARGET (a JDK's java) with STUB, writing only what differs. The app's path goes into APP.
static int fill_shell(const char *dir, int n, const char *stub, const char *target, char *app, size_t size) {
  char jli[PATH_MAX], path[PATH_MAX], tmp[PATH_MAX + 32], folder[PATH_MAX], name[NAME_MAX_BYTES + 1];
  struct stat st;
  // A shell of an earlier layout, DIR/N.app: nothing runs from it while its lock is this process's.
  snprintf(path, sizeof path, "%s/%d.app", dir, n);
  if (lstat(path, &st) == 0) removefile(path, NULL, REMOVEFILE_RECURSIVE);
  snprintf(folder, sizeof folder, "%s/%d", dir, n);
  if (lstat(folder, &st) != 0 && (mkdir(folder, 0755) != 0 || lstat(folder, &st) != 0)) return -1;
  if (!S_ISDIR(st.st_mode)) return errno = ENOTDIR, -1;
  find_app(folder, name, sizeof name);
  if (snprintf(app, size, "%s/%s", folder, name[0] ? name : GENERIC ".app") >= (int)size) return errno = ENAMETOOLONG, -1;
  const char *folders[] = {"", "/Contents", "/Contents/MacOS", "/Contents/Resources"};
  for (size_t i = 0; i < sizeof folders / sizeof *folders; i++) {
    snprintf(path, sizeof path, "%s%s", app, folders[i]);
    if (lstat(path, &st) != 0 && (mkdir(path, 0755) != 0 || lstat(path, &st) != 0)) return -1;
    if (!S_ISDIR(st.st_mode)) return errno = ENOTDIR, -1;
  }
  // Compared at every launch: apksim-app or the JDK may have changed.
  snprintf(path, sizeof path, "%s/Contents/MacOS/java", app);
  if (!same_file(stub, path)) {
    snprintf(tmp, sizeof tmp, "%s.%d", path, (int)getpid());
    unlink(tmp);
    if (copyfile(stub, tmp, NULL, COPYFILE_CLONE) != 0 || chmod(tmp, 0755) != 0 || rename(tmp, path) != 0) return -1;
  }
  snprintf(path, sizeof path, "%s/Contents/MacOS/jdkjava", app);
  if (link_to(path, target) != 0) return -1;
  // JDK_HOME/bin/java's libjli.
  snprintf(jli, sizeof jli, "%s", target);
  snprintf(tmp, sizeof tmp, "%s/lib/libjli.dylib", dirname(dirname(jli)));
  snprintf(path, sizeof path, "%s/Contents/MacOS/jli", app);
  if (access(tmp, R_OK) != 0 || link_to(path, tmp) != 0) return -1;
  // A bundle needs an Info.plist. One that is there stays until a name differs from it: LaunchServices reads a bundle
  // that changed anew, which every launch would wait for.
  snprintf(path, sizeof path, "%s/Contents/Info.plist", app);
  if (lstat(path, &st) == 0 && S_ISREG(st.st_mode)) return 0;
  static const char plist[] = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<plist version=\"1.0\"><dict>"
                              "<key>CFBundleExecutable</key><string>java</string>"
                              "<key>CFBundleIdentifier</key><string>dev.apksim.app</string>"
                              "<key>CFBundleName</key><string>apksim</string>"
                              "<key>CFBundlePackageType</key><string>APPL</string></dict></plist>\n";
  return write_data(path, plist, sizeof plist - 1);
}

// The next character of S, which is moved past it, or 0 for a byte that is not UTF-8's.
static unsigned next_char(const unsigned char **s) {
  const unsigned char *p = *s;
  unsigned c = *p++;
  int more = c < 0x80 ? 0 : (c & 0xe0) == 0xc0 ? 1 : (c & 0xf0) == 0xe0 ? 2 : (c & 0xf8) == 0xf0 ? 3 : -1;
  if (more > 0) c &= 0x3f >> more;
  for (int i = 0; i < more; i++) {
    if ((*p & 0xc0) != 0x80) return *s = p, 0;
    c = c << 6 | (*p++ & 0x3f);
  }
  *s = p;
  if (more < 0 || (more == 1 && c < 0x80) || (more == 2 && (c < 0x800 || (c >= 0xd800 && c <= 0xdfff))) ||
      (more == 3 && (c < 0x10000 || c > 0x10ffff))) {
    return 0;
  }
  return c;
}

// Appends what of IN may stand in a name, up to MAX bytes of OUT in all, never part of a character. For a file name
// (FILE) a leading dot or space goes, and '/' and ':' (which the Finder shows as '/') become '-'.
static void add_name(char *out, size_t max, const char *in, int file) {
  size_t len = strlen(out);
  for (const unsigned char *s = (const unsigned char *)in; *s;) {
    const unsigned char *from = s;
    unsigned c = next_char(&s);
    // Controls, the bidirectional overrides and what XML does not take.
    if (c < 0x20 || (c >= 0x7f && c <= 0x9f) || (c >= 0x200e && c <= 0x200f) || (c >= 0x2028 && c <= 0x202e) ||
        (c >= 0x2066 && c <= 0x2069) || c == 0xfffe || c == 0xffff) {
      continue;
    }
    if (file && !len && (c == '.' || c == ' ')) continue;
    size_t n = (size_t)(s - from);
    if (len + n > max) break;
    if (file && (c == '/' || c == ':')) out[len] = '-';
    else memcpy(out + len, from, n);
    len += n;
    out[len] = 0;
  }
}

static void add_xml(char *out, size_t size, const char *key, const char *value) {
  size_t len = strlen(out);
  len += (size_t)snprintf(out + len, size - len, "<key>%s</key><string>", key);
  for (const char *p = value; *p && len + 8 < size; p++) {
    const char *as = *p == '&' ? "&amp;" : *p == '<' ? "&lt;" : *p == '>' ? "&gt;" : NULL;
    if (as) len += (size_t)snprintf(out + len, size - len, "%s", as);
    else out[len++] = *p;
  }
  snprintf(out + len, size - len, "</string>\n");
}

static int only(const char *s, const char *also) {
  for (; *s; s++) {
    if (!((*s >= 'a' && *s <= 'z') || (*s >= 'A' && *s <= 'Z') || (*s >= '0' && *s <= '9') || strchr(also, *s))) return 0;
  }
  return 1;
}

// Names the shell N of DIR, held by process HOLDER, as DATA says: N, a token, the name, what follows it (an instance's
// own), the bundle ID, the instance's ID, each ending in a NUL, then the icon (.icns, or nothing yet). The sender is the
// app's process, so nothing of it is trusted: the folder and the plist are made here. Returns whether DATA held an icon.
static int name_shell(const char *dir, int n, const char *data, size_t len, pid_t holder) {
  const char *field[6], *p = data, *end = data + len;
  for (int i = 0; i < 6; i++) {
    const char *nul = memchr(p, 0, (size_t)(end - p));
    if (!nul) return 0;
    field[i] = p;
    p = nul + 1;
  }
  const char *token = field[1], *name = field[2], *suffix = field[3], *bundle = field[4], *instance = field[5];
  size_t icon = (size_t)(end - p);
  if (n < 0 || n >= SHELL_MAX || !holds_shell(dir, n, holder)) return icon > 0;
  char folder[PATH_MAX], have[NAME_MAX_BYTES + 1], app[PATH_MAX], to[PATH_MAX], path[PATH_MAX];
  snprintf(folder, sizeof folder, "%s/%d", dir, n);
  struct stat st;
  if (lstat(folder, &st) != 0 || !S_ISDIR(st.st_mode)) return icon > 0;
  find_app(folder, have, sizeof have);
  if (!have[0]) return icon > 0;

  // The folder's name: the suffix, which tells instances apart, is kept whole and the name is cut to make room.
  char file[NAME_MAX_BYTES + 1] = "", tail[128] = "";
  add_name(tail, sizeof tail - 1, suffix, 0);
  for (char *c = tail; *c; c++) {
    if (*c == '/' || *c == ':') *c = '-';
  }
  size_t room = NAME_MAX_BYTES - 4 - strlen(tail);
  add_name(file, room, name, 1);
  if (!file[0]) snprintf(file, sizeof file, GENERIC);
  strcat(file, tail);
  strcat(file, ".app");
  snprintf(app, sizeof app, "%s/%s", folder, have);
  int changed = 0;
  if (strcmp(have, file) != 0 && snprintf(to, sizeof to, "%s/%s", folder, file) < (int)sizeof to && rename(app, to) == 0) {
    snprintf(app, sizeof app, "%s", to);
    changed = 1;
  }

  snprintf(path, sizeof path, "%s/Contents/Resources/app.icns", app);
  if (icon > 0 && icon <= ICON_MAX) changed |= update_data(path, p, icon) == 1;
  else changed |= unlink(path) == 0;  // the last app's in this shell

  char shown[1024] = "", plist[8192] = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<plist version=\"1.0\"><dict>\n";
  add_name(shown, sizeof shown - 1 - strlen(tail), name, 0);
  if (!shown[0]) snprintf(shown, sizeof shown, GENERIC);
  strcat(shown, tail);
  add_xml(plist, sizeof plist, "CFBundleExecutable", "java");
  int ours = strncmp(bundle, "dev.apksim.app", 14) == 0 && strlen(bundle) < 256 && only(bundle, ".-");
  add_xml(plist, sizeof plist, "CFBundleIdentifier", ours ? bundle : "dev.apksim.app");
  // `instance delete` removes the shells that carry its id (scripts/instance.py).
  if (*instance && strlen(instance) < 128 && only(instance, "._-")) add_xml(plist, sizeof plist, "ApksimInstance", instance);
  add_xml(plist, sizeof plist, "CFBundleName", shown);
  add_xml(plist, sizeof plist, "CFBundleDisplayName", shown);
  add_xml(plist, sizeof plist, "CFBundlePackageType", "APPL");
  if (icon > 0 && icon <= ICON_MAX) add_xml(plist, sizeof plist, "CFBundleIconFile", "app.icns");
  add_xml(plist, sizeof plist, "NSMicrophoneUsageDescription", "The microphone is used by the Android app running in apksim.");
  add_xml(plist, sizeof plist, "NSCameraUsageDescription", "The camera is used by the Android app running in apksim.");
  strlcat(plist, "<key>NSHighResolutionCapable</key><true/>\n</dict></plist>\n", sizeof plist);
  snprintf(path, sizeof path, "%s/Contents/Info.plist", app);
  changed |= update_data(path, plist, strlen(plist)) == 1;
  // LaunchServices keeps what it read of a bundle until the bundle's date changes.
  if (changed) utime(app, NULL);
  // The JVM waits for this before it registers with AppKit.
  snprintf(path, sizeof path, "%s/named", folder);
  write_data(path, token, strlen(token));
  return icon > 0;
}

// Reads a message's bytes after its five first ('N' and the length) and names the shell: of DIR, held by HOLDER, the
// shell N, or with N < 0 the one the message names. Returns 1 when it held an icon, -1 when it could not be read.
static int read_name(int fd, const unsigned char x[5], const char *dir, int n, pid_t holder) {
  uint32_t len = ((uint32_t)x[1] << 24) | (x[2] << 16) | (x[3] << 8) | x[4];
  if (len > ICON_MAX + 4096) return -1;
  char *data = malloc((size_t)len + 1);
  if (!data || read_full(fd, data, len) != 0) return free(data), -1;
  data[len] = 0;
  int icon = dir ? name_shell(dir, n < 0 ? atoi(data) : n, data, len, holder) : 0;
  free(data);
  return icon;
}

// `namer DIR N PID`: names PID's shell as the messages on stdin say, until one brought the icon or PID is gone.
static int namer(char **argv) {
  const char *dir = argv[2];
  int n = atoi(argv[3]);
  pid_t pid = (pid_t)atoi(argv[4]);
  struct pollfd in = {0, POLLIN, 0};
  while (kill(pid, 0) == 0) {
    if (poll(&in, 1, 500) <= 0) continue;
    unsigned char x[5];
    if (read_full(0, x, 5) != 0 || x[0] != 'N' || read_name(0, x, dir, n, pid) != 0) break;
  }
  return 0;
}

// Starts `namer` for this process, outside the sandbox it is about to enter, and returns the descriptor to write to, or
// -1. It is not this process's child: the JVM has none it did not start itself.
static int spawn_namer(const char *self, const char *dir, int n) {
  int p[2];
  // Inside a sandbox (a restart, a standby of an app's) it could write nothing.
  char probe[PATH_MAX];
  snprintf(probe, sizeof probe, "%s/%d/named", dir, n);
  if (write_data(probe, "", 0) != 0 || pipe(p) != 0) return -1;
  char num[16], pid[16];
  snprintf(num, sizeof num, "%d", n);
  snprintf(pid, sizeof pid, "%d", (int)getpid());
  pid_t child = fork();
  if (child == 0) {
    if (fork() != 0) _exit(0);
    setsid();
    int null = open("/dev/null", O_RDWR);
    dup2(p[0], 0);
    dup2(null, 1);
    dup2(null, 2);
    for (int i = 3; i < 256; i++) close(i);
    execl(self, self, "namer", dir, num, pid, (char *)NULL);
    _exit(127);
  }
  if (child > 0) waitpid(child, NULL, 0);
  close(p[0]);
  int fd = child > 0 ? fcntl(p[1], F_DUPFD, 201) : -1;
  close(p[1]);
  return fd;
}

// Takes a shell of DIR (SHELL N if it is free, the one a restart was in) for TARGET: its number, the app in APP.
static int take_shell(const char *dir, int held, const char *java, char *app, size_t size, char *self, size_t self_size) {
  char target[PATH_MAX], stub[PATH_MAX + 16], spare[PATH_MAX], folder[PATH_MAX];
  if (!realpath(java, target)) return -1;
  struct stat top;
  if (lstat(dir, &top) != 0 && (mkdir(dir, 0755) != 0 && errno != EEXIST)) return -1;
  if (lstat(dir, &top) != 0) return -1;
  if (!S_ISDIR(top.st_mode)) return errno = ENOTDIR, -1;
  uint32_t len = (uint32_t)self_size;
  if (_NSGetExecutablePath(self, &len) != 0) return -1;
  snprintf(folder, sizeof folder, "%s", self);
  snprintf(stub, sizeof stub, "%s/apksim-app", dirname(folder));
  // What the shells are to hold: the stub, or for a release its copy signed by nobody.
  char source[sizeof stub], made[PATH_MAX];
  strlcpy(source, stub, sizeof source);
  if (signed_stub(dir, source, made, sizeof made) != 0) return -1;
  int n = -1, failed = 0;
  for (int i = held >= 0 ? -1 : 0; i < SHELL_MAX; i++) {
    int m = i < 0 ? held : i;
    int fd = lock_shell(dir, m);
    if (fd < 0) {
      if (errno != EAGAIN) failed = errno;
      continue;
    }
    if (fill_shell(dir, m, made, target, app, size) == 0) {
      n = m;
      break;
    }
    failed = errno;
    close(fd);
  }
  if (n < 0) return errno = failed, -1;  // 0: every shell is in use
  // Inside the sandbox these fail, and nothing is lost.
  for (int m = 0; m < SHELL_POOL; m++) {
    int fd = m == n ? -1 : lock_shell(dir, m);
    if (fd < 0) continue;
    fill_shell(dir, m, made, target, spare, sizeof spare);
    close(fd);
  }
  return n;
}

// `shell DIR JAVA CMD...`, or `reshell DIR/N JAVA CMD...` for an app's restart, which stays in shell N.
static int shell_exec(int argc, char **argv) {
  char dir[PATH_MAX], app[PATH_MAX], self[PATH_MAX], exe[PATH_MAX + 32], flag[PATH_MAX], namer_flag[64];
  const char *java = argv[3];
  snprintf(dir, sizeof dir, "%s", argv[2]);
  int held = -1;
  if (strcmp(argv[1], "reshell") == 0) {
    char *slash = strrchr(dir, '/');
    if (slash) *slash = 0, held = atoi(slash + 1);
    if (held < 0 || held >= SHELL_MAX) held = -1;
  }
  // An app's restart execs this from a JVM with the runtime's preloads in its environment (standby.c nativeExec): they
  // load here too and take themselves out of it (devicepaths.c take_preload_variable). Put them back for the next JVM.
  // Only then: the system's own programs (sandbox-exec, env) must not get them.
  const char *preloaded = getenv("APKSIM_PRELOADED");
  if (preloaded && !getenv("DYLD_INSERT_LIBRARIES") && strcmp(argv[4], java) == 0) {
    setenv("DYLD_INSERT_LIBRARIES", preloaded, 1);
  }
  int at = 4;
  while (at < argc && strcmp(argv[at], java) != 0) at++;
  // java's own main() expands @argfiles; JLI_Launch, which the shell's program calls, does not.
  int argfile = 0, standby = 0;
  for (int i = at + 1; i < argc; i++) {
    argfile |= argv[i][0] == '@';
    standby |= strncmp(argv[i], "-Dapksim.standby=", 17) == 0;  // the client that hands it a launch names it
  }
  char **args = calloc((size_t)argc + 3, sizeof *args);
  int shell = -1;
  if (argfile) {
    fprintf(stderr, "[apksim] macOS shows this app as java: only java itself reads an @argfile\n");
  } else if (args && at < argc && (shell = take_shell(dir, held, java, app, sizeof app, self, sizeof self)) >= 0) {
    snprintf(exe, sizeof exe, "%s/Contents/MacOS/java", app);
    snprintf(flag, sizeof flag, "-Dapksim.shell=%s/%d", dir, shell);
    int namer_fd = standby ? -1 : spawn_namer(self, dir, shell);
    snprintf(namer_flag, sizeof namer_flag, "-Dapksim.namer=%d", namer_fd);
    int n = 0;
    for (int i = 4; i < argc; i++) {
      // A restart's copy of the last JVM's: that pipe closed with the exec.
      if (i > at && strncmp(argv[i], "-Dapksim.namer=", 15) == 0) continue;
      args[n++] = i == at ? exe : argv[i];
      if (i == at) {
        args[n++] = flag;
        if (namer_fd >= 0) args[n++] = namer_flag;
      }
    }
    execvp(args[0], args);
  }
  if (!argfile) {
    fprintf(stderr, "[apksim] macOS shows this app as java: no app shell under %s (%s)\n", dir,
            stub_error ? stub_error : shell < 0 && errno == 0 ? "every one is in use" : strerror(errno));
  }
  execvp(argv[4], argv + 4);
  fprintf(stderr, "apksim: cannot run %s: %s\n", argv[4], strerror(errno));
  return 127;
}
#endif

// Waits until the other end of fd has closed, at most ms.
static void await_end(int fd, int ms) {
  struct pollfd pf = {fd, POLLIN, 0};
  long long until = now_ms() + ms;
  char b;
  while (now_ms() < until) {
    if (poll(&pf, 1, 200) <= 0) continue;
    ssize_t r = read(fd, &b, 1);
    if (r == 0 || (r < 0 && errno != EINTR)) break;
  }
}

// ART: starts the next standby, ms from now, so that its boot does not compete with this launch. An instance in the
// sandbox may start nothing. Only what finds the engine and its folders is passed on: what else this launch's
// environment has must not reach the next one.
static void refill(const char *launcher, const char *flags, int ms) {
  pid_t pid = fork();
  if (pid > 0) while (waitpid(pid, NULL, 0) < 0 && errno == EINTR) {}
  if (pid != 0) return;
  if (fork() != 0) _exit(0);  // not this process's child: it would stay a zombie as long as the app runs
  setsid();
  signal(SIGHUP, SIG_IGN);
  int null = open("/dev/null", O_RDWR);
  for (int i = 0; i < 3; i++) dup2(null, i);
  for (int i = 3; i < 256; i++) close(i);
  static const char *const keep[] = {"HOME", "PATH", "TMPDIR", "USER", "LOGNAME", "LANG", "LC_ALL", "LC_CTYPE", "SHELL",
      "JAVA_HOME", "ANDROID_HOME", "ANDROID_SDK_ROOT", "APKSIM_HOME", "APKSIM_JDK", "APKSIM_SKINS_DIR", "APKSIM_SKINS",
      "APKSIM_NO_PIN", "MallocSpaceEfficient", "DISPLAY", "XAUTHORITY", "APKSIM_ART_WINDOW_STANDBY", NULL};
  char *env[32];
  int n = 0;
  for (int i = 0; keep[i]; i++) {
    const char *value = getenv(keep[i]);
    size_t len = strlen(keep[i]) + (value ? strlen(value) : 0) + 2;
    if (value && (env[n] = malloc(len))) snprintf(env[n++], len, "%s=%s", keep[i], value);
  }
  env[n++] = "APKSIM_STANDBY=1";
  env[n] = NULL;
  usleep((useconds_t) ms * 1000);
  char *args[] = {(char *) launcher, "--spawn-standby", (char *) flags, "1", NULL};
  execve(launcher, args, env);
  _exit(127);
}

// ART: whether the standby at the other end is ready, waiting at most ms for it to finish booting.
static int greeted(int fd, long long ms) {
  struct pollfd pf = {fd, POLLIN, 0};
  long long until = now_ms() + ms;
  char b;
  for (;;) {
    long long left = until - now_ms();
    int r = poll(&pf, 1, left > 0 ? (int) left : 0);
    if (r < 0 && errno == EINTR) continue;
    return r > 0 && read(fd, &b, 1) == 1 && b == 'G';
  }
}

// Hands the launch to the standby at the other end of fd. Returns -1 if it did not take it (it declined, or another
// launch got it first: a standby accepts one connection and closes its socket, so a second launch that connected in
// the meantime is never answered), and the instance's exit code once it has; an app's restart execs the launcher.
// ART: the APK's descriptor, and a test APK's, go along behind the stdio, and the names of the standby taken are removed (taken).
static int handoff(int fd, long long t0, const char *launcher, int argc, char **argv, int sep, const int *apks, int napk,
                   const char *taken, int *code) {
  // Message: T0, the working directory, then the launch's arguments, NUL-separated.
  char cwd[4096];
  if (!getcwd(cwd, sizeof cwd)) cwd[0] = 0;
  size_t len = 0;
  char t0s[32];
  snprintf(t0s, sizeof t0s, "%lld", t0);
  len += strlen(t0s) + 1 + strlen(cwd) + 1;
  for (int i = 6; i < sep; i++) len += strlen(argv[i]) + 1;
  char *body = malloc(len);
  char *p = body;
  p = stpcpy(p, t0s) + 1;
  p = stpcpy(p, cwd) + 1;
  for (int i = 6; i < sep; i++) p = stpcpy(p, argv[i]) + 1;
  uint32_t n = (uint32_t) len;
  int fds[3 + HAND_MAX] = {0, 1, 2};
  int handed = napk == 0 ? handed_fds(fds + 3) : napk;
  for (int i = 0; i < napk; i++) fds[3 + i] = apks[i];
  size_t fdlen = (size_t) (3 + handed) * sizeof(int);
  char control[CMSG_SPACE(sizeof fds)];
  memset(control, 0, sizeof control);
  struct iovec iov = {&n, sizeof n};
  struct msghdr msg;
  memset(&msg, 0, sizeof msg);
  msg.msg_iov = &iov;
  msg.msg_iovlen = 1;
  msg.msg_control = control;
  msg.msg_controllen = CMSG_SPACE(fdlen);
  struct cmsghdr *cm = CMSG_FIRSTHDR(&msg);
  cm->cmsg_level = SOL_SOCKET;
  cm->cmsg_type = SCM_RIGHTS;
  cm->cmsg_len = CMSG_LEN(fdlen);
  memcpy(CMSG_DATA(cm), fds, fdlen);
  signal(SIGPIPE, SIG_IGN);
  char ack = 0;
  if (sendmsg(fd, &msg, 0) == (ssize_t) sizeof n && write(fd, body, len) == (ssize_t) len && read_full(fd, &ack, 1) == 0 &&
      ack == 'A') {
    // The launch is the standby's now. Wait for its exit code; Ctrl-C or a kill ends this process, and the
    // instance, seeing the connection close, quits too.
    for (int i = 0; i < handed; i++) close(fds[3 + i]);  // the instance's own now: they close when it closes them
    if (taken) {
      char pidfile[1100];
      snprintf(pidfile, sizeof pidfile, "%s.pid", taken);
      unlink(taken);
      unlink(pidfile);
      refill(launcher, argv[4], 2000);
    }
    unsigned char x[5];
    int next[HAND_MAX], nnext = 0;
    for (;;) {
      if (read_answer(fd, x, next, &nnext) != 0) return *code = 134, 1;  // the instance died without an exit code (crashed)
      if (x[0] != 'N') break;
      // The standby's name for its app shell, now that it knows its APK: this process is outside its sandbox.
      int bad = -1;
#ifdef __APPLE__
      pid_t peer = 0;
      socklen_t size = sizeof peer;
      if (getsockopt(fd, SOL_LOCAL, LOCAL_PEERPID, &peer, &size) != 0) peer = 0;
      bad = read_name(fd, x, getenv("APKSIM_SHELLS"), -1, peer);
#endif
      if (bad < 0) return *code = 134, 1;
    }
    if (x[0] == 'X' && taken) await_end(fd, 5000);  // its port and scratch folder are free when the shell goes on
    if (x[0] == 'X') return *code = (x[1] << 24) | (x[2] << 16) | (x[3] << 8) | x[4], 1;
    if (x[0] == 'R') {
      // The app restarted its process (Restarts.java, issue 658): the same launch again, from this process, which
      // the shell and the terminal still know as the launch. What the new instance keeps of the old one (its data
      // slot, control port, window position) travels in APKSIM_RESTART, which the launcher passes on.
      uint32_t plen = ((uint32_t) x[1] << 24) | (x[2] << 16) | (x[3] << 8) | x[4];
      char payload[4097 + 5 + HAND_MAX * 12];
      if (plen > 4096 || read_full(fd, payload, plen) != 0) return *code = 134, 1;
      payload[plen] = 0;
      for (int i = 0; i < nnext; i++) {
        size_t at = strlen(payload);
        snprintf(payload + at, sizeof payload - at, "%s%d", i == 0 ? ";fds=" : ":", next[i]);
      }
      // Until the old instance has gone (its end closes the connection): it holds the data slot and the port. At
      // most 10 s; the new instance then waits for the slot itself.
      await_end(fd, 10000);
      close(fd);
      setenv("APKSIM_RESTART", payload, 1);
      char now[32];
      snprintf(now, sizeof now, "%lld", now_ms());
      setenv("APKSIM_T0", now, 1);
      char **again = calloc((size_t) argc + 2, sizeof(char *));
      int n = 0;
      again[n++] = (char *) launcher;
      for (int i = sep + 1; i < argc; i++) again[n++] = argv[i];
      again[n] = NULL;
      execv(launcher, again);
      perror("apksim-client: exec launcher");
      return *code = 127, 1;
    }
    return *code = 134, 1;
  }
  free(body);
  close(fd);
  return 0;
}

// The same arguments through the launcher, for a cold launch.
static int cold(const char *launcher, long long t0, int argc, char **argv, int sep) {
  setenv("APKSIM_STANDBY", "cold", 1);
  char t0buf[32];
  snprintf(t0buf, sizeof t0buf, "%lld", t0);
  setenv("APKSIM_T0", t0buf, 1);
  char **args = calloc((size_t) argc + 2, sizeof(char *));
  int k = 0;
  args[k++] = (char *) launcher;
  for (int i = sep + 1; i < argc; i++) args[k++] = argv[i];
  args[k] = NULL;
  execv(launcher, args);
  perror("apksim-client: exec launcher");
  return 127;
}

static unsigned le(const unsigned char *p, int n) {
  unsigned v = 0;
  while (n-- > 0) v = v << 8 | p[n];
  return v;
}

// What an APK's native code asks of the JVM: 0 it has none, 1 the options for it, 2 the optimizing compiler (Flutter, or
// a JavaScript bundle), or that its list of files cannot be read here. The launcher does the same for a cold launch.
static int native_code(int fd, off_t size) {
  unsigned char tail[22 + 65535], *dir = NULL;
  size_t n = size < (off_t) sizeof tail ? (size_t) size : sizeof tail;
  if (n < 22 || pread(fd, tail, n, size - (off_t) n) != (ssize_t) n) return 2;
  long end = (long) n - 22;
  while (end >= 0 && memcmp(tail + end, "PK\5\6", 4) != 0) end--;
  if (end < 0) return 2;
  size_t length = le(tail + end + 12, 4);
  off_t at = le(tail + end + 16, 4);
  static const char LIB[] = "lib/arm64-v8a/", FLUTTER[] = "lib/arm64-v8a/libflutter.so", BUNDLE[] = "assets/index.android.bundle";
  if (at + (off_t) length > size || !(dir = malloc(length + 1)) || pread(fd, dir, length, at) != (ssize_t) length) {
    free(dir);
    return 2;
  }
  int native = 0, heavy = 0;
  for (size_t p = 0; p + 46 <= length && memcmp(dir + p, "PK\1\2", 4) == 0;) {
    size_t name = le(dir + p + 28, 2);
    const char *s = (const char *) dir + p + 46;
    if (p + 46 + name > length) break;
    if (name > sizeof LIB + 2 && memcmp(s, LIB, sizeof LIB - 1) == 0 && memcmp(s + name - 3, ".so", 3) == 0) native = 1;
    if ((name == sizeof FLUTTER - 1 && memcmp(s, FLUTTER, name) == 0) || (name == sizeof BUNDLE - 1 && memcmp(s, BUNDLE, name) == 0)) heavy = 1;
    p += 46 + name + le(dir + p + 30, 2) + le(dir + p + 32, 2);
  }
  free(dir);
  return !native ? 0 : heavy ? 2 : 1;
}

static int launch_art(int argc, char **argv) {
  const char *launcher = argv[2], *root = argv[3], *flags = argv[4], *why = "no standby is waiting";
  int sep = argc;
  for (int i = 6; i < argc; i++) {
    if (strcmp(argv[i], "--") == 0) {
      sep = i;
      break;
    }
  }
  const char *t0env = getenv("APKSIM_T0");
  long long t0 = t0env && *t0env ? atoll(t0env) : now_ms();
  char path[1024], pidfile[1100], name[32];
  struct stat st;
  // The app's APK is the last argument. The launcher names a test APK in one of the options in front.
  const char *names[2] = {sep > 6 ? argv[sep - 1] : "", NULL}, test[] = "-Dapksim.art.test=";
  int apks[2], napk = 1;
  for (int i = 6; i < sep && strncmp(argv[i], "-D", 2) == 0; i++)
    if (strncmp(argv[i], test, sizeof test - 1) == 0) names[1] = argv[i] + sizeof test - 1, napk = 2;
  for (int i = 0; i < napk; i++) {
    apks[i] = open(names[i], O_RDONLY | O_CLOEXEC);
    if (apks[i] < 0 || fstat(apks[i], &st) != 0 || !S_ISREG(st.st_mode)) return cold(launcher, t0, argc, argv, sep);  // which says what is wrong
  }
  // j: the JVM options for native libraries. q: only if the APK has any.
  char *mark = snprintf(name, sizeof name, "%s", flags) < (int) sizeof name ? strpbrk(name, "jq") : NULL;
  if (mark) {
    int native = fstat(apks[0], &st) == 0 ? native_code(apks[0], st.st_size) : 2;
    if (native == 2) return cold(launcher, t0, argc, argv, sep);
    if (*mark == 'q' && native) *mark = 'j';
    else if (*mark == 'q') memmove(mark, mark + 1, strlen(mark));
    flags = argv[4] = name;  // also what the next standby is started as
  }
  sock_path(path, sizeof path, root, flags, 0);
  snprintf(pidfile, sizeof pidfile, "%s.pid", path);
  int fd = try_connect(path);
  if (fd >= 0) {
    // One just started saves nothing, and one that takes far longer than a cold launch is on a busy machine.
    long long age = age_ms(pidfile);
    long long ms = age < 700 ? 100 : age < 4000 ? 4000 - age : 500;
    int code;
    if (!greeted(fd, ms)) close(fd), why = "the standby is still booting, or another launch took it";
    else if (handoff(fd, t0, launcher, argc, argv, sep, apks, napk, path, &code)) return code;
    else why = "the standby declined the launch";
  } else if (age_ms(pidfile) > 10000) {
    // Its names outlived it: they are not its own to remove. Another process may have its PID by now.
    unlink(path);
    unlink(pidfile);
  }
  for (int i = 0; i < napk; i++) close(apks[i]);
  if (getenv("APKSIM_COLD_WHY_LOG")) fprintf(stderr, "[apksim] cold launch: %s (standby name \"%s\")\n", why, flags);
  refill(launcher, flags, 3000);
  return cold(launcher, t0, argc, argv, sep);
}

// Binds SOCK and becomes CMD, which finds it listening on descriptor 3. The launcher has claimed SOCK.pid for this PID.
static int listen_for(int argc, char **argv) {
  const char *path = argv[2];
  char tmp[1100];
  snprintf(tmp, sizeof tmp, "%s.pid", path);
  FILE *f = fopen(tmp, "r");
  long pid = 0;
  if (!f || fscanf(f, "%ld", &pid) != 1 || pid != (long) getpid()) {
    fprintf(stderr, "[apksim] standby: another standby took this slot, quitting\n");
    return 0;
  }
  fclose(f);
  // Under a temporary name and then renamed, so that a client never finds the name before it accepts.
  snprintf(tmp, sizeof tmp, "%s.%d", path, (int) getpid());
  struct sockaddr_un addr;
  memset(&addr, 0, sizeof addr);
  addr.sun_family = AF_UNIX;
  int fd = -1;
  if (strlen(tmp) >= sizeof addr.sun_path) errno = ENAMETOOLONG;
  else {
    strcpy(addr.sun_path, tmp);
    unlink(tmp);
    fd = socket(AF_UNIX, SOCK_STREAM, 0);
    if (fd >= 0 && bind(fd, (struct sockaddr *) &addr, sizeof addr) == 0 && chmod(tmp, 0600) == 0 && listen(fd, 4) == 0 &&
        rename(tmp, path) == 0 && (fd == 3 || dup2(fd, 3) == 3)) {
      if (fd != 3) close(fd);
      execvp(argv[3], argv + 3);
      unlink(path);
    }
  }
  perror("[apksim] standby");
  unlink(tmp);
  snprintf(tmp, sizeof tmp, "%s.pid", path);
  unlink(tmp);
  return 1;
}

static int launch(int argc, char **argv) {
  // argv: launch LAUNCHER ROOT FLAGS -- ARG...
  const char *launcher = argv[2], *root = argv[3], *flags = argv[4];
  // The message arguments run up to a second "--"; after it come the launcher's own arguments, for a cold launch.
  int sep = argc;
  for (int i = 6; i < argc; i++) {
    if (strcmp(argv[i], "--") == 0) {
      sep = i;
      break;
    }
  }
  const char *t0env = getenv("APKSIM_T0");
  long long t0 = t0env && *t0env ? atoll(t0env) : now_ms();
  char path[POOL_MAX][1024], pidfile[POOL_MAX][1100];
  for (int s = 0; s < POOL_MAX; s++) {
    sock_path(path[s], sizeof path[s], root, flags, s);
    snprintf(pidfile[s], sizeof pidfile[s], "%s.pid", path[s]);
  }
  // Any ready standby, slot 0 first (the only one unless APKSIM_STANDBYS asked for more).
  int fd = -1, declined = 0;
  for (int s = 0; s < POOL_MAX; s++) {
    if ((fd = try_connect(path[s])) < 0) continue;
    int code;
    if (handoff(fd, t0, launcher, argc, argv, sep, NULL, 0, NULL, &code)) return code;
    fd = -1, declined = 1;
  }
  // None ready, but one booting (~2.2 s to ready, a cold launch ~1.3 s): wait for the oldest that is past the first
  // second of it, and give up on one that is slow (a busy machine) after 6 s in all.
  int booting = -1;
  long long oldest = -1;
  for (int s = 0; s < POOL_MAX; s++) {
    if (!pid_alive(pidfile[s])) continue;
    long long age = age_ms(pidfile[s]);
    if (age > oldest) oldest = age, booting = s;
  }
  if (booting >= 0 && oldest >= 1000) {
    long long deadline = now_ms() + (6000 - oldest);
    while (fd < 0 && pid_alive(pidfile[booting]) && now_ms() < deadline) {
      usleep(2000);
      fd = try_connect(path[booting]);
    }
    if (fd >= 0) {
      int code;
      if (handoff(fd, t0, launcher, argc, argv, sep, NULL, 0, NULL, &code)) return code;
      declined = 1;
    }
  }
  // No standby (or it declined): a cold launch, the same arguments through the launcher, which says why when asked
  // (issue 577: a beamed launch's log).
  if (getenv("APKSIM_BEAM_SANDBOX") || getenv("APKSIM_COLD_WHY_LOG")) {
    char why[1300];
    if (declined) snprintf(why, sizeof why, "the standby %s declined the launch, or another launch took it", flags);
    else if (booting >= 0) {
      if (oldest < 1000) snprintf(why, sizeof why, "the standby %s was still booting (%lld ms old: the hand-off waits only for one past 1 s)", flags, oldest);
      else snprintf(why, sizeof why, "the standby %s was still booting after 6 s", flags);
    } else snprintf(why, sizeof why, "no standby named %s (%s)", flags, path[0]);
    setenv("APKSIM_COLD_WHY", why, 1);
  }
  return cold(launcher, t0, argc, argv, sep);
}

// The value of a line `NAME: value` in a crash record's head, or "" (CrashRecord.java). An app may have written the file.
static void field(const char *head, const char *name, char *out, size_t n) {
  size_t len = strlen(name);
  out[0] = 0;
  for (const char *p = head; p && *p && *p != '\n'; p = strchr(p, '\n') ? strchr(p, '\n') + 1 : NULL) {
    if (strncmp(p, name, len) != 0 || strncmp(p + len, ": ", 2) != 0) continue;
    snprintf(out, n, "%.*s", (int) strcspn(p + len + 2, "\n"), p + len + 2);
    return;
  }
}

// The crash record that a launch begun at since (ms) and ended with code left, if there is something to ask about it.
static const char *asked_about(const char *state, long long since, int code, char *other, size_t n) {
  static const char *const names[] = {"default.txt", "art.txt", "native.txt"};
  const char *found = NULL;
  since -= 20;  // Linux stamps files with a clock that ticks only every few milliseconds
  for (int i = 0; i < 3; i++) {
    char path[4096], head[1024], value[32], engine[32];
    struct stat st;
    snprintf(path, sizeof path, "%s/cache/crashes/%s", state, names[i]);
    int fd = open(path, O_RDONLY | O_NOFOLLOW | O_NONBLOCK | O_CLOEXEC);
    if (fd < 0) continue;
    ssize_t r = fstat(fd, &st) == 0 && S_ISREG(st.st_mode) && written_ms(&st) >= since ? read(fd, head, sizeof head - 1) : 0;
    close(fd);
    if (r <= 0) continue;
    head[r] = 0;
    field(head, "exit", value, sizeof value);
    if (atoi(value) != code) continue;
    since = written_ms(&st);  // the newest: the engine before this one may have crashed a moment ago
    found = NULL;
    field(head, "other", engine, sizeof engine);
    // droidsim is another download with another license: it is only named.
    if (strcmp(engine, "art") != 0 && strcmp(engine, "default") != 0) strcpy(engine, "none");
    field(head, "likely", value, sizeof value);
    if (strcmp(value, "apksim") == 0 || strcmp(engine, "none") != 0) found = names[i], snprintf(other, n, "%s", engine);
  }
  return found;
}

static volatile pid_t offered;
static void pass_on(int sig, siginfo_t *info, void *context) {
  (void) context;
  // The terminal's own (Ctrl-C) reach the launch by themselves, and name no sender.
  if (offered > 0 && ((sig != SIGINT && sig != SIGQUIT) || info->si_pid > 0)) kill(offered, sig);
}

static int offer(int argc, char **argv) {
  const char *launcher = argv[2], *state = argv[3];
  int n = atoi(argv[4]), cmd = 5 + n;
  if (n < 0 || cmd >= argc) return 2;
  long long since = now_ms();
  setenv("APKSIM_OFFERED", "1", 1);  // the launchers under this one leave the asking to it
  static const int passed[] = {SIGINT, SIGQUIT, SIGTERM, SIGHUP, SIGUSR1, SIGUSR2};
  enum { PASSED = sizeof passed / sizeof *passed };
  sigset_t all, before;
  sigfillset(&all);
  sigprocmask(SIG_BLOCK, &all, &before);  // none may come between the fork and `offered`
  int life[2];
  if (pipe(life) != 0) life[0] = life[1] = -1;
  pid_t pid = fork();
  if (pid <= 0) {  // the launch, or no room for another process: the launch without the questions
    if (life[0] >= 0) close(life[0]), close(life[1]);
    sigprocmask(SIG_SETMASK, &before, NULL);
    execvp(argv[cmd], argv + cmd);
    perror("apksim-client: exec");
    if (pid < 0) return 127;
    _exit(127);
  }
  offered = pid;
  // Killed with SIGKILL this process can pass nothing on: a second one waits for its end, and ends the launch then.
  pid_t guard = life[0] >= 0 ? fork() : -1;
  if (guard == 0) {
    char b;
    close(life[1]);
    setsid();
    for (int i = 0; i < 256; i++) if (i != life[0]) close(i);  // nobody waits for an end of a terminal or pipe of ours
    if (read_full(life[0], &b, 1) != 0) kill(pid, SIGTERM);
    _exit(0);
  }
  if (life[0] >= 0) close(life[0]), fcntl(life[1], F_SETFD, FD_CLOEXEC);
  struct sigaction sa;
  memset(&sa, 0, sizeof sa);
  sa.sa_sigaction = pass_on;
  sa.sa_flags = SA_RESTART | SA_SIGINFO;
  struct sigaction old[PASSED];
  for (int i = 0; i < PASSED; i++) {
    sigaction(passed[i], NULL, &old[i]);
    if (old[i].sa_handler != SIG_IGN) sigaction(passed[i], &sa, NULL);  // nohup's stays
  }
  sigprocmask(SIG_SETMASK, &before, NULL);
  int status = 0;
  while (waitpid(pid, &status, 0) < 0 && errno == EINTR) {}
  offered = 0;
  if (guard > 0) {
    signal(SIGPIPE, SIG_IGN);
    if (write(life[1], "q", 1) != 1) kill(guard, SIGKILL);
    close(life[1]);
    while (waitpid(guard, NULL, 0) < 0 && errno == EINTR) {}
    signal(SIGPIPE, SIG_DFL);
  }
  for (int i = 0; i < PASSED; i++) sigaction(passed[i], &old[i], NULL);
  int code = WIFEXITED(status) ? WEXITSTATUS(status) : 128 + WTERMSIG(status);
  char other[32];
  // In the background nobody can answer: reading would stop this process.
  const char *record = code != 0 && tcgetpgrp(0) == getpgrp() ? asked_about(state, since, code, other, sizeof other) : NULL;
  if (record) {
    tcflush(0, TCIFLUSH);  // keys meant for the app are no answers
    char codes[16];
    snprintf(codes, sizeof codes, "%d", code);
    unsetenv("APKSIM_OFFERED");
    char **args = calloc((size_t) n + 6, sizeof(char *));
    int k = 0;
    args[k++] = (char *) launcher;
    args[k++] = "--after-crash";
    args[k++] = codes;
    args[k++] = (char *) record;
    args[k++] = other;
    for (int i = 0; i < n; i++) args[k++] = argv[5 + i];
    execv(launcher, args);
    return code;
  }
  if (WIFSIGNALED(status)) {
    signal(WTERMSIG(status), SIG_DFL);
    raise(WTERMSIG(status));
  }
  return code;
}

int main(int argc, char **argv) {
#ifdef __APPLE__
  if (argc >= 5 && (strcmp(argv[1], "shell") == 0 || strcmp(argv[1], "reshell") == 0)) return shell_exec(argc, argv);
  if (argc == 5 && strcmp(argv[1], "namer") == 0) return namer(argv);
#endif
  if (argc >= 4 && strcmp(argv[1], "sock") == 0) {
    char path[1024];
    int n = argc >= 5 ? atoi(argv[4]) : 0;
    if (n > POOL_MAX) n = POOL_MAX;
    for (int s = 0; s < (n > 0 ? n : 1); s++) {
      sock_path(path, sizeof path, argv[2], argv[3], s);
      puts(path);
    }
    return 0;
  }
  if (argc >= 4 && strcmp(argv[1], "detach") == 0) {
    pid_t pid = fork();
    if (pid < 0) return 1;
    if (pid > 0) return 0;
    setsid();
    int in = open("/dev/null", O_RDONLY);
    int out = open(argv[2], O_WRONLY | O_CREAT | O_TRUNC, 0644);
    if (in >= 0) dup2(in, 0);
    if (out >= 0) {
      dup2(out, 1);
      dup2(out, 2);
    }
    for (int i = 3; i < 256; i++) close(i);
    signal(SIGHUP, SIG_IGN);
    execv(argv[3], argv + 3);
    _exit(127);
  }
  if (argc >= 6 && strcmp(argv[1], "launch") == 0 && strcmp(argv[5], "--") == 0) return launch(argc, argv);
  if (argc >= 7 && strcmp(argv[1], "launch-art") == 0 && strcmp(argv[5], "--") == 0) return launch_art(argc, argv);
  if (argc >= 6 && strcmp(argv[1], "offer") == 0) return offer(argc, argv);
  if (argc >= 4 && strcmp(argv[1], "listen") == 0) return listen_for(argc, argv);
  fprintf(stderr, "usage: apksim-client launch|launch-art LAUNCHER ROOT FLAGS -- ARG... [-- ORIG...] | listen SOCK CMD... | offer LAUNCHER STATE N ORIG... CMD... | sock ROOT FLAGS [N] | detach LOG CMD... | shell DIR JAVA CMD... | reshell DIR/N JAVA CMD...\n");
  return 2;
}
