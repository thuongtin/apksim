package dev.apksim;

import java.util.ArrayList;
import java.util.List;

/**
 * logcat's words as its getopt_long reads them, one option or value each: {@code -dv time} is {@code -d -v time},
 * {@code -t5} is {@code -t 5} and {@code --regex=x} is {@code --regex x}. Read bundled, {@code -dv} was no option at all,
 * and a command that should have ended streamed for ever.
 */
final class LogcatOptions {
  private LogcatOptions() {}

  private static final String FLAGS = "BcdDghLpQsS", VALUED = "befGmnPrtTv";

  private static final List<String> LONG_VALUED = List.of("--buffer", "--file", "--format", "--max-count", "--pid",
      "--regex", "--rotate-count", "--rotate-kbytes", "--uid");

  /** A letter logcat has no option for stays in a word of its own, {@code -x}, for the caller to refuse. */
  static List<String> split(List<String> words) {
    List<String> out = new ArrayList<>();
    for (int i = 0; i < words.size(); i++) {
      String w = words.get(i);
      if (w.startsWith("--")) {
        int equals = w.indexOf('=');
        String name = equals < 0 ? w : w.substring(0, equals);
        if (equals >= 0) {
          // Two options whose value is optional: without one they read what is set, with one they set it.
          out.add(name.equals("--buffer-size") ? "-G" : name.equals("--prune") ? "-P" : name);
          out.add(w.substring(equals + 1));
        } else {
          // Without its value --buffer-size prints the sizes, as -g does.
          out.add(w.equals("--buffer-size") ? "-g" : w);
          if (LONG_VALUED.contains(w) && i + 1 < words.size()) out.add(words.get(++i));
        }
        continue;
      }
      if (w.length() < 2 || w.charAt(0) != '-') {
        out.add(w);
        continue;
      }
      for (int j = 1; j < w.length(); j++) {
        char c = w.charAt(j);
        out.add("-" + c);
        if (VALUED.indexOf(c) >= 0) {
          if (j + 1 < w.length()) out.add(w.substring(j + 1));
          else if (i + 1 < words.size()) out.add(words.get(++i));
          break;
        }
        if (FLAGS.indexOf(c) < 0) break;
      }
    }
    return out;
  }

  /** The options of {@link #split} words, without the values: {@code -e -c} clears nothing. */
  static List<String> options(List<String> words) {
    List<String> split = split(words), options = new ArrayList<>();
    for (int i = 0; i < split.size(); i++) {
      String w = split.get(i);
      options.add(w);
      if (w.length() == 2 && w.charAt(0) == '-' && VALUED.indexOf(w.charAt(1)) >= 0 || LONG_VALUED.contains(w)) i++;
    }
    return options;
  }
}
