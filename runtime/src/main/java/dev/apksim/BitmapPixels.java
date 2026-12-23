package dev.apksim;

import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.media.Image;
import android.media.ImageReader;
import java.nio.Buffer;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.nio.ShortBuffer;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * An app's own calls that see an ARGB_8888 bitmap's pixels as memory: {@code Bitmap.copyPixelsFromBuffer},
 * {@code copyPixelsToBuffer}, and {@code Image.Plane.getBuffer} of a frame a renderer drew into an ImageReader. Android
 * documents that memory as R, G, B, A; Skia on macOS keeps B, G, R, A ({@link NativeBitmaps#bgra}). MethodTranslator sends
 * the app's calls here. apksim and Robolectric call the platform's methods, whose order the bitmap and the frame share.
 */
public final class BitmapPixels {
  private static final int CHUNK = 4096;

  /** Planes already asked for: getBuffer answers one buffer for as long as the image is open, and so its position stays. */
  private static final Map<Image.Plane, ByteBuffer> PLANES = Collections.synchronizedMap(new WeakHashMap<>());

  private BitmapPixels() {}

  public static void copyPixelsFromBuffer(Bitmap bitmap, Buffer src) {
    int bytes = swapped(bitmap, src);
    if (bytes == 0) {
      bitmap.copyPixelsFromBuffer(src);
      return;
    }
    // The caller's buffer is not to change, and may be read-only.
    ByteBuffer own = ByteBuffer.allocate(bytes);
    int at = src.position(), elements = bytes >> shift(src);
    switch (src) {
      case ByteBuffer b -> own.put(0, b, at, elements);
      case ShortBuffer s -> own.order(s.order()).asShortBuffer().put(0, s, at, elements);
      case IntBuffer i -> own.order(i.order()).asIntBuffer().put(0, i, at, elements);
      default -> throw new AssertionError(src);
    }
    swap(own, 0, bytes);
    bitmap.copyPixelsFromBuffer(own);
    src.position(at + elements);
  }

  public static void copyPixelsToBuffer(Bitmap bitmap, Buffer dst) {
    int bytes = swapped(bitmap, dst);
    if (bytes == 0 || dst.isReadOnly()) {
      bitmap.copyPixelsToBuffer(dst);
      return;
    }
    int at = dst.position(), elements = bytes >> shift(dst);
    if (dst instanceof ByteBuffer b) {
      bitmap.copyPixelsToBuffer(b);
      swap(b, at, bytes);
      return;
    }
    ByteBuffer own = ByteBuffer.allocate(bytes);
    bitmap.copyPixelsToBuffer(own);
    swap(own, 0, bytes);
    if (dst instanceof ShortBuffer s) s.put(at, own.order(s.order()).rewind().asShortBuffer(), 0, elements);
    else if (dst instanceof IntBuffer i) i.put(at, own.order(i.order()).rewind().asIntBuffer(), 0, elements);
    dst.position(at + elements);
  }

  /**
   * A frame HWUI drew into an ImageReader is in Skia's order; apksim's own images (the camera's, lockCanvas's) are R, G, B, A
   * already. A copy, because the reader's memory is drawn into again.
   */
  public static ByteBuffer getBuffer(Image.Plane plane) {
    ByteBuffer pixels = plane.getBuffer();
    if (pixels == null || !Frames.isRgba(plane) || !NativeBitmaps.bgra()) return pixels;
    synchronized (PLANES) {
      ByteBuffer own = PLANES.get(plane);
      if (own == null) {
        int size = pixels.capacity();
        own = ByteBuffer.allocateDirect(size).order(pixels.order());
        own.put(0, pixels, 0, size);
        swap(own, 0, size);
        own.limit(pixels.limit()).position(pixels.position());
        PLANES.put(plane, own);
      }
      return own;
    }
  }

  /** The bytes a call moves when red and blue must change places; 0 for the platform's own call, with its errors. */
  private static int swapped(Bitmap bitmap, Buffer buffer) {
    int shift = shift(buffer);
    if (shift < 0 || bitmap.isRecycled() || bitmap.getConfig() != Bitmap.Config.ARGB_8888 || !NativeBitmaps.bgra()) {
      return 0;
    }
    int bytes = bitmap.getByteCount();
    return (long) buffer.remaining() << shift < bytes ? 0 : bytes;
  }

  private static int shift(Buffer b) {
    return b instanceof ByteBuffer ? 0 : b instanceof ShortBuffer ? 1 : b instanceof IntBuffer ? 2 : -1;
  }

  /** Swaps the first and third byte of each pixel, whatever the buffer's order; its position and limit stay. */
  static void swap(ByteBuffer pixels, int at, int bytes) {
    IntBuffer words = pixels.duplicate().order(ByteOrder.LITTLE_ENDIAN).limit(at + bytes).position(at).asIntBuffer();
    int[] chunk = new int[Math.min(CHUNK, words.capacity())];
    for (int from = 0; from < words.capacity(); from += chunk.length) {
      int n = Math.min(chunk.length, words.capacity() - from);
      words.get(from, chunk, 0, n);
      for (int i = 0; i < n; i++) {
        int v = chunk[i];
        chunk[i] = v & 0xff00ff00 | (v & 0xff) << 16 | v >>> 16 & 0xff;
      }
      words.put(from, chunk, 0, n);
    }
  }

  /** The platform's private plane class, whose outer objects say what the plane holds. */
  private static final class Frames {
    private static final java.lang.reflect.Field IMAGE, READER;

    static {
      java.lang.reflect.Field image = null, reader = null;
      try {
        Class<?> plane = Class.forName("android.media.ImageReader$SurfaceImage$SurfacePlane", false,
            ImageReader.class.getClassLoader());
        image = plane.getDeclaredField("this$1");
        reader = image.getType().getDeclaredField("this$0");
        image.setAccessible(true);
        reader.setAccessible(true);
      } catch (ReflectiveOperationException e) {
        System.err.println("[apksim] ImageReader planes keep the Mac's pixel order: " + e);
      }
      IMAGE = image;
      READER = reader;
    }

    static boolean isRgba(Image.Plane plane) {
      if (READER == null || !IMAGE.getDeclaringClass().isInstance(plane)) return false;
      try {
        int format = ((ImageReader) READER.get(IMAGE.get(plane))).getImageFormat();
        return format == PixelFormat.RGBA_8888 || format == PixelFormat.RGBX_8888;
      } catch (IllegalAccessException e) {
        return false;
      }
    }
  }
}
