// apksim-open: hands a web or mail link to the Mac, or shows the instance's screenshots folder in the Finder, from
// inside the app's sandbox (docs/internals/browser.md "Handing things to the Mac").
//
//   apksim-open url URL               URL: http://, https:// or mailto:
//   apksim-open reveal STATE          shows STATE/screenshots; STATE: this instance's own state folder
//   apksim-open check url|reveal X    everything but the opening
//   apksim-open check app PATH        whether an app at PATH would be given a link
//   apksim-open check env -           the names in the environment it ended up with
//
// The launcher's profile refuses the app LaunchServices and Apple events, with which macOS would run a program or open a
// file for it outside the sandbox, and lets this one program start outside it. The app shares the JVM that starts it, so
// nothing the caller says is trusted: no file, no path of the caller's choosing, no program, no environment. Exit 0:
// done. 1: refused, with a line on stderr (which never has the address: it may hold a sign-in's secret). 2: usage.
#import <AppKit/AppKit.h>
#include <crt_externs.h>
#include <mach-o/dyld.h>
#include <pwd.h>
#include <sys/stat.h>
#include <unistd.h>

// libsystem_sandbox: whether a process's sandbox refuses an operation (0: allowed). NULL operation: whether it has one.
extern int sandbox_check(pid_t pid, const char *operation, int type, ...);
extern const int SANDBOX_CHECK_NO_REPORT;
enum { FILTER_NONE = 0, FILTER_PATH = 1, FILTER_GLOBAL_NAME = 2 };

static pid_t caller;

static void refuse(const char *why) {
  fprintf(stderr, "apksim-open: refused: %s\n", why);
  exit(1);
}

static BOOL boxed(pid_t pid) {
  return sandbox_check(pid, NULL, FILTER_NONE | SANDBOX_CHECK_NO_REPORT) != 0;
}

// Starts this program again with an environment of its own, unless it has exactly that one already: the caller's could
// say where the frameworks find their preferences. Told by the environment itself, never by a mark the caller could set.
// (The hardened runtime already ignores libraries named in it.)
static void cleanEnvironment(char **argv) {
  char self[PATH_MAX], home[PATH_MAX], tmp[PATH_MAX] = "/tmp", homeVar[PATH_MAX + 8], tmpVar[PATH_MAX + 8];
  uint32_t size = sizeof self;
  struct passwd *pw = getpwuid(getuid());
  if (_NSGetExecutablePath(self, &size) != 0 || !pw || !pw->pw_dir || strlcpy(home, pw->pw_dir, sizeof home) >= sizeof home) refuse("no home folder");
  confstr(_CS_DARWIN_USER_TEMP_DIR, tmp, sizeof tmp);
  snprintf(homeVar, sizeof homeVar, "HOME=%s", home);
  snprintf(tmpVar, sizeof tmpVar, "TMPDIR=%s", tmp);
  char *env[] = { homeVar, tmpVar, "PATH=/usr/bin:/bin", "LANG=en_US.UTF-8", NULL };
  int same = 0;
  for (char **var = *_NSGetEnviron(); *var; var++) {
    // CoreFoundation may add this one itself (the user's text encoding).
    if (strncmp(*var, "__CF_USER_TEXT_ENCODING=", 24) == 0) continue;
    if (!env[same] || strcmp(*var, env[same]) != 0) { same = -1; break; }
    same++;
  }
  if (same >= 0 && !env[same]) return;
  execve(self, argv, env);
  refuse("cannot start again");
}

// A web link with a host, or a mail link with nothing to attach.
static NSURL *allowedLink(NSString *text) {
  if (text.length == 0 || text.length > 32768) refuse("no address, or too long a one");
  NSMutableCharacterSet *bad = [NSMutableCharacterSet controlCharacterSet];
  [bad formUnionWithCharacterSet:NSCharacterSet.whitespaceAndNewlineCharacterSet];
  if ([text rangeOfCharacterFromSet:bad].location != NSNotFound) refuse("a space or a control character");
  NSString *lower = text.lowercaseString;
  BOOL web = [lower hasPrefix:@"http://"] || [lower hasPrefix:@"https://"];
  if (!web && ![lower hasPrefix:@"mailto:"]) refuse("only http, https and mailto links");
  NSURL *url = [NSURL URLWithString:text];
  if (!url) refuse("not an address");
  NSString *scheme = url.scheme.lowercaseString;
  if (web) {
    if (!([scheme isEqualToString:@"http"] || [scheme isEqualToString:@"https"]) || url.host.length == 0) refuse("a web link without a host");
    return url;
  }
  // Some mail apps attach the file such a field names.
  NSRange q = [text rangeOfString:@"?"];
  if (q.location != NSNotFound) {
    for (NSString *field in [[text substringFromIndex:q.location + 1] componentsSeparatedByCharactersInSet:[NSCharacterSet characterSetWithCharactersInString:@"&;"]]) {
      NSString *name = [field componentsSeparatedByString:@"="].firstObject.stringByRemovingPercentEncoding.lowercaseString;
      if (!name || [name hasPrefix:@"attach"]) refuse("a mail link that attaches a file");
    }
  }
  return url;
}

