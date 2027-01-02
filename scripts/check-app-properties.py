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
import java.util.Properties;

public final class AppPropertiesCheck {
  private static void check(boolean ok, String msg) {
    if (!ok) throw new AssertionError(msg);
  }

  public static void main(String[] args) throws Exception {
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
    check("Linux".equals(AppProperties.clearProperty("os.name")), "clearProperty os.name return");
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
    check("Linux".equals(view.remove("os.name")), "view.remove os.name ignored");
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
        subprocess.run([jdk / "java", "-cp", f"{tmp}:{jar}:{ROOT}/work/runtime/lib/*", "dev.apksim.AppPropertiesCheck"], check=True)


if __name__ == "__main__":
    main()
