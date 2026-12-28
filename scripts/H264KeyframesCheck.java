package dev.apksim.video;

import java.nio.ByteBuffer;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * SESSIONS MediaCodec H.264 encoders at once, ROUNDS times each: only the first picture may be a key frame, and each
 * picture is encoded (check-h264-keyframes.sh).
 */
public final class H264KeyframesCheck {
  private static final int SESSIONS = 16, ROUNDS = 4, PICTURES = 60, W = 320, H = 240;

  public static void main(String[] args) throws Exception {
    if (H264Encoder.openYuv(W, H, 4_000_000, 30, H264Encoder.CONSTRAINED_BASELINE, false, false, 0, 0, 0) instanceof H264Encoder probe) probe.close();
    else {
      System.out.println("check-h264-keyframes: skipped, this Mac has no H.264 encoder");
      return;
    }
    AtomicInteger keys = new AtomicInteger(), lost = new AtomicInteger(), pictures = new AtomicInteger();
    Thread[] threads = new Thread[SESSIONS];
    for (int s = 0; s < SESSIONS; s++) {
      boolean constant = s % 2 == 1;  // both kinds of bit rate
      threads[s] = new Thread(() -> {
        ByteBuffer frame = ByteBuffer.allocateDirect(W * H * 3 / 2);
        Random random = new Random(7);
        for (int round = 0; round < ROUNDS; round++) {
          try (H264Encoder e = H264Encoder.openYuv(W, H, 4_000_000, 30, H264Encoder.CONSTRAINED_BASELINE, constant, false, 0, 0, 0)) {
            if (e == null) {
              lost.addAndGet(PICTURES);
              continue;
            }
            for (int n = 0; n < PICTURES; n++) {
              for (int i = 0; i < W * H * 3 / 2; i++) frame.put(i, (byte) (i < W * H ? 88 + random.nextInt(80) : 128));
              byte[] unit = e.encodeYuv(frame, 0, W, W * H, W * H + 1, W, 2, n * 1_000_000L / 30, n == 0);
              if (unit == null || unit.length < 2) lost.incrementAndGet();
              else if (n > 0 && unit[0] == 1) keys.incrementAndGet();
              pictures.incrementAndGet();
            }
          }
        }
      });
      threads[s].setDaemon(true);
      threads[s].start();
    }
    long until = System.nanoTime() + 120_000_000_000L;
    for (Thread t : threads) t.join(Math.max(1, (until - System.nanoTime()) / 1_000_000));
    boolean all = pictures.get() == SESSIONS * ROUNDS * PICTURES;
    System.out.println("check-h264-keyframes: " + keys + " key frames nobody asked for and " + lost + " pictures not encoded, of " + pictures + (all ? "" : " (did not finish)"));
    System.exit(all && keys.get() == 0 && lost.get() == 0 ? 0 : 1);
  }
}
