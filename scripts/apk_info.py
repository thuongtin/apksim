"""What an APK, or a set of splits (.apks, .xapk, .apkm, a folder), says of its app without launching it: its package,
its label and its icon. `apksim instance` uses it (docs/instances.md); Splits.java is what a launch uses for sets, and
which APK of a set is the base is decided here as it is there.

Files are only read: no APK is unpacked, merged or signed again.
"""
import base64
import io
import os
import struct
import tempfile
import zipfile

SETS = (".apks", ".xapk", ".apkm")
MAX_APKS = 256
MAX_MANIFEST = 1 << 20
MAX_TABLE = 64 << 20
MAX_ICON = 2 << 20
# Attributes by resource id: a shrunk APK can have lost their names.
ATTRS = {0x01010001: "label", 0x01010002: "icon", 0x01010199: "drawable", 0x01010119: "src", 0x010101a5: "color",
         0x01010155: "height", 0x01010159: "width", 0x01010402: "viewportWidth", 0x01010403: "viewportHeight",
         0x01010404: "fillColor", 0x01010405: "pathData", 0x01010406: "strokeColor", 0x01010407: "strokeWidth",
         0x010104cc: "fillAlpha", 0x010104cb: "strokeAlpha", 0x0101031f: "alpha", 0x01010326: "rotation",
         0x01010324: "scaleX", 0x01010325: "scaleY", 0x010101b5: "pivotX", 0x010101b6: "pivotY",
         0x0101045a: "translateX", 0x0101045b: "translateY", 0x0101019d: "startColor", 0x0101019e: "endColor",
         0x01010510: "startX", 0x01010511: "startY", 0x01010512: "endX", 0x01010513: "endY", 0x010101a1: "type",
         0x010101a2: "centerX", 0x010101a3: "centerY", 0x010101a4: "gradientRadius", 0x01010514: "offset",
         0x010101b7: "insetLeft", 0x010101b8: "insetRight", 0x010101b9: "insetTop", 0x010101ba: "insetBottom",
         0x010104b5: "inset", 0x0101051e: "fillType"}
# The framework colours icons use; its other resources are not in an APK.
FRAMEWORK = {0x0106000b: 0xffffffff, 0x0106000c: 0xff000000, 0x0106000d: 0}
REF, STRING, FLOAT, DIMENSION, FRACTION = 0x01, 0x03, 0x04, 0x05, 0x06


class Unreadable(ValueError):
    """Not an APK or a set of one app's splits; the message says why."""


# Archives ---------------------------------------------------------------------------------------------------------------

def is_set(path):
    return os.path.isdir(path) or path.lower().endswith(SETS)


class Part(io.RawIOBase):
    """A stretch of an open file, as a file: an APK stored in an archive is read where it is."""

    def __init__(self, f, start, size):
        self.f, self.start, self.size, self.at = f, start, size, 0

    def readable(self):
        return True

    def seekable(self):
        return True

    def tell(self):
        return self.at

    def seek(self, to, whence=0):
        self.at = max(0, to + (0, self.at, self.size)[whence])
        return self.at

    def readinto(self, b):
        self.f.seek(self.start + self.at)
        got = self.f.read(max(0, min(len(b), self.size - self.at)))
        b[:len(got)] = got
        self.at += len(got)
        return len(got)


def inner(outer, f, entry):
    """An APK inside an archive, as an open file."""
    if entry.compress_type == zipfile.ZIP_STORED and not entry.flag_bits & 1:
        f.seek(entry.header_offset)
        head = f.read(30)
        if len(head) == 30 and head[:4] == b"PK\x03\x04":
            names = sum(struct.unpack_from("<HH", head, 26))
            return io.BufferedReader(Part(f, entry.header_offset + 30 + names, entry.file_size))
    copy = tempfile.TemporaryFile()
    try:
        with outer.open(entry) as src:
            while True:
                more = src.read(1 << 20)
                if not more:
                    return copy
                copy.write(more)
    except BaseException:
        copy.close()
        raise


