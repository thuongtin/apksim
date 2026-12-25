"""The simulated phone identity shared by `apksim instance` and the runtime's PhoneProfile.java.

The algorithm, catalog and validation rules are kept in step with runtime/src/main/java/dev/apksim/PhoneProfile.java:
a profile generated here for an instance id is the same one the runtime derives from that data slot when an old
instance has no saved phone field. A profile is fictional and deterministic; see docs/phone-identity.md.
"""
import hashlib
import re

KEYS = ("sim", "imei", "imeiSv", "meid", "phoneType", "iccid", "imsi", "simOperator", "simOperatorName",
        "simCountryIso", "networkOperator", "networkOperatorName", "networkCountryIso", "phoneNumber", "networkType")
SIM_FIELDS = ("iccid", "imsi", "simOperator", "simOperatorName", "simCountryIso", "networkOperator",
              "networkOperatorName", "networkCountryIso", "phoneNumber")
CARRIERS = (
    ("310", "990", "us", "Northstar Mobile", "202-555-01##"),
    ("234", "99", "gb", "Kestrel Wireless", "07700 900###"),
    ("208", "99", "fr", "Iris Mobile", "01 99 00 ## ##"),
    ("302", "990", "ca", "Maple Mobile", "416-555-01##"),
    ("505", "99", "au", "Southern Cross Mobile", "0491 570 ###"),
)
MCC_ISO = {
    "202": "gr", "204": "nl", "206": "be", "208": "fr", "209": "fr", "214": "es", "216": "hu", "222": "it",
    "226": "ro", "228": "ch", "230": "cz", "232": "at", "234": "gb", "235": "gb", "238": "dk", "240": "se",
    "242": "no", "244": "fi", "246": "lt", "247": "lv", "248": "ee", "250": "ru", "255": "ua", "260": "pl",
    "262": "de", "268": "pt", "270": "lu", "272": "ie", "274": "is", "276": "al", "280": "cy", "284": "bg",
    "286": "tr", "293": "si", "294": "mk", "297": "me", "302": "ca", "310": "us", "311": "us", "312": "us",
    "313": "us", "314": "us", "315": "us", "316": "us", "330": "pr", "334": "mx", "338": "jm", "370": "do",
    "400": "az", "401": "kz", "404": "in", "405": "in", "406": "in", "410": "pk", "413": "lk", "414": "mm",
    "416": "jo", "419": "kw", "420": "sa", "424": "ae", "425": "il", "426": "bh", "427": "qa", "429": "np",
    "440": "jp", "441": "jp", "450": "kr", "452": "vn", "454": "hk", "455": "hk", "456": "kh", "460": "cn",
    "466": "tw", "470": "bd", "472": "mv", "502": "my", "505": "au", "510": "id", "515": "ph", "520": "th",
    "525": "sg", "528": "bn", "530": "nz", "602": "eg", "603": "dz", "604": "ma", "605": "tn", "620": "gh",
    "621": "ng", "639": "ke", "640": "tz", "655": "za",
}
COUNTRY_CALLING = {
    "us": "1", "ca": "1", "gb": "44", "fr": "33", "au": "61", "de": "49", "jp": "81", "cn": "86",
    "in": "91", "br": "55", "es": "34", "it": "39", "nl": "31", "se": "46", "ch": "41", "sg": "65",
    "hk": "852", "kr": "82", "mx": "52", "nz": "64", "za": "27", "ng": "234", "eg": "20", "ae": "971",
    "sa": "966", "il": "972", "tr": "90", "ru": "7", "ua": "380", "pl": "48", "cz": "420", "at": "43",
    "be": "32", "dk": "45", "no": "47", "fi": "358", "ie": "353", "pt": "351", "gr": "30", "hu": "36",
    "ro": "40", "bg": "359", "hr": "385", "rs": "381", "si": "386", "sk": "421", "lt": "370", "lv": "371",
    "ee": "372", "is": "354", "lu": "352", "mt": "356", "cy": "357", "al": "355", "mk": "389", "me": "382",
    "ba": "387",
}



