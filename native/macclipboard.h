// Every touch of the Mac's pasteboard (macclipboard.m). None of these calls waits for it.
#import <Foundation/Foundation.h>

/** The pasteboard to use instead of the general one: checks only, so they leave the Mac's clipboard alone. */
void macClipboardSelect(NSString *name);

/** Whether the app is the active one. The Mac's contents are only read on their own while it is. */
void macClipboardSetActive(BOOL active);

/** Starts following the Mac's clipboard, and returns what another app copied since the last call, or nil. */
NSString *macClipboardSync(void);

/** Puts the app's copied text on the Mac's clipboard. */
void macClipboardWrite(NSString *text);

/** What was last read from or written to the pasteboard, or nil. */
NSString *macClipboardLatest(void);

/**
 * Reads the pasteboard now, active or not, and calls `done` once, on another thread: with its text (nil without any)
 * and YES, or with NO when it has not answered in `seconds`. An answer after that is not passed on.
 */
void macClipboardAsk(double seconds, void (^done)(NSString *text, BOOL ok));