def read(z, name, limit):
    """An entry, or None when there is none or it is over the limit."""
    try:
        entry = z.getinfo(name)
    except KeyError:
        return None
    if entry.file_size > limit:
        return None
    with z.open(entry) as f:
        return f.read(limit)


def identity(z, name):
    """(package, split name) of an open APK; the split name of a base is ''."""
    raw = read(z, "AndroidManifest.xml", MAX_MANIFEST)
    if raw is None:
        raise Unreadable(f"{name} has no AndroidManifest.xml of up to 1 MB")
    top = xml(raw)
    if top.name != "manifest" or not isinstance(top.a.get("package"), str):
        raise Unreadable(f"{name} names no package")
    split = top.a.get("split")
    return top.a["package"], split if isinstance(split, str) else ""


class App:
    """An APK or a set, open: `package`, and `apks`, its open ZIPs, the base first. Raises Unreadable."""

    def __init__(self, path):
        self.apks, self.files = [], []
        try:
            self.package = self.open(path)
        except BaseException as e:
            self.close()
            if isinstance(e, (OSError, KeyError, ValueError, IndexError, struct.error, NotImplementedError, RuntimeError,
                              RecursionError, zipfile.BadZipFile)) and not isinstance(e, Unreadable):
                raise Unreadable(str(e) or type(e).__name__) from None
            raise

    def __enter__(self):
        return self

    def __exit__(self, *why):
        self.close()

    def close(self):
        for f in reversed(self.files):
            f.close()

    def zip(self, f):
        self.files.append(f)
        z = zipfile.ZipFile(f)
        self.files.append(z)
        return z

    def open(self, path):
        if not is_set(path):
            self.apks = [self.zip(open(path, "rb"))]
            return identity(self.apks[0], os.path.basename(path))[0]
        several = False
        if os.path.isdir(path):
            names = sorted(n for n in os.listdir(path) if n.lower().endswith(".apk") and os.path.isfile(os.path.join(path, n)))
            opened = lambda n: open(os.path.join(path, n), "rb")
        else:
            f = open(path, "rb")
            outer = self.zip(f)
            names = [e for e in outer.infolist() if not e.is_dir() and e.filename.lower().endswith(".apk")
                     and not e.filename.replace("\\", "/").startswith(("standalones/", "instant/", "system/"))]
            opened = lambda e: inner(outer, f, e)
            # bundletool's table of contents: the set can hold a base for each range of Android versions.
            several = "toc.pb" in outer.namelist()
        if len(names) > MAX_APKS:
            raise Unreadable(f"more than {MAX_APKS} APKs in it")
        if not names:
            raise Unreadable("no APKs in it")
        bases, splits = [], []
        for n in names:
            z = self.zip(opened(n))
            package, split = identity(z, getattr(n, "filename", n))
            (splits if split else bases).append((package, z))
        if not bases:
            raise Unreadable("no base APK in it (every APK is a split)")
        package = bases[0][0]
        if len(bases) > 1 and (not several or any(p != package for p, _ in bases)):
            raise Unreadable(f"more than one base APK in it ({package}, {bases[1][0]}): one app's splits only")
        other = next((p for p, _ in splits if p != package), None)
        if other:
            raise Unreadable(f"a split of {other} beside the base of {package}")
        self.apks = [bases[0][1]] + [z for _, z in splits]
        return package


# Binary XML and resources -----------------------------------------------------------------------------------------------

class Value:
    """A typed value that is not a string: a reference, a colour, a number."""

    def __init__(self, kind, data):
        self.kind, self.data = kind, data


class Element:
    def __init__(self, name, a):
        self.name, self.a, self.kids = name, a, []


