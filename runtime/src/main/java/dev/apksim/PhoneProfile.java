package dev.apksim;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * The simulated phone's identity: an IMEI/MEID and, unless the launch asks for no SIM, one inserted SIM with its own
 * ICCID, IMSI, carrier and phone number. The profile is fictional and deterministic: values a launch does not set are
 * derived from the instance's data slot name (the instance id, or "default" for an ordinary launch), and the same seed
 * gives the same profile in every process, reopen and test. Instances keep the resolved profile in instance.json;
 * one from before this profile existed still gets the same deterministic profile from its slot name.
 *
 * <p>Choices are validated here and in scripts/instance.py (the same messages, so a bad launch exits 2 and a bad
 * instance create/set is refused before anything is saved): IMEI 15 digits with a valid Luhn check digit, MEID 14 hex
 * digits, ICCID 19 or 20 digits (generated with the carrier country's E.164 calling code and a Luhn check digit),
 * IMSI 15 digits beginning with the SIM operator (MCC/MNC), an MCC of 200-799, a 5- or 6-digit operator, a 2-letter
 * country code, and a phone number of digits, spaces, +, -, ( and ).
 *
 * <p>Only JDK types are used here: the Android telephony classes are loaded by {@link PhoneTelephony} when an app
 * actually asks the telephony service, so an ordinary launch that never asks loads none of them.
 */
final class PhoneProfile {
  /** A fictional home carrier: MCC, MNC, ISO country, name and a national phone number mask (# is a digit). */
  record Carrier(String mcc, String mnc, String iso, String name, String numberMask) {}

  static final Carrier[] CARRIERS = {
      new Carrier("310", "990", "us", "Northstar Mobile", "202-555-01##"),
      new Carrier("234", "99", "gb", "Kestrel Wireless", "07700 900###"),
      new Carrier("208", "99", "fr", "Iris Mobile", "01 99 00 ## ##"),
      new Carrier("302", "990", "ca", "Maple Mobile", "416-555-01##"),
      new Carrier("505", "99", "au", "Southern Cross Mobile", "0491 570 ###"),
  };

  static final Set<String> SIM_FIELDS = Set.of("iccid", "imsi", "simOperator", "simOperatorName",
      "simCountryIso", "networkOperator", "networkOperatorName", "networkCountryIso", "phoneNumber");
  static final Set<String> KEYS = Set.of("sim", "imei", "imeiSv", "meid", "phoneType", "iccid", "imsi",
      "simOperator", "simOperatorName", "simCountryIso", "networkOperator", "networkOperatorName",
      "networkCountryIso", "phoneNumber", "networkType");

  /** Common MCCs to their ISO country, so an explicit operator without a country still gets a matching one. */
  private static final Map<String, String> MCC_ISO = Map.ofEntries(
      Map.entry("202", "gr"), Map.entry("204", "nl"), Map.entry("206", "be"), Map.entry("208", "fr"),
      Map.entry("209", "fr"), Map.entry("214", "es"), Map.entry("216", "hu"), Map.entry("222", "it"),
      Map.entry("226", "ro"), Map.entry("228", "ch"), Map.entry("230", "cz"), Map.entry("232", "at"),
      Map.entry("234", "gb"), Map.entry("235", "gb"), Map.entry("238", "dk"), Map.entry("240", "se"),
      Map.entry("242", "no"), Map.entry("244", "fi"), Map.entry("246", "lt"), Map.entry("247", "lv"),
      Map.entry("248", "ee"), Map.entry("250", "ru"), Map.entry("255", "ua"), Map.entry("260", "pl"),
      Map.entry("262", "de"), Map.entry("268", "pt"), Map.entry("270", "lu"), Map.entry("272", "ie"),
      Map.entry("274", "is"), Map.entry("276", "al"), Map.entry("280", "cy"), Map.entry("284", "bg"),
      Map.entry("286", "tr"), Map.entry("293", "si"), Map.entry("294", "mk"), Map.entry("297", "me"),
      Map.entry("302", "ca"), Map.entry("310", "us"), Map.entry("311", "us"), Map.entry("312", "us"),
      Map.entry("313", "us"), Map.entry("314", "us"), Map.entry("315", "us"), Map.entry("316", "us"),
      Map.entry("330", "pr"), Map.entry("334", "mx"), Map.entry("338", "jm"), Map.entry("370", "do"),
      Map.entry("400", "az"), Map.entry("401", "kz"), Map.entry("404", "in"), Map.entry("405", "in"),
      Map.entry("406", "in"), Map.entry("410", "pk"), Map.entry("413", "lk"), Map.entry("414", "mm"),
      Map.entry("416", "jo"), Map.entry("419", "kw"), Map.entry("420", "sa"), Map.entry("424", "ae"),
      Map.entry("425", "il"), Map.entry("426", "bh"), Map.entry("427", "qa"), Map.entry("429", "np"),
      Map.entry("440", "jp"), Map.entry("441", "jp"), Map.entry("450", "kr"), Map.entry("452", "vn"),
      Map.entry("454", "hk"), Map.entry("455", "hk"), Map.entry("456", "kh"), Map.entry("460", "cn"),
      Map.entry("466", "tw"), Map.entry("470", "bd"), Map.entry("472", "mv"), Map.entry("502", "my"),
      Map.entry("505", "au"), Map.entry("510", "id"), Map.entry("515", "ph"), Map.entry("520", "th"),
      Map.entry("525", "sg"), Map.entry("528", "bn"), Map.entry("530", "nz"), Map.entry("602", "eg"),
      Map.entry("603", "dz"), Map.entry("604", "ma"), Map.entry("605", "tn"), Map.entry("620", "gh"),
      Map.entry("621", "ng"), Map.entry("639", "ke"), Map.entry("640", "tz"), Map.entry("655", "za"));

  /** E.164 calling codes for countries whose carriers or explicit country options are common. */
  private static final Map<String, String> COUNTRY_CALLING = Map.ofEntries(
      Map.entry("us", "1"), Map.entry("ca", "1"), Map.entry("gb", "44"), Map.entry("fr", "33"),
      Map.entry("au", "61"), Map.entry("de", "49"), Map.entry("jp", "81"), Map.entry("cn", "86"),
      Map.entry("in", "91"), Map.entry("br", "55"), Map.entry("es", "34"), Map.entry("it", "39"),
      Map.entry("nl", "31"), Map.entry("se", "46"), Map.entry("ch", "41"), Map.entry("sg", "65"),
      Map.entry("hk", "852"), Map.entry("kr", "82"), Map.entry("mx", "52"), Map.entry("nz", "64"),
      Map.entry("za", "27"), Map.entry("ng", "234"), Map.entry("eg", "20"), Map.entry("ae", "971"),
      Map.entry("sa", "966"), Map.entry("il", "972"), Map.entry("tr", "90"), Map.entry("ru", "7"),
      Map.entry("ua", "380"), Map.entry("pl", "48"), Map.entry("cz", "420"), Map.entry("at", "43"),
      Map.entry("be", "32"), Map.entry("dk", "45"), Map.entry("no", "47"), Map.entry("fi", "358"),
      Map.entry("ie", "353"), Map.entry("pt", "351"), Map.entry("gr", "30"), Map.entry("hu", "36"),
      Map.entry("ro", "40"), Map.entry("bg", "359"), Map.entry("hr", "385"), Map.entry("rs", "381"),
      Map.entry("si", "386"), Map.entry("sk", "421"), Map.entry("lt", "370"), Map.entry("lv", "371"),
      Map.entry("ee", "372"), Map.entry("is", "354"), Map.entry("lu", "352"), Map.entry("mt", "356"),
      Map.entry("cy", "357"), Map.entry("al", "355"), Map.entry("mk", "389"), Map.entry("me", "382"),
      Map.entry("ba", "387"));

  private static volatile PhoneProfile current;

  final boolean sim;
  final String imei;
  final String imeiSv;
  final String meid;
  final String phoneType;
  final String iccid;
  final String imsi;
  final String simOperator;
  final String simOperatorName;
  final String simCountryIso;
  final String networkOperator;
  final String networkOperatorName;
  final String networkCountryIso;
  final String phoneNumber;
  final String networkType;
  final int carrierId;
  final int signalDbm;

  private PhoneProfile(boolean sim, String imei, String imeiSv, String meid, String phoneType, String iccid,
      String imsi, String simOperator, String simOperatorName, String simCountryIso, String networkOperator,
      String networkOperatorName, String networkCountryIso, String phoneNumber, String networkType, int carrierId,
      int signalDbm) {
    this.sim = sim;
    this.imei = imei;
    this.imeiSv = imeiSv;
    this.meid = meid;
    this.phoneType = phoneType;
    this.iccid = sim ? iccid : "";
    this.imsi = sim ? imsi : "";
    this.simOperator = sim ? simOperator : "";
    this.simOperatorName = sim ? simOperatorName : "";
    this.simCountryIso = sim ? simCountryIso : "";
    this.networkOperator = sim ? networkOperator : "";
    this.networkOperatorName = sim ? networkOperatorName : "";
    this.networkCountryIso = sim ? networkCountryIso : "";
    this.phoneNumber = sim ? phoneNumber : "";
    this.networkType = networkType;
    this.carrierId = carrierId;
    this.signalDbm = signalDbm;
  }

  /** The running app's profile. */
  static PhoneProfile current() {
    PhoneProfile p = current;
    return p != null ? p : launching();
  }

  /**
   * Reads the launch's options ({@code --phone KEY=VALUE} as -Dapksim.phone.KEY=VALUE, and --no-sim as sim=false) and
   * the seed of this launch. Called before the Application is made and at each test's setup, so a warm launch and a
   * test run see the launch's own values; an invalid value throws IllegalArgumentException (the launcher exits 2).
   */
  static PhoneProfile launching() {
    Map<String, String> opts = new TreeMap<>();
    for (String key : System.getProperties().stringPropertyNames()) {
      if (key.startsWith("apksim.phone.")) opts.put(key.substring("apksim.phone.".length()), System.getProperty(key));
    }
    PhoneProfile p = forSeedAndOptions(seed(), opts);
    current = p;
    return p;
  }

  /** The data slot taken for this launch may be newer than what was known before the Application was made. */
  static void slotTaken() {
    PhoneProfile was = current;
    PhoneProfile now = launching();
    if (was != null && !was.sameAs(now)) DeviceIdentity.applyPhoneProperties();
  }

  private boolean sameAs(PhoneProfile o) {
    return sim == o.sim && imei.equals(o.imei) && imeiSv.equals(o.imeiSv) && meid.equals(o.meid)
        && phoneType.equals(o.phoneType) && iccid.equals(o.iccid) && imsi.equals(o.imsi)
        && simOperator.equals(o.simOperator) && simOperatorName.equals(o.simOperatorName)
        && simCountryIso.equals(o.simCountryIso) && networkOperator.equals(o.networkOperator)
        && networkOperatorName.equals(o.networkOperatorName) && networkCountryIso.equals(o.networkCountryIso)
        && phoneNumber.equals(o.phoneNumber) && networkType.equals(o.networkType);
  }

  /**
   * The seed of an instance: its data slot name (the instance id for an instance), or "default". `--identity-seed` names
   * another slot, the one the data came from.
   */
  static String seed() {
    String of = System.getProperty("apksim.identitySeed");
    if (of != null && !of.isEmpty()) return of;
    String named = System.getProperty("apksim.dataSlot");
    if (named != null && !named.isEmpty()) return named;
    if (System.getProperty("apksim.instrument") != null) return "default";
    String held = Storage.heldSlot();
    return held != null && !held.isEmpty() ? held : "default";
  }

  /** A generated profile for one seed; every field an option does not set is derived from it. */
  static PhoneProfile forSeedAndOptions(String seed, Map<String, String> opts) {
    for (String k : opts.keySet()) {
      if (!KEYS.contains(k)) {
        throw new IllegalArgumentException("unknown --phone field '" + k + "' (known: " + String.join(", ", new ArrayList<>(new java.util.TreeSet<>(KEYS))) + ")");
      }
    }
    PhoneProfile base = generate(seed);
    boolean sim = opts.containsKey("sim") ? parseOnOff("sim", opts.get("sim")) : base.sim;
    if (!sim) {
      for (String k : opts.keySet()) {
        if (SIM_FIELDS.contains(k)) {
          throw new IllegalArgumentException("--phone " + k + " cannot be set with no SIM (sim=false)");
        }
      }
    }
    String imei = base.imei;
    String imeiSv = base.imeiSv;
    String meid = base.meid;
    String phoneType = base.phoneType;
    if (opts.containsKey("imei")) {
      imei = requireText("imei", opts.get("imei"));
      validateImei(imei);
    }
    if (opts.containsKey("imeiSv")) {
      imeiSv = requireText("imeiSv", opts.get("imeiSv"));
      if (!imeiSv.matches("[0-9]{2}")) throw new IllegalArgumentException("imeiSv must be 2 digits (as 01)");
    }
    if (opts.containsKey("meid")) {
      meid = requireText("meid", opts.get("meid")).toUpperCase(Locale.ROOT);
      if (!meid.matches("[0-9A-F]{14}")) throw new IllegalArgumentException("meid must be 14 hexadecimal digits");
    }
    if (opts.containsKey("phoneType")) {
      phoneType = normalizePhoneType(opts.get("phoneType"));
    }
    String networkType = opts.containsKey("networkType") ? normalizeNetworkType(opts.get("networkType")) : base.networkType;
    if (!sim) return new PhoneProfile(false, imei, imeiSv, meid, phoneType, "", "", "", "", "", "", "", "", "", networkType, base.carrierId, base.signalDbm);

    String exSimOp = nonEmpty(opts.get("simOperator"));
    String exNetOp = nonEmpty(opts.get("networkOperator"));
    if (exSimOp != null) validateOperator("simOperator", exSimOp);
    if (exNetOp != null) validateOperator("networkOperator", exNetOp);
    if (exSimOp != null && exNetOp != null && !exSimOp.equals(exNetOp)) {
      throw new IllegalArgumentException("simOperator and networkOperator differ (" + exSimOp + " and " + exNetOp + "); a home network has one operator");
    }
    String exImsi = nonEmpty(opts.get("imsi"));
    if (exImsi != null) validateImsiDigits(exImsi);
    String operator = exSimOp != null ? exSimOp : exNetOp;
    if (operator == null) {
      if (exImsi != null) {
        if (base.simOperator != null && exImsi.startsWith(base.simOperator)) {
          operator = base.simOperator;
        } else {
          String found = null;
          for (Carrier c : CARRIERS) {
            String op = c.mcc() + c.mnc();
            if (exImsi.startsWith(op) && (found == null || op.length() > found.length())) found = op;
          }
          if (found != null) {
            operator = found;
          } else {
            int mcc = Integer.parseInt(exImsi.substring(0, 3));
            boolean threeDigitMnc = (mcc >= 302 && mcc <= 366) || mcc == 376;
            operator = exImsi.substring(0, threeDigitMnc ? 6 : 5);
          }
        }
      } else {
        operator = base.simOperator;
      }
    }
    validateOperator("simOperator", operator);
    Carrier carrier = carrierForOperator(operator);

    String exName = carrierNameOption(opts, "simOperatorName", "networkOperatorName");
    String name = exName != null ? exName
        : carrier != null ? carrier.name()
        : operator.equals(base.simOperator) ? base.simOperatorName : "Fictional Mobile";

    String exIso = isoOption(opts, "simCountryIso", "networkCountryIso");
    String iso = exIso != null ? exIso
        : carrier != null ? carrier.iso()
        : MCC_ISO.getOrDefault(operator.substring(0, 3), base.simCountryIso);

    String iccid = opts.containsKey("iccid") ? requireText("iccid", opts.get("iccid")) : generateIccid(seed, iso);
    validateIccid(iccid);

    String imsi = exImsi != null ? exImsi : operator + digits(seed, "imsi", 15 - operator.length());
    if (!imsi.startsWith(operator)) {
      throw new IllegalArgumentException("imsi must be 15 digits beginning with simOperator " + operator + " (MCC/MNC)");
    }

    String phoneNumber;
    if (opts.containsKey("phoneNumber")) {
      phoneNumber = requireText("phoneNumber", opts.get("phoneNumber"));
      validatePhoneNumber(phoneNumber);
    } else if (carrier != null) {
      phoneNumber = fillMask(seed, carrier.numberMask());
    } else if (operator.equals(base.simOperator)) {
      phoneNumber = base.phoneNumber;
    } else {
      phoneNumber = fillMask(seed, "555-01##");
    }

    String mcc = operator.substring(0, 3);
    String mnc = operator.substring(3);
    return new PhoneProfile(true, imei, imeiSv, meid, phoneType, iccid, imsi, operator, name, iso,
        operator, name, iso, phoneNumber, networkType, carrierId(seed, operator), signalDbm(seed, networkType));
  }

  /** Deterministic fictional profile for [seed]: one catalog carrier and identifiers derived from a SHA-256 stream. */
  static PhoneProfile generate(String seed) {
    byte[] b = digest(seed, "carrier");
    Carrier c = CARRIERS[(b[0] & 0xff) % CARRIERS.length];
    String operator = c.mcc() + c.mnc();
    String tac = "35" + digits(seed, "tac", 6);
    String serial = digits(seed, "imei-serial", 6);
    String imei = tac + serial + luhnCheck(tac + serial);
    int sv = 1 + ((digest(seed, "imei-sv")[0] & 0xff) % 99);
    String imeiSv = String.format(Locale.ROOT, "%02d", sv);
    String meid = "A1" + hex6(seed, "meid");
    String iccid = generateIccid(seed, c.iso());
    String imsi = operator + digits(seed, "imsi", 15 - operator.length());
    String phoneNumber = fillMask(seed, c.numberMask());
    return new PhoneProfile(true, imei, imeiSv, meid, "gsm", iccid, imsi, operator, c.name(), c.iso(),
        operator, c.name(), c.iso(), phoneNumber, "lte", carrierId(seed, operator), signalDbm(seed, "lte"));
  }

  /** The system properties the app, native code and getprop read. Empty values remove a property. */
  Map<String, String> properties() {
    Map<String, String> out = new TreeMap<>();
    out.put("gsm.current.phone-type", phoneType.equals("cdma") ? "2" : "1");
    out.put("persist.radio.multisim.config", "none");
    out.put("gsm.sim.state", sim ? "READY" : "ABSENT");
    out.put("gsm.operator.isroaming", "false");
    out.put("gsm.sim.operator.numeric", sim ? simOperator : "");
    out.put("gsm.sim.operator.alpha", sim ? simOperatorName : "");
    out.put("gsm.sim.operator.iso-country", sim ? simCountryIso : "");
    out.put("gsm.operator.numeric", sim ? networkOperator : "");
    out.put("gsm.operator.alpha", sim ? networkOperatorName : "");
    out.put("gsm.operator.iso-country", sim ? networkCountryIso : "");
    out.put("gsm.network.type", sim ? (networkType.equals("nr") ? "NR" : "LTE") : "");
    return out;
  }

  int mcc() { return Integer.parseInt(simOperator.substring(0, 3)); }
  int mnc() { return Integer.parseInt(simOperator.substring(3)); }
  String mccString() { return simOperator.substring(0, 3); }
  String mncString() { return simOperator.substring(3); }
  int networkTypeInt() { return networkType.equals("nr") ? 20 : 13; }  // TelephonyManager.NETWORK_TYPE_NR / LTE
  int phoneTypeInt() { return phoneType.equals("cdma") ? 2 : 1; }  // TelephonyManager.PHONE_TYPE_CDMA / GSM

  static Carrier carrierForOperator(String operator) {
    for (Carrier c : CARRIERS) if ((c.mcc() + c.mnc()).equals(operator)) return c;
    return null;
  }

  static void validateImei(String imei) {
    if (!imei.matches("[0-9]{15}")) throw new IllegalArgumentException("imei must be 15 digits");
    if (!luhnValid(imei)) throw new IllegalArgumentException("imei must have a valid Luhn check digit: " + imei);
  }

  static void validateIccid(String iccid) {
    if (!iccid.matches("[0-9]{19,20}")) throw new IllegalArgumentException("iccid must be 19 or 20 digits");
  }

  static void validateImsiDigits(String imsi) {
    if (!imsi.matches("[0-9]{15}")) throw new IllegalArgumentException("imsi must be 15 digits");
  }

  static void validateOperator(String name, String operator) {
    if (operator == null || !operator.matches("[0-9]{5,6}")) {
      throw new IllegalArgumentException(name + " must be an MCC and MNC of 5 or 6 digits (MCC 3 digits, MNC 2 or 3)");
    }
    int mcc = Integer.parseInt(operator.substring(0, 3));
    if (mcc < 200 || mcc > 799) {
      throw new IllegalArgumentException(name + " has MCC " + operator.substring(0, 3) + ", outside 200-799");
    }
  }

  static void validatePhoneNumber(String number) {
    if (!number.matches("[0-9+() -]{5,24}") || number.chars().filter(Character::isDigit).count() < 5) {
      throw new IllegalArgumentException("phoneNumber must be 5 to 24 characters of digits, spaces, +, -, ( and ) with at least 5 digits");
    }
  }

  static String normalizePhoneType(String value) {
    String v = value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    if (v.equals("gsm") || v.equals("cdma")) return v;
    throw new IllegalArgumentException("phoneType must be gsm or cdma, not " + value);
  }

  static String normalizeNetworkType(String value) {
    String v = value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    if (v.equals("lte") || v.equals("4g")) return "lte";
    if (v.equals("nr") || v.equals("5g")) return "nr";
    throw new IllegalArgumentException("networkType must be lte or nr (5g), not " + value);
  }

  static boolean luhnValid(String digits) {
    int sum = 0;
    boolean dbl = false;
    for (int i = digits.length() - 1; i >= 0; i--) {
      int d = digits.charAt(i) - '0';
      if (dbl) {
        d *= 2;
        if (d > 9) d -= 9;
      }
      sum += d;
      dbl = !dbl;
    }
    return sum % 10 == 0;
  }

  static char luhnCheck(String payload) {
    int sum = 0;
    boolean dbl = true;
    for (int i = payload.length() - 1; i >= 0; i--) {
      int d = payload.charAt(i) - '0';
      if (dbl) {
        d *= 2;
        if (d > 9) d -= 9;
      }
      sum += d;
      dbl = !dbl;
    }
    return (char) ('0' + ((10 - sum % 10) % 10));
  }

  static byte[] digest(String seed, String field) {
    try {
      return MessageDigest.getInstance("SHA-256")
          .digest(("apksim-phone-v1:" + seed + ":" + field).getBytes(StandardCharsets.UTF_8));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  static String digits(String seed, String field, int n) {
    byte[] b = digest(seed, field);
    StringBuilder s = new StringBuilder(n);
    for (int i = 0; i < n; i++) s.append((char) ('0' + ((b[i % b.length] & 0xff) % 10)));
    return s.toString();
  }

  static String hex6(String seed, String field) {
    byte[] b = digest(seed, field);
    StringBuilder s = new StringBuilder(12);
    for (int i = 0; i < 6; i++) s.append(String.format(Locale.ROOT, "%02X", b[i] & 0xff));
    return s.toString();
  }

  static String fillMask(String seed, String mask) {
    int count = 0;
    for (int i = 0; i < mask.length(); i++) if (mask.charAt(i) == '#') count++;
    String digits = digits(seed, "phone-number", count);
    StringBuilder out = new StringBuilder();
    int at = 0;
    for (int i = 0; i < mask.length(); i++) {
      char c = mask.charAt(i);
      out.append(c == '#' ? digits.charAt(at++) : c);
    }
    return out.toString();
  }

  static int carrierId(String seed, String operator) {
    byte[] b = digest(seed, "carrier-id:" + operator);
    return 1000 + (((b[0] & 0xff) << 8) | (b[1] & 0xff)) % 9000;
  }

  static int signalDbm(String seed, String networkType) {
    byte[] b = digest(seed, "signal:" + networkType);
    return -85 - ((b[0] & 0xff) % 21);
  }

  static String generateIccid(String seed, String iso) {
    String prefix = "89" + COUNTRY_CALLING.getOrDefault(iso, "0");
    String payload = prefix + digits(seed, "iccid", 18 - prefix.length());
    return payload + luhnCheck(payload);
  }

  private static String requireText(String name, String value) {
    if (value == null) throw new IllegalArgumentException("--phone " + name + " needs a value");
    String v = value.trim();
    if (v.isEmpty()) throw new IllegalArgumentException("--phone " + name + " is empty");
    for (int i = 0; i < v.length(); i++) {
      if (Character.isISOControl(v.charAt(i))) throw new IllegalArgumentException("--phone " + name + " has a control character");
    }
    return v;
  }

  private static String nonEmpty(String value) {
    if (value == null) return null;
    String v = value.trim();
    return v.isEmpty() ? null : v;
  }

  private static String carrierNameOption(Map<String, String> opts, String a, String b) {
    String x = nonEmpty(opts.get(a));
    String y = nonEmpty(opts.get(b));
    if (x != null && y != null && !x.equals(y)) throw new IllegalArgumentException(a + " and " + b + " differ");
    String v = x != null ? x : y;
    if (v == null) return null;
    if (v.length() > 64) throw new IllegalArgumentException(a + " is longer than 64 characters");
    for (int i = 0; i < v.length(); i++) {
      if (Character.isISOControl(v.charAt(i))) throw new IllegalArgumentException(a + " has a control character");
    }
    return v;
  }

  private static String isoOption(Map<String, String> opts, String a, String b) {
    String x = nonEmpty(opts.get(a));
    String y = nonEmpty(opts.get(b));
    if (x != null && y != null && !x.equalsIgnoreCase(y)) throw new IllegalArgumentException(a + " and " + b + " differ");
    String v = x != null ? x : y;
    if (v == null) return null;
    if (!v.matches("[A-Za-z]{2}")) throw new IllegalArgumentException(a + " must be a two-letter ISO country code");
    return v.toLowerCase(Locale.ROOT);
  }

  private static boolean parseOnOff(String name, String value) {
    String v = value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    if (v.equals("true") || v.equals("on") || v.equals("yes") || v.equals("1")) return true;
    if (v.equals("false") || v.equals("off") || v.equals("no") || v.equals("0")) return false;
    throw new IllegalArgumentException("--phone " + name + " must be true or false, not " + value);
  }
}
