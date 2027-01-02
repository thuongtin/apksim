package dev.apksim.componentfixture;

import android.app.Application;
import android.content.ComponentName;
import android.content.Context;
import android.content.pm.ComponentInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import java.util.List;

/**
 * What scripts/component-state-check.sh reads: the enabled states of the app's components as onCreate sees them, then,
 * with the environment variable STATES (--env STATES=...; on a device `am start -e STATES ...`, which Main passes on),
 * what it changes. "set" is what an app does to tell a restored backup from its own install: it disables a component
 * that nothing starts and looks at it again at its next start.
 */
public class App extends Application {
  @Override
  public void onCreate() {
    super.onCreate();
    say("states " + states(this));
    act(this, System.getenv("STATES"));
  }

  static void act(Context context, String mode) {
    if (mode == null) return;
    PackageManager pm = context.getPackageManager();
    int keep = PackageManager.DONT_KILL_APP;
    switch (mode) {
      case "set" -> {
        pm.setComponentEnabledSetting(name(context, "Marker"), PackageManager.COMPONENT_ENABLED_STATE_DISABLED, keep);
        pm.setComponentEnabledSetting(name(context, "Gone"), PackageManager.COMPONENT_ENABLED_STATE_DISABLED, keep);
        pm.setComponentEnabledSetting(name(context, "Off"), PackageManager.COMPONENT_ENABLED_STATE_ENABLED, keep);
        pm.setComponentEnabledSetting(name(context, "Plain"), PackageManager.COMPONENT_ENABLED_STATE_DISABLED, keep);
        pm.setComponentEnabledSetting(name(context, "Plain"), PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, keep);
        pm.setComponentEnabledSettings(List.of(new PackageManager.ComponentEnabledSetting(name(context, "Batch"),
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED, keep)));
      }
      case "default" -> {
        pm.setComponentEnabledSetting(name(context, "Marker"), PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, keep);
        pm.setComponentEnabledSetting(name(context, "Off"), PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, keep);
        pm.setComponentEnabledSettings(List.of(new PackageManager.ComponentEnabledSetting(name(context, "Batch"),
            PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, keep)));
      }
      default -> throw new IllegalArgumentException(mode);
    }
    say("did " + mode + ": " + states(context));
  }

  /** Each component's setting, and whether a query that leaves disabled components out has it. */
  static String states(Context context) {
    PackageManager pm = context.getPackageManager();
    StringBuilder out = new StringBuilder();
    for (String each : new String[] {"Marker", "Gone", "Off", "Plain", "Batch"}) {
      String setting;
      try {
        setting = String.valueOf(pm.getComponentEnabledSetting(name(context, each)));
      } catch (IllegalArgumentException e) {
        setting = "none";
      }
      out.append(each).append('=').append(setting).append(listed(context, pm, each) ? "+ " : "- ");
    }
    return out.toString().trim();
  }

  private static boolean listed(Context context, PackageManager pm, String simple) {
    try {
      PackageInfo info = pm.getPackageInfo(context.getPackageName(),
          PackageManager.GET_ACTIVITIES | PackageManager.GET_RECEIVERS | PackageManager.GET_SERVICES);
      for (ComponentInfo[] kind : new ComponentInfo[][] {info.activities, info.receivers, info.services}) {
        if (kind != null) for (ComponentInfo c : kind) if (c.name.endsWith("." + simple)) return true;
      }
    } catch (PackageManager.NameNotFoundException e) {
      throw new IllegalStateException(e);
    }
    return false;
  }

  private static ComponentName name(Context context, String simple) {
    return new ComponentName(context.getPackageName(), "dev.apksim.componentfixture." + simple);
  }

  static void say(String text) {
    System.out.println("componentfixture: " + text);
    android.util.Log.i("componentfixture", text);
  }
}