def strings(d, at):
    """The string pool chunk at `at`, as a function from an index to its string."""
    count, _, flags, start = struct.unpack_from("<4I", d, at + 8)
    utf8 = flags & 0x100

    def length(p, wide):
        if wide:
            n = struct.unpack_from("<H", d, p)[0]
            return ((n & 0x7fff) << 16 | struct.unpack_from("<H", d, p + 2)[0], p + 4) if n & 0x8000 else (n, p + 2)
        return ((d[p] & 0x7f) << 8 | d[p + 1], p + 2) if d[p] & 0x80 else (d[p], p + 1)

    def get(i):
        if not 0 <= i < count:
            return ""
        p = at + start + struct.unpack_from("<I", d, at + 28 + 4 * i)[0]
        if utf8:
            n, p = length(length(p, False)[1], False)
            return d[p:p + n].decode("utf-8", "replace")
        n, p = length(p, True)
        return d[p:p + 2 * n].decode("utf-16le", "replace")
    return get


def chunks(d, at, end):
    while at + 8 <= end:
        kind, head, size = struct.unpack_from("<HHI", d, at)
        if size < 8 or at + size > len(d):
            raise ValueError("a bad chunk")
        yield kind, at, head, size
        at += size


def xml(d):
    """The root Element of a binary XML file. Attributes are keyed by name; a string's value is a str, another's a Value."""
    kind, head, size = struct.unpack_from("<HHI", d, 0)
    if kind != 3:
        raise ValueError("not binary XML")
    pool, ids, top, open_ = None, (), None, []
    for kind, at, head, size in chunks(d, head, min(size, len(d))):
        if kind == 1:
            pool = strings(d, at)
        elif kind == 0x180:
            ids = struct.unpack_from(f"<{(size - head) // 4}I", d, at + head)
        elif kind == 0x102:
            name, start, step, count = struct.unpack_from("<iHHH", d, at + 20)
            e = Element(pool(name), {})
            for p in range(at + 16 + start, at + 16 + start + count * step, step):
                ns, key, _, _, _, typ, data = struct.unpack_from("<iiiHBBI", d, p)
                rid = ids[key] if 0 <= key < len(ids) else 0
                name = ATTRS.get(rid) or (pool(key) if ns < 0 or pool(ns).endswith("/res/android") else None)
                if name:
                    e.a[name] = pool(data) if typ == STRING else Value(typ, data)
            if open_:
                open_[-1].kids.append(e)
            top = top or e
            open_.append(e)
        elif kind == 0x103 and open_:
            open_.pop()
    if top is None:
        raise ValueError("no element")
    return top


class Table:
    """A resources.arsc: what an id is in each configuration."""

    def __init__(self, d, z):
        self.d, self.z, self.types, self.pool = d, z, {}, None
        kind, head, size = struct.unpack_from("<HHI", d, 0)
        if kind != 2:
            raise ValueError("not a resource table")
        for kind, at, head, size in chunks(d, head, len(d)):
            if kind == 1:
                self.pool = strings(d, at)
            elif kind == 0x200:
                package = struct.unpack_from("<I", d, at + 8)[0]
                for kind, a, h, _ in chunks(d, at + head, at + size):
                    if kind == 0x201:
                        self.types.setdefault((package, d[a + 8]), []).append((a, h))

    def find(self, rid):
        """(configuration, value type, data) of each configuration that has a plain value for the id."""
        d, entry = self.d, rid & 0xffff
        for at, head in self.types.get((rid >> 24, rid >> 16 & 0xff), ()):
            flags, count, start = struct.unpack_from("<BxxII", d, at + 9)
            if flags & 1:  # sparse: (index, offset / 4) pairs
                offset = next((o * 4 for i, o in struct.iter_unpack("<HH", d[at + head:at + head + 4 * count]) if i == entry), None)
            elif entry >= count:
                offset = None
            elif flags & 2:
                offset = struct.unpack_from("<H", d, at + head + 2 * entry)[0] * 4
                offset = None if offset == 0xffff * 4 else offset
            else:
                offset = struct.unpack_from("<I", d, at + head + 4 * entry)[0]
                offset = None if offset == 0xffffffff else offset
            if offset is None:
                continue
            p = at + start + offset
            size, bits = struct.unpack_from("<HH", d, p)
            if bits & 8:  # compact: the value is in the entry
                typ, data = bits >> 8, struct.unpack_from("<I", d, p + 4)[0]
            elif bits & 1:
                continue  # a style or an array
            else:
                typ, data = struct.unpack_from("<xxxBI", d, p + size)
            yield d[at + 20:at + 20 + struct.unpack_from("<I", d, at + 20)[0]], typ, data


