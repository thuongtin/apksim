package dev.apksim.shellfixture;

import android.app.Activity;
import android.os.Bundle;
import android.util.Log;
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
    run("id", () -> r.exec("id"));
    run("whoami", () -> new ProcessBuilder("whoami").start());
    run("uname", () -> r.exec("uname -a"));
    run("hostname", () -> r.exec(new String[] {"hostname"}));
    run("users", () -> r.exec(new String[] {"ls", "/Users"}));
    run("root", () -> r.exec("ls /"));
    run("passwd", () -> r.exec("cat /etc/passwd"));
    run("escape", () -> r.exec(new String[] {"sh", "-c", "ls " + files + "/../../../../../../../../../../../Users"}));
    run("otherData", () -> r.exec("ls /data/data/com.android.settings"));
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
    long left = Thread.getAllStackTraces().keySet().stream().filter(t -> t.getName().equals("apksim-app-exec")).count();
    say("threads", "0", String.valueOf(left), "");
    System.out.println("SHELL done|0||");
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
