// apksim-browser: starts an instance's own browser (docs/internals/browser.md) from inside the app's sandbox.
//
//   apksim-browser window STATE PACKAGE SLOT ID [--proxy SCHEME://HOST:PORT] [--headless] [--background]
//   apksim-browser webview STATE PACKAGE SLOT ID [--proxy SCHEME://HOST:PORT] [--scale N]
//   apksim-browser status [window|webview]
//
// `window` is the browser for pages outside the app (links, Custom Tabs, sign-ins), described next. `webview` is the
// engine behind the app's own WebViews: see webview() below.
//
// Chromium's own sandbox cannot start inside the app's (a seatbelt cannot be nested), so the launcher's profile lets this
// one program, and no other, start outside it. The app shares the JVM that starts it, so nothing the caller says is
// trusted: the engine, its flags and the profile folder are chosen here, and the browser is driven here too. The caller
// can open an http(s) page, is asked about an address only when it may be the app's own (a redirect back to it), and
// never gets a DevTools connection to this browser: its cookies and pages are as far from the app as Chrome's on a phone.
//
// One JSON object per line. In: {"cmd":"open","id":N,"url":U,"schemes":[S...],"hosts":[H...]}, {"cmd":"take","id":N},
// {"cmd":"pass","id":N}, {"cmd":"front","id":N}, {"cmd":"close","id":N}; end of input quits the browser. Out:
// {"ev":"ready"}, {"ev":"opened","id":N}, {"ev":"candidate","id":N,"url":U[,"from":U]}, {"ev":"closed","id":N[,"why":W]},
// {"ev":"gone"}, {"ev":"failed","why":W}. ("from": the page it leaves, when that is on the same host; no query.) There is
// no way to ask for a page's picture or text.
// No address is ever written to stderr: they carry sign-in codes.
#import <AppKit/AppKit.h>
#include <arpa/inet.h>
#include <errno.h>
#include <fcntl.h>
#include <pwd.h>
#include <signal.h>
#include <spawn.h>
#include <sys/file.h>
#include <sys/stat.h>
#include <sys/wait.h>
#include <unistd.h>

#include "browser_engine.h"  // ENGINE_WINDOW_DIR, ENGINE_WINDOW_EXE, ENGINE_WEBVIEW_DIR, ...: written by build-native.sh from scripts/browser-engine.tsv

// libsystem_sandbox: whether a process's sandbox refuses an operation (0: allowed). NULL operation: whether it has one.
extern int sandbox_check(pid_t pid, const char *operation, int type, ...);
extern const int SANDBOX_CHECK_NO_REPORT;
enum { FILTER_NONE = 0, FILTER_GLOBAL_NAME = 2 };

static NSString *const BOXED = @"this instance's sandbox has no browser (--no-network, or a beamed app)";
static dispatch_queue_t queue;  // everything below but the two reader threads runs here

static void say(NSDictionary *o) {
  NSData *d = [NSJSONSerialization dataWithJSONObject:o options:NSJSONWritingWithoutEscapingSlashes error:nil];
  NSMutableData *line = [d mutableCopy];
  [line appendBytes:"\n" length:1];
  const char *p = line.bytes;
  for (size_t left = line.length; left > 0;) {
    ssize_t n = write(1, p, left);
    if (n < 0 && errno == EINTR) continue;
    if (n <= 0) return;  // the JVM has gone: end of input follows
    p += n;
    left -= n;
  }
}

static void die(NSString *why) {
  say(@{@"ev": @"failed", @"why": why});
  exit(3);
}

// The user's home folder from the account, not $HOME: the environment is the app's to choose.
static NSString *home(void) {
  struct passwd *pw = getpwuid(getuid());
  char real[PATH_MAX];
  if (!pw || !pw->pw_dir || !realpath(pw->pw_dir, real)) return nil;
  return @(real);
}

static NSString *engineRoot(void) {
  return [home() stringByAppendingPathComponent:@".apksim-browsers"];
}

// A folder or file of the engine: this user's (or root's), and nobody else's to change.
static BOOL ours(NSString *path, mode_t type) {
  struct stat st;
  return lstat(path.fileSystemRepresentation, &st) == 0 && (st.st_mode & S_IFMT) == type && (st.st_uid == getuid() || st.st_uid == 0)
      && (st.st_mode & (S_IWGRP | S_IWOTH)) == 0;
}

static NSString *engine(BOOL web) {
  NSString *root = engineRoot(), *dir = [root stringByAppendingPathComponent:web ? @ENGINE_WEBVIEW_DIR : @ENGINE_WINDOW_DIR];
  NSString *exe = [dir stringByAppendingPathComponent:web ? @ENGINE_WEBVIEW_EXE : @ENGINE_WINDOW_EXE];
  return ours(root, S_IFDIR) && ours(dir, S_IFDIR) && ours(exe, S_IFREG) ? exe : nil;
}

// Letters, digits and . _ - only, not starting with a dot: a package, a slot and an id are single path components.
static BOOL plain(NSString *s, NSUInteger max) {
  if (s.length == 0 || s.length > max || [s hasPrefix:@"."]) return NO;
  static NSCharacterSet *other;
  other = [[NSCharacterSet characterSetWithCharactersInString:@"abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789._-"] invertedSet];
  return [s rangeOfCharacterFromSet:other].location == NSNotFound;
}