def _ascii_digits(value):
    return bool(value) and all("0" <= c <= "9" for c in value)


def _trim(value):
    """Java String.trim(): strip leading and trailing characters at or below U+0020."""
    left, right = 0, len(value)
    while left < right and ord(value[left]) <= 0x20:
        left += 1
    while right > left and ord(value[right - 1]) <= 0x20:
        right -= 1
    return value[left:right]


def _is_control(ch):
    """Java Character.isISOControl(char): C0, DEL and C1 control characters."""
    n = ord(ch)
    return n <= 0x1F or 0x7F <= n <= 0x9F


def _utf16_len(value):
    """Java String.length(): UTF-16 code units."""
    return len(value.encode("utf-16-le")) // 2


class Invalid(ValueError):
    pass


def _digest(seed, field):
    return hashlib.sha256(f"apksim-phone-v1:{seed}:{field}".encode()).digest()


def _digits(seed, field, n):
    b = _digest(seed, field)
    return "".join(str(x % 10) for x in b[:n])


def _hex6(seed, field):
    return "".join(f"{x:02X}" for x in _digest(seed, field)[:6])


def _luhn_check(payload):
    total, dbl = 0, True
    for ch in reversed(payload):
        d = ord(ch) - 48
        if dbl:
            d *= 2
            if d > 9:
                d -= 9
        total += d
        dbl = not dbl
    return str((10 - total % 10) % 10)


def _luhn_valid(digits):
    total, dbl = 0, False
    for ch in reversed(digits):
        d = ord(ch) - 48
        if dbl:
            d *= 2
            if d > 9:
                d -= 9
        total += d
        dbl = not dbl
    return total % 10 == 0


def _fill_mask(seed, mask):
    ds = _digits(seed, "phone-number", mask.count("#"))
    it = iter(ds)
    return "".join(next(it) if c == "#" else c for c in mask)


def _carrier(operator):
    for c in CARRIERS:
        if c[0] + c[1] == operator:
            return c
    return None


def _signal_dbm(seed, network_type):
    return -85 - (_digest(seed, "signal:" + network_type)[0] % 21)


def iccid_prefix(iso):
    return "89" + COUNTRY_CALLING.get(iso, "0")


def generate_iccid(seed, iso):
    prefix = iccid_prefix(iso)
    payload = prefix + _digits(seed, "iccid", 18 - len(prefix))
    return payload + _luhn_check(payload)


def generate(seed):
    b = _digest(seed, "carrier")
    mcc, mnc, iso, name, mask = CARRIERS[b[0] % len(CARRIERS)]
    operator = mcc + mnc
    tac = "35" + _digits(seed, "tac", 6)
    serial = _digits(seed, "imei-serial", 6)
    imei = tac + serial + _luhn_check(tac + serial)
    sv = 1 + (_digest(seed, "imei-sv")[0] % 99)
    return {
        "sim": True,
        "imei": imei,
        "imeiSv": f"{sv:02d}",
        "meid": "A1" + _hex6(seed, "meid"),
        "phoneType": "gsm",
        "iccid": generate_iccid(seed, iso),
        "imsi": operator + _digits(seed, "imsi", 15 - len(operator)),
        "simOperator": operator,
        "simOperatorName": name,
        "simCountryIso": iso,
        "networkOperator": operator,
        "networkOperatorName": name,
        "networkCountryIso": iso,
        "phoneNumber": _fill_mask(seed, mask),
        "networkType": "lte",
    }


def _text(name, value):
    if not isinstance(value, str):
        raise Invalid(f"{name} must be text")
    v = _trim(value)
    if not v:
        raise Invalid(f"{name} is empty")
    if any(_is_control(c) for c in v):
        raise Invalid(f"{name} has a control character")
    return v


def _non_empty(value):
    if value is None:
        return None
    v = _trim(value)
    return v or None