def language(config):
    return config[8:10] if len(config) >= 10 else b"\0\0"


def density(config):
    return struct.unpack_from("<H", config, 14)[0] if len(config) >= 16 else 0


class Resources:
    """The resource tables of an app's APKs together, as a device has them."""

    def __init__(self, app):
        self.tables = []
        for z in app.apks:
            raw = read(z, "resources.arsc", MAX_TABLE)
            if raw:
                self.tables.append(Table(raw, z))

    def values(self, rid, depth=0):
        """(configuration, table, value) for the id, references followed. A str is a string or a file's name."""
        if rid in FRAMEWORK:
            yield b"", None, Value(0x1c, FRAMEWORK[rid])
        if depth > 8:
            return
        for t in self.tables:
            for config, typ, data in t.find(rid):
                if typ == REF:
                    for deeper, table, value in self.values(data, depth + 1):
                        yield deeper if density(deeper) else config, table, value
                else:
                    yield config, t, t.pool(data) if typ == STRING else Value(typ, data)

    def text(self, value):
        """A label: the default language's, else English, else any."""
        if isinstance(value, str):
            return value
        if value is None or value.kind != REF:
            return ""
        found = [(language(c), v) for c, _, v in self.values(value.data) if isinstance(v, str)]
        return next((v for want in (b"\0\0", b"en") for lang, v in found if lang == want), found[0][1] if found else "")


# The icon ---------------------------------------------------------------------------------------------------------------

def image_type(raw):
    return "image/png" if raw[:8] == b"\x89PNG\r\n\x1a\n" else "image/webp" if raw[:4] == b"RIFF" and raw[8:12] == b"WEBP" \
        else "image/jpeg" if raw[:3] == b"\xff\xd8\xff" else None


def number(value, default=0.0):
    if isinstance(value, str):
        try:
            return float(value)
        except ValueError:
            return default
    if value is None:
        return default
    if value.kind == FLOAT:
        return struct.unpack("<f", struct.pack("<I", value.data))[0]
    if value.kind in (DIMENSION, FRACTION):
        mantissa = (value.data >> 8) - (1 << 24 if value.data & 0x80000000 else 0)
        return mantissa * (1, 1 / 128, 1 / 32768, 1 / 8388608)[value.data >> 4 & 3]
    return float(value.data) if 0x10 <= value.kind <= 0x11 else default