// Opens (making it, 0700) folder NAME in the folder AT: never through a link.
static int folder(int at, const char *name) {
  if (mkdirat(at, name, 0700) != 0 && errno != EEXIST) return -1;
  return openat(at, name, O_RDONLY | O_DIRECTORY | O_NOFOLLOW | O_CLOEXEC);
}

// STATE is the caller's word. The launcher's profile, which the app cannot change, says which one is the caller's: it
// refuses the Mach name made of that folder's real path, and allows any other. (Not by asking what the caller may write:
// a path's answer changes with what the app puts there between two questions.) The launcher has the path as it was typed,
// links resolved: on a disk that ignores case that may not be how the folder is spelled, so STATE's own spelling counts too.
// KIND: "window" or "webview", a folder each, so that a page outside the app and a WebView share no cookie, as on a phone.
static NSString *profileFolder(NSString *kind, NSString *state, NSString *package, NSString *slot, NSString *ident, pid_t caller, int *lock) {
  char real[PATH_MAX];
  if (![state hasPrefix:@"/"] || !realpath(state.fileSystemRepresentation, real)) die(@"no such state folder");
  NSString *top = [@(real) stringByAppendingPathComponent:@"browser"];
  if (caller <= 1) die(@"the instance has gone");  // its parent, not sandboxed, would answer the checks below
  if (sandbox_check(caller, NULL, FILTER_NONE | SANDBOX_CHECK_NO_REPORT)) {
    int f = FILTER_GLOBAL_NAME | SANDBOX_CHECK_NO_REPORT;
    BOOL its = NO;
    for (NSString *path in @[@(real), state]) {
      its |= sandbox_check(caller, "mach-lookup", f, [@"dev.apksim.state:" stringByAppendingString:path].UTF8String) != 0;
    }
    // The empty one is asked too: a sandbox that refuses every name says nothing about this folder.
    if (!its || sandbox_check(caller, "mach-lookup", f, "dev.apksim.state:") != 0) die(@"not this instance's state folder");
  }
  int s = open(real, O_RDONLY | O_DIRECTORY | O_CLOEXEC);
  int b = s < 0 ? -1 : folder(s, "browser"), p = b < 0 ? -1 : folder(b, package.UTF8String);
  int d = p < 0 ? -1 : folder(p, slot.UTF8String);
  if (d < 0) die([NSString stringWithFormat:@"cannot make the browser's folder: %s", strerror(errno)]);
  // One browser of a kind at a time in a slot: the last instance's may still be writing its cookies.
  BOOL web = [kind isEqualToString:@"webview"];
  const char *mine = web ? ".lock-webview" : ".lock", *others = web ? ".lock" : ".lock-webview";
  int l = openat(d, mine, O_RDWR | O_CREAT | O_NOFOLLOW | O_CLOEXEC, 0600);
  for (int i = 0; l >= 0 && flock(l, LOCK_EX | LOCK_NB) != 0; i++) {
    if (i == 100) die(@"another browser holds this data slot");
    usleep(100000);
  }
  if (l < 0) die(@"cannot lock the browser's folder");
  *lock = l;
  // ID is kept with the slot's data: a slot that was emptied or deleted has another, and what the last one left goes,
  // unless the slot's other browser runs (it may be the last instance's, on its way out: the next start does it).
  NSString *dir = [NSString pathWithComponents:@[top, package, slot]];
  int o = openat(d, others, O_RDWR | O_CREAT | O_NOFOLLOW | O_CLOEXEC, 0600);
  if (o >= 0 && flock(o, LOCK_EX | LOCK_NB) == 0) {
    for (NSString *old in [NSFileManager.defaultManager contentsOfDirectoryAtPath:dir error:nil]) {
      if (![old isEqualToString:ident] && ![old hasPrefix:@".lock"]) [NSFileManager.defaultManager removeItemAtPath:[dir stringByAppendingPathComponent:old] error:nil];
    }
  }
  if (o >= 0) close(o);
  int i = folder(d, ident.UTF8String);
  int f = i < 0 ? -1 : folder(i, kind.UTF8String);
  if (f < 0) die(@"cannot make the browser's profile");  // (a WebView's store is another folder)
  // By its real name: on a volume that ignores case, a folder an app made as "Browser" would be this one to open and not
  // the one the profile's rule names.
  char at[PATH_MAX];
  if (fcntl(f, F_GETPATH, at) != 0 || ![@(at) isEqualToString:[NSString pathWithComponents:@[dir, ident, kind]]]) die(@"the browser's folder is not where it should be");
  if (getppid() != caller) die(@"the instance has gone");  // what was checked above may have been another process
  return [NSString pathWithComponents:@[dir, ident, kind]];
}

