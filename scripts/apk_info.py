"""What an APK, or a set of splits (.apks, .xapk, .apkm, a folder), says of its app without launching it: its package,
its version, its label and its icon. `apksim instance` uses it (docs/instances.md); Splits.java is what a launch uses for sets, and
which APK of a set is the base is decided here as it is there.

Files are only read: no APK is merged or signed again, and one that is compressed in its archive is unpacked into a
temporary file that is gone when this ends.
"""
import base64
import io
import os
import shutil
import struct
import tempfile
import zipfile

SETS = (".apks", ".xapk", ".apkm")
MAX_APKS = 256
MAX_MANIFEST = 1 << 20
MAX_TABLE = 64 << 20  # of resources, of all the APKs of a set together; the base's is read first
MAX_NAMES = 64 << 20  # of the lists of files of all its APKs together
MAX_ICON = 2 << 20
MAX_COPY = 4 << 30  # of APKs compressed in an archive, all together; and at most half of the free space
SDK = 37  # Splits.java's
# What one icon and one label may cost, since a few kilobytes of a made-up APK can name each other without end.
MAX_ELEMENTS = 5000
MAX_DRAWN = 8 << 20
MAX_VALUES = 50_000
MAX_CHARS = 16 << 20
MAX_FILES = 20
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
         0x010104b5: "inset", 0x0101051e: "fillType",
         0x0101021b: "versionCode", 0x0101021c: "versionName", 0x01010576: "versionCodeMajor"}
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


def messages(b, want):
    """The bytes of each embedded message of field `want` in a protobuf message."""
    at = 0

    def varint():
        nonlocal at
        n = shift = 0
        while True:
            if at >= len(b) or shift > 63:
                raise ValueError("a bad varint")
            n |= (b[at] & 0x7f) << shift
            at += 1
            if b[at - 1] < 0x80:
                return n
            shift += 7
    while at < len(b):
        tag = varint()
        kind = tag & 7
        if kind == 0:
            value = varint()
        elif kind in (1, 5):
            at += 8 if kind == 1 else 4
            value = None
        elif kind == 2:
            size = varint()
            value, at = b[at:at + size], at + size
        else:
            raise ValueError("a bad field")
        if tag >> 3 == 0 or at > len(b):
            raise ValueError("a bad field")
        if tag >> 3 == want and kind in (0, 2):
            yield value


