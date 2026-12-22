package dev.apksim;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;

/**
 * libcore's reads and writes of memory by address. Protobuf's Java runtime (and the copies of it inside apps) takes them,
 * by reflection, for direct buffers and native memory. They had no shadow: a peek answered 0 and a poke wrote nothing, so
 * a message read or written that way was wrong and nobody was told.
 *
 * <p>An address that is not mapped ends the process, as on a device. {@code swap} is the other byte order than the
 * machine's, which is little endian here as there.
 */
@Implements(className = "libcore.io.Memory", isInAndroidSdk = false)
public class ShadowSimMemory {
  private static final MemorySegment ALL = MemorySegment.NULL.reinterpret(Long.MAX_VALUE);
  private static final ValueLayout.OfByte BYTE = ValueLayout.JAVA_BYTE;
  private static final ValueLayout.OfShort SHORT = ValueLayout.JAVA_SHORT_UNALIGNED;
  private static final ValueLayout.OfInt INT = ValueLayout.JAVA_INT_UNALIGNED;
  private static final ValueLayout.OfLong LONG = ValueLayout.JAVA_LONG_UNALIGNED;

  @Implementation
  protected static byte peekByte(long address) {
    return ALL.get(BYTE, address);
  }

  @Implementation
  protected static short peekShortNative(long address) {
    return ALL.get(SHORT, address);
  }

  @Implementation
  protected static int peekIntNative(long address) {
    return ALL.get(INT, address);
  }

  @Implementation
  protected static long peekLongNative(long address) {
    return ALL.get(LONG, address);
  }

  @Implementation
  protected static void pokeByte(long address, byte value) {
    ALL.set(BYTE, address, value);
  }

  @Implementation
  protected static void pokeShortNative(long address, short value) {
    ALL.set(SHORT, address, value);
  }

  @Implementation
  protected static void pokeIntNative(long address, int value) {
    ALL.set(INT, address, value);
  }

  @Implementation
  protected static void pokeLongNative(long address, long value) {
    ALL.set(LONG, address, value);
  }

  @Implementation
  protected static void peekByteArray(long address, byte[] dst, int offset, int count) {
    peek(address, dst, dst.length, offset, count, BYTE, false);
  }

  @Implementation
  protected static void peekCharArray(long address, char[] dst, int offset, int count, boolean swap) {
    peek(address, dst, dst.length, offset, count, ValueLayout.JAVA_CHAR_UNALIGNED, swap);
  }

  @Implementation
  protected static void peekShortArray(long address, short[] dst, int offset, int count, boolean swap) {
    peek(address, dst, dst.length, offset, count, SHORT, swap);
  }

  @Implementation
  protected static void peekIntArray(long address, int[] dst, int offset, int count, boolean swap) {
    peek(address, dst, dst.length, offset, count, INT, swap);
  }

  @Implementation
  protected static void peekLongArray(long address, long[] dst, int offset, int count, boolean swap) {
    peek(address, dst, dst.length, offset, count, LONG, swap);
  }

  @Implementation
  protected static void peekFloatArray(long address, float[] dst, int offset, int count, boolean swap) {
    peek(address, dst, dst.length, offset, count, ValueLayout.JAVA_FLOAT_UNALIGNED, swap);
  }

  @Implementation
  protected static void peekDoubleArray(long address, double[] dst, int offset, int count, boolean swap) {
    peek(address, dst, dst.length, offset, count, ValueLayout.JAVA_DOUBLE_UNALIGNED, swap);
  }

  @Implementation
  protected static void pokeByteArray(long address, byte[] src, int offset, int count) {
    poke(address, src, src.length, offset, count, BYTE, false);
  }

  @Implementation
  protected static void pokeCharArray(long address, char[] src, int offset, int count, boolean swap) {
    poke(address, src, src.length, offset, count, ValueLayout.JAVA_CHAR_UNALIGNED, swap);
  }

  @Implementation
  protected static void pokeShortArray(long address, short[] src, int offset, int count, boolean swap) {
    poke(address, src, src.length, offset, count, SHORT, swap);
  }