// The proxy's host as Chromium writes it where it compares names: an IPv6 address without its brackets, in the short form
// of the URL standard (never a dotted end, which inet_ntop gives some). nil for brackets around anything else.
static NSString *bareHost(NSString *host) {
  if (![host hasPrefix:@"["]) return host.lowercaseString;
  struct in6_addr a;
  if (host.length < 4 || ![host hasSuffix:@"]"] || inet_pton(AF_INET6, [host substringWithRange:NSMakeRange(1, host.length - 2)].UTF8String, &a) != 1) return nil;
  int part[8], from = -1, zeros = 1;  // the first of the longest runs of zeros, of two or more
  for (int i = 0; i < 8; i++) part[i] = a.s6_addr[2 * i] << 8 | a.s6_addr[2 * i + 1];
  for (int i = 0; i < 8; i++) {
    int n = 0;
    while (i + n < 8 && part[i + n] == 0) n++;
    if (n > zeros) from = i, zeros = n;
  }
  NSMutableString *out = [NSMutableString string];
  for (int i = 0; i < 8; i++) {
    if (i == from) {
      [out appendString:@"::"];
      i += zeros - 1;
    } else [out appendFormat:i == 0 || (from >= 0 && i == from + zeros) ? @"%x" : @":%x", part[i]];
  }
  return out;
}

// The proxy flags (docs/internals/browser.md "Proxy"): everything through it, names resolved by it, loopback too, and
// nothing that does not go through a proxy (QUIC, WebRTC's UDP). It fails closed: there is no fallback to a direct
// connection. nil for an endpoint that is not one, which stops the launch rather than going without.
static NSArray<NSString *> *proxyFlags(NSString *proxy) {
  NSURLComponents *u = [NSURLComponents componentsWithString:proxy];
  NSString *host = u.host;
  if (![@[@"http", @"https", @"socks5"] containsObject:u.scheme ?: @""] || host.length == 0 || u.port.intValue < 1 || u.port.intValue > 65535
      || u.user || u.password || u.path.length > 0 || u.query || u.fragment) return nil;
  NSCharacterSet *odd = [[NSCharacterSet characterSetWithCharactersInString:@"abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789.-:[]"] invertedSet];
  NSString *bare = bareHost(host);
  if ([host rangeOfCharacterFromSet:odd].location != NSNotFound || !bare) return nil;
  return @[[NSString stringWithFormat:@"--proxy-server=%@://%@:%@", u.scheme, host, u.port], @"--proxy-bypass-list=<-loopback>",
    [NSString stringWithFormat:@"--host-resolver-rules=MAP * ~NOTFOUND , EXCLUDE %@", bare], @"--disable-quic",
    @"--force-webrtc-ip-handling-policy=disable_non_proxied_udp", @"--webrtc-ip-handling-policy=disable_non_proxied_udp"];
}

// ---------------------------------------------------------------- the browser, over DevTools (its fds 3 and 4)

static int toBrowser = -1;
static pid_t browser = -1;
static BOOL quitting, ready;
static long lastId;
static NSMutableDictionary<NSNumber *, void (^)(NSDictionary *)> *answers;

@interface Page : NSObject {
 @public
  long ident;           // the caller's id; a window the page opened has its opener's
  NSString *target, *session;
  NSString *start;      // the address asked for: never a redirect back to the app
  BOOL started;         // its request was seen, and `start` is as the browser writes it
  NSString *at;         // the web page it shows, or the one asked for before it shows any
  NSArray *schemes, *hosts;
  NSString *paused, *pausedSession;  // the request held while the caller is asked
}
@end
@implementation Page
@end
static NSMutableDictionary<NSString *, Page *> *pages;  // by target id
static NSMutableDictionary<NSString *, NSString *> *loose;  // pages not known yet, held: target id to session
static int creating;  // pages asked for whose target id has not come back
static long latest;  // the last id opened: whose a window is that names no opener (rel=noopener, one the user opens)
static NSMutableSet<NSNumber *> *ended;
static NSMutableSet<NSNumber *> *unwanted;  // closed before their page was made

static void call(NSString *method, NSDictionary *params, NSString *session, void (^then)(NSDictionary *)) {
  long n = ++lastId;
  NSMutableDictionary *m = [@{@"id": @(n), @"method": method, @"params": params ?: @{}} mutableCopy];
  if (session) m[@"sessionId"] = session;
  if (then) answers[@(n)] = then;
  NSData *d = [NSJSONSerialization dataWithJSONObject:m options:0 error:nil];
  NSMutableData *z = [d mutableCopy];
  [z appendBytes:"\0" length:1];
  const char *p = z.bytes;
  for (size_t left = z.length; left > 0;) {
    ssize_t w = write(toBrowser, p, left);
    if (w < 0 && errno == EINTR) continue;
    if (w <= 0) return;
    p += w;
    left -= w;
  }
}

static BOOL startsWithPackage(NSString *url);
static NSString *package;

static BOOL web(NSString *url) {
  NSString *scheme = [url componentsSeparatedByString:@":"].firstObject.lowercaseString;
  return [scheme isEqualToString:@"http"] || [scheme isEqualToString:@"https"];
}

