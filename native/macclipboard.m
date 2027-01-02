// The Mac's clipboard, away from the app's and the window's threads. Reading a pasteboard asks the app that owns it
// for data it only promised (NSPasteboardItemDataProvider): that app can take seconds, or never answer, and the call
// has no time limit. The app's main thread asking this way was ended by --anr-timeout. So every call to NSPasteboard
// is here, on queues of its own: a read nobody waits for past its deadline, writes in order, and for the callers only
// what has already arrived.
#import <AppKit/AppKit.h>
#include <pthread.h>
#include <time.h>
#import "macclipboard.h"

// A read of one change count at a time. One that has hung this long may be passed by a read of newer contents,
// as many as leave this many threads stuck.
static const double READ_OVERDUE = 2, WRITE_OVERDUE = 5, POLL = 0.3;
enum { MAX_READS = 4 };

@interface SimClipboardRead : NSObject
@property long count;
@property double since;
@end
@implementation SimClipboardRead
@end

@interface SimClipboardAsk : NSObject
@property(copy) void (^done)(NSString *, BOOL);
@end
@implementation SimClipboardAsk
@end

static pthread_mutex_t lock = PTHREAD_MUTEX_INITIALIZER;  // of everything below; never held across a pasteboard call
static NSString *boardName, *latest, *delivery, *pendingWrite;
static NSMutableArray<SimClipboardRead *> *reads;
static NSMutableArray<SimClipboardAsk *> *asks;
static long seen = -1;   // the change count taken into account: imported, written by us, or there before we started
static long untouched = -1;  // the count at the start, while its contents have not reached the app: only an ask brings them
static long generation;  // moves with every copy the app makes: a read begun before it is out of date
static BOOL following, active, writing;
static double writingSince;

static double now(void) { return clock_gettime_nsec_np(CLOCK_UPTIME_RAW) / 1e9; }

static NSPasteboard *board(void) {
  pthread_mutex_lock(&lock);
  NSString *name = boardName;
  pthread_mutex_unlock(&lock);
  return name ? [NSPasteboard pasteboardWithName:name] : NSPasteboard.generalPasteboard;
}

/** Decides what to read. Alone on its queue, as it asks for the change count. */
static dispatch_queue_t watchQueue(void) {
  static dispatch_queue_t q;
  static dispatch_once_t once;
  dispatch_once(&once, ^{
    q = dispatch_queue_create("dev.apksim.clipboard", DISPATCH_QUEUE_SERIAL);
    reads = [NSMutableArray array];
    asks = [NSMutableArray array];
  });
  return q;
}

static void check(void);

static void readContents(SimClipboardRead *read, long atGeneration) {
  dispatch_async(dispatch_get_global_queue(QOS_CLASS_USER_INITIATED, 0), ^{
    @autoreleasepool {
      NSPasteboard *pb = board();
      NSString *text = [[pb stringForType:NSPasteboardTypeString] copy];
      long after = pb.changeCount;
      NSArray<SimClipboardAsk *> *answered = @[];
      pthread_mutex_lock(&lock);
      [reads removeObject:read];
      // A late answer never replaces something newer: neither the Mac's next copy nor the app's.
      BOOL current = after == read.count && atGeneration == generation;
      if (current) {
        latest = text;
        if (after != seen || asks.count && after == untouched) {
          seen = after;
          untouched = -1;
          delivery = text;
        }
        answered = [asks copy];
        [asks removeAllObjects];
      }
      BOOL again = !current && asks.count;
      pthread_mutex_unlock(&lock);
      for (SimClipboardAsk *a in answered) a.done(text, YES);
      if (again) dispatch_async(watchQueue(), ^{ check(); });
    }
  });
}

static void check(void) {
  @autoreleasepool {
    pthread_mutex_lock(&lock);
    BOOL needed = asks.count || seen < 0 || following && active;
    // Not while the app's copy is on its way there: the contents are about to be ours.
    BOOL ours = writing && now() - writingSince < WRITE_OVERDUE;
    long atGeneration = generation;  // before the look: a copy the app makes during it outdates the read
    pthread_mutex_unlock(&lock);
    if (!needed || ours) return;
    long count = board().changeCount;
    pthread_mutex_lock(&lock);
    if (seen < 0) seen = untouched = count;  // what was on the Mac's clipboard before launch stays there
    if (generation != atGeneration) {  // the next look decides
      pthread_mutex_unlock(&lock);
      return;
    }
    BOOL read = asks.count || following && active && count != seen;
    for (SimClipboardRead *r in reads) read = read && r.count != count && now() - r.since >= READ_OVERDUE;
    read = read && reads.count < MAX_READS;
    SimClipboardRead *r = nil;
    if (read) {
      r = [SimClipboardRead new];
      r.count = count;
      r.since = now();
      [reads addObject:r];
    }
    pthread_mutex_unlock(&lock);
    if (r) readContents(r, atGeneration);
  }
}

