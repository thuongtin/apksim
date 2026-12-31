package dev.apksim.shellfixture;

import android.app.Activity;
import android.os.Bundle;
import android.util.Log;
import android.system.Os;
import android.system.ErrnoException;
import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

/**
 * Runs programs the ways an app can and prints one line for each on stdout:
 * {@code SHELL name|exit|stdout|stderr}, or {@code SHELL name|IOException|message|}, newlines written as {@code \n}.
 */
public class MainActivity extends Activity {
  private interface Start {
    Process start() throws IOException;
  }

  @Override
  protected void onCreate(Bundle state) {
    super.onCreate(state);
    // Read on the main thread while the script runs: nothing in it may wait for this thread.
    long from = android.os.SystemClock.elapsedRealtime();
    run("mainThread", () -> Runtime.getRuntime().exec(
        new String[] {"sh", "-c", "sleep 0; settings get secure android_id >/dev/null && pm list features"}));
    say("mainThreadTime", "0", String.valueOf(android.os.SystemClock.elapsedRealtime() - from < 10_000), "");
    new Thread(this::commands, "shell-fixture").start();
  }

  private void commands() {
    Runtime r = Runtime.getRuntime();
    File files = getFilesDir();
    try {
      Files.write(new File(files, "note.txt").toPath(), "own file\n".getBytes(StandardCharsets.UTF_8));
    } catch (IOException e) {
      Log.e("ShellFixture", "note", e);
    }
    run("flags", () -> {
      try {
        StringBuilder flags = new StringBuilder(android.os.Build.TYPE);
        for (String name : new String[] {"IS_USER", "IS_USERDEBUG", "IS_ENG"}) {
          flags.append(' ').append(android.os.Build.class.getField(name).getBoolean(null));
        }
        return r.exec(new String[] {"echo", flags.toString()});
      } catch (ReflectiveOperationException e) {
        throw new IOException(e);
      }
    });
    run("id", () -> r.exec("id"));
    run("whoami", () -> new ProcessBuilder("whoami").start());
    run("uname", () -> r.exec("uname -a"));
    run("hostname", () -> r.exec(new String[] {"hostname"}));
    run("users", () -> r.exec(new String[] {"ls", "/Users"}));
    run("root", () -> r.exec("ls /"));
    run("passwd", () -> r.exec("cat /etc/passwd"));
    run("escape", () -> r.exec(new String[] {"sh", "-c", "ls " + files + "/../../../../../../../../../../../Users"}));
    run("otherData", () -> r.exec("ls /data/data/com.android.settings"));
    // getprop and Build are two views of one device: every field has to read the same in both.
    run("build", () -> {
      StringBuilder said = new StringBuilder();
      String[][] fields = {{"ro.build.type", android.os.Build.TYPE}, {"ro.build.tags", android.os.Build.TAGS},
          {"ro.build.fingerprint", android.os.Build.FINGERPRINT}, {"ro.build.display.id", android.os.Build.DISPLAY},
          {"ro.build.id", android.os.Build.ID}, {"ro.product.brand", android.os.Build.BRAND},
          {"ro.product.manufacturer", android.os.Build.MANUFACTURER}, {"ro.product.model", android.os.Build.MODEL},
          {"ro.product.name", android.os.Build.PRODUCT}, {"ro.product.device", android.os.Build.DEVICE},
          {"ro.hardware", android.os.Build.HARDWARE}};
      for (String[] f : fields) {
        String prop = text(r.exec(new String[] {"getprop", f[0]}).getInputStream()).trim();
        boolean same = prop.equals(f[1]) || prop.isEmpty() && f[1].equals(android.os.Build.UNKNOWN);
        if (!same) said.append(f[0]).append(": getprop ").append(prop).append(", Build ").append(f[1]).append("; ");
      }
      return r.exec(new String[] {"echo", said.toString()});
    });
    run("retail", () -> r.exec(new String[] {"sh", "-c",
        "getprop ro.debuggable; getprop ro.secure; getprop ro.adb.secure; getprop ro.build.type; getprop ro.build.tags"}));
    run("systemProperties", () -> {
      try {
        java.lang.reflect.Method get = Class.forName("android.os.SystemProperties").getMethod("get", String.class);
        return r.exec(new String[] {"echo", (String) get.invoke(null, "ro.build.type"), (String) get.invoke(null, "ro.build.tags")});
      } catch (ReflectiveOperationException e) {
        throw new IOException(e);
      }
    });
    // An end that never comes reads as a failure here instead of holding the rest of the script.
    for (String[] words : new String[][] {{"-dv", "time"}, {"-S"}, {"--help"}, {"-d", "-f", "out.log"}, {"-G1M"}, {"-dz"}}) {
      run("logcat " + String.join(" ", words), () -> {
        java.util.List<String> command = new java.util.ArrayList<>(java.util.List.of("logcat"));
        command.addAll(java.util.List.of(words));
        Process p = new ProcessBuilder(command).directory(files).start();
        try {
          if (!p.waitFor(5, TimeUnit.SECONDS)) {
            p.destroy();
            throw new IOException("still runs");
          }
        } catch (InterruptedException e) {
          throw new IOException(e);
        }
        return p;
      });
    }
    run("variables", () -> r.exec(new String[] {"sh", "-c", "echo $HOME $?"}));
    run("substitution", () -> r.exec(new String[] {"sh", "-c", "echo \"$(id)\""}));
    run("backticks", () -> r.exec(new String[] {"sh", "-c", "echo `id`"}));
    run("comment", () -> r.exec(new String[] {"sh", "-c", "echo hi # there"}));
    run("scriptComments", () -> {
      Files.write(new File(files, "comments.sh").toPath(),
          "#!/system/bin/sh\n# it's `not` run: $HOME\necho hi # $(id)\n\n# end".getBytes(StandardCharsets.UTF_8));
      return new ProcessBuilder("sh", "comments.sh").directory(files).start();
    });
    run("commentThenVariable", () -> r.exec(new String[] {"sh", "-c", "# home\necho $HOME"}));
    run("logcat --buffer-size", () -> {
      Process p = r.exec("logcat --buffer-size");
      try {
        if (!p.waitFor(5, TimeUnit.SECONDS)) {
          p.destroy();
          throw new IOException("still runs");
        }
      } catch (InterruptedException e) {
        throw new IOException(e);
      }
      return p;
    });
    run("literals", () -> r.exec(new String[] {"sh", "-c", "echo 'a $b `c` #d' e#f g$"}));
    run("devNull", () -> r.exec("cat /dev/null"));
    run("bigFile", () -> {
      java.io.File big = new java.io.File(files, "big");
      try (java.io.RandomAccessFile f = new java.io.RandomAccessFile(big, "rw")) {
        f.setLength(32 << 20);
      }
      Process p = r.exec(new String[] {"cat", big.getAbsolutePath()});
      try {
        // Still writing: the pipe holds a part of the file and waits for its reader.
        Thread.sleep(500);
      } catch (InterruptedException e) {
        throw new IOException(e);
      }
      boolean alive = p.isAlive();
      int held = p.getInputStream().available();
      long length = p.getInputStream().transferTo(OutputStream.nullOutputStream());
      big.delete();
      return r.exec(new String[] {"echo", alive + " " + (held >= 0 && held <= 1 << 20) + " " + (length == 32 << 20)});
    });
    java.io.File unreadable = new java.io.File(files, "unreadable");
    unreadable.mkdirs();
    unreadable.setReadable(false);
    run("unreadable", () -> r.exec(new String[] {"ls", "unreadable"}, null, files));
    unreadable.setReadable(true);
    unreadable.delete();
    run("reflectedExec", () -> {
      try {
        return (Process) Runtime.class.getMethod("exec", String.class).invoke(r, "id");
      } catch (ReflectiveOperationException e) {
        throw new IOException(e.getCause() == null ? e : e.getCause());
      }
    });
    run("reflectedStart", () -> {
      try {
        return (Process) ProcessBuilder.class.getMethod("start").invoke(new ProcessBuilder("whoami"));
      } catch (ReflectiveOperationException e) {
        throw new IOException(e.getCause() == null ? e : e.getCause());
      }
    });
    run("reflectedPipeline", () -> {
      try {
        java.util.List<?> all = (java.util.List<?>) ProcessBuilder.class.getMethod("startPipeline", java.util.List.class)
            .invoke(null, java.util.List.of(new ProcessBuilder("hostname"), new ProcessBuilder("cat")));
        return (Process) all.get(1);
      } catch (ReflectiveOperationException e) {
        throw new IOException(e.getCause() == null ? e : e.getCause());
      }
    });
    run("reflectedInvoke", () -> {
      try {
        java.lang.reflect.Method invoke = java.lang.reflect.Method.class.getMethod("invoke", Object.class, Object[].class);
        return (Process) invoke.invoke(Runtime.class.getMethod("exec", String.class), r, new Object[] {"id -un"});
      } catch (ReflectiveOperationException e) {
        throw new IOException(e);
      }
    });
    run("serial", () -> r.exec(new String[] {"getprop", "ro.serialno"}));
    run("sdk", () -> r.exec("/system/bin/getprop ro.build.version.sdk", null));
    run("sh", () -> r.exec(new String[] {"sh", "-c", "id; uname"}, null, files));
    run("shPath", () -> new ProcessBuilder("/system/bin/sh", "-c", "echo ok && exit 3").start());
    run("own", () -> r.exec(new String[] {"cat", new File(files, "note.txt").getAbsolutePath()}));
    run("cwd", () -> new ProcessBuilder("cat", "note.txt").directory(files).start());
    run("su", () -> r.exec("su"));
    run("whichSu", () -> r.exec("which su"));
    run("grant", () -> r.exec("pm grant " + getPackageName() + " android.permission.CAMERA"));
    run("control", () -> r.exec("apksim quit"));
    run("merged", () -> new ProcessBuilder("ls", "/nope").redirectErrorStream(true).start());
    Function<ProcessBuilder, Process> reference = b -> {
      try {
        return b.start();
      } catch (IOException e) {
        throw new IllegalStateException(e);
      }
    };
    run("lambda", () -> reference.apply(new ProcessBuilder("hostname")));
    run("redirect", () -> r.exec(
        new String[] {"sh", "-c", "getprop ro.build.version.sdk > sdk.txt; cat sdk.txt; id -u > /dev/null"}, null, files));
    run("shSystem", () -> r.exec(new String[] {"sh", "-c", "/system/bin/uname; /system/bin/echo hi"}));
    run("exitLast", () -> r.exec(new String[] {"sh", "-c", "false; exit"}));
    run("idNames", () -> r.exec("id -un"));
    run("catDash", () -> {
      Process p = new ProcessBuilder("cat", "note.txt", "-").directory(files).start();
      p.getOutputStream().write("typed\n".getBytes(StandardCharsets.UTF_8));
      p.getOutputStream().close();
      return p;
    });
    run("errMerged", () -> {
      Process p = new ProcessBuilder("logcat", "-e", "-d").redirectErrorStream(true).start();
      // Returned at all: it streams. Its error stream ends while it runs.
      int end = p.getErrorStream().read();
      boolean alive = p.isAlive();
      p.destroy();
      System.out.println("SHELL errMergedState|0|" + end + " " + alive + "|");
      return p;
    });
    run("errorsToOutput", () -> r.exec(new String[] {"sh", "-c", "ls /nope 2>&1"}));
    run("errorsDropped", () -> r.exec(new String[] {"sh", "-c", "ls /nope 2>/dev/null"}));
    run("errorsToFile", () -> r.exec(
        new String[] {"sh", "-c", "ls /nope >both.txt 2>&1; cat both.txt; echo to >&2"}, null, files));
    run("errorsOrder", () -> r.exec(new String[] {"sh", "-c", "echo hidden 2>/dev/null >&2; echo moved >ordered.txt >&2; cat ordered.txt"}, null, files));
    run("noRedirect", () -> r.exec(
        new String[] {"sh", "-c", "ls /nope 2>missing/errors || echo recovered"}, null, files));
    java.io.File locked = new java.io.File(files, "locked");
    java.io.File kept = new java.io.File(locked, "kept");
    kept.mkdirs();
    locked.setWritable(false);
    run("rmFails", () -> r.exec(new String[] {"rm", "-r", "locked/kept"}, null, files));
    locked.setWritable(true);
    kept.delete();
    locked.delete();
    run("inputFile", () -> r.exec(
        new String[] {"sh", "-c", "echo from a file >input.txt; cat <input.txt; cat </dev/null; cat <. || echo recovered"}, null, files));
    run("startFails", () -> {
      try {
        new ProcessBuilder("true").directory(files).redirectOutput(new java.io.File(files, "opened.txt"))
            .redirectError(new java.io.File(files, "missing/errors")).start();
      } catch (IOException e) {
        boolean clean = e.getMessage().equals(new java.io.File(files, "missing/errors") + " (No such file or directory)");
        return r.exec(new String[] {"echo", String.valueOf(clean)});
      }
      throw new IOException("it started");
    });
    Log.i("ShellFixture", "for the -c pattern");
    run("logcatPattern", () -> r.exec(new String[] {"sh", "-c", "logcat -d -e -c >found.txt; cat found.txt"},
        null, files));
    run("brokenPipe", () -> {
      java.util.List<Process> both = ProcessBuilder.startPipeline(java.util.List.of(
          new ProcessBuilder("logcat"), new ProcessBuilder("true")));
      Log.i("ShellFixture", "for the broken pipe");
      try {
        if (!both.get(0).waitFor(5, TimeUnit.SECONDS)) throw new IOException("the writer still runs");
      } catch (InterruptedException e) {
        throw new IOException(e);
      }
      return both.get(0);
    });
    stdin(r, "stdin", "echo first\nwhoami\nexit 0\n");
    stdin(r, "stdinStatus", "false\n\n");
    logcat(r, "logcat", "logcat", "-s", "ShellFixture");
    logcat(r, "shLogcat", "sh", "-c", "X=1 exec logcat -s ShellFixture");
    run("pipeline", () -> ProcessBuilder.startPipeline(java.util.List.of(
        new ProcessBuilder("logcat"), new ProcessBuilder("su"))).get(0));
    programs(r, files);
    long left = Thread.getAllStackTraces().keySet().stream().filter(t -> t.getName().equals("apksim-app-exec")).count();
    say("threads", "0", String.valueOf(left), "");
    long pings = Thread.getAllStackTraces().keySet().stream().filter(t -> t.getName().equals("apksim-ping")).count();
    say("pingThreads", "0", String.valueOf(pings), "");
    System.out.println("SHELL done|0||");
  }