// Whether the caller may be asked about URL: a scheme or host of its own, or an intent: link that names its package.
static BOOL candidate(Page *p, NSString *url) {
  if (p->ident == 0 || [ended containsObject:@(p->ident)]) return NO;
  NSURLComponents *u = [NSURLComponents componentsWithString:url];
  NSString *scheme = [url componentsSeparatedByString:@":"].firstObject.lowercaseString;
  if ([scheme isEqualToString:@"intent"] || [scheme isEqualToString:@"android-app"]) return startsWithPackage(url);
  if (!web(url)) return [p->schemes containsObject:scheme];
  NSString *host = u.host.lowercaseString;
  if (!host || [url isEqualToString:p->start]) return NO;
  NSString *withPort = u.port ? [NSString stringWithFormat:@"%@:%@", host, u.port] : host;
  for (NSString *h in p->hosts) {
    if ([h isEqualToString:host] || [h isEqualToString:withPort]) return YES;
    // Android's: a leading * stands for any beginning, a dot after it or not (IntentFilter.AuthorityEntry).
    if ([h hasPrefix:@"*"] && ([host hasSuffix:[h substringFromIndex:1]] || [withPort hasSuffix:[h substringFromIndex:1]])) return YES;
  }
  return NO;
}

// intent://...#Intent;scheme=S;package=THE.APP;end, android-app://THE.APP/...
static BOOL startsWithPackage(NSString *url) {
  if ([url hasPrefix:@"android-app://"]) return [[NSURLComponents componentsWithString:url].host isEqualToString:package];
  NSString *tail = [url componentsSeparatedByString:@"#Intent;"].lastObject;
  return [[tail componentsSeparatedByString:@";"] containsObject:[@"package=" stringByAppendingString:package]];
}

static void end(Page *p) {
  if (p->ident == 0 || [ended containsObject:@(p->ident)]) return;
  [ended addObject:@(p->ident)];
  say(@{@"ev": @"closed", @"id": @(p->ident)});
}

// The page P leaves for URL when both are on one host, without its query: a phone's Chrome stays on a site that the app
// takes links to, and the caller knows whether the app takes both.
static NSString *sameHost(Page *p, NSString *url) {
  NSURLComponents *from = p->at ? [NSURLComponents componentsWithString:p->at] : nil;
  NSString *host = [NSURLComponents componentsWithString:url].host;
  if (!host || [from.host caseInsensitiveCompare:host] != NSOrderedSame) return nil;
  from.query = from.fragment = from.user = from.password = nil;
  return from.string;
}

static void ask(Page *p, NSString *url, NSString *request) {
  if (p->paused) call(@"Fetch.failRequest", @{@"requestId": p->paused, @"errorReason": @"Aborted"}, p->session, nil);
  p->paused = request;
  NSString *from = web(url) ? sameHost(p, url) : nil;
  say(from ? @{@"ev": @"candidate", @"id": @(p->ident), @"url": url, @"from": from} : @{@"ev": @"candidate", @"id": @(p->ident), @"url": url});
}

static Page *pageOf(NSString *session) {
  for (Page *p in pages.allValues) if ([p->session isEqualToString:session]) return p;
  return nil;
}

// Watches a held page's redirects, then lets it go (to the address it was opened for).
static void begin(Page *p, NSString *session) {
  p->session = session;
  pages[p->target] = p;
  call(@"Page.enable", nil, session, nil);
  // Documents only: a page's other requests never wait here. The answer too, because a redirect to an app's own scheme
  // is a Location header and never becomes a request.
  call(@"Fetch.enable", @{@"patterns": @[@{@"resourceType": @"Document", @"requestStage": @"Request"}, @{@"resourceType": @"Document", @"requestStage": @"Response"}]}, session, nil);
  call(@"Runtime.runIfWaitingForDebugger", nil, session, nil);
  if (p->start) call(@"Page.navigate", @{@"url": p->start}, session, nil);
}

// A window nobody asked for by address: a page's (its sign-in goes on there), or the user's own new tab.
static void adopt(NSString *target, NSString *opener, NSString *session) {
  Page *from = opener ? pages[opener] : nil;
  if (!from) for (Page *o in pages.allValues) if (o->ident == latest) from = o;
  Page *p = [Page new];
  p->target = target;
  if (from) {
    p->ident = from->ident;
    p->schemes = from->schemes;
    p->hosts = from->hosts;
  }
  begin(p, session);
}

static BOOL isOpen(long ident) {
  for (Page *p in pages.allValues) if (p->ident == ident) return YES;
  return NO;
}

static void quit(void);

