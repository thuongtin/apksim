package dev.apksim;

import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadows.ShadowVMRuntime;

/**
 * dalvik.system.VMRuntime's names for the runtime, which had no shadow and were null. A native library loader that puts
 * the instruction set into the path of an odex file ended the app in a NullPointerException. The values are ART's own
 * (dalvik_system_VMRuntime.cc): the runtime version is the same on every Android with ART, as System's java.vm.version
 * (AppProperties), and the library that of a build without debug checks.
 */
@Implements(className = "dalvik.system.VMRuntime", isInAndroidSdk = false)
public class ShadowSimVMRuntime extends ShadowVMRuntime {
  /** In running instances and test runs (issue 1400); the host's where the runtime was not told one. */
  @Implementation
  protected String vmInstructionSet() {
    String isa = getCurrentInstructionSet();
    return isa != null ? isa : HostOs.instructionSet();
  }

  @Implementation
  protected String vmVersion() {
    return "2.1.0";
  }

  @Implementation
  protected String vmLibrary() {
    return "libart.so";
  }

  /** An app's process is started without a class path: its classes come from its class loader. */
  @Implementation
  protected String classPath() {
    return ".";
  }
}