  @Implementation
  protected static void pokeIntArray(long address, int[] src, int offset, int count, boolean swap) {
    poke(address, src, src.length, offset, count, INT, swap);
  }

  @Implementation
  protected static void pokeLongArray(long address, long[] src, int offset, int count, boolean swap) {
    poke(address, src, src.length, offset, count, LONG, swap);
  }

  @Implementation
  protected static void pokeFloatArray(long address, float[] src, int offset, int count, boolean swap) {
    poke(address, src, src.length, offset, count, ValueLayout.JAVA_FLOAT_UNALIGNED, swap);
  }

  @Implementation
  protected static void pokeDoubleArray(long address, double[] src, int offset, int count, boolean swap) {
    poke(address, src, src.length, offset, count, ValueLayout.JAVA_DOUBLE_UNALIGNED, swap);
  }

  /** {@code dstOffset} counts elements, {@code srcOffset} bytes. */
  @Implementation
  protected static void unsafeBulkGet(Object dst, int dstOffset, int byteCount, byte[] src, int srcOffset, int size,
      boolean swap) {
    ValueLayout element = element(size);
    MemorySegment.copy(MemorySegment.ofArray(src), ordered(element, swap), srcOffset,
        array(dst), element, (long) dstOffset * size, byteCount / size);
  }

  /** {@code dstOffset} counts bytes, {@code srcOffset} elements. */
  @Implementation
  protected static void unsafeBulkPut(byte[] dst, int dstOffset, int byteCount, Object src, int srcOffset, int size,
      boolean swap) {
    ValueLayout element = element(size);
    MemorySegment.copy(array(src), element, (long) srcOffset * size,
        MemorySegment.ofArray(dst), ordered(element, swap), dstOffset, byteCount / size);
  }

  /** Each side is a byte[] or a direct buffer, whose offset counts from its start and not from its position. */
  @Implementation
  protected static void memmove(Object dst, int dstOffset, Object src, int srcOffset, long byteCount) {
    MemorySegment.copy(bytes(src), srcOffset, bytes(dst), dstOffset, byteCount);
  }

  private static void peek(long address, Object dst, int length, int offset, int count, ValueLayout element, boolean swap) {
    check(length, offset, count);
    MemorySegment.copy(ALL, ordered(element, swap), address, array(dst), element, offset * element.byteSize(), count);
  }

  private static void poke(long address, Object src, int length, int offset, int count, ValueLayout element, boolean swap) {
    check(length, offset, count);
    MemorySegment.copy(array(src), element, offset * element.byteSize(), ALL, ordered(element, swap), address, count);
  }

  /** What JNI's Get and Set...ArrayRegion throw. */
  private static void check(int length, int offset, int count) {
    if (offset < 0 || count < 0 || count > length - offset) {
      throw new ArrayIndexOutOfBoundsException("offset=" + offset + " length=" + count + " array length=" + length);
    }
  }

  private static ValueLayout ordered(ValueLayout element, boolean swap) {
    return swap ? element.withOrder(ByteOrder.BIG_ENDIAN) : element;
  }

  private static ValueLayout element(int size) {
    return switch (size) {
      case 1 -> BYTE;
      case 2 -> SHORT;
      case 4 -> INT;
      case 8 -> LONG;
      default -> throw new IllegalArgumentException("element size " + size);
    };
  }

  private static MemorySegment bytes(Object o) {
    return o instanceof byte[] b ? MemorySegment.ofArray(b) : MemorySegment.ofBuffer(((ByteBuffer) o).duplicate().clear());
  }

  private static MemorySegment array(Object o) {
    return switch (o) {
      case byte[] a -> MemorySegment.ofArray(a);
      case char[] a -> MemorySegment.ofArray(a);
      case short[] a -> MemorySegment.ofArray(a);
      case int[] a -> MemorySegment.ofArray(a);
      case long[] a -> MemorySegment.ofArray(a);
      case float[] a -> MemorySegment.ofArray(a);
      case double[] a -> MemorySegment.ofArray(a);
      default -> throw new IllegalArgumentException("not a primitive array: " + o);
    };
  }
}
