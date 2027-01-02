package dev.apksim;

import dev.apksim.net.Net;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.time.temporal.IsoFields;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import javax.net.SocketFactory;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import org.robolectric.RuntimeEnvironment;

/**
 * {@code ping df date env grep chmod} of the app's own shell (AppExec), as toybox and iputils on a device answer them,
 * from what the simulated device says of itself: nothing of the Mac's disks, environment or files.
 */
final class AppPrograms {
  private AppPrograms() {}

  /** A command line a program does not take: what it says, and the status it leaves. */
  private static final class Usage extends Exception {
    Usage(String message) {
      super(message, null, false, false);
    }
  }

  /** getopt: the options in order with their values, and the other words. */
  private static final class Options {
    final List<Character> flags = new ArrayList<>();
    final List<String> values = new ArrayList<>();  // "" for an option that takes none
    final List<String> operands = new ArrayList<>();

    boolean has(char c) {
      return flags.contains(c);
    }

    String value(char c) {
      int i = flags.lastIndexOf(c);
      return i < 0 ? null : values.get(i);
    }

    /** The options {@code bare} takes alone and those {@code valued} takes with a value; with {@code stop}, up to the first other word. */
    static Options of(List<String> args, String bare, String valued, boolean stop) throws Usage {
      Options o = new Options();
      for (int i = 0; i < args.size(); i++) {
        String a = args.get(i);
        if (a.equals("--")) {
          o.operands.addAll(args.subList(i + 1, args.size()));
          break;
        }
        if (a.length() < 2 || a.charAt(0) != '-') {
          if (stop) {
            o.operands.addAll(args.subList(i, args.size()));
            break;
          }
          o.operands.add(a);
          continue;
        }
        if (a.startsWith("--")) throw new Usage("Unknown option '" + a.substring(2) + "'");
        for (int j = 1; j < a.length(); j++) {
          char c = a.charAt(j);
          if (valued.indexOf(c) >= 0) {
            String v = j + 1 < a.length() ? a.substring(j + 1) : i + 1 < args.size() ? args.get(++i) : null;
            if (v == null) throw new Usage("Missing argument to -" + c);
            o.flags.add(c);
            o.values.add(v);
            break;
          }
          if (bare.indexOf(c) < 0) throw new Usage("Unknown option '" + c + "'");
          o.flags.add(c);
          o.values.add("");
        }
      }
      return o;
    }
  }

  private static int usage(AppExec.Shell sh, String program, Usage u, int status) throws IOException {
    return sh.error(program + ": " + u.getMessage() + " (see \"" + program + " --help\")", status);
  }

  /** Why nothing is at {@code file}, the host file of {@code name}: a folder the app does not see, or no file there. */
  private static String absent(AppExec.Shell sh, String name, Path file) {
    return file == null ? sh.missing(name) : "No such file or directory";
  }

  // ---------------------------------------------------------------- df

  private record Mount(String device, String type, String path) {}

  private static final Mount ROOT = new Mount("/dev/block/dm-0", "erofs", "/");
  private static final Mount DATA = new Mount("/dev/block/dm-6", "f2fs", "/data");
  private static final Mount SHARED = new Mount("/dev/fuse", "fuse", "/storage/emulated");

  /**
   * The simulated device's disk, 128 GB with half of it free (what a beamed app's StatFs says): the figures StatFs
   * otherwise reports are the Mac's own disk's.
   */
  static int df(AppExec.Shell sh, List<String> args) throws IOException {
    Options o;
    try {
      o = Options.of(args, "HPkhia", "t", false);
    } catch (Usage u) {
      return usage(sh, "df", u, 1);
    }
    boolean human = o.has('h') || o.has('H'), inodes = o.has('i'), posix = o.has('P');
    List<Mount> mounts = new ArrayList<>();
    int status = 0;
    if (o.operands.isEmpty()) {
      mounts.add(DATA);
      mounts.add(SHARED);
    }
    for (String f : o.operands) {
      Mount m = mount(sh, f);
      if (m == null) status = sh.error("df: '" + f + "': " + absent(sh, f, sh.file(f)), 1);
      else mounts.add(m);
    }
    String type = o.value('t');
    if (type != null) mounts.removeIf(m -> !m.type.equals(type));
    List<String[]> rows = new ArrayList<>();
    rows.add(new String[] {"Filesystem",
        inodes ? "Inodes" : human ? "Size" : posix ? "1024-blocks" : "1K-blocks",
        inodes ? "IUsed" : "Used",
        inodes ? "IFree" : human ? "Avail" : "Available",
        inodes ? "IUse%" : posix ? "Capacity" : "Use%", "Mounted on"});
    for (Mount m : mounts) {
      long total = ShadowSimStatFs.BEAM_TOTAL * 4;  // in KiB
      if (inodes) total /= 4;
      long used = total / 2, free = total - used;
      long unit = o.has('H') ? 1000 : 1024;
      long bytes = inodes ? 1 : 1024;
      rows.add(new String[] {m.device,
          human ? human(total * bytes, unit) : Long.toString(total),
          human ? human(used * bytes, unit) : Long.toString(used),
          human ? human(free * bytes, unit) : Long.toString(free),
          (used * 100 + used + free - 1) / (used + free) + "%", m.path});
    }
    int[] width = {human ? 15 : 14, 0, 0, 0, 0};
    for (String[] r : rows) for (int i = 0; i < width.length; i++) width[i] = Math.max(width[i], r[i].length());
    for (String[] r : rows) {
      sh.print(String.format("%-" + width[0] + "s %" + width[1] + "s %" + width[2] + "s %" + width[3] + "s %" + width[4] + "s %s\n",
          (Object[]) r));
    }
    return status;
  }

  /** The mount a path of the device's is on, or null where the app sees nothing. */
  private static Mount mount(AppExec.Shell sh, String f) throws IOException {
    String dev = AppExec.deviceName(AdbShell.Paths.normalize(f, sh.cwd()));
    Path host = sh.file(f);
    boolean data = dev.equals("/data") || dev.startsWith("/data/");
    boolean shared = dev.equals("/storage") || dev.startsWith("/storage/") || dev.equals("/mnt");
    if (host != null ? !Files.exists(host)
        : !Set.of("/", "/data", "/data/data", "/storage", "/storage/emulated", "/mnt", "/system", "/system/bin", "/vendor",
            "/product").contains(dev)) {
      return null;
    }
    return shared ? SHARED : data ? DATA : ROOT;
  }

