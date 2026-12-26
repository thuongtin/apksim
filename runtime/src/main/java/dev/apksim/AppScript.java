package dev.apksim;

/** What an app's sh does not do, found before a script runs so that none of it is printed or run as it is written. */
final class AppScript {
  private AppScript() {}

  /**
   * {@code script} without its comments, by the shell's rule: a {@code #} that starts a word, outside quotes, to the end
   * of its line. A {@code #!} line is one.
   */
  static String uncommented(String script) {
    StringBuilder out = new StringBuilder();
    boolean doubled = false, start = true;
    for (int i = 0; i < script.length(); i++) {
      char c = script.charAt(i);
      if (c == '#' && start) {
        int end = script.indexOf('\n', i);
        i = (end < 0 ? script.length() : end) - 1;
        continue;
      }
      int to = i;
      if (c == '\\') {
        to = Math.min(i + 1, script.length() - 1);
      } else if (c == '\'' && !doubled) {
        int close = script.indexOf('\'', i + 1);
        to = close < 0 ? script.length() - 1 : close;
      } else if (c == '"') {
        doubled = !doubled;
      }
      out.append(script, i, to + 1);
      i = to;
      start = !doubled && " \t\n;&|()<>".indexOf(c) >= 0;
    }
    return out.toString();
  }

  /** The name of the first such thing outside single quotes in an {@link #uncommented} script, or null. */
  static String unsupported(String script) {
    boolean doubled = false;  // inside double quotes, where $ and ` still expand
    for (int i = 0; i < script.length(); i++) {
      char c = script.charAt(i);
      char next = i + 1 < script.length() ? script.charAt(i + 1) : 0;
      if (c == '\\') {
        i++;
      } else if (c == '"') {
        doubled = !doubled;
      } else if (c == '\'' && !doubled) {
        int close = script.indexOf('\'', i + 1);
        i = close < 0 ? script.length() : close;
      } else if (c == '`' || c == '$' && next == '(') {
        return "command substitution";
      } else if (c == '$' && next != 0 && (Character.isLetterOrDigit(next) || "_{?#@*!$-".indexOf(next) >= 0)) {
        return "variables";
      }
    }
    return null;
  }
}
