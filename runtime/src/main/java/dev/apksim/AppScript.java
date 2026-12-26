package dev.apksim;

/** What an app's sh does not do, found before a script runs so that none of it is printed or run as it is written. */
final class AppScript {
  private AppScript() {}

  /** The name of the first such thing outside single quotes, or null. */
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
      } else if (c == '#' && !doubled && (i == 0 || " \t\n;&|()".indexOf(script.charAt(i - 1)) >= 0)) {
        return "comments";
      }
    }
    return null;
  }
}