void macClipboardSelect(NSString *name) {
  pthread_mutex_lock(&lock);
  boardName = [name copy];
  pthread_mutex_unlock(&lock);
}

void macClipboardSetActive(BOOL isActive) {
  pthread_mutex_lock(&lock);
  active = isActive;
  BOOL look = isActive && following;
  pthread_mutex_unlock(&lock);
  if (look) dispatch_async(watchQueue(), ^{ check(); });
}

NSString *macClipboardSync(void) {
  dispatch_queue_t q = watchQueue();
  pthread_mutex_lock(&lock);
  BOOL first = !following;
  following = YES;
  NSString *text = delivery;
  delivery = nil;
  pthread_mutex_unlock(&lock);
  if (first) {
    static dispatch_source_t timer;
    timer = dispatch_source_create(DISPATCH_SOURCE_TYPE_TIMER, 0, 0, q);
    dispatch_source_set_timer(timer, DISPATCH_TIME_NOW, (uint64_t)(POLL * NSEC_PER_SEC), NSEC_PER_SEC / 20);
    dispatch_source_set_event_handler(timer, ^{ check(); });
    dispatch_resume(timer);
  }
  return text;
}

void macClipboardWrite(NSString *text) {
  static dispatch_queue_t writes;
  static dispatch_once_t once;
  dispatch_once(&once, ^{ writes = dispatch_queue_create("dev.apksim.clipboard.write", DISPATCH_QUEUE_SERIAL); });
  pthread_mutex_lock(&lock);
  generation++;
  delivery = nil;
  latest = pendingWrite = [text copy];
  BOOL start = !writing;
  if (start) {
    writing = YES;
    writingSince = now();
  }
  pthread_mutex_unlock(&lock);
  if (!start) return;  // the writer takes the newest text when it gets there
  dispatch_async(writes, ^{
    for (;;) {
      @autoreleasepool {
        pthread_mutex_lock(&lock);
        NSString *t = pendingWrite;
        pendingWrite = nil;
        if (t) writingSince = now();
        else writing = NO;
        pthread_mutex_unlock(&lock);
        if (!t) return;
        NSPasteboard *pb = board();
        long count = [pb clearContents];  // the new change count: ours, so not read back
        [pb setString:t forType:NSPasteboardTypeString];
        pthread_mutex_lock(&lock);
        seen = count;
        pthread_mutex_unlock(&lock);
      }
    }
  });
}

NSString *macClipboardLatest(void) {
  pthread_mutex_lock(&lock);
  NSString *text = latest;
  pthread_mutex_unlock(&lock);
  return text;
}

void macClipboardAsk(double seconds, void (^done)(NSString *, BOOL)) {
  dispatch_queue_t q = watchQueue();
  SimClipboardAsk *ask = [SimClipboardAsk new];
  ask.done = done;
  pthread_mutex_lock(&lock);
  BOOL ours = writing;  // the app's own copy, still on its way to the Mac
  NSString *copy = latest;
  if (!ours) [asks addObject:ask];
  pthread_mutex_unlock(&lock);
  if (ours) {
    dispatch_async(dispatch_get_global_queue(QOS_CLASS_USER_INITIATED, 0), ^{ done(copy, YES); });
    return;
  }
  dispatch_after(dispatch_time(DISPATCH_TIME_NOW, (int64_t)(seconds * NSEC_PER_SEC)),
                 dispatch_get_global_queue(QOS_CLASS_USER_INITIATED, 0), ^{
    pthread_mutex_lock(&lock);
    BOOL waiting = [asks containsObject:ask];
    [asks removeObject:ask];
    pthread_mutex_unlock(&lock);
    if (waiting) {
      NSLog(@"[apksim] the Mac's clipboard did not answer in %g s (the app that copied may be stuck)", seconds);
      ask.done(nil, NO);
    }
  });
  dispatch_async(q, ^{ check(); });
}