def _parse_sim(value):
    if isinstance(value, bool):
        return value
    if not isinstance(value, str):
        raise Invalid("sim must be true or false")
    v = _trim(value).lower()
    if v in ("true", "on", "yes", "1"):
        return True
    if v in ("false", "off", "no", "0"):
        return False
    raise Invalid(f"sim must be true or false, not {value!r}")


def _validate_operator(name, op):
    if not isinstance(op, str) or not (5 <= len(op) <= 6) or not _ascii_digits(op):
        raise Invalid(f"{name} must be an MCC and MNC of 5 or 6 digits (MCC 3 digits, MNC 2 or 3)")
    mcc = int(op[:3])
    if not 200 <= mcc <= 799:
        raise Invalid(f"{name} has MCC {op[:3]}, outside 200-799")


def _validate_imei(imei):
    if not isinstance(imei, str) or len(imei) != 15 or not _ascii_digits(imei):
        raise Invalid("imei must be 15 digits")
    if not _luhn_valid(imei):
        raise Invalid(f"imei must have a valid Luhn check digit: {imei}")


def _validate_phone_number(value):
    if not isinstance(value, str) or not re.fullmatch(r"[0-9+() -]{5,24}", value) or sum("0" <= c <= "9" for c in value) < 5:
        raise Invalid("phoneNumber must be 5 to 24 characters of digits, spaces, +, -, ( and ) with at least 5 digits")


def normalize_options(explicit):
    """A JSON or CLI `--phone` map into the canonical option strings (`sim` stays a bool)."""
    if explicit is None:
        return {}
    if not isinstance(explicit, dict):
        raise Invalid("phone must be a JSON object")
    out = {}
    for key, value in explicit.items():
        if key not in KEYS:
            raise Invalid(f"unknown phone field '{key}' (known: {', '.join(sorted(KEYS))})")
        if key == "sim":
            out[key] = _parse_sim(value)
        else:
            if not isinstance(value, str):
                raise Invalid(f"phone.{key} must be text")
            out[key] = value
    return out


