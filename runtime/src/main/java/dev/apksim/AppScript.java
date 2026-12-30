package dev.apksim;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * The part of sh that an app's script gets (AppExec): words and quoting, {@code ; & && || |}, redirections, {@code $NAME},
 * {@code ${NAME}}, {@code $?}, {@code $$} and file name patterns. A script is read whole before any of it runs, so what
 * is not done (command substitution, positional parameters, subshells, here documents) is said and nothing is printed or
 * run as it is written. Words keep their quoting here and are expanded as their command is about to run.
 */
final class AppScript {
  private AppScript() {}

  /** A script that does not run: its message is what sh says, [status] what it leaves with. */
  static final class Refused extends Exception {
    final int status;

    Refused(String message, int status) {
      super(message, null, false, false);
      this.status = status;
    }
  }

  /** A redirection as written: [path] still quoted, or null with [copy] the descriptor duplicated. */
  record Redirect(int fd, String path, boolean append, int copy) {}

  /** A command as written, and the operator before it: {@code ; && || |}. */
  static final class Command {
    final List<String> words = new ArrayList<>();
    final List<Redirect> redirects = new ArrayList<>();
    String after = ";";

    boolean empty() {
      return words.isEmpty() && redirects.isEmpty();
    }
  }

  private static final Pattern ASSIGNMENT = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*=.*", Pattern.DOTALL);

  static boolean assignment(String raw) {
    return ASSIGNMENT.matcher(raw).matches();
  }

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

  /** The commands of an {@link #uncommented} script. */
  static List<Command> parse(String script) throws Refused {
    List<Command> all = new ArrayList<>();
    Command c = new Command();
    StringBuilder word = new StringBuilder();
    Redirect pending = null;  // a redirection waiting for its file
    int n = script.length();
    for (int i = 0; i <= n; i++) {
      char ch = i < n ? script.charAt(i) : 0;
      boolean blank = ch == ' ' || ch == '\t' || ch == '\r';
      boolean operator = ch == 0 || ";&|<>\n".indexOf(ch) >= 0;
      if (!blank && !operator) {
        if (ch == '(' || ch == ')') throw new Refused("subshells not supported here", 2);
        if (ch == '`') throw new Refused("command substitution not supported here", 2);
        if (ch == '\\') {
          if (i + 1 < n && script.charAt(i + 1) == '\n') i++;  // the line goes on
          else {
            word.append(ch);
            if (i + 1 < n) word.append(script.charAt(++i));
          }
        } else if (ch == '\'') {
          int close = script.indexOf('\'', i + 1);
          if (close < 0) throw new Refused("no closing quote", 1);
          word.append(script, i, close + 1);
          i = close;
        } else if (ch == '"') {
          int j = i + 1;
          while (j < n && script.charAt(j) != '"') {
            if (script.charAt(j) == '\\') j++;
            else if (script.charAt(j) == '`') throw new Refused("command substitution not supported here", 2);
            else if (script.charAt(j) == '$') dollar(script, j);
            j++;
          }
          if (j >= n) throw new Refused("no closing quote", 1);
          word.append(script, i, j + 1);
          i = j;
        } else {
          if (ch == '$') {
            dollar(script, i);
            if (i + 1 < n && script.charAt(i + 1) == '{') {
              int close = script.indexOf('}', i);
              word.append(script, i, close + 1);
              i = close;
              continue;
            }
            if (i + 1 < n && script.charAt(i + 1) == '$') {
              word.append("$$");
              i++;
              continue;
            }
          }
          word.append(ch);
        }
        continue;
      }
      // A digit right before < or > is the descriptor redirected.
      int fd = -1;
      if ((ch == '<' || ch == '>') && word.length() == 1 && Character.isDigit(word.charAt(0))) {
        fd = word.charAt(0) - '0';
        word.setLength(0);
      }
      if (word.length() > 0) {
        if (pending != null) c.redirects.add(new Redirect(pending.fd, word.toString(), pending.append, 0));
        else c.words.add(word.toString());
        pending = null;
        word.setLength(0);
      }
      if (blank) continue;
      if (ch == '<' || ch == '>') {
        if (pending != null) throw unexpected(String.valueOf(ch));
        boolean twice = i + 1 < n && script.charAt(i + 1) == ch;
        if (ch == '<') {
          if (twice) throw new Refused("here documents not supported here", 2);
          if (fd > 0) throw new Refused("redirecting descriptor " + fd + " not supported here", 2);
          pending = new Redirect(0, null, false, 0);
          continue;
        }
        if (fd == 0 || fd > 2) throw new Refused("redirecting descriptor " + fd + " not supported here", 2);
        if (twice) i++;
        if (i + 1 < n && script.charAt(i + 1) == '&') {
          char to = i + 2 < n ? script.charAt(i + 2) : 0;
          if (to != '1' && to != '2') throw unexpected("&");
          c.redirects.add(new Redirect(fd < 0 ? 1 : fd, null, twice, to - '0'));
          i += 2;
        } else {
          pending = new Redirect(fd < 0 ? 1 : fd, null, twice, 0);
        }
        continue;
      }
      // The end of a command.
      if (pending != null) throw unexpected(ch == '\n' || ch == 0 ? "newline" : String.valueOf(ch));
      String next = ";";
      if ((ch == '&' || ch == '|') && i + 1 < n && script.charAt(i + 1) == ch) {
        next = ch == '&' ? "&&" : "||";
        i++;
      } else if (ch == '|') {
        next = "|";
      }
      boolean open = !c.after.equals(";");  // && || | still wait for their command
      if (c.empty()) {
        if (ch == '\n') continue;
        if (ch == 0) {
          if (open) throw unexpected("end of file");
          break;
        }
        if (open || !next.equals(";")) throw unexpected(next);
        continue;
      }
      all.add(c);
      c = new Command();
      c.after = next;
    }
    return all;
  }

