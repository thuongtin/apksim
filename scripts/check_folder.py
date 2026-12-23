"""The temporary folder a check keeps its log and pictures in. It goes when the check passed; when it did not, it stays
and the last line of the output names it, because what is in it says why.

    work = check_folder.make("skin-window-", inputs=["app.apk"])
    ...
    check_folder.leave(1 if failures else 0)  # in the place of every sys.exit a check that passed can end with

Any other end (an exception, sys.exit with a message) counts as a failure. An empty folder goes anyway, and so do the
INPUTS in it, copies of what the check was given. A check killed by a signal keeps the folder and names nothing.
"""
import atexit, os, shutil, sys, tempfile

_passed = False


def make(prefix, inputs=(), dir=None):
    folder = tempfile.mkdtemp(prefix=prefix, dir=dir)
    atexit.register(_end, folder, inputs)
    return folder


def leave(status):
    global _passed
    _passed = status == 0
    sys.exit(status)


def _end(folder, inputs):
    if _passed:
        shutil.rmtree(folder, ignore_errors=True)
        return
    try:
        for name in inputs:
            if os.path.exists(os.path.join(folder, name)):
                os.unlink(os.path.join(folder, name))
        os.rmdir(folder)
    except OSError:  # not empty
        print(f"kept for a look: {folder}", file=sys.stderr, flush=True)
