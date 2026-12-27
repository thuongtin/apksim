package dev.apksim;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Base64;

/** `thumb`'s pixels and answers (Thumbnail.java), with no device (scripts/check-thumbnail.sh). */
final class ThumbnailCheck {
  public static void main(String[] args) {
    check(Thumbnail.factor(822, 1782, 900) == 2, "a phone at 900");
    check(Thumbnail.factor(1782, 822, 900) == 2, "the same turned");
    check(Thumbnail.factor(1440, 3120, 700) == 5, "a large phone at 700");
    check(Thumbnail.factor(454, 454, 900) == 1, "a watch is not divided");

    // 4x2, divided by 2: each pixel is the mean of its four, per channel, and no channel runs into the next.
    ByteBuffer frame = frame(4, 2, 0xff000000, 0xff0000ff, 0x00ffffff, 0x00ffffff,
                                   0xff00ff00, 0xffff0000, 0x00ffffff, 0x00ffffff);
    byte[] small = Thumbnail.shrink(frame, 4, 2, 2);
    check(pixel(small, 0) == 0xff3f3f3f, "mean of four: " + Integer.toHexString(pixel(small, 0)));
    check(pixel(small, 1) == 0x00ffffff, "full channels: " + Integer.toHexString(pixel(small, 1)));
    check(frame.position() == 0, "the frame's position is left alone");

    // A factor of 1 is the frame; a remainder at the edges is left out.
    byte[] same = Thumbnail.shrink(frame, 4, 2, 1);
    check(same.length == 32 && pixel(same, 1) == 0xff0000ff && pixel(same, 4) == 0xff00ff00, "a factor of 1");
    check(Thumbnail.shrink(frame(5, 3), 5, 3, 2).length == 2 * 1 * 4, "remainders");

    String answer = Thumbnail.answer(small, 2, 1, null);
    String[] words = answer.split(" ");
    check(words.length == 5 && words[0].equals("thumb") && words[1].equals("2") && words[2].equals("1"), answer);
    check(java.util.Arrays.equals(Base64.getDecoder().decode(words[4]), small), "the pixels as sent");
    check(Thumbnail.answer(small, 2, 1, words[3]).equals("same"), "shown already");
    check(Thumbnail.answer(small, 1, 2, words[3]).startsWith("thumb 1 2 "), "the same bytes turned are another picture");
    System.out.println("thumbnail: ok");
  }

  private static ByteBuffer frame(int w, int h, int... pixels) {
    ByteBuffer b = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.LITTLE_ENDIAN);
    for (int p : pixels) b.putInt(p);
    b.clear();
    return b;
  }

  private static int pixel(byte[] bytes, int i) {
    return ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).getInt(i * 4);
  }

  private static void check(boolean ok, String what) {
    if (!ok) throw new AssertionError(what);
  }
}
