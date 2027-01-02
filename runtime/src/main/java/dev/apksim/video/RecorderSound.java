package dev.apksim.video;

import dev.apksim.Microphone;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * MediaRecorder's sound with a simulated microphone (--mic): what a {@link Microphone.Capture} hears, encoded as AAC-LC.
 * A sample's place is the recorder's clock, the one the pictures are timed by, so the two stay together. Not thread safe:
 * the recorder calls it under its own lock.
 */
final class RecorderSound {
  static final int BLOCK = 1024;
  private static final int PACKET = 8192;

  final Mp4Writer.Track track;
  private final Mp4Writer writer;
  private final Microphone.Capture microphone;
  private final int frameBytes;
  private final ByteBuffer pcm, packet;
  private long encoder;
  private long frames;  // of the recording, given to the encoder or waiting in [pcm]
  private int filled;  // frames waiting in [pcm]
  private long packets;
  private int peak;
  private boolean measuring;

  /** Null when there is no AAC encoder (--audio off, or a Linux build without one). */
  static RecorderSound open(Mp4Writer writer, Mp4Writer.Track track, int bitrate) {
    if (!SimAudio.encoderAvailable()) return null;
    long encoder = SimAudio.nativeEncoderCreate(track.rate, track.channels, bitrate);
    return encoder == 0 ? null : new RecorderSound(writer, track, encoder);
  }

  private RecorderSound(Mp4Writer writer, Mp4Writer.Track track, long encoder) {
    this.writer = writer;
    this.track = track;
    this.encoder = encoder;
    track.delay = SimAudio.nativeEncoderDelay(encoder);
    microphone = new Microphone.Capture(track.rate, track.channels, android.media.AudioFormat.ENCODING_PCM_16BIT);
    frameBytes = 2 * track.channels;
    pcm = direct(BLOCK * frameBytes);
    packet = direct(PACKET);
  }

  private static ByteBuffer direct(int bytes) {
    return ByteBuffer.allocateDirect(bytes).order(ByteOrder.LITTLE_ENDIAN);
  }

  /** The recording starts now: what a program sends (`micwatch`) is placed by this. */
  void start() {
    microphone.start();
  }

  /** How far short of [us] to stop while a program's next piece is awaited, in microseconds. */
  long behindUs(long us) {
    return microphone.behindUs(framesAt(us) - frames);
  }

  /** Records what was heard up to [us] into the recording. */
  void hear(long us) throws IOException {
    for (long want = framesAt(us) - frames; want > 0; ) {
      int n = (int) Math.min(want, BLOCK - filled);
      ByteBuffer into = pcm.slice(filled * frameBytes, n * frameBytes).order(ByteOrder.LITTLE_ENDIAN);
      microphone.take(into, n);
      for (int i = 0; i < n * track.channels; i++) peak = Math.max(peak, Math.abs(into.getShort(i * 2)));
      filled += n;
      frames += n;
      want -= n;
      if (filled == BLOCK) {
        encode(BLOCK, false);
        filled = 0;
      }
    }
  }

  /** Leaves out [us] of sound, a pause: the microphone goes on hearing meanwhile. */
  void skip(long us) {
    microphone.pass(framesAt(us));
  }

  /** The largest sample since the last call. As Android's AudioSource, the first call only starts the measuring. */
  int maxAmplitude() {
    int value = measuring ? Math.min(peak, Short.MAX_VALUE) : 0;
    measuring = true;
    peak = 0;
    return value;
  }

  /** The recording ends [us] in: every sample up to there is encoded and written, then the encoder's last packets. */
  void finish(long us) throws IOException {
    hear(us);
    if (filled > 0) encode(filled, false);
    filled = 0;
    while (encode(0, true)) { }
    track.endUs = us + track.delay * 1_000_000L / track.rate;
  }

  void close() {
    microphone.stop();
    if (encoder != 0) SimAudio.nativeEncoderRelease(encoder);
    encoder = 0;
  }

  private long framesAt(long us) {
    return us * track.rate / 1_000_000L;
  }

  /** Writes the packet the encoder has, if any: whether it had one. */
  private boolean encode(int count, boolean end) throws IOException {
    int n = SimAudio.nativeEncode(encoder, pcm, 0, count, end, packet, PACKET);
    if (n < 0) throw new IOException("AAC encode failed");
    if (n == 0) return false;
    byte[] data = new byte[n];
    packet.get(0, data);
    writer.write(track, data, packets++ * BLOCK * 1_000_000L / track.rate, true);
    return true;
  }
}