static void event(NSString *method, NSDictionary *a, NSString *session) {
  if ([method isEqualToString:@"Target.attachedToTarget"]) {
    NSDictionary *t = a[@"targetInfo"];
    NSString *target = t[@"targetId"];
    if (pages[target]) begin(pages[target], a[@"sessionId"]);
    else if (creating > 0 && !t[@"openerId"]) loose[target] = a[@"sessionId"];  // perhaps the one being made
    else adopt(target, t[@"openerId"], a[@"sessionId"]);
  } else if ([method isEqualToString:@"Target.targetDestroyed"]) {
    Page *p = pages[a[@"targetId"]];
    [pages removeObjectForKey:a[@"targetId"] ?: @""];
    if (p && !isOpen(p->ident)) end(p);  // the user closed the last of them
    // Nothing left to show: the browser goes too (its memory), if nothing opens meanwhile. The next open starts it.
    if (pages.count == 0) {
      long was = latest;
      dispatch_after(dispatch_time(DISPATCH_TIME_NOW, 10 * NSEC_PER_SEC), queue, ^{
        if (pages.count == 0 && creating == 0 && latest == was) quit();
      });
    }
  } else if ([method isEqualToString:@"Fetch.requestPaused"]) {
    Page *p = pageOf(session);
    NSString *request = a[@"requestId"], *url = a[@"request"][@"url"];
    BOOL answered = a[@"responseStatusCode"] || a[@"responseErrorReason"];
    BOOL main = [a[@"frameId"] isEqual:p->target];
    if (main && !answered && p->start && !p->started) {  // the first request is the opening itself, however the caller wrote it
      p->started = YES;
      p->start = url;
    }
    if (main && !answered && [a[@"request"][@"method"] isEqual:@"GET"] && candidate(p, url)) {
      // Its fragment comes beside it, and some sign-ins answer in it.
      return ask(p, [url stringByAppendingString:a[@"request"][@"urlFragment"] ?: @""], request);
    }
    int status = [a[@"responseStatusCode"] intValue];
    if (main && status >= 300 && status < 400) {
      for (NSDictionary *h in a[@"responseHeaders"]) {
        if ([[h[@"name"] lowercaseString] isEqual:@"location"]) {
          NSString *to = h[@"value"];
          // Web addresses become a request of their own; relative ones are.
          if ([to containsString:@":"] && !web(to) && candidate(p, to)) return ask(p, to, request);
        }
      }
    }
    call(@"Fetch.continueRequest", @{@"requestId": request}, session, nil);
  } else if ([method isEqualToString:@"Page.frameRequestedNavigation"]) {
    // A link or a script going to the app's scheme: no request is made for it.
    Page *p = pageOf(session);
    NSString *url = a[@"url"];
    if (p && [a[@"frameId"] isEqual:p->target] && !web(url) && candidate(p, url)) ask(p, url, nil);
  } else if ([method isEqualToString:@"Page.frameNavigated"]) {
    Page *p = pageOf(session);
    NSString *url = a[@"frame"][@"url"];
    if (p && !a[@"frame"][@"parentId"] && web(url)) p->at = url;
  }
}

static void message(NSDictionary *m) {
  NSNumber *n = m[@"id"];
  if (n) {
    void (^then)(NSDictionary *) = answers[n];
    [answers removeObjectForKey:n];
    if (then) then(m);
  } else {
    event(m[@"method"], m[@"params"], m[@"sessionId"]);
  }
}

static void closePages(long ident) {
  for (Page *p in pages.allValues) if (p->ident == ident) call(@"Target.closeTarget", @{@"targetId": p->target}, nil, nil);
}

static NSArray *strings(id v) {
  NSMutableArray *r = [NSMutableArray array];
  if ([v isKindOfClass:NSArray.class]) for (id s in v) if ([s isKindOfClass:NSString.class]) [r addObject:[s lowercaseString]];
  return r;
}

static BOOL background;

static void command(NSDictionary *c) {
  NSString *cmd = c[@"cmd"];
  long ident = [c[@"id"] respondsToSelector:@selector(longValue)] ? [c[@"id"] longValue] : 0;
  if ([cmd isEqual:@"open"]) {
    NSString *url = [c[@"url"] isKindOfClass:NSString.class] ? c[@"url"] : @"";
    if (!web(url)) {
      say(@{@"ev": @"closed", @"id": @(ident), @"why": @"not an http(s) address"});
      return;
    }
    Page *p = [Page new];
    p->ident = ident;
    p->start = p->at = url;
    p->schemes = strings(c[@"schemes"]);
    p->hosts = strings(c[@"hosts"]);
    latest = ident;
    creating++;
    // An empty page first: the address goes to it once its redirects are watched.
    call(@"Target.createTarget", @{@"url": @"about:blank", @"newWindow": @YES, @"background": @(background)}, nil, ^(NSDictionary *m) {
      creating--;
      p->target = m[@"result"][@"targetId"];
      if (!p->target) {
        say(@{@"ev": @"closed", @"id": @(ident), @"why": @"the browser opened no page"});
      } else {
        pages[p->target] = p;
        say(@{@"ev": @"opened", @"id": @(ident)});
        NSString *held = loose[p->target];
        [loose removeObjectForKey:p->target];
        if (held) begin(p, held);  // else its attachedToTarget is still to come
        if ([unwanted containsObject:@(ident)]) closePages(ident);
      }
      if (creating > 0) return;
      for (NSString *t in loose) adopt(t, nil, loose[t]);
      [loose removeAllObjects];
    });
  } else if ([cmd isEqual:@"take"] || [cmd isEqual:@"pass"]) {
    BOOL take = [cmd isEqual:@"take"];
    for (Page *p in pages.allValues) {
      if (p->ident != ident || !p->paused) continue;
      if (take) call(@"Fetch.failRequest", @{@"requestId": p->paused, @"errorReason": @"Aborted"}, p->session, nil);
      else call(@"Fetch.continueRequest", @{@"requestId": p->paused}, p->session, nil);
      p->paused = nil;
    }
    if (take) {
      [ended addObject:@(ident)];
      closePages(ident);
    }
  } else if ([cmd isEqual:@"front"]) {
    for (Page *p in pages.allValues) if (p->ident == ident) call(@"Page.bringToFront", nil, p->session, nil);
    [[NSRunningApplication runningApplicationWithProcessIdentifier:browser] activateWithOptions:0];
  } else if ([cmd isEqual:@"close"]) {
    [unwanted addObject:@(ident)];
    closePages(ident);
  }
}

