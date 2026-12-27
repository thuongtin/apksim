package dev.apksim;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Base64;
import java.util.zip.CRC32C;

/**
 * `thumb MAXPX [HASH]`: the screen made small, for a program on this Mac that shows it about once a second (the manager's
 * desk). Nothing is written to disk or compressed: the latest frame is divided by the smallest whole factor that brings
 * its long side to MAXPX or under, and answered in one line, {@code thumb W H HASH BASE64}, the pixels as the renderer
 * lays them out (BGRA). HASH is what the caller already shows: the answer is {@code same} when the pixels still have it.
 */
final class Thumbnail {
  private Thumbnail() {}

  /** The factor a `w` x `h` frame is divided by so that neither side is over `max`. */
  static int factor(int w, int h, int max) {
    return Math.max(1, (Math.max(w, h) + max - 1) / max);
  }

  /**
   * The frame divided by `factor`: each pixel is the mean of four of its block, which at a factor of 2 is all of it.
   * `w / factor` x `h / factor` pixels; a remainder at the right and bottom edges is left out.
   */
  static byte[] shrink(ByteBuffer pixels, int w, int h, int factor) {
    int tw = w / factor, th = h / factor, near = factor / 4, far = factor == 1 ? 0 : Math.max(near + 1, factor * 3 / 4);
    ByteBuffer in = pixels.duplicate().order(ByteOrder.LITTLE_ENDIAN);
    byte[] out = new byte[tw * th * 4];
    ByteBuffer to = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN);
    for (int y = 0; y < th; y++) {
      int top = (y * factor + near) * w, bottom = (y * factor + far) * w;
      for (int x = 0; x < tw; x++) {
        int left = x * factor + near, right = x * factor + far;
        int a = in.getInt((top + left) * 4), b = in.getInt((top + right) * 4);
        int c = in.getInt((bottom + left) * 4), d = in.getInt((bottom + right) * 4);
        // Two channels at a time: each has eight bits of room above it for the sum of four.
        int low = (a & 0x00ff00ff) + (b & 0x00ff00ff) + (c & 0x00ff00ff) + (d & 0x00ff00ff);
        int high = (a >>> 8 & 0x00ff00ff) + (b >>> 8 & 0x00ff00ff) + (c >>> 8 & 0x00ff00ff) + (d >>> 8 & 0x00ff00ff);
        to.putInt((low >>> 2 & 0x00ff00ff) | (high >>> 2 & 0x00ff00ff) << 8);
      }
    }
    return out;
  }

  /** What names these pixels in an answer. */
  static String hash(byte[] small, int w, int h) {
    CRC32C crc = new CRC32C();
    crc.update(small);
    return Long.toHexString(crc.getValue()) + '-' + w + 'x' + h;
  }

  /** The answer for these pixels to a caller that shows `shown` (null: nothing yet). */
  static String answer(byte[] small, int w, int h, String shown) {
    String hash = hash(small, w, h);
    if (hash.equals(shown)) return "same";
    return "thumb " + w + ' ' + h + ' ' + hash + ' ' + Base64.getEncoder().encodeToString(small);
  }
}