def make(seed, explicit=None):
    """The resolved profile for `seed`, with explicit options applied and validated."""
    opts = normalize_options(explicit)
    base = generate(seed)
    sim = opts.get("sim", base["sim"])
    if not sim:
        for k in SIM_FIELDS:
            if k in opts:
                raise Invalid(f"phone.{k} cannot be set with no SIM (sim=false)")
    imei = base["imei"]
    if "imei" in opts:
        imei = _text("imei", opts["imei"])
        _validate_imei(imei)
    meid = base["meid"]
    if "meid" in opts:
        meid = _text("meid", opts["meid"]).upper()
        if len(meid) != 14 or any(c not in "0123456789ABCDEF" for c in meid):
            raise Invalid("meid must be 14 hexadecimal digits")
    phone_type = base["phoneType"]
    if "phoneType" in opts:
        v = _trim(opts["phoneType"]).lower()
        if v not in ("gsm", "cdma"):
            raise Invalid(f"phoneType must be gsm or cdma, not {opts['phoneType']!r}")
        phone_type = v
    imei_sv = base["imeiSv"]
    if "imeiSv" in opts:
        imei_sv = _text("imeiSv", opts["imeiSv"])
        if len(imei_sv) != 2 or not _ascii_digits(imei_sv):
            raise Invalid("imeiSv must be 2 digits (as 01)")
    network_type = base["networkType"]
    if "networkType" in opts:
        v = _trim(opts["networkType"]).lower()
        if v in ("lte", "4g"):
            v = "lte"
        elif v in ("nr", "5g"):
            v = "nr"
        else:
            raise Invalid(f"networkType must be lte or nr (5g), not {opts['networkType']!r}")
        network_type = v
    if not sim:
        out = {k: ("" if k in SIM_FIELDS else None) for k in KEYS}
        out.update(sim=False, imei=imei, imeiSv=imei_sv, meid=meid, phoneType=phone_type, networkType=network_type)
        return out
    ex_sim_op, ex_net_op = _non_empty(opts.get("simOperator")), _non_empty(opts.get("networkOperator"))
    if ex_sim_op is not None:
        _validate_operator("simOperator", ex_sim_op)
    if ex_net_op is not None:
        _validate_operator("networkOperator", ex_net_op)
    if ex_sim_op is not None and ex_net_op is not None and ex_sim_op != ex_net_op:
        raise Invalid(f"simOperator and networkOperator differ ({ex_sim_op} and {ex_net_op}); a home network has one operator")
    ex_imsi = _non_empty(opts.get("imsi"))
    if ex_imsi is not None and (len(ex_imsi) != 15 or not _ascii_digits(ex_imsi)):
        raise Invalid("imsi must be 15 digits")
    operator = ex_sim_op or ex_net_op
    if operator is None:
        if ex_imsi is not None:
            if base["simOperator"] and ex_imsi.startswith(base["simOperator"]):
                operator = base["simOperator"]
            else:
                found = None
                for c in CARRIERS:
                    op = c[0] + c[1]
                    if ex_imsi.startswith(op) and (found is None or len(op) > len(found)):
                        found = op
                if found:
                    operator = found
                else:
                    mcc = int(ex_imsi[:3])
                    three_digit_mnc = 302 <= mcc <= 366 or mcc == 376
                    operator = ex_imsi[:6 if three_digit_mnc else 5]
        else:
            operator = base["simOperator"]
    _validate_operator("simOperator", operator)
    carrier = _carrier(operator)

    ex_name = _non_empty(opts.get("simOperatorName"))
    ex_net_name = _non_empty(opts.get("networkOperatorName"))
    if ex_name is not None and ex_net_name is not None and ex_name != ex_net_name:
        raise Invalid("simOperatorName and networkOperatorName differ")
    name = ex_name if ex_name is not None else ex_net_name
    if name is not None:
        if _utf16_len(name) > 64 or any(_is_control(c) for c in name):
            raise Invalid("simOperatorName has a control character or is longer than 64 characters")
    else:
        name = carrier[3] if carrier else (base["simOperatorName"] if operator == base["simOperator"] else "Fictional Mobile")

    ex_iso = _non_empty(opts.get("simCountryIso"))
    ex_net_iso = _non_empty(opts.get("networkCountryIso"))
    if ex_iso is not None and ex_net_iso is not None and ex_iso.lower() != ex_net_iso.lower():
        raise Invalid("simCountryIso and networkCountryIso differ")
    iso = ex_iso if ex_iso is not None else ex_net_iso
    if iso is not None:
        if len(iso) != 2 or not iso.isalpha() or not iso.isascii():
            raise Invalid("simCountryIso must be a two-letter ISO country code")
        iso = iso.lower()
    else:
        iso = carrier[2] if carrier else MCC_ISO.get(operator[:3], base["simCountryIso"])

    iccid = _text("iccid", opts["iccid"]) if "iccid" in opts else generate_iccid(seed, iso)
    if len(iccid) not in (19, 20) or not _ascii_digits(iccid):
        raise Invalid("iccid must be 19 or 20 digits")
    imsi = ex_imsi if ex_imsi is not None else operator + _digits(seed, "imsi", 15 - len(operator))
    if not imsi.startswith(operator):
        raise Invalid(f"imsi must be 15 digits beginning with simOperator {operator} (MCC/MNC)")
    if "phoneNumber" in opts:
        phone_number = _text("phoneNumber", opts["phoneNumber"])
        _validate_phone_number(phone_number)
    elif carrier:
        phone_number = _fill_mask(seed, carrier[4])
    elif operator == base["simOperator"]:
        phone_number = base["phoneNumber"]
    else:
        phone_number = _fill_mask(seed, "555-01##")
    return {
        "sim": True,
        "imei": imei,
        "imeiSv": imei_sv,
        "meid": meid,
        "phoneType": phone_type,
        "iccid": iccid,
        "imsi": imsi,
        "simOperator": operator,
        "simOperatorName": name,
        "simCountryIso": iso,
        "networkOperator": operator,
        "networkOperatorName": name,
        "networkCountryIso": iso,
        "phoneNumber": phone_number,
        "networkType": network_type,
    }


