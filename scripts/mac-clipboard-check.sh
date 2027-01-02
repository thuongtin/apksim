#!/bin/bash
# native/macclipboard.m without a window or a JVM, on a pasteboard of its own (the Mac's clipboard is not touched):
# another process promises data and answers late or never, as a stuck app that copied does. Mac only, about 30 s.
set -euo pipefail
cd "$(dirname "$0")/.."
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
cat >"$tmp/probe.m" <<'PROBE'
#import "macclipboard.m"
#include <objc/runtime.h>
#include <signal.h>
#include <spawn.h>
#include <sys/wait.h>
#include <unistd.h>

extern char **environ;
static int failed;
static void expect(BOOL ok, const char *what) {
  printf("%s: %s\n", ok ? "ok" : "FAIL", what);
  fflush(stdout);
  if (!ok) failed = 1;
}

// ---- the other app: `probe write NAME TEXT`, `probe promise NAME MS|never TEXT`

@interface Promise : NSObject <NSPasteboardItemDataProvider>
@property int ms;
@property(copy) NSString *text;
@end
@implementation Promise
- (void)pasteboard:(NSPasteboard *)pb item:(NSPasteboardItem *)item provideDataForType:(NSPasteboardType)type {
  if (_ms < 0) pause();
  usleep(_ms * 1000);
  [item setString:_text forType:type];
}
@end

static int other(char **argv) {
  NSPasteboard *pb = [NSPasteboard pasteboardWithName:@(argv[2])];
  if (!strcmp(argv[1], "write")) {
    [pb clearContents];
    [pb setString:@(argv[3]) forType:NSPasteboardTypeString];
    return 0;
  }
  Promise *p = [Promise new];
  p.ms = strcmp(argv[3], "never") ? atoi(argv[3]) : -1;
  p.text = @(argv[4]);
  NSPasteboardItem *item = [NSPasteboardItem new];
  [item setDataProvider:p forTypes:@[ NSPasteboardTypeString ]];
  [pb clearContents];
  [pb writeObjects:@[ item ]];
  puts("promised");
  fflush(stdout);
  [NSRunLoop.currentRunLoop runUntilDate:[NSDate dateWithTimeIntervalSinceNow:60]];
  return 0;
}

static const char *self_, *name;
static pid_t providers[32];
static int provided;

static void copyElsewhere(const char *text) {
  pid_t pid;
  char *argv[] = {(char *)self_, "write", (char *)name, (char *)text, NULL};
  posix_spawn(&pid, self_, NULL, NULL, argv, environ);
  waitpid(pid, NULL, 0);
}

static void promiseElsewhere(const char *ms, const char *text) {
  int out[2];
  pipe(out);
  posix_spawn_file_actions_t actions;
  posix_spawn_file_actions_init(&actions);
  posix_spawn_file_actions_adddup2(&actions, out[1], 1);
  char *argv[] = {(char *)self_, "promise", (char *)name, (char *)ms, (char *)text, NULL};
  posix_spawn(&providers[provided++], self_, &actions, NULL, argv, environ);
  close(out[1]);
  char line[16];
  read(out[0], line, sizeof line);  // the promise is on the pasteboard
  close(out[0]);
}

// ---- the app

static _Atomic int contentReads;
static void (^afterCount)(void);  // run once, inside the next -changeCount of this process
static IMP countImp, stringImp;
static NSInteger hookedCount(id self, SEL sel) {
  NSInteger count = ((NSInteger (*)(id, SEL))countImp)(self, sel);
  void (^hook)(void) = afterCount;
  afterCount = nil;
  if (hook) hook();
  return count;
}
static NSString *countedString(id self, SEL sel, NSString *type) {
  contentReads++;
  return ((NSString * (*)(id, SEL, NSString *))stringImp)(self, sel, type);
}

static double longestCall;  // of any call the app's or the window's thread makes
#define CALL(x) ({ double t0 = now(); __typeof__(x) r = (x); longestCall = MAX(longestCall, now() - t0); r; })
#define RUN(x) ({ double t0 = now(); x; longestCall = MAX(longestCall, now() - t0); })

/** Syncs every 20 ms, as the app's loop does, until something arrives or `seconds` passed. */
static NSString *arrives(double seconds) {
  for (double end = now() + seconds; now() < end; usleep(20000)) {
    NSString *text = CALL(macClipboardSync());
    if (text) return text;
  }
  return nil;
}

static NSString *ask(double seconds, BOOL *ok, double *took) {
  dispatch_semaphore_t done = dispatch_semaphore_create(0);
  __block NSString *text;
  __block BOOL answered;
  double t0 = now();
  RUN(macClipboardAsk(seconds, ^(NSString *t, BOOL a) {
    text = t;
    answered = a;
    dispatch_semaphore_signal(done);
  }));
  dispatch_semaphore_wait(done, DISPATCH_TIME_FOREVER);
  *ok = answered;
  if (took) *took = now() - t0;
  return text;
}