// Reads FD to its end, handing each piece ended by SEP to `each` on the queue.
static void pieces(int fd, char sep, void (^each)(NSDictionary *), void (^gone)(void)) {
  [NSThread detachNewThreadWithBlock:^{
    NSMutableData *buf = [NSMutableData data];
    char *chunk = malloc(1 << 16);
    for (;;) {
      ssize_t n = read(fd, chunk, 1 << 16);
      if (n < 0 && errno == EINTR) continue;
      if (n <= 0) break;
      [buf appendBytes:chunk length:n];
      const char *b = buf.bytes, *e;
      size_t at = 0;
      while ((e = memchr(b + at, sep, buf.length - at))) {
        @autoreleasepool {
          NSData *one = [NSData dataWithBytes:b + at length:e - (b + at)];
          id o = [NSJSONSerialization JSONObjectWithData:one options:0 error:nil];
          if ([o isKindOfClass:NSDictionary.class]) dispatch_async(queue, ^{ each(o); });
        }
        at = e - b + 1;
      }
      [buf replaceBytesInRange:NSMakeRange(0, at) withBytes:NULL length:0];
    }
    dispatch_async(queue, gone);
  }];
}

static void quit(void) {
  if (quitting) return;
  quitting = YES;
  call(@"Browser.close", nil, nil, nil);  // it writes its cookies as it ends
  dispatch_after(dispatch_time(DISPATCH_TIME_NOW, 5 * NSEC_PER_SEC), queue, ^{
    if (browser > 0) kill(-browser, SIGKILL);
    exit(0);
  });
}

static void start(NSString *exe, NSArray<NSString *> *args) {
  int in[2], out[2];
  if (pipe(in) != 0 || pipe(out) != 0) die(@"no pipe");
  // Off 3 and 4, which the browser reads and writes its DevTools messages on.
  int r = fcntl(in[0], F_DUPFD, 10), w = fcntl(out[1], F_DUPFD, 10);
  toBrowser = fcntl(in[1], F_DUPFD_CLOEXEC, 10);
  int from = fcntl(out[0], F_DUPFD_CLOEXEC, 10);
  close(in[0]); close(in[1]); close(out[0]); close(out[1]);
  posix_spawn_file_actions_t fa;
  posix_spawn_file_actions_init(&fa);
  posix_spawn_file_actions_addopen(&fa, 0, "/dev/null", O_RDONLY, 0);
  posix_spawn_file_actions_addopen(&fa, 1, "/dev/null", O_WRONLY, 0);
  posix_spawn_file_actions_addopen(&fa, 2, "/dev/null", O_WRONLY, 0);  // its log names addresses
  posix_spawn_file_actions_adddup2(&fa, r, 3);
  posix_spawn_file_actions_adddup2(&fa, w, 4);
  posix_spawnattr_t at;
  posix_spawnattr_init(&at);
  // Its own process group (Ctrl-C in the terminal ends the instance, which ends this), and no other descriptor of ours.
  posix_spawnattr_setflags(&at, POSIX_SPAWN_SETPGROUP | POSIX_SPAWN_CLOEXEC_DEFAULT);
  posix_spawnattr_setpgroup(&at, 0);
  char tmp[PATH_MAX] = "/tmp";
  confstr(_CS_DARWIN_USER_TEMP_DIR, tmp, sizeof tmp);
  // Not the caller's environment: it could name libraries, or a proxy, of the app's.
  NSArray *env = @[[@"HOME=" stringByAppendingString:home()], [@"TMPDIR=" stringByAppendingString:@(tmp)], @"PATH=/usr/bin:/bin", @"LANG=en_US.UTF-8"];
  char **av = calloc(args.count + 2, sizeof *av), **ev = calloc(env.count + 1, sizeof *ev);
  av[0] = strdup(exe.fileSystemRepresentation);
  for (NSUInteger i = 0; i < args.count; i++) av[i + 1] = strdup([args[i] UTF8String]);
  for (NSUInteger i = 0; i < env.count; i++) ev[i] = strdup([env[i] UTF8String]);
  int err = posix_spawn(&browser, av[0], &fa, &at, av, ev);
  if (err) die([NSString stringWithFormat:@"the browser did not start: %s", strerror(err)]);
  close(r);
  close(w);
  pieces(from, 0, ^(NSDictionary *m) { message(m); }, ^{
    int st;
    waitpid(browser, &st, 0);
    for (Page *p in pages.allValues) end(p);
    if (!ready) die(@"the browser engine ended as it started");
    say(@{@"ev": @"gone"});
    exit(quitting ? 0 : 4);  // 0: idle, or told to; a page asked for just then can have another
  });
}

// ---------------------------------------------------------------- the engine of the app's WebViews