def validate_saved(value):
    """A phone object read from instance.json, checked in full; returns it canonically."""
    if not isinstance(value, dict) or set(value) != set(KEYS):
        raise Invalid(f"phone must have exactly these fields: {', '.join(KEYS)}")
    if not isinstance(value["sim"], bool):
        raise Invalid("phone.sim must be true or false")
    sim = value["sim"]
    for key in KEYS:
        if key == "sim":
            continue
        if not isinstance(value[key], str):
            raise Invalid(f"phone.{key} must be text")
    _validate_imei(value["imei"])
    if len(value["imeiSv"]) != 2 or not _ascii_digits(value["imeiSv"]):
        raise Invalid("phone.imeiSv must be 2 digits")
    meid = value["meid"].upper()
    if len(meid) != 14 or any(c not in "0123456789ABCDEF" for c in meid):
        raise Invalid("phone.meid must be 14 hexadecimal digits")
    if value["phoneType"] not in ("gsm", "cdma"):
        raise Invalid("phone.phoneType must be gsm or cdma")
    if value["networkType"] not in ("lte", "nr"):
        raise Invalid("phone.networkType must be lte or nr")
    out = dict(value)
    out["meid"] = meid
    if not sim:
        for k in SIM_FIELDS:
            if out[k] != "":
                raise Invalid(f"phone.{k} must be empty with no SIM (sim=false)")
        return out
    for k in ("simOperator", "networkOperator"):
        _validate_operator(f"phone.{k}", out[k])
    if out["simOperator"] != out["networkOperator"]:
        raise Invalid("phone.simOperator and phone.networkOperator differ")
    if len(out["iccid"]) not in (19, 20) or not _ascii_digits(out["iccid"]):
        raise Invalid("phone.iccid must be 19 or 20 digits")
    if len(out["imsi"]) != 15 or not _ascii_digits(out["imsi"]):
        raise Invalid("phone.imsi must be 15 digits")
    if not out["imsi"].startswith(out["simOperator"]):
        raise Invalid(f"phone.imsi must begin with phone.simOperator {out['simOperator']}")
    for k in ("simOperatorName", "networkOperatorName"):
        if not out[k] or _utf16_len(out[k]) > 64 or any(_is_control(c) for c in out[k]):
            raise Invalid(f"phone.{k} is empty or longer than 64 characters")
    for k in ("simCountryIso", "networkCountryIso"):
        if len(out[k]) != 2 or not out[k].isalpha() or not out[k].isascii():
            raise Invalid(f"phone.{k} must be a two-letter ISO country code")
        out[k] = out[k].lower()
    if out["simCountryIso"] != out["networkCountryIso"] or out["simOperatorName"] != out["networkOperatorName"]:
        raise Invalid("phone SIM and network carrier fields differ on a home network")
    _validate_phone_number(out["phoneNumber"])
    return out


def args(phone):
    """The launcher options that apply a saved profile."""
    cmd = []
    if not phone["sim"]:
        cmd.append("--no-sim")
    for key in ("imei", "imeiSv", "meid", "phoneType"):
        cmd += ["--phone", f"{key}={phone[key]}"]
    if phone["sim"]:
        for key in ("iccid", "imsi", "simOperator", "simOperatorName", "simCountryIso",
                    "networkOperator", "networkOperatorName", "networkCountryIso", "phoneNumber"):
            cmd += ["--phone", f"{key}={phone[key]}"]
    cmd += ["--phone", f"networkType={phone['networkType']}"]
    return cmd