static NSUInteger stuck(void) {
  pthread_mutex_lock(&lock);
  NSUInteger n = reads.count;
  pthread_mutex_unlock(&lock);
  return n;
}

int main(int argc, char **argv) {
  @autoreleasepool {
    self_ = argv[0];
    if (argc > 2) return other(argv);
    NSString *board = [NSString stringWithFormat:@"dev.apksim.check.%d", getpid()];
    name = board.UTF8String;
    macClipboardSelect(board);
    BOOL ok;
    double took;

    copyElsewhere("before launch");
    macClipboardSetActive(YES);
    expect(!arrives(1), "what was copied before the start stays on the Mac");
    expect([ask(2, &ok, NULL) isEqual:@"before launch"] && ok, "until it is asked for");
    expect([CALL(macClipboardSync()) isEqual:@"before launch"], "which brings it to the app's clipboard");
    copyElsewhere("one");
    expect([arrives(2) isEqual:@"one"], "a copy elsewhere arrives while active");

    macClipboardSetActive(NO);
    usleep(400000);
    copyElsewhere("while away");
    expect(!arrives(1), "nothing is read on its own while inactive");
    macClipboardSetActive(YES);
    expect([arrives(2) isEqual:@"while away"], "it arrives once active again");
    macClipboardSetActive(NO);
    copyElsewhere("asked for");
    expect([ask(2, &ok, NULL) isEqual:@"asked for"] && ok, "an explicit ask reads while inactive");
    expect([CALL(macClipboardSync()) isEqual:@"asked for"], "and what it read reaches the app's clipboard");
    macClipboardSetActive(YES);

    RUN(macClipboardWrite(@"mine"));
    expect([ask(2, &ok, NULL) isEqual:@"mine"] && ok, "the app's copy is pasted at once");
    expect(!arrives(1), "the app's copy is not read back");
    NSPasteboard *pb = [NSPasteboard pasteboardWithName:board];
    expect([[pb stringForType:NSPasteboardTypeString] isEqual:@"mine"], "and is on the Mac");

    // The app copies between the watcher's look at the change count and its decision to read.
    macClipboardSetActive(NO);
    usleep(400000);
    copyElsewhere("about to be replaced");
    Class cls = object_getClass([NSPasteboard pasteboardWithName:board]);
    countImp = method_setImplementation(class_getInstanceMethod(cls, @selector(changeCount)), (IMP)hookedCount);
    stringImp = method_setImplementation(class_getInstanceMethod(cls, @selector(stringForType:)), (IMP)countedString);
    contentReads = 0;
    afterCount = ^{ macClipboardWrite(@"copied mid-look"); };
    macClipboardSetActive(YES);
    expect(!arrives(1) && contentReads == 0 && [macClipboardLatest() isEqual:@"copied mid-look"],
           "a copy by the app during a look at the count is not read over");

    promiseElsewhere("1000", "slow");
    expect([arrives(3) isEqual:@"slow"], "a promise answered after 1 s arrives");

    promiseElsewhere("3000", "outdated");
    usleep(700000);
    copyElsewhere("newer");
    expect([arrives(4) isEqual:@"newer"], "a newer copy passes a read that hangs");
    expect(!arrives(2) && [macClipboardLatest() isEqual:@"newer"], "the late answer does not replace it");

    promiseElsewhere("1500", "outdated too");
    usleep(700000);
    RUN(macClipboardWrite(@"app wins"));
    expect(!arrives(2) && [macClipboardLatest() isEqual:@"app wins"], "nor does one replace the app's newer copy");

    promiseElsewhere("never", "x");
    usleep(700000);
    expect(!ask(1, &ok, &took) && !ok && took > 0.9 && took < 1.5, "a promise never answered: no answer at the deadline");
    ask(1, &ok, NULL);
    expect(!ok && stuck() == 1, "reads of the same contents do not pile up");
    copyElsewhere("after the stuck one");
    expect([arrives(4) isEqual:@"after the stuck one"], "the next copy still arrives");
    for (int i = 0; i < 5; i++) {
      promiseElsewhere("never", "x");
      usleep(2500000);
    }
    expect(stuck() == MAX_READS, "at most a few threads are left stuck");
    copyElsewhere("too many");
    ask(1, &ok, NULL);
    expect(!ok, "then an ask fails, without waiting past its deadline");
    RUN(macClipboardWrite(@"still writes"));
    usleep(500000);
    expect([[pb stringForType:NSPasteboardTypeString] isEqual:@"still writes"], "and the app can still copy");

    printf("longest call on the app's side: %.1f ms\n", longestCall * 1000);
    expect(longestCall < 0.1, "no call waits for the pasteboard");
    for (int i = 0; i < provided; i++) {
      kill(providers[i], SIGKILL);
      waitpid(providers[i], NULL, 0);
    }
    [pb releaseGlobally];
  }
  return failed;
}
PROBE
clang -O2 -fobjc-arc -Inative -framework Cocoa "$tmp/probe.m" -o "$tmp/probe"
"$tmp/probe"
