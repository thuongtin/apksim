package dev.apksim.gl;

import android.graphics.Bitmap;
import android.opengl.GLUtils;
import dev.apksim.NativeBitmaps;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;

/**
 * android.opengl.GLUtils' natives: a Bitmap's pixels as a texture (AOSP's core/jni/android/opengl/util.cpp, whose
 * tables these are). Nothing implemented them, so texImage2D answered success and the texture stayed empty. With the
 * stand-in GL a Bitmap is checked as a device checks it, and nothing is uploaded.
 */
@Implements(GLUtils.class)
public class ShadowSimGLUtils {
  private static final int GL_UNSIGNED_BYTE = 0x1401, GL_HALF_FLOAT = 0x140B, GL_ALPHA = 0x1906, GL_RGB = 0x1907,
      GL_RGBA = 0x1908, GL_UNSIGNED_SHORT_4_4_4_4 = 0x8033, GL_RGB10_A2 = 0x8059, GL_UNSIGNED_SHORT_5_6_5 = 0x8363,
      GL_UNSIGNED_INT_2_10_10_10_REV = 0x8368, GL_RGBA16F = 0x881A, GL_SRGB8_ALPHA8 = 0x8C43;

  @Implementation
  protected static int native_getInternalFormat(Bitmap bitmap) {
    return switch (NativeBitmaps.format(bitmap.getConfig())) {
      case NativeBitmaps.A_8 -> GL_ALPHA;
      case NativeBitmaps.RGBA_4444, NativeBitmaps.RGBA_8888 -> GL_RGBA;
      case NativeBitmaps.RGB_565 -> GL_RGB;
      case NativeBitmaps.RGBA_F16 -> GL_RGBA16F;
      case NativeBitmaps.RGBA_1010102 -> GL_RGB10_A2;
      default -> -1;
    };
  }

  @Implementation
  protected static int native_getType(Bitmap bitmap) {
    return switch (NativeBitmaps.format(bitmap.getConfig())) {
      case NativeBitmaps.A_8, NativeBitmaps.RGBA_8888 -> GL_UNSIGNED_BYTE;
      case NativeBitmaps.RGBA_4444 -> GL_UNSIGNED_SHORT_4_4_4_4;
      case NativeBitmaps.RGB_565 -> GL_UNSIGNED_SHORT_5_6_5;
      case NativeBitmaps.RGBA_F16 -> GL_HALF_FLOAT;
      case NativeBitmaps.RGBA_1010102 -> GL_UNSIGNED_INT_2_10_10_10_REV;
      default -> -1;
    };
  }

  @Implementation
  protected static int native_texImage2D(int target, int level, int internalFormat, Bitmap bitmap, int type, int border) {
    if (internalFormat < 0) internalFormat = native_getInternalFormat(bitmap);
    if (type < 0) type = native_getType(bitmap);
    if (!hasPixels(bitmap) || !fits(bitmap, internalFormat, type)) return -1;
    if (!Gl.on()) return 0;
    try (Arena a = Arena.ofConfined()) {
      Gl.call("glTexImage2D", "VIIIIIIIIP", target, level, internalFormat, bitmap.getWidth(), bitmap.getHeight(), border,
          pixelFormat(internalFormat), type, pixels(a, bitmap));
    }
    return 0;
  }

  @Implementation
  protected static int native_texSubImage2D(int target, int level, int x, int y, Bitmap bitmap, int format, int type) {
    int internalFormat = native_getInternalFormat(bitmap);
    if (format < 0) format = pixelFormat(internalFormat);
    if (!hasPixels(bitmap) || !fits(bitmap, internalFormat, type)) return -1;
    if (!Gl.on()) return 0;
    try (Arena a = Arena.ofConfined()) {
      Gl.call("glTexSubImage2D", "VIIIIIIIIP", target, level, x, y, bitmap.getWidth(), bitmap.getHeight(), format, type,
          pixels(a, bitmap));
    }
    return 0;
  }

  /** Whether GL can read the pixels: a hardware bitmap has none in memory. (GLUtils refused a recycled one.) */
  private static boolean hasPixels(Bitmap bitmap) {
    return bitmap.getConfig() != Bitmap.Config.HARDWARE;
  }

  /** util.cpp's checkInternalFormat: only a Bitmap's own format and type, or sRGB for one of 8 bits a channel. */
  private static boolean fits(Bitmap bitmap, int internalFormat, int type) {
    int own = native_getInternalFormat(bitmap);
    if (own < 0 || type != native_getType(bitmap)) return false;
    return internalFormat == own || (internalFormat == GL_SRGB8_ALPHA8 && bitmap.getConfig() == Bitmap.Config.ARGB_8888);
  }

  private static int pixelFormat(int internalFormat) {
    return internalFormat == GL_RGBA16F || internalFormat == GL_SRGB8_ALPHA8 ? GL_RGBA : internalFormat;
  }

  /**
   * The pixels as Android has them in memory: premultiplied, R first. GL steps from row to row by its unpack alignment
   * (4 unless the app says otherwise, at most 8), which can be further than a row of the Bitmap goes; the room after
   * the last one keeps it from reading past the end.
   */
  private static MemorySegment pixels(Arena a, Bitmap bitmap) {
    int size = bitmap.getRowBytes() * bitmap.getHeight();
    MemorySegment seg = a.allocate(size + 8L * bitmap.getHeight(), 8);
    ByteBuffer px = seg.asSlice(0, size).asByteBuffer();
    bitmap.copyPixelsToBuffer(px);
    if (bitmap.getConfig() == Bitmap.Config.ARGB_8888 && NativeBitmaps.bgra()) {
      IntBuffer ints = px.rewind().order(ByteOrder.nativeOrder()).asIntBuffer();
      for (int i = 0, n = ints.limit(); i < n; i++) {
        int p = ints.get(i);
        ints.put(i, (p & 0xff00ff00) | (p & 0xff) << 16 | (p >>> 16 & 0xff));
      }
    }
    return seg;
  }
}