// Becomes the headless engine, its DevTools pipe on this program's own stdin and stdout, so that the app's JVM speaks to
// it directly: on a phone too an app has all of its WebViews (their pages, scripts and cookies). What the app must not get
// this way is anything its own sandbox refuses it, so the engine gets a sandbox here that allows less than the app has: it
// reads nothing of the home folder, other volumes or apksim's state but its own program and profile (the app's files
// reach a page through the JVM, which reads them), writes only its profile, and with a proxy reaches nothing else.
//
// Chromium's own sandbox stays on for its renderers and the rest: they start outside this one (`kid`, a second name for
// the program, the only one that may) and shut themselves into theirs, which are tighter. The network code runs in the
// main process, inside this one. A page that broke out of a renderer is where it would be in Chrome; one that broke the
// main process as well could start `kid` as it likes.
static void webview(NSString *exe, NSString *profile, NSString *state, NSArray *viaProxy, NSString *proxy, NSString *scale) {
  NSString *dir = [exe stringByDeletingLastPathComponent], *kid = [dir stringByAppendingPathComponent:@"kid"];
  if (!ours(kid, S_IFREG)) die(@"the WebView engine is not complete: run `apksim browser install`");
  // Chromium's temporary files, by the name it gives them: it takes the folder from the system, not from TMPDIR.
  char real[PATH_MAX], tmp[PATH_MAX], temp[PATH_MAX];
  if (confstr(_CS_DARWIN_USER_TEMP_DIR, tmp, sizeof tmp) == 0 || !realpath(tmp, temp)) die(@"no temporary folder");
  if (!realpath(state.fileSystemRepresentation, real)) die(@"no such state folder");
  for (NSString *p in @[dir, profile, home(), @(real), @(temp)]) if ([p rangeOfCharacterFromSet:[NSCharacterSet characterSetWithCharactersInString:@"\"\\\n"]].location != NSNotFound) die(@"a folder's name has a quote or a backslash");
  NSMutableString *box = [NSMutableString stringWithFormat:@"(version 1)(allow default)"
      "(deny file-read-data (subpath \"%@\") (subpath \"%@\") (subpath \"/Volumes\"))(deny file-write*)"
      "(allow file-read-data (subpath \"%@\") (subpath \"%@\"))"
      "(allow file-write* (subpath \"%@\") (literal \"/dev/null\") (literal \"/dev/dtracehelper\") (prefix \"%@/.org.chromium.Chromium.\"))"
      "(deny process-exec)(allow process-exec (literal \"%@\"))(allow process-exec (with no-sandbox) (literal \"%@\"))",
      home(), @(real), dir, profile, profile, @(temp), exe, kid];
  if (proxy) {
    NSURLComponents *u = [NSURLComponents componentsWithString:proxy];
    BOOL here = [@[@"localhost", @"127.0.0.1", @"::1"] containsObject:bareHost(u.host)];
    [box appendFormat:@"(deny network-outbound (remote ip))(allow network-outbound (remote ip \"%@:%@\"))", here ? @"localhost" : @"*", u.port];
  }
  NSMutableArray *av = [@[@"/usr/bin/sandbox-exec", @"-p", box, exe, @"--remote-debugging-pipe", [@"--user-data-dir=" stringByAppendingString:profile],
    [@"--browser-subprocess-path=" stringByAppendingString:kid], @"--no-first-run", @"--no-default-browser-check",
    @"--use-mock-keychain", @"--password-store=basic", @"--disable-background-networking", @"--disable-component-update",
    @"--disable-sync", @"--disable-popup-blocking",  // the app's WebSettings decide about windows, in the JVM
    [@"--force-device-scale-factor=" stringByAppendingString:scale],
    // A frame of another site is in its page's process and session, as in a WebView on a phone, and may ask the app.
    @"--disable-site-isolation-trials",
    @"--disable-features=SuppressDifferentOriginSubframeJSDialogs,IsolateOrigins,site-per-process,BackForwardCache,OptimizationHints",
    @"--enable-features=NetworkServiceInProcess2,NetworkServiceInProcess"] mutableCopy];
  [av addObjectsFromArray:viaProxy];
  NSArray *env = @[[@"HOME=" stringByAppendingString:home()], @"PATH=/usr/bin:/bin", @"LANG=en_US.UTF-8"];
  char **a = calloc(av.count + 1, sizeof *a), **e = calloc(env.count + 1, sizeof *e);
  for (NSUInteger i = 0; i < av.count; i++) a[i] = strdup([av[i] UTF8String]);
  for (NSUInteger i = 0; i < env.count; i++) e[i] = strdup([env[i] UTF8String]);
  setpgid(0, 0);  // Ctrl-C in the terminal ends the instance; the engine writes its cookies when its pipe closes
  signal(SIGINT, SIG_DFL);
  signal(SIGHUP, SIG_DFL);
  signal(SIGPIPE, SIG_DFL);
  int in = fcntl(0, F_DUPFD_CLOEXEC, 10), out = fcntl(1, F_DUPFD_CLOEXEC, 10);
  if (in < 0 || out < 0) die(@"no pipe");
  int null = open("/dev/null", O_RDWR | O_CLOEXEC);
  dup2(in, 3);
  dup2(out, 4);
  dup2(null, 0);
  dup2(null, 1);
  dup2(null, 2);  // its log names addresses
  execve(a[0], a, e);
  dup2(out, 1);
  die([NSString stringWithFormat:@"the engine did not start: %s", strerror(errno)]);
}

