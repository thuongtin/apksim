#!/usr/bin/env python3
"""Checks AppProperties: System.getProperties() view, setProperties, same-value writes and host property protection."""
from pathlib import Path
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]

JAVA_TEST = r"""
package dev.apksim;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.Properties;

public final class AppPropertiesCheck {
  /** --instrument: the calls read, write and clear one source, and a test can put what it saved back. */
  private static void testRun() {
    System.setProperty("apksim.instrument", "check");
    AppProperties.beforeApp();
    String home = System.getProperty("user.home");
    Properties saved = AppProperties.getProperties();
    check(saved == System.getProperties(), "a test run has the host's object");
    for (String key : new String[] {"user.home", "user.dir", "os.name"}) {
      String one = AppProperties.getProperty(key);
      String all = AppProperties.getProperties().getProperty(key);
      Properties copy = new Properties();
      copy.putAll(saved);
      AppProperties.setProperties(copy);
      AppProperties.setProperty(key, "/changed");
      check("/changed".equals(AppProperties.getProperties().getProperty(key)), key + ": set, read by getProperties");
      if (!key.equals("os.name")) check("/changed".equals(AppProperties.getProperty(key)), key + ": set, read by getProperty");
      AppProperties.setProperties(saved);
      check(Objects.equals(one, AppProperties.getProperty(key)), key + ": restored, getProperty " + AppProperties.getProperty(key));
      check(Objects.equals(all, AppProperties.getProperties().getProperty(key)), key + ": restored, getProperties");
    }
    AppProperties.setProperties(new Properties(saved));
    AppProperties.clearProperty("user.home");
    AppProperties.getProperties().setProperty("user.home", "/p");
    check("/p".equals(AppProperties.getProperty("user.home")), "cleared, then set through getProperties");
    AppProperties.clearProperty("user.home");
    check(System.getProperties().get("user.home") == null, "clearProperty clears System's");
    AppProperties.setProperties(saved);
    check(Objects.equals(home, System.getProperty("user.home")), "host user.home restored");
  }

  private static void check(boolean ok, String msg) {
    if (!ok) throw new AssertionError(msg);
  }

  public static void main(String[] args) throws Exception {
    if (args.length > 0) {
      testRun();
      System.out.println("AppPropertiesCheck: test run ok");
      return;
    }
    String hostOs = System.getProperty("os.name");
    check(hostOs != null && !hostOs.isEmpty(), "host os.name missing");
    System.setProperty("robolectric.offline", "true");
    System.setProperty("robolectric.enabledSdks", "37");
    System.setProperty("apksim.package", "dev.apksim.check");
    AppProperties.beforeApp();

    // 1. Fixed ART properties cannot mutate or clear host System properties.
    check("Linux".equals(AppProperties.getProperty("os.name")), "os.name should be Linux");
    check("Linux".equals(AppProperties.setProperty("os.name", "Mutated")), "setProperty os.name return");
    check("Linux".equals(AppProperties.getProperty("os.name")), "os.name unchanged after set");
    check(hostOs.equals(System.getProperty("os.name")), "host os.name must stay " + hostOs + ", got " + System.getProperty("os.name"));
    check(AppProperties.clearProperty("os.name") == null, "clearProperty of a fixed key says null, as libcore does");
    check("Linux".equals(AppProperties.getProperty("os.name")), "os.name unchanged after clear");
    check(hostOs.equals(System.getProperty("os.name")), "host os.name must not be cleared");

    // 2. Same-value write on engine property reads back as set, and never mutates host System.
    check(AppProperties.getProperty("robolectric.offline") == null, "engine prop hidden initially");
    check(AppProperties.setProperty("robolectric.offline", "true") == null, "setProperty engine prop returns null");
    check("true".equals(AppProperties.getProperty("robolectric.offline")), "same-value write must read back true");
    check("true".equals(AppProperties.clearProperty("robolectric.offline")), "clearProperty returns app value");
    check(AppProperties.getProperty("robolectric.offline") == null, "hidden again after clear");
    check("true".equals(System.getProperty("robolectric.offline")), "host robolectric.offline untouched after clear");

    // 3. System.getProperties() view filters robolectric.* and DESKTOP across all traversals.
    Properties view = AppProperties.getProperties();
    check(view.getProperty("robolectric.offline") == null, "view.getProperty hides robolectric.offline");
    check(view.get("robolectric.enabledSdks") == null, "view.get hides robolectric.enabledSdks");
    check(!view.containsKey("robolectric.offline"), "view.containsKey hides robolectric.offline");
    check("Linux".equals(view.getProperty("os.name")), "view.getProperty os.name");
    check("Dalvik".equals(view.getProperty("java.vm.name")), "view.getProperty java.vm.name");
    check(view.getProperty("") == null, "view.getProperty empty string returns null");
    check(view.stringPropertyNames().stream().noneMatch(k -> k.startsWith("robolectric.")), "stringPropertyNames leaks robolectric");
    check(view.entrySet().stream().noneMatch(e -> String.valueOf(e.getKey()).startsWith("robolectric.")), "entrySet leaks robolectric");
    check(view.keySet().stream().noneMatch(k -> String.valueOf(k).startsWith("robolectric.")), "keySet leaks robolectric");
    StringWriter listW = new StringWriter();
    view.list(new PrintWriter(listW));
    check(!listW.toString().contains("robolectric."), "list(PrintWriter) leaks robolectric");
    ByteArrayOutputStream listOut = new ByteArrayOutputStream();
    view.list(new PrintStream(listOut, true, StandardCharsets.UTF_8));
    check(!listOut.toString(StandardCharsets.UTF_8).contains("robolectric."), "list(PrintStream) leaks robolectric");
    StringWriter storeW = new StringWriter();
    view.store(storeW, null);
    check(!storeW.toString().contains("robolectric."), "store(Writer) leaks robolectric");
    ByteArrayOutputStream xmlOut = new ByteArrayOutputStream();
    view.storeToXML(xmlOut, null);
    check(!xmlOut.toString(StandardCharsets.UTF_8).contains("robolectric."), "storeToXML leaks robolectric");
    check(!view.toString().contains("robolectric."), "toString leaks robolectric");

    // 4. Writes through view go to real System for normal keys, and protect fixed/engine keys.
    check(view.setProperty("custom.prop", "alpha") == null, "view.setProperty custom");
    check("alpha".equals(System.getProperty("custom.prop")), "custom.prop visible in real System");
    check("alpha".equals(AppProperties.getProperty("custom.prop")), "custom.prop visible in AppProperties");
    check("alpha".equals(view.remove("custom.prop")), "view.remove custom");
    check(System.getProperty("custom.prop") == null, "custom.prop removed from real System");
    check("Linux".equals(view.put("os.name", "Bad")), "view.put os.name ignored");
    check(hostOs.equals(System.getProperty("os.name")), "host os.name untouched after view.put");
    check(view.remove("os.name") == null, "view.remove os.name ignored");
    check(hostOs.equals(System.getProperty("os.name")), "host os.name untouched after view.remove");
    view.load(new StringReader("loaded.key=loaded.val\n"));
    check("loaded.val".equals(System.getProperty("loaded.key")), "view.load reaches System");
    view.remove("loaded.key");

    // 5. System.setProperties(new Properties(System.getProperties())) and setProperties(new Properties()) and setProperties(null).
    Properties wrapped = new Properties(AppProperties.getProperties());
    wrapped.setProperty("wrapped.key", "w1");
    AppProperties.setProperties(wrapped);
    check("w1".equals(AppProperties.getProperty("wrapped.key")), "wrapped.key visible");
    check("true".equals(System.getProperty("robolectric.offline")), "host robolectric preserved after wrapped setProperties");
    check("dev.apksim.check".equals(System.getProperty("apksim.package")), "host apksim.package preserved");

    Properties fresh = new Properties();
    fresh.setProperty("fresh.key", "f1");
    AppProperties.setProperties(fresh);
    check("f1".equals(AppProperties.getProperty("fresh.key")), "fresh.key visible");
    check(AppProperties.getProperty("wrapped.key") == null, "wrapped.key cleared by fresh setProperties");
    check("Linux".equals(AppProperties.getProperty("os.name")), "os.name still Linux after fresh setProperties");
    check(hostOs.equals(System.getProperty("os.name")), "host os.name untouched after fresh setProperties");
    check("true".equals(System.getProperty("robolectric.offline")), "host robolectric untouched after fresh setProperties");
    check("dev.apksim.check".equals(System.getProperty("apksim.package")), "host apksim.package untouched after fresh setProperties");

    AppProperties.setProperties(null);
    check(AppProperties.getProperty("fresh.key") == null, "setProperties(null) clears ordinary app-written properties");
    check("dev.apksim.check".equals(System.getProperty("apksim.package")), "host apksim.package untouched after setProperties(null)");
    check("true".equals(System.getProperty("robolectric.offline")), "host robolectric untouched after setProperties(null)");

    // 6. Backed values() removal, entry.setValue() update, and serialization snapshot.
    view.setProperty("val.remove.key", "unique-val-123");
    check(view.values().remove("unique-val-123"), "values().remove returns true");
    check(AppProperties.getProperty("val.remove.key") == null, "values().remove deletes live property");

    view.setProperty("entry.update.key", "old-val");
    java.util.Map.Entry<Object, Object> found = null;
    for (java.util.Map.Entry<Object, Object> e : view.entrySet()) {
      if ("entry.update.key".equals(e.getKey())) { found = e; break; }
    }
    check(found != null, "entrySet contains entry.update.key");
    check("old-val".equals(found.setValue("new-val")), "entry.setValue returns old value");
    check("new-val".equals(found.getValue()), "entry.getValue reflects new value");
    check(found.equals(java.util.Map.entry("entry.update.key", "new-val")), "entry.equals reflects new value");
    check(found.hashCode() == java.util.Map.entry("entry.update.key", "new-val").hashCode(), "entry.hashCode reflects new value");

    java.io.ByteArrayOutputStream ser = new java.io.ByteArrayOutputStream();
    try (java.io.ObjectOutputStream oos = new java.io.ObjectOutputStream(ser)) {
      oos.writeObject(view);
    }
    view.setProperty("entry.update.key", "changed-after-ser");
    Properties deser;
    try (java.io.ObjectInputStream ois = new java.io.ObjectInputStream(new java.io.ByteArrayInputStream(ser.toByteArray()))) {
      deser = (Properties) ois.readObject();
    }
    check(deser.getClass() == Properties.class, "deserialized as plain Properties");
    check("new-val".equals(deser.getProperty("entry.update.key")), "deserialized snapshot keeps serialized value");
    check("Linux".equals(deser.getProperty("os.name")), "deserialized snapshot keeps ART os.name");
    check(deser.getProperty("robolectric.offline") == null, "deserialized snapshot hides robolectric");
    view.remove("entry.update.key");

    // 7. Empty key allowed in Properties view, still rejected by direct System.getProperty.
    check(view.put("", "empty-val") == null, "view.put empty key");
    check("empty-val".equals(view.get("")), "view.get empty key");
    check("empty-val".equals(view.getProperty("")), "view.getProperty empty key");
    check(view.containsKey(""), "view.containsKey empty key");
    check("empty-val".equals(view.remove("")), "view.remove empty key");
    boolean threw = false;
    try { AppProperties.getProperty(""); } catch (IllegalArgumentException expected) { threw = true; }
    check(threw, "direct AppProperties.getProperty empty key throws IAE");

    // 8. Direct AppProperties.getProperty honors defaults when System.setProperties installs a Properties with defaults.
    Properties origSys = System.getProperties();
    try {
      Properties defs = new Properties();
      defs.setProperty("from.defaults.key", "def-val");
      Properties withDefs = new Properties(defs);
      withDefs.putAll(origSys);
      System.setProperties(withDefs);
      check("def-val".equals(AppProperties.getProperty("from.defaults.key")), "direct getProperty honors defaults");
    } finally {
      System.setProperties(origSys);
    }

    // 9. Put the old properties back after replacing them all, with nothing cleaned up by hand.
    AppProperties.beforeApp();
    for (boolean defaulted : new boolean[] {false, true}) {
      String form = defaulted ? "new Properties(old)" : "new Properties()";
      Properties old = AppProperties.getProperties();
      AppProperties.setProperty("kept.key", "k");
      java.util.Map<Object, Object> before = new java.util.HashMap<>(old);
      String hostTmp = System.getProperty("java.io.tmpdir");
      AppProperties.setProperties(defaulted ? new Properties(old) : new Properties());
      AppProperties.setProperty("temp.key", "t");
      AppProperties.getProperties().setProperty("temp.view.key", "t");
      AppProperties.setProperty("http.proxyHost", "proxy.invalid");
      AppProperties.clearProperty("kept.key");
      check(hostTmp.equals(System.getProperty("java.io.tmpdir")), form + ": the host keeps java.io.tmpdir meanwhile");
      check("proxy.invalid".equals(System.getProperty("http.proxyHost")), form + ": the host sees the app's new keys");
      check("dev.apksim.check".equals(System.getProperty("apksim.package")), form + ": the host keeps apksim.*");
      check(AppProperties.getProperty("robolectric.offline") == null, form + ": engine key hidden meanwhile");
      check(AppProperties.getProperties().stringPropertyNames().stream().noneMatch(k -> k.startsWith("robolectric.")),
          form + ": engine key listed meanwhile");
      check(defaulted == (AppProperties.getProperty("java.io.tmpdir") != null), form + ": what the app has meanwhile");
      AppProperties.setProperties(old);
      check(hostTmp.equals(AppProperties.getProperty("java.io.tmpdir")), form + ": java.io.tmpdir is back");
      check(AppProperties.getProperty("temp.key") == null && AppProperties.getProperty("temp.view.key") == null
          && AppProperties.getProperty("http.proxyHost") == null, form + ": temporary keys are gone");
      check("k".equals(AppProperties.getProperty("kept.key")), form + ": a cleared key is back");
      check(before.equals(new java.util.HashMap<>(AppProperties.getProperties())), form + ": the old content exactly");
      check(System.getProperty("http.proxyHost") == null && System.getProperty("temp.key") == null, form + ": host clean");
      AppProperties.clearProperty("kept.key");
    }
    check(new Properties(AppProperties.getProperties()).stringPropertyNames().contains("os.name"), "a view's names as defaults");

    // While a set is replaced, what the host writes and clears is read back, and an app's clear reaches the host.
    AppProperties.beforeApp();
    System.setProperty("late.host.key", "late");  // one the engine sets after the app was about to start
    Properties kept = AppProperties.getProperties();
    AppProperties.setProperty("app.added.key", "a");
    AppProperties.setProperties(new Properties(kept));
    System.setProperty("user.timezone", "Asia/Tokyo");
    check("Asia/Tokyo".equals(System.getProperty("user.timezone")), "the host reads back what it writes");
    check("Asia/Tokyo".equals(AppProperties.getProperty("user.timezone")), "and the app reads it");
    System.clearProperty("user.timezone");
    check(System.getProperty("user.timezone") == null, "the host reads back what it clears");
    AppProperties.clearProperty("late.host.key");
    check(System.getProperty("late.host.key") == null, "an app's clear reaches the host");
    AppProperties.setProperties(kept);
    AppProperties.setProperties(new Properties());
    check("late".equals(System.getProperty("late.host.key")), "the host keeps a key set late");
    check(System.getProperty("app.added.key") == null, "the host does not keep one the app added");
    System.setProperty("host.first.key", "h");
    AppProperties.setProperties(new Properties());
    check("h".equals(System.getProperty("host.first.key")), "a key the host wrote survives the next replacement");
    Properties swapped = System.getProperties();
    swapped.putAll(java.util.Map.of("through.host", "1"));
    check("1".equals(System.getProperty("through.host")), "putAll on what System has");
    check("2".equals(swapped.merge("through.host", "2", (a, b) -> b)) && "2".equals(System.getProperty("through.host")), "merge on it");
    check(swapped.containsValue("2") && swapped.values().contains("2") && swapped.toString().contains("through.host=2"), "reads of all of it");
    AppProperties.setProperties(kept);
    System.clearProperty("through.host");
    System.clearProperty("host.first.key");
    System.clearProperty("late.host.key");
    AppProperties.clearProperty("app.added.key");

    // A cleared http.agent, which apksim makes up where a set lacks it, stays cleared however the set is read.
    AppProperties.setProperties(new Properties());
    check(AppProperties.getProperties().stringPropertyNames().contains("http.agent"), "http.agent listed");
    check(AppProperties.clearProperty("http.agent") != null, "clearing http.agent says what was there");
    Properties cleared = AppProperties.getProperties();
    check(cleared.getProperty("http.agent") == null && !cleared.stringPropertyNames().contains("http.agent")
        && !((Properties) cleared.clone()).containsKey("http.agent"), "a cleared http.agent is not listed");
    check(AppProperties.clearProperty("http.agent") == null, "clearing it again says null");
    AppProperties.setProperties(kept);

    // 10. Streams while another thread writes, and small parts of the contract.
    Properties live = AppProperties.getProperties();
    java.util.concurrent.atomic.AtomicBoolean stop = new java.util.concurrent.atomic.AtomicBoolean();
    Thread writer = new Thread(() -> {
      for (int i = 0; !stop.get(); i++) {
        live.setProperty("churn." + i % 64, "v");
        live.remove("churn." + (i + 32) % 64);
      }
    });
    writer.start();
    try {
      for (int i = 0; i < 3000; i++) {
        live.entrySet().stream().toList();
        live.keySet().stream().toArray();
        live.values().stream().toList();
      }
    } finally {
      stop.set(true);
      writer.join();
    }
    live.setProperty("e.key", "e.val");
    check(live.entrySet().stream().anyMatch(e -> "e.key=e.val".equals(e.toString())), "Entry.toString");
    check(!live.entrySet().contains(new java.util.AbstractMap.SimpleEntry<Object, Object>("absent.key", null)), "contains a null value");
    boolean npe = false;
    try { live.keySet().remove(null); } catch (NullPointerException expected) { npe = true; }
    check(npe, "keySet().remove(null) throws");
    check(!live.remove("os.name", "Linux"), "remove(fixed, value)");
    check(!live.replace("os.name", "Linux", "x"), "replace(fixed, old, new)");
    check(live.compute("os.name", (k, v) -> "x") == null, "compute(fixed)");
    check("Linux".equals(live.computeIfPresent("os.name", (k, v) -> null)), "computeIfPresent(fixed)");
    check("Linux".equals(live.merge("os.name", "x", (a, b) -> b)), "merge(fixed)");
    check(!live.keySet().remove("os.name"), "keySet().remove(fixed)");
    check("Linux".equals(live.getProperty("os.name")) && hostOs.equals(System.getProperty("os.name")), "os.name untouched");

    System.out.println("AppPropertiesCheck: ok");
  }
}
"""


def main():
    jdk = Path(subprocess.check_output(["bash", "-ec", 'ROOT="$PWD"; source scripts/jdk.sh; echo "$JDK"'],
                                      cwd=ROOT, text=True).strip()) / "bin"
    jar = ROOT / "work/apksim.jar"
    with tempfile.TemporaryDirectory() as tmp:
        src = Path(tmp) / "AppPropertiesCheck.java"
        src.write_text(JAVA_TEST)
        subprocess.run([jdk / "javac", "-cp", f"{jar}:{ROOT}/work/runtime/lib/*", "-d", tmp, src], check=True)
        for args in ([], ["--instrument"]):
            subprocess.run([jdk / "java", "-cp", f"{tmp}:{jar}:{ROOT}/work/runtime/lib/*", "dev.apksim.AppPropertiesCheck", *args],
                           check=True)


if __name__ == "__main__":
    main()