  /** toybox's three digits and a unit. */
  private static String human(long n, long unit) {
    long snap = 0;
    int u = 0;
    for (; Long.toString(n).length() > 3; u++) n = ((snap = n) + unit / 2) / unit;
    String s = Long.toString(n);
    if (u > 0 && s.length() == 1) {
      long whole = snap / unit, rest = snap - whole * unit;
      s = whole + "." + (rest * 100 + unit / 2) / unit / 10;
    }
    if (u == 0) return s;
    char c = " kMGTPE".charAt(u);
    return s + (unit == 1024 ? Character.toUpperCase(c) : c);
  }

  // ---------------------------------------------------------------- date

  static int date(AppExec.Shell sh, List<String> args) throws IOException {
    Options o;
    try {
      // -I takes its resolution only from the same word.
      List<String> words = new ArrayList<>(args);
      words.replaceAll(a -> a.equals("-I") ? "-Id" : a);
      o = Options.of(words, "u", "dDIrs", false);
      if (o.operands.size() > 1) throw new Usage("Max 1 argument");
    } catch (Usage u) {
      return usage(sh, "date", u, 1);
    }
    ZoneId zone = o.has('u') ? ZoneOffset.UTC : java.util.TimeZone.getDefault().toZoneId();
    String format = "%a %b %e %H:%M:%S %Z %Y";
    String iso = o.value('I');
    if (iso != null) {
      int i = iso.isEmpty() ? -1 : "dhmsn".indexOf(iso.charAt(0));
      if (i < 0) return sh.error("date: bad -I: " + iso, 1);
      format = new String[] {"%F", "%FT%H%:z", "%FT%R%:z", "%FT%T%:z", "%FT%T,%N%:z"}[i];
    }
    Instant at = Instant.ofEpochMilli(SimClock.currentTimeMillis());
    String set = o.value('s');
    if (!o.operands.isEmpty()) {
      String operand = o.operands.get(0);
      if (operand.startsWith("+")) format = operand.substring(1);
      else set = operand;
    }
    if (o.value('D') != null) return sh.error("date: -D is not supported here", 1);
    String asked = o.value('d') != null ? o.value('d') : set;
    if (o.value('r') != null) {
      String f = o.value('r');
      Path p = sh.file(f);
      if (p == null || !Files.exists(p)) return sh.error("date: " + f + ": " + absent(sh, f, p), 1);
      at = Files.getLastModifiedTime(p).toInstant();
    }
    if (asked != null) {
      at = parseDate(asked, at, zone);
      if (at == null) return sh.error("date: bad date '" + asked + "'", 1);
    }
    // An app may not set the clock: toybox says so and shows the date it was given.
    int status = 0;
    if (set != null) status = sh.error("date: cannot set date: Operation not permitted", 1);
    sh.print(strftime(format, at.atZone(zone)) + "\n");
    return status;
  }

  private static Instant parseDate(String s, Instant now, ZoneId zone) {
    try {
      if (s.startsWith("@")) {
        return Instant.ofEpochMilli(new java.math.BigDecimal(s.substring(1)).movePointRight(3).longValueExact());
      }
      Matcher m = Pattern.compile("(\\d{4}-\\d\\d-\\d\\d)?(?:(?:^|[ T])(\\d\\d:\\d\\d(?::\\d\\d(?:\\.\\d+)?)?))?").matcher(s);
      if (!m.matches() || m.group(1) == null && m.group(2) == null) return null;
      LocalDate day = m.group(1) == null ? now.atZone(zone).toLocalDate()
          : LocalDate.parse(m.group(1), DateTimeFormatter.ofPattern("uuuu-MM-dd").withResolverStyle(ResolverStyle.STRICT));
      LocalTime time = m.group(2) == null ? LocalTime.MIDNIGHT : LocalTime.parse(m.group(2));
      return LocalDateTime.of(day, time).atZone(zone).toInstant();
    } catch (NumberFormatException | ArithmeticException | DateTimeParseException e) {
      return null;
    }
  }

