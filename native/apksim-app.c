// The executable of an instance's app shell (apksim-client shell copies it to DIR/N/NAME.app/Contents/MacOS/java): `java`,
// loaded into this process from the JDK's libjli, so that macOS takes the process for the shell's app. A link to java
// is not enough: for a sandboxed process LaunchServices resolves the link and finds no bundle.
// The JDK is found through two links beside this file, which apksim-client makes: jli (libjli.dylib) and jdkjava (java,
// run instead when libjli cannot be). What java's own main() adds, @argfiles and JDK_JAVA_OPTIONS, is not done here: the
// launcher runs plain java when that variable is set.
#include <CoreFoundation/CoreFoundation.h>
#include <dlfcn.h>
#include <libgen.h>
#include <limits.h>
#include <mach-o/dyld.h>
#include <objc/message.h>
#include <objc/runtime.h>
#include <stdio.h>
#include <stdlib.h>
#include <unistd.h>

typedef int launch_fn(int argc, char **argv, int jargc, const char **jargv, int appclassc, const char **appclassv,
                      const char *fullversion, const char *dotversion, const char *pname, const char *lname,
                      unsigned char javaargs, unsigned char cpwildcard, unsigned char javaw, int ergo);

int main(int argc, char **argv) {
  // The shell's folder is renamed once the APK is known, under this process's feet. CoreFoundation and Foundation have
  // to know the main bundle and its dictionary before then: looked up after the rename there is none, and AppKit crashes
  // on that. The name read now is the shell's last: SimWindow.nativeSetIdentity puts the app's over it.
  CFBundleGetMainBundle();
  id bundle = ((id (*)(Class, SEL))objc_msgSend)(objc_getClass("NSBundle"), sel_registerName("mainBundle"));
  ((id (*)(id, SEL))objc_msgSend)(bundle, sel_registerName("infoDictionary"));
  char self[PATH_MAX], path[PATH_MAX + 16];
  uint32_t size = sizeof self;
  if (_NSGetExecutablePath(self, &size) != 0) return 127;
  const char *dir = dirname(self);
  snprintf(path, sizeof path, "%s/jli", dir);
  void *jli = dlopen(path, RTLD_NOW | RTLD_GLOBAL);
  launch_fn *launch = jli ? (launch_fn *)dlsym(jli, "JLI_Launch") : NULL;
  if (launch) return launch(argc, argv, 0, NULL, 0, NULL, "", "0", "java", "java", 0, 1, 0, 0);
  fprintf(stderr, "[apksim] macOS shows this app as java: %s\n", dlerror());
  snprintf(path, sizeof path, "%s/jdkjava", dir);
  execv(path, argv);
  perror(path);
  return 127;
}