int main(int argc, char **argv) {
  @autoreleasepool {
    signal(SIGPIPE, SIG_IGN);
    signal(SIGINT, SIG_IGN);  // the instance's end is end of input, which lets the browser write its cookies
    signal(SIGHUP, SIG_IGN);
    pid_t caller = getppid();
    NSMutableArray<NSString *> *a = [NSMutableArray array];
    for (int i = 1; i < argc; i++) [a addObject:@(argv[i]) ?: @""];
    BOOL web = a.count > 0 && [a[a.count == 2 ? 1 : 0] isEqualToString:@"webview"];
    if (a.count >= 1 && a.count <= 2 && [a[0] isEqualToString:@"status"]) {
      BOOL boxed = sandbox_check(getpid(), NULL, FILTER_NONE | SANDBOX_CHECK_NO_REPORT);
      NSString *w = boxed ? nil : engine(web);
      printf("%s\n", boxed ? BOXED.UTF8String : w ? "installed" : "missing");
      return w ? 0 : 1;
    }
    if (a.count < 5 || (!web && ![a[0] isEqualToString:@"window"])) {
      fprintf(stderr, "usage: apksim-browser window STATE PACKAGE SLOT ID [--proxy URL] [--headless] [--background]"
          " | webview STATE PACKAGE SLOT ID [--proxy URL] [--scale N] | status [window|webview]\n");
      return 2;
    }
    // Under --no-network and in the beam sandbox the launcher gives this program no way out, and there is no browser.
    if (sandbox_check(getpid(), NULL, FILTER_NONE | SANDBOX_CHECK_NO_REPORT)) die(BOXED);
    package = a[2];
    if (!plain(a[2], 200) || !plain(a[3], 100) || !plain(a[4], 64)) die(@"bad package, slot or id");
    NSString *proxy = nil, *scale = @"1";
    BOOL headless = NO;
    for (NSUInteger i = 5; i < a.count; i++) {
      if ([a[i] isEqualToString:@"--proxy"] && i + 1 < a.count) proxy = a[++i];
      else if (web && [a[i] isEqualToString:@"--scale"] && i + 1 < a.count) scale = [NSString stringWithFormat:@"%.4f", MIN(8, MAX(0.5, a[++i].doubleValue))];
      else if (!web && [a[i] isEqualToString:@"--headless"]) headless = YES;
      else if (!web && [a[i] isEqualToString:@"--background"]) background = YES;
      else die(@"unknown option");
    }
    NSArray *viaProxy = proxy ? proxyFlags(proxy) : @[];
    if (!viaProxy) die(@"the proxy is not http, https or socks5://HOST:PORT without a sign-in");
    NSString *exe = engine(web);
    if (!exe) die(@"no browser engine: run `apksim browser install`");
    int lock;
    NSString *profile = profileFolder(a[0], a[1], a[2], a[3], a[4], caller, &lock);
    if (web) {
      fcntl(lock, F_SETFD, 0);  // the engine holds it for as long as it runs
      webview(exe, profile, a[1], viaProxy, proxy, scale);
    }
    NSMutableArray *args = [@[@"--remote-debugging-pipe", [@"--user-data-dir=" stringByAppendingString:profile],
      @"--no-first-run", @"--no-default-browser-check", @"--no-startup-window", @"--hide-crash-restore-bubble",
      // Session cookies outlive the browser's process, as they do on a phone, where Chrome's is ended behind the app.
      @"--restore-last-session",
      // Its own cookie key, not one in the Mac's keychain, which would ask for a password.
      @"--use-mock-keychain", @"--password-store=basic",
      @"--disable-background-networking", @"--disable-component-update", @"--disable-sync", @"--disable-default-apps",
      @"--disable-component-extensions-with-background-pages", @"--window-size=520,860",
      @"--disable-features=OptimizationHints,Glic,PreloadTopChromeWebUI,SearchPrefetch"] mutableCopy];
    if (headless) [args addObject:@"--headless=new"];
    [args addObjectsFromArray:viaProxy];
    queue = dispatch_queue_create("browser", DISPATCH_QUEUE_SERIAL);
    answers = [NSMutableDictionary dictionary];
    pages = [NSMutableDictionary dictionary];
    ended = [NSMutableSet set];
    unwanted = [NSMutableSet set];
    loose = [NSMutableDictionary dictionary];
    dispatch_async(queue, ^{
      start(exe, args);
      // No downloads: a page could otherwise write any file into the user's Downloads folder, which the app's sandbox closes.
      call(@"Browser.setDownloadBehavior", @{@"behavior": @"deny"}, nil, nil);
      call(@"Target.setDiscoverTargets", @{@"discover": @YES, @"filter": @[@{@"type": @"page"}]}, nil, nil);
      // The windows a page opens, held until their redirects are watched.
      call(@"Target.setAutoAttach", @{@"autoAttach": @YES, @"waitForDebuggerOnStart": @YES, @"flatten": @YES, @"filter": @[@{@"type": @"page"}]}, nil, ^(NSDictionary *m) {
        ready = YES;
        say(@{@"ev": @"ready"});
        pieces(0, '\n', ^(NSDictionary *c) { command(c); }, ^{ quit(); });
      });
    });
    dispatch_main();
  }
}