  /** As a device's (bionic's) strftime, with its modifiers: {@code - _ 0} for a number's padding, {@code ^ #} for case. */
  private static String strftime(String format, ZonedDateTime t) {
    StringBuilder out = new StringBuilder();
    for (int i = 0; i < format.length(); i++) {
      char c = format.charAt(i);
      if (c != '%' || i + 1 == format.length()) {
        out.append(c);
        continue;
      }
      char f = format.charAt(++i);
      char modifier = 0;
      while ("-_0^#".indexOf(f) >= 0 && i + 1 < format.length()) {
        modifier = f;
        f = format.charAt(++i);
      }
      if (f == ':' && i + 1 < format.length() && format.charAt(i + 1) == 'z') {
        i++;
        String z = strftime("%z", t);
        out.append(z, 0, 3).append(':').append(z.substring(3));
        continue;
      }
      if (f >= '0' && f <= '9' && i + 1 < format.length() && format.charAt(i + 1) == 'N') {
        i++;
        out.append(String.format("%09d", t.getNano()), 0, f - '0');
        continue;
      }
      int day = t.getDayOfWeek().getValue(), yday = t.getDayOfYear(), hour12 = (t.getHour() + 11) % 12 + 1;
      int year = t.getYear(), week = t.get(IsoFields.WEEK_BASED_YEAR);
      char m = modifier;
      out.append(switch (f) {
        case 'a' -> cased(DateTimeFormatter.ofPattern("EEE", Locale.US).format(t), m);
        case 'A' -> cased(DateTimeFormatter.ofPattern("EEEE", Locale.US).format(t), m);
        case 'b', 'h' -> cased(DateTimeFormatter.ofPattern("MMM", Locale.US).format(t), m);
        case 'B' -> cased(DateTimeFormatter.ofPattern("MMMM", Locale.US).format(t), m);
        case 'c' -> strftime("%a %b %e %T %Y", t);
        case 'C' -> number(year / 100, '0', 2, m);
        case 'd' -> number(t.getDayOfMonth(), '0', 2, m);
        case 'D', 'x' -> strftime("%m/%d/%y", t);
        case 'e' -> number(t.getDayOfMonth(), ' ', 2, m);
        case 'F' -> strftime("%Y-%m-%d", t);
        case 'g' -> number(week % 100, '0', 2, m);
        // A year's two halves are padded one by one, as bionic writes it.
        case 'G' -> number(week / 100, '0', 2, m) + number(week % 100, '0', 2, m);
        case 'H' -> number(t.getHour(), '0', 2, m);
        case 'I' -> number(hour12, '0', 2, m);
        case 'j' -> number(yday, '0', 3, m);
        case 'k' -> number(t.getHour(), ' ', 2, m);
        case 'l' -> number(hour12, ' ', 2, m);
        case 'm' -> number(t.getMonthValue(), '0', 2, m);
        case 'M' -> number(t.getMinute(), '0', 2, m);
        case 'n' -> "\n";
        case 'N' -> String.format("%09d", t.getNano());
        case 'p' -> cased(t.getHour() < 12 ? "AM" : "PM", m);
        case 'P' -> t.getHour() < 12 ? "am" : "pm";
        case 'r' -> strftime("%I:%M:%S %p", t);
        case 'R' -> strftime("%H:%M", t);
        case 's' -> Long.toString(t.toEpochSecond());
        case 'S' -> number(t.getSecond(), '0', 2, m);
        case 't' -> "\t";
        case 'T', 'X' -> strftime("%H:%M:%S", t);
        case 'u' -> Integer.toString(day);
        case 'U' -> number((yday + 6 - day % 7) / 7, '0', 2, m);
        case 'V' -> number(t.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR), '0', 2, m);
        case 'w' -> Integer.toString(day % 7);
        case 'W' -> number((yday + 6 - (day - 1)) / 7, '0', 2, m);
        case 'y' -> number(year % 100, '0', 2, m);
        case 'Y' -> number(year / 100, '0', 2, m) + number(year % 100, '0', 2, m);
        case 'z' -> {
          int s = t.getOffset().getTotalSeconds(), a = Math.abs(s) / 60;
          yield (s < 0 ? "-" : "+") + number(a / 60 * 100 + a % 60, '0', 4, m);
        }
        case 'Z' -> cased(abbreviation(t), m);
        case '%' -> "%";
        default -> "%" + f;
      });
    }
    return out.toString();
  }

  /** [n] in [width] places filled with [fill], unless a modifier asks for none, blanks or zeros. */
  private static String number(int n, char fill, int width, char modifier) {
    if (modifier == '_') fill = ' ';
    else if (modifier == '0') fill = '0';
    String digits = Integer.toString(n);
    return modifier == '-' ? digits : String.valueOf(fill).repeat(Math.max(0, width - digits.length())) + digits;
  }

  /** A name under {@code ^} (capitals) or {@code #} (each letter's case swapped). */
  private static String cased(String name, char modifier) {
    if (modifier == '^') return name.toUpperCase(Locale.ROOT);
    if (modifier != '#') return name;
    StringBuilder out = new StringBuilder(name.length());
    for (char c : name.toCharArray()) out.append(Character.isUpperCase(c) ? Character.toLowerCase(c) : Character.toUpperCase(c));
    return out.toString();
  }

  /**
   * The zone's abbreviation as a device's tzdata has it ("PST", "+07"): the names at the end of the zone's TZif file,
   * {@code STD offset[DST]}. Where the host has no such file, Java's short name.
   */
  private static String abbreviation(ZonedDateTime t) {
    String id = t.getZone().getId();
    if (t.getZone().equals(ZoneOffset.UTC) || id.equals("UTC")) return "UTC";
    boolean summer = t.getZone().getRules().isDaylightSavings(t.toInstant());
    Path file = Path.of("/usr/share/zoneinfo", id);
    if (file.normalize().startsWith("/usr/share/zoneinfo") && Files.isRegularFile(file)) {
      try {
        String all = Files.readString(file, StandardCharsets.ISO_8859_1).stripTrailing();
        String rule = all.substring(all.lastIndexOf('\n') + 1);
        Matcher m = Pattern.compile("(<[^>]+>|[A-Za-z]+)[-+]?[\\d:]*(<[^>]+>|[A-Za-z]+)?.*").matcher(rule);
        if (m.matches()) {
          String name = summer && m.group(2) != null ? m.group(2) : m.group(1);
          return name.startsWith("<") ? name.substring(1, name.length() - 1) : name;
        }
      } catch (IOException e) {
        // Java's name then
      }
    }
    return java.util.TimeZone.getTimeZone(t.getZone()).getDisplayName(summer, java.util.TimeZone.SHORT, Locale.US);
  }

  // ---------------------------------------------------------------- env

  static int env(AppExec.Shell sh, List<String> args) throws Exception {
    Options o;
    try {
      o = Options.of(args.stream().map(a -> a.equals("-") ? "-i" : a).toList(), "i0", "u", true);
    } catch (Usage u) {
      return usage(sh, "env", u, 125);
    }
    Map<String, String> env = o.has('i') ? new java.util.LinkedHashMap<>() : sh.environment();
    for (int i = 0; i < o.flags.size(); i++) {
      if (o.flags.get(i) == 'u') env.remove(o.values.get(i));
    }
    int n = 0;
    for (; n < o.operands.size() && o.operands.get(n).indexOf('=') >= 0; n++) {
      String a = o.operands.get(n);
      env.put(a.substring(0, a.indexOf('=')), a.substring(a.indexOf('=') + 1));
    }
    if (n < o.operands.size()) return sh.spawn(env, o.operands.subList(n, o.operands.size()));
    for (Map.Entry<String, String> e : env.entrySet()) sh.print(e.getKey() + "=" + e.getValue() + (o.has('0') ? "\0" : "\n"));
    return 0;
  }

  /** The variables named, or all of them; status 1 where one named is not set. */
  static int printenv(AppExec.Shell sh, List<String> args) throws IOException {
    Map<String, String> env = sh.environment();
    if (args.isEmpty()) {
      for (Map.Entry<String, String> e : env.entrySet()) sh.print(e.getKey() + "=" + e.getValue() + "\n");
      return 0;
    }
    int status = 0;
    for (String name : args) {
      String value = env.get(name);
      if (value == null) status = 1;
      else sh.print(value + "\n");
    }
    return status;
  }

  /** The command it is given, at the priority every program here has; without one, that niceness. */
  static int nice(AppExec.Shell sh, List<String> args) throws Exception {
    Options o;
    try {
      o = Options.of(args, "", "n", true);
    } catch (Usage u) {
      return usage(sh, "nice", u, 125);
    }
    if (!o.operands.isEmpty()) return sh.spawn(sh.environment(), o.operands);
    sh.print("0\n");
    return 0;
  }

  // ---------------------------------------------------------------- grep

  private static final class Grep {
    AppExec.Shell sh;
    Options o;
    final List<Pattern> patterns = new ArrayList<>();
    /** Those with a choice in them, where Java's match need not be the longest. */
    final Set<Pattern> choosy = new HashSet<>();
    boolean names, found, failed, printed;
  }

  static int grep(AppExec.Shell sh, List<String> args) throws IOException {
    Grep g = new Grep();
    g.sh = sh;
    try {
      Options o = g.o = Options.of(args, "EFHIabchiLlnoqrRsvwx", "efmABC", false);
      List<String> operands = new ArrayList<>(o.operands);
      List<String> patterns = new ArrayList<>();
      for (int i = 0; i < o.flags.size(); i++) {
        if (o.flags.get(i) == 'e') patterns.addAll(List.of(o.values.get(i).split("\n", -1)));
        if (o.flags.get(i) == 'f') {
          String f = o.values.get(i);
          Path p = sh.readable(f);
          if (p == null || !Files.isRegularFile(p)) return sh.error("grep: " + f + ": " + absent(sh, f, p), 2);
          patterns.addAll(Files.readAllLines(p, StandardCharsets.UTF_8));
        }
      }
      if (!o.has('e') && !o.has('f')) {
        if (operands.isEmpty()) return sh.error("grep: no REGEX", 2);
        patterns.addAll(List.of(operands.remove(0).split("\n", -1)));
      }
      for (char c : new char[] {'m', 'A', 'B', 'C'}) {
        if (o.value(c) != null && !o.value(c).matches("\\d{1,9}")) throw new Usage("not integer: " + o.value(c));
      }
      for (String p : patterns) {
        String regex = o.has('F') ? Pattern.quote(p) : regex(p, o.has('E'));
        // An alternative, an optional part or a group. A literal has none, and [0-9]+ costs no second look.
        boolean choosy = !o.has('F') && (regex.indexOf('|') >= 0 || regex.indexOf('?') >= 0 || regex.indexOf('(') >= 0);
        if (o.has('w')) regex = "(?<![A-Za-z0-9_])(?:" + regex + ")(?![A-Za-z0-9_])";
        try {
          // A line ends at its \n alone: the \r of a CRLF file is a character of it, to `.` and before `$`.
          int flags = Pattern.UNIX_LINES | Pattern.DOTALL | (o.has('i') ? Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE : 0);
          Pattern compiled = Pattern.compile(regex, flags);
          g.patterns.add(compiled);
          if (choosy) g.choosy.add(compiled);
        } catch (PatternSyntaxException e) {
          return sh.error("grep: bad regex '" + p + "': " + e.getDescription(), 2);
        }
      }
      boolean recursive = o.has('r') || o.has('R');
      if (operands.isEmpty()) operands.add(recursive ? "." : "-");
      g.names = !o.has('h') && (o.has('H') || recursive || operands.size() > 1);
      for (String f : operands) {
        if (f.equals("-")) {
          search(g, sh.input(), "(standard input)");
          continue;
        }
        if (AdbShell.Paths.normalize(f, sh.cwd()).equals("/dev/null")) continue;
        Path p = sh.readable(f);
        if (p == null || !Files.exists(p)) {
          fail(g, f, absent(sh, f, p));
        } else if (Files.isDirectory(p)) {
          if (recursive) tree(g, f, p);
          else fail(g, f, "Is a directory");
        } else {
          file(g, f, p);
        }
        if (g.found && o.has('q')) break;
      }
    } catch (Usage u) {
      return usage(sh, "grep", u, 2);
    }
    if (g.found && g.o.has('q')) return 0;
    return g.failed ? 2 : g.found ? 0 : 1;
  }

  private static void fail(Grep g, String name, String why) throws IOException {
    g.failed = true;
    if (!g.o.has('s')) g.sh.error("grep: " + name + ": " + why, 2);
  }

  private static void tree(Grep g, String name, Path dir) throws IOException {
    List<Path> entries;
    try (var s = Files.list(dir)) {
      entries = s.sorted().toList();
    } catch (IOException e) {
      fail(g, name, AppExec.why(e));
      return;
    }
    for (Path e : entries) {
      // A link met on the way is not followed: it may leave the app's folders.
      if (Files.isSymbolicLink(e)) continue;
      String child = (name.endsWith("/") ? name : name + "/") + e.getFileName();
      if (Files.isDirectory(e)) tree(g, child, e);
      else if (Files.isRegularFile(e)) file(g, child, e);
    }
  }

  private static void file(Grep g, String name, Path p) throws IOException {
    try (InputStream s = Files.newInputStream(p)) {
      search(g, s, name);
    } catch (java.nio.file.FileSystemException e) {
      fail(g, name, AppExec.why(e));
    }
  }

  private static void search(Grep g, InputStream from, String name) throws IOException {
    Options o = g.o;
    InputStream in = new BufferedInputStream(from);
    int before = number(o, 'B', number(o, 'C', 0)), after = number(o, 'A', number(o, 'C', 0)), max = number(o, 'm', Integer.MAX_VALUE);
    boolean context = before > 0 || after > 0, counting = o.has('c'), listing = o.has('l') || o.has('L');
    ArrayDeque<Held> held = new ArrayDeque<>();
    long offset = 0;  // of the next line, in bytes
    int count = 0, line = 0, trailing = 0, last = 0;
    boolean binary = false;
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    while (count < max || trailing > 0) {
      bytes.reset();
      int b;
      while ((b = in.read()) >= 0 && b != '\n') {
        binary |= b == 0 && !o.has('a');
        bytes.write(b);
      }
      if (b < 0 && bytes.size() == 0) break;
      line++;
      if (binary && o.has('I')) return;
      byte[] raw = bytes.toByteArray();
      long at = offset;
      offset += raw.length + (b < 0 ? 0 : 1);
      String text = new String(raw, StandardCharsets.UTF_8);
      // With -o -v what is printed is what lies between the matches, and a line with any of that is selected (toybox).
      boolean rest = o.has('o') && o.has('v');
      List<int[]> matches = null;
      if (count < max) {
        try {
          matches = deeply(() -> rest ? between(g, text) : matches(g, text));
        } catch (StackOverflowError e) {
          fail(g, name, "stack overflow matching line " + line);
          return;
        }
      }
      boolean selected = count < max && (matches != null) == (rest || !o.has('v'));
      if (selected) {
        count++;
        g.found = true;
        if (o.has('q') || listing) break;
        if (counting) continue;
        if (binary) {
          g.sh.print("Binary file " + name + " matches\n");
          return;
        }
        if (context && g.printed && (last == 0 || line - held.size() > last + 1)) g.sh.print("--\n");
        int n = line - held.size();
        while (!held.isEmpty()) {
          Held h = held.poll();
          emit(g, name, n++, h.at, '-', h.text);
        }
        if (o.has('o')) {
          if (matches != null) {
            // A byte of no UTF-8 sequence reads as one U+FFFD, which would be written as three.
            boolean exact = !o.has('b') || Arrays.equals(text.getBytes(StandardCharsets.UTF_8), raw);
            long byteAt = at;  // the offset of the character done in text: counted on from match to match
            int done = 0;
            for (int[] m : matches) {
              if (o.has('b')) {
                String ahead = text.substring(done, m[0]);
                byteAt += (exact ? ahead : ahead.replace('\ufffd', '?')).getBytes(StandardCharsets.UTF_8).length;
                done = m[0];
              }
              // An empty line's rest is selected, and nothing of it printed.
              if (m[1] > m[0]) emit(g, name, line, byteAt, ':', text.substring(m[0], m[1]).getBytes(StandardCharsets.UTF_8));
            }
          }
        } else {
          emit(g, name, line, at, ':', raw);
        }
        last = line;
        trailing = after;
      } else if (trailing > 0) {
        if (!counting && !o.has('o')) emit(g, name, line, -1, '-', raw);  // toybox gives these no offset
        last = line;
        trailing--;
      } else if (before > 0) {
        held.add(new Held(raw, at));
        if (held.size() > before) held.poll();
      }
    }
    if (o.has('q')) return;
    if (listing) {
      if (o.has('l') == count > 0) g.sh.print(name + "\n");
    } else if (counting) {
      g.sh.print((g.names ? name + ":" : "") + count + "\n");
    }
  }

  private record Held(byte[] text, long at) {}

  private static void emit(Grep g, String name, int line, long at, char mark, byte[] text) throws IOException {
    g.sh.print((g.names ? name + mark : "") + (g.o.has('n') ? "" + line + mark : "") + (g.o.has('b') && at >= 0 ? "" + at + mark : ""));
    g.sh.out().write(text);
    g.sh.print("\n");
    g.sh.out().flush();
    g.printed = true;
  }

  /** A deeper stack than a thread has, for {@link #deeply}. Reserved, not used up, until a line needs it. */
  private static final long DEEP = 64 << 20;

  /**
   * {@code match}'s answer. java.util.regex calls itself for each repetition of a group, so {@code (a|b)*} runs past a
   * thread's stack on a long line: it runs again on a thread with a deeper one, and what is too deep for that too is the
   * StackOverflowError the caller reports.
   */
  private static List<int[]> deeply(Supplier<List<int[]>> match) throws IOException {
    try {
      return match.get();
    } catch (StackOverflowError e) {
      FutureTask<List<int[]>> again = new FutureTask<>(match::get);
      Thread thread = new Thread(null, again, "apksim-app-grep", DEEP);
      thread.setDaemon(true);
      thread.start();
      try {
        return again.get();
      } catch (InterruptedException stop) {
        Thread.currentThread().interrupt();
        throw new InterruptedIOException();
      } catch (ExecutionException failed) {
        if (failed.getCause() instanceof Error error) throw error;
        throw new IllegalStateException(failed.getCause());
      }
    }
  }

  /** The matched parts of a line, leftmost first, or null where no pattern matches it. */
  private static List<int[]> matches(Grep g, String text) {
    List<Matcher> all = g.patterns.stream().map(p -> p.matcher(text)).toList();
    if (g.o.has('x')) return all.stream().anyMatch(Matcher::matches) ? List.of(new int[] {0, text.length()}) : null;
    List<int[]> found = null;
    for (int from = 0; from <= text.length(); ) {
      int[] m = next(g, all, text, from);
      if (m == null) break;
      if (found == null) found = new ArrayList<>();
      if (!g.o.has('o')) break;
      if (m[1] > m[0]) found.add(m);
      from = m[1] > m[0] ? m[1] : m[1] + 1;
    }
    return found;
  }

  /**
   * What -o -v prints of a line: the parts between the matches, as toybox walks them, or null where there is none. An
   * empty match where it stands takes one character with it.
   */
  private static List<int[]> between(Grep g, String text) {
    List<Matcher> all = g.patterns.stream().map(p -> p.matcher(text)).toList();
    List<int[]> rest = new ArrayList<>();
    int from = 0;
    do {
      int[] m = next(g, all, text, from);
      if (m != null && m[1] == from && from < text.length()) {
        from++;
        continue;
      }
      // -x: a match is the whole of what is left, or none.
      if (g.o.has('x') && m != null && (m[0] != from || m[1] != text.length())) m = null;
      if (m != null && m[0] == from) {
        from = m[1];
        continue;
      }
      int to = m == null ? text.length() : m[0];
      rest.add(new int[] {from, to});
      from = to;
    } while (from < text.length());
    return rest.isEmpty() ? null : rest;
  }

  /** The leftmost of the patterns' matches at or after {@code from}, the longest of those that start there. */
  private static int[] next(Grep g, List<Matcher> all, String text, int from) {
    int start = -1, end = -1;
    for (Matcher m : all) {
      if (!m.find(from) || start >= 0 && m.start() > start) continue;
      int to = g.o.has('o') && g.choosy.contains(m.pattern()) ? longest(m.pattern(), text, m.start(), m.end()) : m.end();
      if (start < 0 || m.start() < start || to > end) {
        start = m.start();
        end = to;
      }
    }
    return start < 0 ? null : new int[] {start, end};
  }

  /** How far past Java's match a longer alternative is looked for, so a long line costs no more than its matches. */
  private static final int LONGER = 256;

  /**
   * Where the longest match at {@code start} ends: POSIX takes it, Java the first alternative that matches
   * (grep -Eo 'a|ab'). {@code end} is where Java's match ends.
   */
  private static int longest(Pattern p, String text, int start, int end) {
    Matcher m = p.matcher(text).useTransparentBounds(true).useAnchoringBounds(false);
    for (int to = Math.min(text.length(), end + LONGER); to > end; to--) {
      if (m.region(start, to).matches()) return to;
    }
    return end;
  }

  private static int number(Options o, char c, int otherwise) {
    return o.value(c) == null ? otherwise : Integer.parseInt(o.value(c));
  }

  private static final Map<String, String> CLASSES = Map.ofEntries(Map.entry("alpha", "\\p{Alpha}"), Map.entry("digit", "\\d"),
      Map.entry("alnum", "\\p{Alnum}"), Map.entry("space", "\\s"), Map.entry("upper", "\\p{Upper}"), Map.entry("lower", "\\p{Lower}"),
      Map.entry("punct", "\\p{Punct}"), Map.entry("xdigit", "\\p{XDigit}"), Map.entry("blank", "\\p{Blank}"),
      Map.entry("cntrl", "\\p{Cntrl}"), Map.entry("print", "\\p{Print}"), Map.entry("graph", "\\p{Graph}"));

  /** A POSIX basic or extended regular expression as Java writes it. */
  private static String regex(String p, boolean extended) {
    StringBuilder out = new StringBuilder();
    boolean start = true;  // of the expression, a group or a branch: * ^ are read by it
    for (int i = 0; i < p.length(); i++) {
      char c = p.charAt(i);
      boolean opens = false;
      if (c == '[') {
        int j = i + 1;
        StringBuilder set = new StringBuilder("[");
        if (j < p.length() && p.charAt(j) == '^') {
          set.append('^');
          j++;
        }
        boolean first = true;
        for (; j < p.length() && (first || p.charAt(j) != ']'); j++, first = false) {
          char x = p.charAt(j);
          int close = x == '[' && p.startsWith("[:", j) ? p.indexOf(":]", j + 2) : -1;
          if (close > 0 && CLASSES.containsKey(p.substring(j + 2, close))) {
            set.append(CLASSES.get(p.substring(j + 2, close)));
            j = close + 1;
          } else if (x == '-') {
            set.append('-');
          } else {
            set.append(Character.isLetterOrDigit(x) ? "" : "\\").append(x);
          }
        }
        if (j >= p.length()) return "[";  // unmatched: Java refuses it too
        out.append(set).append(']');
        i = j;
      } else if (c == '\\') {
        if (i + 1 >= p.length()) return "\\";
        char x = p.charAt(++i);
        if ("(){}|+?".indexOf(x) >= 0) {
          out.append(extended ? "\\" + x : String.valueOf(x));
          opens = !extended && (x == '(' || x == '|');
        } else if ("wWsSbB".indexOf(x) >= 0 || x >= '1' && x <= '9') {
          out.append('\\').append(x);
        } else if (x == '<') {
          out.append("\\b(?=\\w)");
        } else if (x == '>') {
          out.append("\\b(?<=\\w)");
        } else {
          out.append(Pattern.quote(String.valueOf(x)));
        }
      } else if ("(){}|+?".indexOf(c) >= 0) {
        out.append(extended ? String.valueOf(c) : "\\" + c);
        opens = extended && (c == '(' || c == '|');
      } else if (c == '*') {
        out.append(start ? "\\*" : "*");
      } else if (c == '.') {
        out.append('.');
      } else if (c == '^') {
        out.append(extended || start ? "^" : "\\^");
        opens = start;
      } else if (c == '$') {
        out.append(extended || i + 1 == p.length() || p.startsWith("\\)", i + 1) || p.startsWith("\\|", i + 1) ? "$" : "\\$");
      } else {
        out.append(Character.isLetterOrDigit(c) || c == ',' ? "" : "\\").append(c);  // {1,3}
      }
      start = opens;
    }
    return out.toString();
  }

  // ---------------------------------------------------------------- chmod

  static int chmod(AppExec.Shell sh, List<String> args) throws IOException {
    boolean changes = false, verbose = false, quiet = false, recursive = false;
    List<String> operands = new ArrayList<>();
    for (String a : args) {
      // A mode may start with - (chmod -w file): only a word of these letters is options.
      if (a.matches("-[cvfR]+")) {
        changes |= a.contains("c");
        verbose |= a.contains("v");
        quiet |= a.contains("f");
        recursive |= a.contains("R");
      } else if (a.startsWith("--") && a.length() > 2) {
        return usage(sh, "chmod", new Usage("Unknown option '" + a.substring(2) + "'"), 1);
      } else if (!a.equals("--")) {
        operands.add(a);
      }
    }
    if (operands.size() < 2) return usage(sh, "chmod", new Usage("Needs 2 arguments"), 1);
    String mode = operands.get(0);
    if (mode(mode, 0, false) < 0) return sh.error("chmod: bad mode '" + mode + "'", 1);
    int status = 0;
    for (String f : operands.subList(1, operands.size())) {
      Path p = sh.file(f);
      if (p == null || !Files.exists(p)) {
        status = 1;
        if (!quiet) sh.error("chmod: " + f + ": " + absent(sh, f, p), 1);
        continue;
      }
      status |= chmod(sh, f, p, mode, changes, verbose, quiet, recursive);
    }
    return status;
  }

  private static int chmod(AppExec.Shell sh, String name, Path p, String mode, boolean changes, boolean verbose, boolean quiet,
      boolean recursive) throws IOException {
    int status = 0;
    boolean folder = Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS);
    // The shared storage's permissions are the system's, and the app's own are those under its data folder.
    String dev = AppExec.deviceName(AdbShell.Paths.normalize(name, sh.cwd()));
    try {
      if (!dev.startsWith("/data/data/" + AdbShell.pkg() + "/") && !dev.equals("/data/data/" + AdbShell.pkg())) {
        throw new java.nio.file.FileSystemException(name, null, "Operation not permitted");
      }
      int old = bits(Files.getPosixFilePermissions(p));
      int now = mode(mode, old, folder);
      Files.setPosixFilePermissions(p, permissions(now));
      if (verbose || changes && old != now) {
        sh.print(String.format("mode of '%s' %s %04o (%s)\n", name,
            old != now ? String.format("changed from %04o (%s) to", old, letters(old)) : "retained as", now, letters(now)));
      }
    } catch (IOException e) {
      if (!quiet) sh.error("chmod: " + name + ": " + AppExec.why(e), 1);
      status = 1;
    }
    if (recursive && folder) {
      try (var s = Files.list(p)) {
        for (Path e : s.sorted().toList()) {
          if (!Files.isSymbolicLink(e)) {
            status |= chmod(sh, name + "/" + e.getFileName(), e, mode, changes, verbose, quiet, true);
          }
        }
      } catch (IOException e) {
        if (!quiet) sh.error("chmod: " + name + ": " + AppExec.why(e), 1);
        status = 1;
      }
    }
    return status;
  }

  /** toybox's string_to_mode: the mode {@code text} makes of {@code mode}, or -1 for a text that is none. */
  private static int mode(String text, int mode, boolean folder) {
    if (!text.isEmpty() && Character.isDigit(text.charAt(0))) {
      return text.matches("0*[0-7]{1,4}") ? Integer.parseInt(text, 8) : -1;
    }
    int i = 0, n = text.length();
    while (true) {
      int who = 0;
      while (i < n && "ogua".indexOf(text.charAt(i)) >= 0) who |= 1 << "ogua".indexOf(text.charAt(i++));
      int masked = 0;
      if (who == 0) {
        who = 8;
        masked = 0077;  // an app's umask
      }
      while (true) {
        if (i >= n || "=+-".indexOf(text.charAt(i)) < 0) return -1;
        char how = text.charAt(i);
        int what = 0;
        while (++i < n && "xwrstX".indexOf(text.charAt(i)) >= 0) what |= 1 << "xwrstX".indexOf(text.charAt(i));
        if ((what & 32) != 0 && (folder || (mode & 0111) != 0)) what |= 1;
        if (what == 0 && i < n && "ogu".indexOf(text.charAt(i)) >= 0) what = mode >> 3 * "ogu".indexOf(text.charAt(i++)) & 7;
        for (int k = 0; k < 4; k++) {
          for (int j = 0; j < 3; j++) {
            int where = 1 << (3 * k + j);
            if ((masked & where) != 0) continue;
            boolean bit;
            if (k == 3) {
              bit = j == 0 ? (what & 16) != 0 : (what & 8) != 0 && (who & (8 | 1 << j)) != 0;
            } else {
              if ((who & (8 | 1 << k)) == 0) continue;
              bit = (what & 1 << j) != 0;
            }
            if (how == '=' || bit && how == '-') mode &= ~where;
            if (bit && how != '-') mode |= where;
          }
        }
        if (i >= n) return mode;
        if (text.charAt(i) == ',') {
          i++;
          break;
        }
      }
    }
  }

  private static int bits(Set<PosixFilePermission> set) {
    int bits = 0;
    for (PosixFilePermission p : set) bits |= 0400 >> p.ordinal();
    return bits;
  }

  /** The nine permission bits; Java sets no others. */
  private static Set<PosixFilePermission> permissions(int mode) {
    Set<PosixFilePermission> set = EnumSet.noneOf(PosixFilePermission.class);
    for (PosixFilePermission p : PosixFilePermission.values()) {
      if ((mode & 0400 >> p.ordinal()) != 0) set.add(p);
    }
    return set;
  }

  private static String letters(int mode) {
    StringBuilder s = new StringBuilder();
    for (int i = 0; i < 9; i++) s.append((mode & 0400 >> i) != 0 ? "rwx".charAt(i % 3) : '-');
    return s.toString();
  }

  // ---------------------------------------------------------------- ping

  /** The ports a connection is tried on: what a host that answers the Internet has open, or refuses at once. */
  private static final int[] PORTS = {443, 80};
  /**
   * For the device's own DNS servers alone: a network that redirects port 53 to a resolver of its own answers there for
   * any address, a dead one too.
   */
  private static final int[] DNS_PORTS = {443, 80, 53};

  /**
   * iputils' output, from TCP connections made as the app's own are ({@link Net#connect}): an app has no raw or ICMP
   * socket here, and this way offline, airplane mode, latency and loss apply to it as to the app. A refused connection
   * is an answer, and a host that answers ICMP alone does not. No other path to the network than the app's sockets.
   */
  static int ping(AppExec.Shell sh, List<String> args) throws Exception {
    Options o;
    try {
      o = Options.of(args, "qn46", "ciWwst", false);
    } catch (Usage u) {
      return sh.error("ping: invalid option -- " + u.getMessage().replaceAll(".*'(.*)'.*", "'$1'"), 2);
    }
    int count = 0, deadline = 0, size = 56;
    double interval = 1, wait = 10;
    for (int i = 0; i < o.flags.size(); i++) {
      char f = o.flags.get(i);
      String v = o.values.get(i);
      if ("ciWwst".indexOf(f) < 0) continue;
      double n;
      try {
        n = Double.parseDouble(v);
      } catch (NumberFormatException e) {
        return sh.error("ping: invalid argument: '" + v + "'", 1);
      }
      boolean bad = !(n >= 0 && n <= Integer.MAX_VALUE) || f == 'c' && n < 1 || f == 's' && n > 65507 || f == 't' && n > 255;
      if (bad) return sh.error("ping: invalid argument: '" + v + "': out of range", 1);
      if (f == 'c') count = (int) n;
      else if (f == 'i') interval = n;
      else if (f == 'W') wait = n;
      else if (f == 'w') deadline = (int) n;
      else if (f == 's') size = (int) n;
    }
    // Less than 2 ms between packets is for root alone, as on a device.
    if (interval < 0.002) return sh.error("ping: cannot flood, minimal interval for user must be >= 2 ms, use -i 0.002 (or higher)", 2);
    if (o.operands.size() != 1) return sh.error("ping: usage error: Destination address required", 1);
    android.app.Application app = (android.app.Application) RuntimeEnvironment.application;
    if (app != null && app.checkSelfPermission(android.Manifest.permission.INTERNET)
        != android.content.pm.PackageManager.PERMISSION_GRANTED) {
      return sh.error("ping: socket: Operation not permitted", 2);
    }
    String host = o.operands.get(0);
    boolean literal = host.matches("[0-9.]+") || host.indexOf(':') >= 0;
    // A replayed session has no network of its own.
    boolean down = Net.offline() || Net.replaying();
    InetAddress address = null;
    if (literal || host.equals("localhost") || !down) {
      try {
        for (InetAddress a : InetAddress.getAllByName(host)) {
          if (o.has('4') && !(a instanceof Inet4Address) || o.has('6') && !(a instanceof Inet6Address)) continue;
          if (address == null || a instanceof Inet4Address && !(address instanceof Inet4Address)) address = a;
        }
      } catch (UnknownHostException e) {
        // said below
      }
    }
    if (address == null) return sh.error("ping: unknown host " + host, 2);
    boolean loopback = address.isLoopbackAddress();
    if (down && !loopback) return sh.error("ping: connect: Network is unreachable", 2);
    String ip = address.getHostAddress();
    sh.print(address instanceof Inet4Address ? "PING " + host + " (" + ip + ") " + size + "(" + (size + 28) + ") bytes of data.\n"
        : "PING " + host + "(" + ip + ") " + size + " data bytes\n");
    sh.out().flush();
    int[] ports = dnsServer(app, address) ? DNS_PORTS : PORTS;
    long began = System.nanoTime();
    long end = deadline > 0 ? began + deadline * 1_000_000_000L : Long.MAX_VALUE;
    int sent = 0, received = 0;
    double min = Double.MAX_VALUE, max = 0, sum = 0, squares = 0;
    while (!sh.killed() && (count == 0 || sent < count) && System.nanoTime() < end) {
      long t0 = System.nanoTime();
      sent++;
      double ms = -1;
      if (loopback) {
        ms = 0.05;
      } else if (!Net.offline()) {
        long left = Math.max(1, Math.min((long) (wait * 1000), (end - t0) / 1_000_000));
        Answer answer = first(sh, address, ports, (int) Math.min(left, Integer.MAX_VALUE));
        if (answer != null) {
          ms = answer.ms();
          ports = new int[] {answer.port()};  // the later packets ask where one was heard
        }
      }
      if (ms >= 0) {
        received++;
        min = Math.min(min, ms);
        max = Math.max(max, ms);
        sum += ms;
        squares += ms * ms;
        if (!o.has('q')) {
          String time = ms >= 100 ? String.format(Locale.US, "%.0f", ms) : ms >= 10 ? String.format(Locale.US, "%.1f", ms)
              : ms >= 1 ? String.format(Locale.US, "%.2f", ms) : String.format(Locale.US, "%.3f", ms);
          sh.print((size + 8) + " bytes from " + ip + ": icmp_seq=" + sent + " ttl=64 time=" + time + " ms\n");
        }
      }
      sh.out().flush();
      if (count != 0 && sent >= count) break;
      long next = Math.min(t0 + (long) (interval * 1e9), end);
      long nap = next - System.nanoTime();
      if (nap > 0) Thread.sleep(nap / 1_000_000, (int) (nap % 1_000_000));
    }
    if (sh.killed()) return 143;
    sh.print("\n--- " + host + " ping statistics ---\n");
    sh.print(sent + " packets transmitted, " + received + " received, " + (sent == 0 ? 0 : (sent - received) * 100 / sent)
        + "% packet loss, time " + (System.nanoTime() - began) / 1_000_000 + "ms\n");
    if (received > 0) {
      double avg = sum / received;
      sh.print(String.format(Locale.US, "rtt min/avg/max/mdev = %.3f/%.3f/%.3f/%.3f ms\n", min, avg, max,
          Math.sqrt(Math.max(0, squares / received - avg * avg))));
    }
    return received > 0 ? 0 : 1;
  }

  /** Whether the app's network names [address] as one of its DNS servers. */
  private static boolean dnsServer(android.app.Application app, InetAddress address) {
    android.net.ConnectivityManager cm = app == null ? null : app.getSystemService(android.net.ConnectivityManager.class);
    android.net.LinkProperties link = cm == null ? null : cm.getLinkProperties(cm.getActiveNetwork());
    return link != null && link.getDnsServers().contains(address);
  }

  /** The port that answered, and how long it took to. */
  private record Answer(int port, double ms) {}

  /**
   * The first of [ports] to answer within [timeout] ms, one deadline for them all, or null. A port is given a head start
   * over the next one, so that a host that answers at once is asked on one port; the connections still open when one
   * answers are closed, and their threads have ended when this returns.
   */
  private static Answer first(AppExec.Shell sh, InetAddress address, int[] ports, int timeout) throws Exception {
    long now = System.nanoTime(), end = now + timeout * 1_000_000L, next = now;
    long headStart = Math.min(1000, Math.max(1, timeout / 4)) * 1_000_000L;
    var answers = new LinkedBlockingQueue<Answer>();
    Set<Socket> open = ConcurrentHashMap.newKeySet();
    AtomicBoolean over = new AtomicBoolean();
    List<Thread> threads = new ArrayList<>();
    int heard = 0;
    try {
      while (heard < ports.length && (now = System.nanoTime()) < end) {
        if (threads.size() < ports.length && (threads.size() == heard || now >= next)) {
          int port = ports[threads.size()];
          int left = (int) Math.max(1, (end - now) / 1_000_000);
          Thread t = new Thread(() -> {
            double ms = -1;
            try {
              ms = probe(sh, address, port, left, open, over);
            } catch (IOException e) {
              // no socket: no answer on this port
            } finally {
              answers.add(new Answer(port, ms));
            }
          }, "apksim-ping");
          t.setDaemon(true);
          t.start();
          threads.add(t);
          next = now + headStart;
        }
        Answer a = answers.poll((threads.size() < ports.length ? Math.min(next, end) : end) - now, TimeUnit.NANOSECONDS);
        if (a == null) continue;
        if (a.ms() >= 0) return a;
        heard++;
      }
      return null;
    } finally {
      over.set(true);
      for (Socket s : open) {
        try {
          s.close();
        } catch (IOException ignored) {
          // it is going away anyway
        }
      }
      threads.forEach(Thread::interrupt);  // latency is a sleep
      boolean interrupted = false;
      for (Thread t : threads) {
        while (t.isAlive()) {
          try {
            t.join();
          } catch (InterruptedException e) {
            interrupted = true;
          }
        }
      }
      if (interrupted) Thread.currentThread().interrupt();
    }
  }

  /** The milliseconds a connection took to be answered, or -1 for none. */
  private static double probe(AppExec.Shell sh, InetAddress address, int port, int timeout, Set<Socket> open,
      AtomicBoolean over) throws IOException {
    long t0 = System.nanoTime();
    try (Socket s = Net.createSocket(SocketFactory.getDefault())) {
      sh.hold(s);  // destroy() closes it: an interrupt does not end a connect
      try {
        open.add(s);
        if (over.get()) return -1;
        Net.connect(s, new InetSocketAddress(address, port), timeout);
      } finally {
        sh.release(s);
      }
    } catch (SocketTimeoutException e) {
      return -1;
    } catch (ConnectException e) {
      if (e.getMessage() == null || !e.getMessage().toLowerCase(Locale.ROOT).contains("refused")) return -1;
    } catch (IOException e) {
      return -1;
    }
    return (System.nanoTime() - t0) / 1e6;
  }
}
