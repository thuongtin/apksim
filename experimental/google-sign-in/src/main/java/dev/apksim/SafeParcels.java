package dev.apksim;

import android.os.Parcel;
import android.os.Parcelable;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** Google Play services' SafeParcel format: a header, then numbered fields, each with its size. */
final class SafeParcels {
  private static final int MAGIC = 0x4f45;
  private static final int SIZE_FOLLOWS = 0xFFFF0000;

  private SafeParcels() {}

  // ---- Writing ----

  /** One object: its header, the fields {@code body} writes, and its length. */
  static void object(Parcel p, Consumer<Parcel> body) {
    field(p, MAGIC, body);
  }

  /** An argument of an AIDL call: 1 and the object. */
  static void argument(Parcel p, Consumer<Parcel> body) {
    p.writeInt(1);
    object(p, body);
  }

  private static void field(Parcel p, int id, Consumer<Parcel> body) {
    p.writeInt(SIZE_FOLLOWS | id);
    int at = p.dataPosition();
    p.writeInt(0);
    body.accept(p);
    int end = p.dataPosition();
    p.setDataPosition(at);
    p.writeInt(end - at - 4);
    p.setDataPosition(end);
  }

  static void put(Parcel p, int id, int value) {
    p.writeInt((4 << 16) | id);
    p.writeInt(value);
  }

  static void put(Parcel p, int id, long value) {
    p.writeInt((8 << 16) | id);
    p.writeLong(value);
  }

  static void put(Parcel p, int id, String value) {
    if (value != null) field(p, id, q -> q.writeString(value));
  }

  static void put(Parcel p, int id, Parcelable value) {
    if (value != null) field(p, id, q -> value.writeToParcel(q, 0));
  }

  static void nested(Parcel p, int id, Consumer<Parcel> body) {
    field(p, id, q -> object(q, body));
  }

  /** A typed array or list of objects: how many, then each one's size and itself. */
  static void list(Parcel p, int id, List<Consumer<Parcel>> items) {
    field(p, id, q -> {
      q.writeInt(items.size());
      for (Consumer<Parcel> item : items) {
        int at = q.dataPosition();
        q.writeInt(0);
        object(q, item);
        int end = q.dataPosition();
        q.setDataPosition(at);
        q.writeInt(end - at - 4);
        q.setDataPosition(end);
      }
    });
  }

  /** The object as the byte array an intent extra carries. */
  static byte[] bytes(Consumer<Parcel> body) {
    Parcel p = Parcel.obtain();
    try {
      object(p, body);
      return p.marshall();
    } finally {
      p.recycle();
    }
  }

  /** The app's own class for an object, made by the class's CREATOR. Its name is fixed: Play services sends it by name. */
  static Parcelable create(ClassLoader app, String className, Consumer<Parcel> body) throws ReflectiveOperationException {
    Parcelable.Creator<?> creator = (Parcelable.Creator<?>) Class.forName(className, true, app).getField("CREATOR").get(null);
    Parcel p = Parcel.obtain();
    try {
      object(p, body);
      p.setDataPosition(0);
      return (Parcelable) creator.createFromParcel(p);
    } finally {
      p.recycle();
    }
  }

  // ---- Reading ----

  /** An object's fields, read when asked for; the parcel must outlive it. */
  static final class Fields {
    private final Parcel p;
    private final Map<Integer, int[]> at = new HashMap<>();

    /** Reads the object at the parcel's position and leaves the position after it. */
    Fields(Parcel p) {
      this.p = p;
      int head = p.readInt();
      if ((head & 0xFFFF) != MAGIC) throw new IllegalArgumentException("not a SafeParcel object");
      int size = size(head);
      int end = p.dataPosition() + size;
      if (size < 0 || end > p.dataSize()) throw new IllegalArgumentException("a SafeParcel object past its parcel's end");
      while (p.dataPosition() < end) {
        int h = p.readInt();
        int n = size(h);
        int start = p.dataPosition();
        if (n < 0 || start + n > end) throw new IllegalArgumentException("a SafeParcel field past its object's end");
        at.put(h & 0xFFFF, new int[] {start, n});
        p.setDataPosition(start + n);
      }
      p.setDataPosition(end);
    }

    private int size(int head) {
      return (head & SIZE_FOLLOWS) == SIZE_FOLLOWS ? p.readInt() : head >>> 16;
    }

    private <T> T read(int id, T absent, java.util.function.Function<Parcel, T> how) {
      int[] f = at.get(id);
      if (f == null || f[1] == 0) return absent;
      int back = p.dataPosition();
      p.setDataPosition(f[0]);
      try {
        return how.apply(p);
      } finally {
        p.setDataPosition(back);
      }
    }

    String string(int id) {
      return read(id, null, Parcel::readString);
    }

    boolean flag(int id) {
      return read(id, false, q -> q.readInt() != 0);
    }

    boolean flag(int id, boolean absent) {
      return read(id, absent, q -> q.readInt() != 0);
    }

    <T> T parcelable(int id, Parcelable.Creator<T> creator) {
      return read(id, null, creator::createFromParcel);
    }

    Fields object(int id) {
      return read(id, null, Fields::new);
    }

    List<Fields> list(int id) {
      return read(id, List.of(), q -> {
        List<Fields> out = new java.util.ArrayList<>();
        int n = q.readInt();
        for (int i = 0; i < n; i++) if (q.readInt() != 0) out.add(new Fields(q));
        return out;
      });
    }
  }

  /** An AIDL argument: the object, or null. */
  static Fields argument(Parcel data) {
    return data.readInt() == 0 ? null : new Fields(data);
  }
}