  private static Refused unexpected(String what) {
    return new Refused("syntax error: '" + what + "' unexpected", 1);
  }

  /** Throws for what a {@code $} at [i] starts that is not done. */
  private static void dollar(String s, int i) throws Refused {
    char next = i + 1 < s.length() ? s.charAt(i + 1) : 0;
    if (next == '(') throw new Refused("command substitution not supported here", 2);
    if (next == '{') {
      int close = s.indexOf('}', i);
      if (close < 0 || !s.substring(i + 2, close).matches("[A-Za-z_][A-Za-z0-9_]*|\\?|\\$")) {
        throw new Refused("this parameter expansion is not supported here", 2);
      }
    } else if (next != 0 && (next >= '0' && next <= '9' || "#@*!-".indexOf(next) >= 0)) {
      throw new Refused("positional and special parameters are not supported here", 2);
    }
  }

  /**
   * The fields a word as written becomes: quotes removed, {@code $} replaced by what [value] says, and with [split] an
   * unquoted expansion split at blanks. In each field, a character that was quoted is preceded by a backslash, so that
   * only an unquoted {@code * ? [} is a pattern; {@link #literal} takes the backslashes out.
   */
  static List<String> fields(String raw, Function<String, String> value, boolean split) {
    List<String> fields = new ArrayList<>();
    StringBuilder field = new StringBuilder();
    boolean some = false;  // a field exists even when empty: ""
    boolean doubled = false;
    for (int i = 0; i < raw.length(); i++) {
      char c = raw.charAt(i);
      if (c == '\'' && !doubled) {
        int close = raw.indexOf('\'', i + 1);
        for (int j = i + 1; j < close; j++) field.append('\\').append(raw.charAt(j));
        some = true;
        i = close;
      } else if (c == '"') {
        doubled = !doubled;
        some = true;
      } else if (c == '\\' && i + 1 < raw.length()) {
        char next = raw.charAt(i + 1);
        if (doubled && next == '\n') {
          i++;
        } else if (doubled && "$`\"\\".indexOf(next) < 0) {
          field.append("\\\\");
        } else {
          field.append('\\').append(next);
          i++;
        }
      } else if (c == '$') {
        int end = i + 1;
        String name = null;
        if (end < raw.length() && raw.charAt(end) == '{') {
          int close = raw.indexOf('}', end);
          name = raw.substring(end + 1, close);
          end = close + 1;
        } else if (end < raw.length() && (raw.charAt(end) == '?' || raw.charAt(end) == '$')) {
          name = raw.substring(end, ++end);
        } else {
          while (end < raw.length() && (raw.charAt(end) == '_' || raw.charAt(end) < 128 && Character.isLetterOrDigit(raw.charAt(end)))) end++;
          if (end > i + 1) name = raw.substring(i + 1, end);
        }
        if (name == null) {
          field.append("\\$");
          continue;
        }
        String v = value.apply(name);
        i = end - 1;
        if (v == null) continue;
        for (int j = 0; j < v.length(); j++) {
          char x = v.charAt(j);
          if (!doubled && split && (x == ' ' || x == '\t' || x == '\n')) {
            if (some || field.length() > 0) fields.add(field.toString());
            field.setLength(0);
            some = false;
          } else if (doubled || !split || x == '\\') {
            field.append('\\').append(x);
          } else {
            field.append(x);
          }
        }
      } else if (doubled) {
        field.append('\\').append(c);
      } else {
        field.append(c);
      }
    }
    if (some || field.length() > 0 || !split) fields.add(field.toString());
    return fields;
  }