  /** ping, df, date, env, grep and chmod, and the pipes, variables and patterns of {@code sh -c}. */
  private void programs(Runtime r, File files) {
    File g = new File(files, "g");
    new File(g, "sub").mkdirs();
    try {
      Files.write(new File(g, "a.txt").toPath(), "alpha\nbeta\nGamma 12\n".getBytes(StandardCharsets.UTF_8));
      Files.write(new File(g, "b.txt").toPath(), "beta two\n".getBytes(StandardCharsets.UTF_8));
      Files.write(new File(g, ".hidden.txt").toPath(), "hidden beta\n".getBytes(StandardCharsets.UTF_8));
      Files.write(new File(g, "sub/c.txt").toPath(), "c beta\n".getBytes(StandardCharsets.UTF_8));
      Files.write(new File(files, "crlf.txt").toPath(), "one\r\ntwo\r\n".getBytes(StandardCharsets.UTF_8));
      Files.write(new File(files, "bytes.txt").toPath(), "\u0111 match\nplain\nxx match \u00e9 match\ntail\n".getBytes(StandardCharsets.UTF_8));
      // Many matches in one line: finding where each starts must not read the line over again.
      byte[] many = new byte[1 << 20];
      java.util.Arrays.fill(many, (byte) 'a');
      Files.write(new File(files, "long.txt").toPath(), many);
      // A byte of no UTF-8 sequence ahead of a match.
      Files.write(new File(files, "raw.txt").toPath(), "xx\u00e9match\n".getBytes(StandardCharsets.ISO_8859_1));
      // Lines long enough that java.util.regex, which recurses for each repetition of a group, runs out of stack.
      Files.write(new File(files, "ab.txt").toPath(), ("ab".repeat(10_000) + "\n").getBytes(StandardCharsets.UTF_8));
      Files.write(new File(files, "deep.txt").toPath(), "ab".repeat(2 << 20).getBytes(StandardCharsets.UTF_8));
    } catch (IOException e) {
      Log.e("ShellFixture", "files", e);
    }
    String[][] scripts = {
        {"pipe", "echo one two | grep -o two"},
        {"pipeStatus", "true | false; echo $?; false | true; echo $?"},
        {"pipeThree", "cat g/a.txt | grep a | grep -c ."},
        {"pipeWaits", "sleep 0 | echo ok"},
        {"pipeClosed", "logcat | grep -m 1 -c ."},
        {"expand", "A=one; echo $A ${A}x \"$A\" '$A' \\$A [$NOPE]"},
        {"split", "B='x  y'; echo $B; echo \"$B\""},
        {"status", "false; echo $?; echo ${?}"},
        {"ownAssignment", "C=1 env | grep ^C="},
        {"notExported", "C=1; env | grep -c ^C="},
        {"exported", "export C=2; env | grep ^C="},
        {"glob", "echo g/*.txt g/?.txt g/[b].txt"},
        {"globQuoted", "echo 'g/*' \"g/*\" g/\\*"},
        {"globQuotedDir", "D=" + g + "; echo \"$D\"/a*.txt \"g/\"b*.txt"},
        {"grepInterval", "grep -E 'a{1,3}' g/a.txt | grep -c 'a\\{1,3\\}'"},
        {"dateNow", "date -u +%s"},
        {"globNone", "echo g/*.zip /Users/* ../../*"},
        {"globPipe", "cat g/[ab].txt | grep -c beta"},
        {"openPipe", "echo a |"},
        {"pipeFirst", "| echo a"},
        {"quote", "echo 'a"},
        {"expansion", "echo ${A:-x}"},
        {"grepNumbers", "grep -n a g/a.txt"},
        {"grepCount", "grep -ic gamma g/a.txt"},
        {"grepExtended", "grep -E '^(al|be)' g/a.txt"},
        {"grepInverted", "grep -v -e alpha -e beta g/a.txt"},
        {"grepOnly", "grep -o '[0-9]\\+' g/a.txt"},
        {"grepContext", "grep -A1 alpha g/a.txt"},
        {"grepTree", "grep -r beta g"},
        {"grepNames", "grep -l beta g/*.txt"},
        {"grepNone", "grep zzz g/a.txt"},
        {"grepMissing", "grep x nope"},
        {"grepOption", "grep -Z a g/a.txt"},
        {"grepLong", "grep --color a g/a.txt"},
        {"grepRegex", "grep '\\(' g/a.txt"},
        {"grepOutside", "grep a /etc/passwd /data/data/com.android.settings/x"},
        {"df", "df /data"},
        {"dfHuman", "df -h"},
        {"dfMissing", "df nope"},
        {"dfOption", "df -Z"},
        {"dateYear", "date +%Y"},
        {"dateEpoch", "date -u -d @0"},
        {"dateFormat", "date -u -d '2026-03-04 05:06:07' '+%F %T %j %s %z %:z %%'"},
        {"dateIso", "date -u -d @0 -Iseconds"},
        {"dateSet", "date -u -s @0"},
        {"dateBad", "date -u -d nonsense"},
        {"dateOption", "date -k"},
        {"env", "env"},
        {"envAlone", "env -i A=b"},
        {"envRuns", "env -i A=1 sh -c 'echo $A'"},
        {"envUnset", "env -u PATH | grep -c ^PATH="},
        {"envOption", "env -q"},
        {"envMissing", "env nope"},
        {"chmod", "echo x > c.sh; chmod 600 c.sh; chmod -v +x c.sh; chmod -v u=rw c.sh; chmod -c 600 c.sh"},
        {"chmodTakes", "chmod 000 c.sh; cat c.sh; echo $?; chmod 600 c.sh; cat c.sh"},
        {"chmodSystem", "chmod 777 /system/bin/sh"},
        {"chmodMissing", "chmod 600 nope"},
        {"chmodMode", "chmod 999 c.sh"},
        {"chmodOperands", "chmod c.sh"},
        {"pingLocal", "ping -c 2 -i 0.2 127.0.0.1"},
        {"pingQuiet", "ping -q -c 1 localhost"},
        {"pingAway", "ping -c 1 -W 1 192.0.2.1"},
        {"pingUnknown", "ping -c 1 nowhere.invalid"},
        {"pingOption", "ping -z 127.0.0.1"},
        {"pingNowhere", "ping"},
        {"pingRange", "ping -c 0 127.0.0.1"},
        {"pingSlow", "ping -c 2 -i 0.2 -W 1 192.0.2.1"},
        {"pingDeadline", "ping -c 5 -i 0.2 -W 10 -w 2 192.0.2.1"},
        {"grepCrlf", "grep -c 'one$' crlf.txt; grep -c 'one.$' crlf.txt"},
        {"pwd", "echo $PWD; cd g; echo \"${PWD}\""},
        {"grepBytes", "grep -b match bytes.txt; grep -bo match bytes.txt; grep -bnH xx bytes.txt;"
            + " grep -b -B1 -A1 plain bytes.txt; grep -bc match bytes.txt; grep -abo match raw.txt"},
        {"grepLongest", "echo xabab | grep -Eo 'a|ab'; echo xabcd | grep -Eo 'x(a|ab)(c|cd)?'; echo ab | grep -Eob 'a$|ab|b'"},
        {"assignSees", "A=one B=$A/two; echo $B; C=$B D=$C echo [$D]; A=x E=$A true; echo $A; F=1 G=$F env | grep '^G='"},
        {"dateModifiers", "date -u -d '2026-03-04 05:06:07' '+%-d %-m %_H %0e %^a %#a %-j %_j %-I %^B %-y %#p %_m,%-z'"},
        {"grepLongLine", "grep -o a long.txt | grep -c .; grep -ob a long.txt | grep -c ."},
        {"grepDeep", "grep -Ec '^(a|b)*$' ab.txt; grep -Exc '(a|b)*' ab.txt; grep -Eo '(a|b)*' ab.txt | grep -c ."},
        {"grepTooDeep", "grep -Ec '^(a|b)*$' deep.txt ab.txt; echo $?"},
        {"grepGreedy", "echo ab | grep -Eo 'a?(ab)?'; echo aab | grep -Eo 'a*(ab)?'; echo abcd | grep -Eo 'a(b)?';"
            + " echo abcd | grep -Eo '(a|ab)(c|bcd)?'; echo ab | grep -o 'a\\?\\(ab\\)\\?'; echo ab | grep -Ewo 'a?(ab)?'"},
        {"grepRest", "echo abcbd | grep -vo b; echo abc | grep -vo '^a'; grep -vnbo ph g/a.txt; grep -vco alpha g/a.txt;"
            + " grep -vxo beta g/a.txt"},
        {"grepRestNone", "echo abc | grep -vo abc; echo $?; echo | grep -vo x; echo $?; echo ab | grep -vo 'x*'; echo $?"}
    };
    for (String[] s : scripts) run("p." + s[0], () -> r.exec(new String[] {"sh", "-c", s[1]}, null, files));
    run("p.grepDeepDirect", () -> r.exec(new String[] {"grep", "-Ec", "^(a|b)*$", "ab.txt"}, null, files));
    run("p.direct", () -> r.exec("ping -c 1 127.0.0.1"));
    run("p.builderEnv", () -> {
      ProcessBuilder b = new ProcessBuilder("env");
      b.environment().put("APP_SET", "yes");
      return b.start();
    });
    run("p.givenEnv", () -> r.exec(new String[] {"env"}, new String[] {"ONLY=this"}));
    run("p.copiedEnv", () -> {
      java.util.List<String> given = new java.util.ArrayList<>(java.util.List.of("MINE=1"));
      System.getenv().forEach((k, v) -> given.add(k + "=" + v));
      return r.exec(new String[] {"env"}, given.toArray(new String[0]));
    });
    run("p.path", () -> r.exec(new String[] {"sh", "-c", "echo $PATH"}));
    // What the app changes in its own environment is its programs' too, and the Mac's PATH it started with is not.
    try {
      Os.setenv("APP_TOKEN", "value", true);
      Os.setenv("PATH", "/data/local/tmp:" + Os.getenv("PATH"), true);
      Os.unsetenv("ANDROID_DATA");
      Os.unsetenv("ANDROID_BOOTLOGO");
    } catch (ErrnoException e) {
      say("p.osEnv", "errno", e.getMessage(), "");
    }
    String changed = "echo \"[$APP_TOKEN] [$ANDROID_DATA] [$ANDROID_BOOTLOGO] $PATH\"";
    run("p.osEnv", () -> r.exec(new String[] {"sh", "-c", changed}));
    run("p.osEnvBuilder", () -> new ProcessBuilder("sh", "-c", changed).start());
    environments();
    try {
      Process p = r.exec("ping -i 0.2 127.0.0.1");
      BufferedReader lines = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8));
      boolean read = lines.readLine() != null && lines.readLine() != null;
      p.destroy();
      boolean ended = p.waitFor(5, TimeUnit.SECONDS);
      say("p.pingStopped", ended ? String.valueOf(p.exitValue()) : "running", "read=" + read, "");
    } catch (Exception e) {
      say("p.pingStopped", e.getClass().getSimpleName(), String.valueOf(e.getMessage()), "");
    }
    // destroy() ends a ping that is still connecting, not just its Process.
    try {
      Process p = r.exec("ping -c 1 -W 60 192.0.2.1");
      BufferedReader lines = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8));
      lines.readLine();  // about to connect, or already told there is no network
      p.destroy();
      say("p.pingDropped", threadsEnd("apksim-app-exec") && threadsEnd("apksim-ping") ? "ended" : "running", "", "");
    } catch (Exception e) {
      say("p.pingDropped", e.getClass().getSimpleName(), String.valueOf(e.getMessage()), "");
    }
    // A nested script made of a variable may be anything: exec() returns before it has ended.
    try {
      Process p = r.exec(new String[] {"sh", "-c", "CMD=logcat; sh -c \"$CMD\""});
      boolean alive = p.isAlive();
      p.destroy();
      say("p.nestedWaits", alive ? "alive" : "ended", "", "");
    } catch (Exception e) {
      say("p.nestedWaits", e.getClass().getSimpleName(), String.valueOf(e.getMessage()), "");
    }
    new File(files, "c.sh").delete();
  }

  /** The map of ProcessBuilder.environment(): the device's environment, and what its edits make of the program's. */
  private void environments() {
    // app-exec-check.py launches with this very value in the Mac's environment.
    String name = "LC_MONETARY", value = "POSIX";
    say("p.envMap", "0", lines(new ProcessBuilder("env").environment()), "");
    run("p.envUntouched", () -> new ProcessBuilder("env").start());
    run("p.envEdited", () -> {
      ProcessBuilder b = new ProcessBuilder("env");
      b.environment().remove("APP_TOKEN");
      b.environment().put(name, value);  // the second call is the same map, edits and all
      return b.start();
    });
    run("p.envCleared", () -> {
      ProcessBuilder b = new ProcessBuilder("env");
      b.environment().clear();
      b.environment().put("A", "b");
      return b.start();
    });
    run("p.envPipeline", () -> {
      ProcessBuilder b = new ProcessBuilder("env");
      b.environment().put(name, value);
      return ProcessBuilder.startPipeline(java.util.List.of(b, new ProcessBuilder("grep", "^" + name + "="))).get(1);
    });
    run("p.envReference", () -> {
      Function<ProcessBuilder, java.util.Map<String, String>> environment = ProcessBuilder::environment;
      ProcessBuilder b = new ProcessBuilder("env");
      environment.apply(b).put(name, value);
      return b.start();
    });
    try {
      ProcessBuilder b = new ProcessBuilder("env");
      @SuppressWarnings("unchecked") java.util.Map<String, String> map =
          (java.util.Map<String, String>) ProcessBuilder.class.getMethod("environment").invoke(b);
      say("p.envReflected", "0", lines(map), "");
    } catch (ReflectiveOperationException e) {
      say("p.envReflected", e.getClass().getSimpleName(), String.valueOf(e.getMessage()), "");
    }
  }

  private static String lines(java.util.Map<String, String> map) {
    StringBuilder out = new StringBuilder();
    map.forEach((k, v) -> out.append(k).append('=').append(v).append('\n'));
    return out.toString();
  }

  private static boolean threadsEnd(String name) throws InterruptedException {
    for (int i = 0; i < 100; i++) {
      if (Thread.getAllStackTraces().keySet().stream().noneMatch(t -> t.getName().equals(name))) return true;
      Thread.sleep(50);
    }
    return false;
  }

  private void run(String name, Start start) {
    try {
      Process p = start.start();
      p.getOutputStream().close();
      String out = text(p.getInputStream());
      String err = text(p.getErrorStream());
      say(name, String.valueOf(p.waitFor()), out, err);
    } catch (IOException e) {
      say(name, "IOException", e.getMessage(), "");
    } catch (Exception e) {
      say(name, e.getClass().getSimpleName(), String.valueOf(e.getMessage()), "");
    }
  }

  /** A shell fed its commands through its stdin, as apps that keep one open do. */
  private void stdin(Runtime r, String name, String script) {
    run(name, () -> {
      Process p = r.exec("sh");
      OutputStream in = p.getOutputStream();
      in.write(script.getBytes(StandardCharsets.UTF_8));
      in.close();
      return p;
    });
  }

  /** A command that never ends by itself: a line is read, then destroy() has to end it and its stream. */
  private void logcat(Runtime r, String name, String... command) {
    try {
      Process p = r.exec(command);
      Log.i("ShellFixture", "marker line");
      BufferedReader lines = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8));
      String line = lines.readLine();
      while (line != null && !line.contains("marker line")) line = lines.readLine();
      boolean alive = p.isAlive();
      boolean early = p.waitFor(100, TimeUnit.MILLISECONDS);
      p.destroy();
      boolean ended = p.waitFor(5, TimeUnit.SECONDS);
      boolean after = p.isAlive();
      say(name, ended ? String.valueOf(p.exitValue()) : "running",
          "read=" + (line != null) + " alive=" + alive + " early=" + early + " ended=" + ended + " after=" + after, "");
    } catch (Exception e) {
      say(name, e.getClass().getSimpleName(), String.valueOf(e.getMessage()), "");
    }
  }

  private static String text(InputStream in) throws IOException {
    return new String(in.readAllBytes(), StandardCharsets.UTF_8);
  }

  private static void say(String name, String exit, String out, String err) {
    System.out.println("SHELL " + name + "|" + exit + "|" + out.replace("\n", "\\n") + "|" + err.replace("\n", "\\n"));
  }
}