def variant(toc, sdk):
    """The names of the split APKs that bundletool's table of contents gives this Android version, or None: Splits.java's Toc, which
    says what the fields are."""
    best, best_min = None, -1
    try:
        for v in messages(toc, 1):
            low = 0
            for targeting in messages(v, 1):
                said = [next(iter(reversed(list(messages(value, 1)))), 0) for given in messages(targeting, 1)
                        for version in messages(given, 1) for value in messages(version, 1)]
                low = max(low, min(said, default=0))
            names = {bytes(path).decode("utf-8", "replace") for apks in messages(v, 2) for apk in messages(apks, 2)
                     if any(True for _ in messages(apk, 3)) for path in list(messages(apk, 2))[-1:]}
            if names and best_min < low <= sdk:
                best, best_min = names, low
    except (ValueError, TypeError):
        return None
    return best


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
    """An APK or a set, open: `package`, and `apks`, its open ZIPs, the base first. Of a set with several of them for
    ranges of Android versions, those for `sdk`. Raises Unreadable."""

    def __init__(self, path, sdk=SDK):
        self.apks, self.files, self.names, self.sdk = [], [], MAX_NAMES, sdk
        try:
            self.package = self.open(path)
        except BaseException as e:
            self.close()
            # A damaged archive raises what its reader or its decompressor has: zlib.error, EOFError, lzma.LZMAError...
            if isinstance(e, Exception) and not isinstance(e, Unreadable):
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
        end = zipfile._EndRecData(f)  # ZipFile's own look at the end of the file: it would read the whole list next
        self.names -= end[zipfile._ECD_SIZE] if end else 0
        if self.names < 0:
            raise Unreadable("too many files in it")
        z = zipfile.ZipFile(f)
        self.files.append(z)
        return z

    def open(self, path):
        if not is_set(path):
            self.apks = [self.zip(open(path, "rb"))]
            return identity(self.apks[0], os.path.basename(path))[0]
        if os.path.isdir(path):
            names = sorted(n for n in os.listdir(path) if n.lower().endswith(".apk") and os.path.isfile(os.path.join(path, n)))
            opened = lambda n: open(os.path.join(path, n), "rb")
        else:
            f = open(path, "rb")
            outer = self.zip(f)
            # bundletool's table of contents: the set can hold a base, and splits, for each range of Android versions.
            chosen = variant(read(outer, "toc.pb", MAX_MANIFEST) or b"", self.sdk)
            wanted = lambda n: n in chosen if chosen else not n.startswith(("standalones/", "instant/", "system/"))
            names = [e for e in outer.infolist() if not e.is_dir() and e.filename.lower().endswith(".apk")
                     and wanted(e.filename.replace("\\", "/"))]
            opened = lambda e: inner(outer, f, e)
            # ZipFile gives no more of an entry than the size it states.
            copied = sum(e.file_size for e in names if e.compress_type != zipfile.ZIP_STORED)
            if copied > min(MAX_COPY, shutil.disk_usage(tempfile.gettempdir()).free // 2):
                raise Unreadable(f"its compressed APKs take {copied >> 20} MB unpacked: too much to look into")
        if len(names) > MAX_APKS:
            raise Unreadable(f"more than {MAX_APKS} APKs in it")
        if not names:
            raise Unreadable("no APKs in it")
        bases, splits, seen = [], [], set()
        for n in names:
            z = self.zip(opened(n))
            package, split = identity(z, getattr(n, "filename", n))
            (splits if split else bases).append((package, z))
            if split and split in seen:
                raise Unreadable(f"two splits named {split} in it")
            seen.add(split)
        if not bases:
            raise Unreadable("no base APK in it (every APK is a split)")
        package = bases[0][0]
        if len(bases) > 1:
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
    utf8, known, left = flags & 0x100, {}, MAX_CHARS

    def length(p, wide):
        if wide:
            n = struct.unpack_from("<H", d, p)[0]
            return ((n & 0x7fff) << 16 | struct.unpack_from("<H", d, p + 2)[0], p + 4) if n & 0x8000 else (n, p + 2)
        return ((d[p] & 0x7f) << 8 | d[p + 1], p + 2) if d[p] & 0x80 else (d[p], p + 1)

    def decode(i):
        nonlocal left
        p = at + start + struct.unpack_from("<I", d, at + 28 + 4 * i)[0]
        n, p = length(length(p, False)[1], False) if utf8 else length(p, True)
        left -= n
        if left < 0:
            raise ValueError("too many strings")
        if not utf8:
            return d[p:p + 2 * n].decode("utf-16le", "replace")
        try:
            # aapt2 writes a character past U+FFFF, an emoji, as the two halves of its UTF-16.
            return d[p:p + n].decode("utf-8", "surrogatepass").encode("utf-16le", "surrogatepass").decode("utf-16le", "replace")
        except UnicodeDecodeError:
            return d[p:p + n].decode("utf-8", "replace")

    def get(i):
        if not 0 <= i < count:
            return ""
        if i not in known:
            known[i] = decode(i)
        return known[i]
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
            if count and (step < 20 or 16 + start + count * step > size):
                raise ValueError("bad attributes")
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
        self.tables, self.left, room = [], MAX_VALUES, MAX_TABLE
        for z in app.apks:
            raw = read(z, "resources.arsc", room)
            if raw:
                room -= len(raw)
                self.tables.append(Table(raw, z))

    def values(self, rid, depth=0):
        """(configuration, table, value) for the id, references followed. A str is a string or a file's name."""
        if rid in FRAMEWORK:
            yield b"", None, Value(0x1c, FRAMEWORK[rid])
        if depth > 8:
            return
        for t in self.tables:
            for config, typ, data in t.find(rid):
                self.left -= 1
                if self.left < 0:
                    raise ValueError("too many values")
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
    """An icon as SVG. An adaptive one's layers are 108 units wide, of which a launcher shows the middle 72."""

    def __init__(self, res):
        self.res, self.defs, self.ids, self.elements, self.size = res, [], 0, 0, 0

    def file(self, table, name):
        return self.spend(read(table.z, name, MAX_ICON))

    def spend(self, data):
        """Counts an element, and the data it brings (a file, a path's shape), which it answers."""
        self.elements += 1
        self.size += len(data or "")
        if self.elements > MAX_ELEMENTS or self.size > MAX_DRAWN:
            raise ValueError("too much to draw")
        return data

    def icon(self, root):
        layers = [k for name in ("background", "foreground") for k in root.kids if k.name == name]
        drawn = "".join(self.layer(k) for k in layers)
        if not drawn:
            return None
        return ('<svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" width="432" height="432" '
                'viewBox="18 18 72 72"><defs><clipPath id="icon"><rect x="18" y="18" width="72" height="72" rx="16"/></clipPath>'
                + "".join(self.defs) + f'</defs><g clip-path="url(#icon)">{drawn}</g></svg>')

    def flat(self, root):
        """Another drawable (a vector, a shape, a list of layers) as SVG: all of it, with nothing cut off."""
        drawn = self.element(root, 0)
        if not drawn:
            return None
        return ('<svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" width="432" height="432" '
                'viewBox="0 0 108 108"><defs>' + "".join(self.defs) + f'</defs>{drawn}</svg>')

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
            raw = self.file(table, v)
            if raw and image_type(raw):
                data = base64.b64encode(raw).decode()
                return f'<image width="108" height="108" preserveAspectRatio="none" xlink:href="data:{image_type(raw)};base64,{data}"/>'
            if raw and raw[:2] == b"\x03\0":
                return self.element(xml(raw), depth + 1)
        return ""

    def element(self, e, depth):
        self.spend(e.name)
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
            raw = self.file(table, v)
            if not raw or raw[:2] != b"\x03\0":
                continue
            e = xml(raw)
            if e.name == "gradient":
                return self.gradient(e)
            plain = [k for k in e.kids if k.name == "item"]  # a colour state list: the last is the default
            return self.paint(plain[-1].a.get("color")) if plain and plain[-1].a.get("color") is not value else None
        return None

    def gradient(self, e, across=None):
        for _ in e.kids:
            self.spend(None)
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
            self.spend(None)
            if k.name == "group" and depth < 32:
                n = {name: number(k.a.get(name), 1.0 if name.startswith("scale") else 0.0)
                     for name in ("translateX", "translateY", "pivotX", "pivotY", "scaleX", "scaleY", "rotation")}
                out += ('<g transform="translate({:.6g} {:.6g}) rotate({:.6g}) scale({:.6g} {:.6g}) translate({:.6g} {:.6g})">'.format(
                    n["translateX"] + n["pivotX"], n["translateY"] + n["pivotY"], n["rotation"], n["scaleX"], n["scaleY"],
                    -n["pivotX"], -n["pivotY"])) + self.paths(k, depth + 1) + "</g>"
            elif k.name == "path" and isinstance(k.a.get("pathData"), str):
                shape = self.spend(k.a["pathData"]).replace("&", "").replace("<", "").replace('"', "")
                fill, stroke = self.paint(k.a.get("fillColor")), self.paint(k.a.get("strokeColor"))
                rule = k.a.get("fillType")
                out += f'<path d="{shape}"' + (f' fill="{fill[0]}" fill-opacity="{fill[1] * number(k.a.get("fillAlpha"), 1.0):.4g}"' if fill else ' fill="none"') \
                    + (' fill-rule="evenodd"' if isinstance(rule, Value) and rule.data == 1 else "") \
                    + (f' stroke="{stroke[0]}" stroke-opacity="{stroke[1] * number(k.a.get("strokeAlpha"), 1.0):.4g}"'
                       f' stroke-width="{number(k.a.get("strokeWidth")):.6g}"' if stroke else "") + "/>"
        return out


def icon(res, value):
    """(media type, bytes) of the icon: its largest picture, else its drawable drawn as SVG; None when neither works."""
    if not isinstance(value, Value) or value.kind != REF:
        return None
    files = [(density(c), t, v) for c, t, v in res.values(value.data) if isinstance(v, str)]
    for _, t, v in sorted((f for f in files if f[0] < 0xfffe), key=lambda f: f[0], reverse=True)[:MAX_FILES]:
        raw = read(t.z, v, MAX_ICON)
        if raw and image_type(raw):
            return image_type(raw), raw
    for _, t, v in files[:MAX_FILES]:
        raw = read(t.z, v, MAX_ICON)
        if raw and raw[:2] == b"\x03\0":
            root = xml(raw)
            drawn = Drawing(res).icon(root) if root.name == "adaptive-icon" else Drawing(res).flat(root)
            if drawn:
                return "image/svg+xml", drawn.encode()
    return None


def describe(path):
    """{"package", "label", "version", "versionCode", "icon": {"type", "data" (base64)} or None}. Raises Unreadable; what else
    cannot be read is empty (the code None), since the app still runs."""
    def line(text):  # one line, with nothing that a terminal obeys
        return " ".join("".join(c for c in text if c.isprintable() or c.isspace()).split())[:100]

    with App(path) as app:
        out = {"package": app.package, "label": "", "version": "", "versionCode": None, "icon": None}
        try:
            top = xml(read(app.apks[0], "AndroidManifest.xml", MAX_MANIFEST))
            low, high = (v.data if isinstance(v, Value) else None for v in map(top.a.get, ("versionCode", "versionCodeMajor")))
            code = None if low is None else low | (high or 0) << 32
            if code is not None and code < 1 << 63:  # Android's is a long; a larger number is one that some JSON readers refuse
                out["versionCode"] = code
            if isinstance(top.a.get("versionName"), str):  # needs no resources, which may be damaged
                out["version"] = line(top.a["versionName"])
            a = next((k.a for k in top.kids if k.name == "application"), {})
            res = Resources(app)
            out["version"] = line(res.text(top.a.get("versionName")))
            out["label"] = line(res.text(a.get("label")))
            found = icon(res, a.get("icon"))
            if found:
                out["icon"] = {"type": found[0], "data": base64.b64encode(found[1]).decode()}
        except Exception:  # as in App: whatever a damaged file makes a reader raise
            pass
        return out