  /** A field of {@link #fields} as the program gets it. */
  static String literal(String field) {
    StringBuilder out = new StringBuilder(field.length());
    for (int i = 0; i < field.length(); i++) {
      if (field.charAt(i) == '\\' && i + 1 < field.length()) i++;
      out.append(field.charAt(i));
    }
    return out.toString();
  }

  /** The names a pattern of one path segment matches, or null for a segment that is no pattern. */
  static Pattern pattern(String segment) {
    StringBuilder regex = new StringBuilder();
    boolean special = false;
    for (int i = 0; i < segment.length(); i++) {
      char c = segment.charAt(i);
      if (c == '\\' && i + 1 < segment.length()) {
        regex.append(Pattern.quote(String.valueOf(segment.charAt(++i))));
      } else if (c == '*') {
        regex.append(".*");
        special = true;
      } else if (c == '?') {
        regex.append('.');
        special = true;
      } else if (c == '[') {
        int j = i + 1;
        if (j < segment.length() && (segment.charAt(j) == '!' || segment.charAt(j) == '^')) j++;
        if (j < segment.length() && segment.charAt(j) == ']') j++;
        while (j < segment.length() && segment.charAt(j) != ']') j++;
        if (j >= segment.length()) {
          regex.append("\\[");
          continue;
        }
        String body = segment.substring(i + 1, j);
        regex.append('[');
        int k = 0;
        if (body.startsWith("!") || body.startsWith("^")) {
          regex.append('^');
          k++;
        }
        for (; k < body.length(); k++) {
          char x = body.charAt(k);
          if (x == '-') regex.append('-');
          else if (x == '\\' && k + 1 < body.length()) regex.append('\\').append(body.charAt(++k));
          else regex.append(Character.isLetterOrDigit(x) ? "" : "\\").append(x);
        }
        regex.append(']');
        special = true;
        i = j;
      } else {
        regex.append(Pattern.quote(String.valueOf(c)));
      }
    }
    if (!special) return null;
    try {
      return Pattern.compile(regex.toString(), Pattern.DOTALL);
    } catch (java.util.regex.PatternSyntaxException e) {
      return null;  // a range backwards, say: the word stays as written
    }
  }
}