// Refuses an app the caller could have written: LaunchServices may prefer a copy the app under test left behind.
// Root's and closed to this user (the system's apps), it is none the caller could have, whatever its sandbox says:
// without System Integrity Protection the profile alone refuses no write to /System.
static void trustedApp(NSString *path) {
  char real[PATH_MAX];
  struct stat st;
  if (!realpath(path.fileSystemRepresentation, real) || stat(real, &st) != 0) refuse("no such app");
  if (st.st_uid == 0 && access(real, W_OK) != 0) return;
  if (boxed(caller) && sandbox_check(caller, "file-write-data", FILTER_PATH | SANDBOX_CHECK_NO_REPORT, real) == 0) {
    refuse("the app that would open it is one the caller can write");
  }
}

// STATE is the caller's word. The launcher's profile, which the app cannot change, says which one is the caller's: it
// refuses the Mach name made of that folder's real path, and allows any other (browser.m "profileFolder").
static NSURL *screenshots(NSString *state) {
  char real[PATH_MAX];
  if (![state hasPrefix:@"/"] || !realpath(state.fileSystemRepresentation, real)) refuse("no such state folder");
  int f = FILTER_GLOBAL_NAME | SANDBOX_CHECK_NO_REPORT;
  if (boxed(caller)) {
    BOOL its = NO;
    for (NSString *path in @[@(real), state]) {
      its |= sandbox_check(caller, "mach-lookup", f, [@"dev.apksim.state:" stringByAppendingString:path].UTF8String) != 0;
    }
    // The empty one is asked too: a sandbox that refuses every name says nothing about this folder.
    if (!its || sandbox_check(caller, "mach-lookup", f, "dev.apksim.state:") != 0) refuse("not this instance's state folder");
  }
  NSString *folder = [@(real) stringByAppendingPathComponent:@"screenshots"];
  struct stat st;
  if (lstat(folder.fileSystemRepresentation, &st) != 0 || !S_ISDIR(st.st_mode)) refuse("no screenshots folder");
  return [NSURL fileURLWithPath:folder isDirectory:YES];
}

int main(int argc, char **argv) {
  @autoreleasepool {
    caller = getppid();
    BOOL check = argc == 4 && strcmp(argv[1], "check") == 0;
    if (argc != 3 && !check) {
      fprintf(stderr, "usage: apksim-open url URL | reveal STATE | check url|reveal|app|env X\n");
      return 2;
    }
    // Under --no-network and in the beam sandbox the launcher gives this program no way out.
    if (boxed(getpid())) refuse("this instance's sandbox hands nothing to the Mac (--no-network, or a beamed app)");
    if (caller <= 1) refuse("the instance has gone");  // its parent, not sandboxed, would answer the checks below
    cleanEnvironment(argv);
    NSString *what = @(argv[argc - 2]), *arg = @(argv[argc - 1]);
    if (!what || !arg) refuse("not UTF-8");
    if ([what isEqualToString:@"url"]) {
      NSURL *url = allowedLink(arg);
      if (check) return 0;
      NSURL *app = [NSWorkspace.sharedWorkspace URLForApplicationToOpenURL:url];
      if (!app) refuse("no app on this Mac opens it");
      trustedApp(app.path);
      __block NSError *failed = nil;
      dispatch_semaphore_t done = dispatch_semaphore_create(0);
      [NSWorkspace.sharedWorkspace openURLs:@[url] withApplicationAtURL:app configuration:NSWorkspaceOpenConfiguration.configuration
          completionHandler:^(NSRunningApplication *running, NSError *error) {
            failed = error;
            dispatch_semaphore_signal(done);
          }];
      if (dispatch_semaphore_wait(done, dispatch_time(DISPATCH_TIME_NOW, 20 * NSEC_PER_SEC)) != 0) refuse("the Mac did not answer");
      if (failed) refuse(failed.localizedDescription.UTF8String);
    } else if ([what isEqualToString:@"reveal"]) {
      NSURL *folder = screenshots(arg);
      // Selects it in the Finder: nothing is opened or run, whatever the folder holds.
      if (!check) [NSWorkspace.sharedWorkspace activateFileViewerSelectingURLs:@[folder]];
    } else if (check && [what isEqualToString:@"env"]) {
      // What this program ended up running with (check-sandbox-open.sh).
      for (NSString *name in NSProcessInfo.processInfo.environment) printf("env %s\n", name.UTF8String);
    } else if (check && [what isEqualToString:@"app"]) {
      trustedApp(arg);
    } else {
      return 2;
    }
    return 0;
  }
}