class Drawing:
    """An adaptive icon as SVG: its layers are 108 units wide, of which a launcher shows the middle 72."""

    def __init__(self, res):
        self.res, self.defs, self.ids = res, [], 0

    def icon(self, root):
        layers = [k for name in ("background", "foreground") for k in root.kids if k.name == name]
        drawn = "".join(self.layer(k) for k in layers)
        if not drawn:
            return None
        return ('<svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" width="432" height="432" '
                'viewBox="18 18 72 72"><defs><clipPath id="icon"><rect x="18" y="18" width="72" height="72" rx="16"/></clipPath>'
                + "".join(self.defs) + f'</defs><g clip-path="url(#icon)">{drawn}</g></svg>')

    def layer(self, e, depth=0):
        """An element that names a drawable, or holds one."""
        value = e.a.get("drawable") or e.a.get("src")
        if value is not None:
            return self.value(value, depth + 1)
        return "".join(self.element(k, depth + 1) for k in e.kids)

    def value(self, value, depth):
        if depth > 8 or isinstance(value, str):
            return ""
        if value.kind != REF:
            return self.fill(self.solid(value.data)) if 0x1c <= value.kind <= 0x1f else ""
        found = sorted(self.res.values(value.data), key=lambda f: density(f[0]) % 0xfffe, reverse=True)
        for _, table, v in found:
            if isinstance(v, Value):
                return self.fill(self.solid(v.data)) if 0x1c <= v.kind <= 0x1f else ""
            raw = read(table.z, v, MAX_ICON)
            if raw and image_type(raw):
                data = base64.b64encode(raw).decode()
                return f'<image width="108" height="108" preserveAspectRatio="none" xlink:href="data:{image_type(raw)};base64,{data}"/>'
            if raw and raw[:2] == b"\x03\0":
                return self.element(xml(raw), depth + 1)
        return ""

    def element(self, e, depth):
        if depth > 8:
            return ""
        if e.name == "vector":
            w, h = number(e.a.get("viewportWidth")), number(e.a.get("viewportHeight"))
            if w <= 0 or h <= 0:
                return ""
            return f'<g transform="scale({108 / w:.6g} {108 / h:.6g})">{self.paths(e, depth)}</g>'
        if e.name == "inset":
            sides = [e.a.get(k) or e.a.get("inset") for k in ("insetLeft", "insetTop", "insetRight", "insetBottom")]
            # A share of the layer, or dp of its 108.
            left, top, right, bottom = (number(s) * (108 if s is not None and s.kind == FRACTION else 1) for s in sides)
            w, h = 108 - left - right, 108 - top - bottom
            return f'<g transform="translate({left:.6g} {top:.6g}) scale({w / 108:.6g} {h / 108:.6g})">{self.layer(e, depth)}</g>' if w > 0 and h > 0 else ""
        if e.name == "color":
            return self.fill(self.paint(e.a.get("color")))
        if e.name == "shape":
            for k in e.kids:
                if k.name in ("solid", "gradient"):
                    return self.fill(self.paint(k.a.get("color")) if k.name == "solid" else self.gradient(k, 108))
            return ""
        if e.name in ("layer-list", "item", "bitmap", "selector"):
            return self.layer(e, depth)
        return ""

    def fill(self, paint):
        return f'<rect width="108" height="108" fill="{paint[0]}" fill-opacity="{paint[1]:.4g}"/>' if paint else ""

    def solid(self, argb):
        return f"#{argb & 0xffffff:06x}", (argb >> 24) / 255

    def paint(self, value):
        """(an SVG paint, its opacity) for a colour, a reference to one or to a gradient; None when it is none of these."""
        if value is None or isinstance(value, str):
            return None
        if value.kind != REF:
            return self.solid(value.data) if 0x1c <= value.kind <= 0x1f else None
        for _, table, v in self.res.values(value.data):
            if isinstance(v, Value):
                return self.solid(v.data) if 0x1c <= v.kind <= 0x1f else None
            raw = read(table.z, v, MAX_ICON)
            if not raw or raw[:2] != b"\x03\0":
                continue
            e = xml(raw)
            if e.name == "gradient":
                return self.gradient(e)
            plain = [k for k in e.kids if k.name == "item"]  # a colour state list: the last is the default
            return self.paint(plain[-1].a.get("color")) if plain and plain[-1].a.get("color") is not value else None
        return None

    def gradient(self, e, across=None):
        stops = [(number(k.a.get("offset")), self.paint(k.a.get("color"))) for k in e.kids if k.name == "item"] \
            or [(0, self.paint(e.a.get("startColor"))), (1, self.paint(e.a.get("endColor")))]
        stops = [(at, p) for at, p in stops if p]
        if not stops:
            return None
        kind = e.a.get("type")
        kind = kind.data if isinstance(kind, Value) else 0
        if kind == 2:  # a sweep: SVG has none
            return stops[0][1]
        self.ids += 1
        n = {k: number(e.a.get(k)) for k in ("startX", "startY", "endX", "endY", "centerX", "centerY", "gradientRadius")}
        body = "".join(f'<stop offset="{at:.4g}" stop-color="{c}" stop-opacity="{o:.4g}"/>' for at, (c, o) in stops)
        tag, where = ("radialGradient", f'cx="{n["centerX"]:.6g}" cy="{n["centerY"]:.6g}" r="{n["gradientRadius"]:.6g}"') if kind == 1 \
            else ("linearGradient", f'x1="{n["startX"]:.6g}" y1="{n["startY"]:.6g}" x2="{n["endX"]:.6g}" y2="{n["endY"]:.6g}"')
        if across:  # a shape's own gradient has no such points: top to bottom, or from the middle
            where = f'cx="{across / 2}" cy="{across / 2}" r="{across / 2}"' if kind == 1 else f'x1="0" y1="0" x2="0" y2="{across}"'
        self.defs.append(f'<{tag} id="g{self.ids}" gradientUnits="userSpaceOnUse" {where}>{body}</{tag}>')
        return f"url(#g{self.ids})", 1.0

    def paths(self, e, depth):
        out = ""
        for k in e.kids:
            if k.name == "group" and depth < 32:
                n = {name: number(k.a.get(name), 1.0 if name.startswith("scale") else 0.0)
                     for name in ("translateX", "translateY", "pivotX", "pivotY", "scaleX", "scaleY", "rotation")}
                out += ('<g transform="translate({:.6g} {:.6g}) rotate({:.6g}) scale({:.6g} {:.6g}) translate({:.6g} {:.6g})">'.format(
                    n["translateX"] + n["pivotX"], n["translateY"] + n["pivotY"], n["rotation"], n["scaleX"], n["scaleY"],
                    -n["pivotX"], -n["pivotY"])) + self.paths(k, depth + 1) + "</g>"
            elif k.name == "path" and isinstance(k.a.get("pathData"), str):
                shape = k.a["pathData"].replace("&", "").replace("<", "").replace('"', "")
                fill, stroke = self.paint(k.a.get("fillColor")), self.paint(k.a.get("strokeColor"))
                rule = k.a.get("fillType")
                out += f'<path d="{shape}"' + (f' fill="{fill[0]}" fill-opacity="{fill[1] * number(k.a.get("fillAlpha"), 1.0):.4g}"' if fill else ' fill="none"') \
                    + (' fill-rule="evenodd"' if isinstance(rule, Value) and rule.data == 1 else "") \
                    + (f' stroke="{stroke[0]}" stroke-opacity="{stroke[1] * number(k.a.get("strokeAlpha"), 1.0):.4g}"'
                       f' stroke-width="{number(k.a.get("strokeWidth")):.6g}"' if stroke else "") + "/>"
        return out


def icon(res, value):
    """(media type, bytes) of the icon: its largest picture, else its adaptive icon drawn as SVG; None when neither works."""
    if not isinstance(value, Value) or value.kind != REF:
        return None
    files = [(density(c), t, v) for c, t, v in res.values(value.data) if isinstance(v, str)]
    for _, t, v in sorted((f for f in files if f[0] < 0xfffe), key=lambda f: f[0], reverse=True):
        raw = read(t.z, v, MAX_ICON)
        if raw and image_type(raw):
            return image_type(raw), raw
    for _, t, v in files:
        raw = read(t.z, v, MAX_ICON)
        if raw and raw[:2] == b"\x03\0":
            root = xml(raw)
            if root.name == "adaptive-icon":
                drawn = Drawing(res).icon(root)
                if drawn:
                    return "image/svg+xml", drawn.encode()
    return None


def describe(path):
    """{"package", "label", "icon": {"type", "data" (base64)} or None}. Raises Unreadable; a label or an icon that cannot be
    read is empty, since the app still runs."""
    with App(path) as app:
        out = {"package": app.package, "label": "", "icon": None}
        try:
            top = xml(read(app.apks[0], "AndroidManifest.xml", MAX_MANIFEST))
            a = next((k.a for k in top.kids if k.name == "application"), {})
            res = Resources(app)
            out["label"] = " ".join("".join(c for c in res.text(a.get("label")) if c.isprintable() or c.isspace()).split())[:100]
            found = icon(res, a.get("icon"))
            if found:
                out["icon"] = {"type": found[0], "data": base64.b64encode(found[1]).decode()}
        except (OSError, KeyError, ValueError, IndexError, struct.error, NotImplementedError, RuntimeError, RecursionError,
                AttributeError, TypeError, zipfile.BadZipFile):
            pass
        return out
