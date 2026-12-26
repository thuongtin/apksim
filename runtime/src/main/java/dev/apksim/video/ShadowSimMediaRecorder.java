package dev.apksim.video;

import android.graphics.Bitmap;
import android.media.MediaRecorder;
import android.os.SystemClock;
import android.view.Surface;
import dev.apksim.Descriptors;
import dev.apksim.Microphone;
import java.io.File;
import java.io.FileDescriptor;
import java.io.IOException;
import java.util.Arrays;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadows.ShadowMediaRecorder;

/**
 * MP4 recording on the simulated device. The sound is the simulated microphone's ({@link dev.apksim.Microphone}, --mic),
 * with Android's permission and source rules; without one it is silence, and never host microphone data.
 */
@Implements(MediaRecorder.class)
public class ShadowSimMediaRecorder extends ShadowMediaRecorder {
  private boolean sound, video, paused;
  private int rotation;
  private Boolean privacy;
  private FileDescriptor fd;
  private String path;
  private long started, elapsed, pausedAt;
  private Mp4Writer writer;
  private Mp4Writer.Track pictures, audio;
  private RecorderSound heard;  // null: the audio track is silence, written at stop()
  private Runnable catchUp;  // while recording: takes the sound so far before the microphone's input changes
  private H264Encoder encoder;
  private InputSurface surface, persistent;
  /** The app's monotonic clock at start(), and at the last resume(): see {@link #timeUs(long)}. */
  private long startedNanos, elapsedNanos;
  private boolean toldEarly, nanoPictures, devicePictures;
  private final InputSurface.Taker taker = this::frame;
  private IOException failure;

  protected boolean hasAudio() { return sound; }

  @Implementation protected void setOutputFile(File file) { setOutputFile(file.getPath()); }
  @Implementation protected void setOutputFile(String name) { super.setOutputFile(name); path = name; fd = null; }
  @Implementation protected void setOutputFile(FileDescriptor f) { super.setOutputFile(f); fd = f; path = null; }
  @Implementation
  protected void setAudioSource(int source) {
    // Android's checks: the JNI's range (AUDIO_SOURCE_CNT and the FM tuner), then what the media server refuses an app.
    final int fmTuner = 1998;
    if (source < 0 || source > MediaRecorder.AudioSource.VOICE_PERFORMANCE && source != fmTuner)
      throw new IllegalArgumentException("Invalid audio source");
    if (Microphone.present()
        && (source == fmTuner || source == MediaRecorder.AudioSource.REMOTE_SUBMIX || !Microphone.permitted()))
      throw new RuntimeException("setAudioSource failed.");
    super.setAudioSource(source);
    sound = true;
  }
  @Implementation protected void setVideoSource(int source) { super.setVideoSource(source); video = true; }
  @Implementation protected void setPrivacySensitive(boolean value) { privacy = value; }
  @Implementation protected boolean isPrivacySensitive() {
    return privacy != null ? privacy : getAudioSource() == MediaRecorder.AudioSource.CAMCORDER
        || getAudioSource() == MediaRecorder.AudioSource.VOICE_COMMUNICATION;
  }
  @Implementation
  protected synchronized int getMaxAmplitude() {
    if (heard == null || getState() != STATE_RECORDING) return 0;
    hear();
    return heard.maxAmplitude();
  }

  @Implementation
  protected void setOrientationHint(int degrees) {
    if (degrees < 0 || degrees >= 360 || degrees % 90 != 0) throw new IllegalArgumentException("orientation");
    rotation = degrees;
  }

  @Implementation
  protected synchronized void prepare() {
    if (writer != null) throw new IllegalStateException("already prepared");
    if (getOutputFormat() != MediaRecorder.OutputFormat.MPEG_4 && getOutputFormat() != MediaRecorder.OutputFormat.THREE_GPP)
      throw new UnsupportedOperationException("MediaRecorder needs MP4 or 3GP");
    if (!sound && !video) throw new IllegalStateException("no source");
    if (sound && getAudioEncoder() != 0 && getAudioEncoder() != MediaRecorder.AudioEncoder.AAC)
      throw new UnsupportedOperationException("MediaRecorder needs AAC");
    if (video && (getVideoSource() != MediaRecorder.VideoSource.SURFACE ||
        (getVideoEncoder() != 0 && getVideoEncoder() != MediaRecorder.VideoEncoder.H264)))
      throw new UnsupportedOperationException("MediaRecorder needs a Surface and H.264");
    try {
      if (fd == null && path == null) throw new IOException("no output file");
      writer = new Mp4Writer(fd == null ? path : Descriptors.path(fd), getOutputFormat() == MediaRecorder.OutputFormat.THREE_GPP);
      writer.rotation = rotation;
      if (video) {
        int w = getVideoWidth(), h = getVideoHeight();
        if (w < 16 || h < 16 || w > 4096 || h > 4096 || (w | h) % 2 != 0) throw new IllegalArgumentException("video size");
        encoder = openEncoder();
        if (encoder == null) throw new IOException("no H.264 encoder");
        pictures = new Mp4Writer.Track("video/avc", w, h, 0, 0, new byte[0][]);
        writer.tracks.add(pictures);
        if (persistent != null) (surface = persistent).take(taker, w, h);
      }
      if (sound) {
        int rate = getAudioSamplingRate() <= 0 ? 48000 : getAudioSamplingRate();
        int channels = getAudioChannels() <= 0 ? 1 : getAudioChannels();
        // StagefrightRecorder clips to the encoder's range. Do it before both Capture and the track get their clock.
        if (rate == 64000 || rate == 88200 || rate == 96000) rate = SimEncoder.Aac.RATES.getFirst();
        if (!SimEncoder.Aac.RATES.contains(rate) || channels > 2) throw new IllegalArgumentException("AAC sample rate or channel count");
        int config = SimEncoder.Aac.lcConfig(rate, channels);
        audio = new Mp4Writer.Track("audio/mp4a-latm", 0, 0, rate, channels,
            new byte[][]{{(byte) (config >> 8), (byte) config}});
        writer.tracks.add(audio);
        if (Microphone.present()) {
          // 12200 is StagefrightRecorder's bit rate when the app sets none; the encoder takes its nearest.
          int bitrate = getAudioEncodingBitRate() <= 0 ? 12200 : getAudioEncodingBitRate();
          heard = RecorderSound.open(writer, audio, bitrate);
          if (heard == null) System.err.println("[apksim] MediaRecorder: no AAC encoder for " + rate
              + " Hz (--audio off, or none for this rate or build), so the sound is silence");
        }
      }
      writer.start();
      super.prepare();
    } catch (IOException | RuntimeException e) {
      clear();
      if (e instanceof IOException io) ShadowSimMediaRecorder.<RuntimeException>raise(io);
      else throw (RuntimeException) e;
    }
  }

  @SuppressWarnings("unchecked")
  private static <T extends Throwable> void raise(Throwable e) throws T { throw (T) e; }

  @Implementation
  protected synchronized Surface getSurface() {
    if (pictures == null) throw new IllegalStateException("no prepared video source");
    if (surface == null) surface = new InputSurface(taker, pictures.width, pictures.height);
    return surface.surface;
  }

  @Implementation
  protected synchronized void native_setInputSurface(Surface surface) {
    if (writer != null) throw new IllegalStateException("already prepared");
    persistent = InputSurface.of(surface);
    if (persistent == null) throw new IllegalArgumentException("the Surface is released");
  }

  @Implementation
  protected synchronized void start() {
    if (writer == null || getState() == STATE_RECORDING) throw new IllegalStateException("not prepared");
    started = SystemClock.elapsedRealtimeNanos();
    startedNanos = System.nanoTime();
    super.start();
    if (heard != null) {
      RecorderSound mine = heard;
      catchUp = () -> {
        synchronized (this) {
          if (heard != mine) return;
          if (paused) passPaused();  // the old input's part of the pause, so that the new one begins here
          else hear();
        }
      };
      Microphone.beforeSwitch(catchUp);
      int installed = Microphone.installs();
      Thread listener = new Thread(() -> listen(mine, installed), "apksim-recorder-audio");
      listener.setDaemon(true);
      listener.start();
    }
  }

  /**
   * Takes the sound as time passes, until clear(), or until
   * the next test's device is set up: a test may leave its recorder behind.
   */
  private void listen(RecorderSound mine, int installed) {
    while (true) {
      try {
        Thread.sleep(20);
      } catch (InterruptedException e) {
        return;
      }
      synchronized (this) {
        if (heard != mine || Microphone.installs() != installed) return;
        if (!paused) hear();
      }
    }
  }

  /** Under this object's lock. A failure to write is reported by stop(), as a picture's is. */
  private void hear() {
    if (paused || failure != null) return;
    try {
      heard.hear(timeUs());
    } catch (IOException e) {
      failure = e;
    }
  }

  /** Under this object's lock, while paused: the microphone's sound up to now is left out. */
  private void passPaused() {
    long now = SystemClock.elapsedRealtimeNanos();
    heard.skip((now - pausedAt) / 1000);
    pausedAt = now;
  }

  private long timeUs() {
    return (elapsed + (paused ? 0 : SystemClock.elapsedRealtimeNanos() - started)) / 1000;
  }

  @Implementation protected synchronized void pause() {
    if (getState() != STATE_RECORDING) throw new IllegalStateException("not recording");
    if (heard != null) hear();  // up to here; resume() drops the rest
    if (!paused) {
      pausedAt = SystemClock.elapsedRealtimeNanos();
      elapsed += pausedAt - started;
      elapsedNanos += System.nanoTime() - startedNanos;
    }
    paused = true;
  }

  @Implementation protected synchronized void resume() {
    if (getState() != STATE_RECORDING) throw new IllegalStateException("not recording");
    if (paused) {
      if (heard != null) passPaused();
      started = SystemClock.elapsedRealtimeNanos();
      startedNanos = System.nanoTime();
    }
    paused = false;
  }

  private H264Encoder openEncoder() {
    int rate = getVideoEncodingBitRate();
    if (rate <= 0) rate = getVideoWidth() * getVideoHeight() * 6;
    return H264Encoder.open(getVideoWidth(), getVideoHeight(), Math.max(128, rate / 1000));
  }

  /**
   * Where in the movie a picture its producer gave a time belongs: how long after start() (or resume()) that is, less than 0 for one
   * from before. An app may read either of two clocks here, System.nanoTime() or the device's (SystemClock),
   * where a device has one: the picture's is the one it is nearer to.
   */
  private long timeUs(long ns) {
    if (ns == InputSurface.NOW) return timeUs();
    long real = System.nanoTime(), device = SystemClock.elapsedRealtimeNanos();
    boolean nanos = Math.abs(ns - real) < Math.abs(ns - device);
    long since = ns - (nanos ? startedNanos : started);
    if (since < 0) return -1;
    if (nanos) nanoPictures = true;
    else devicePictures = true;
    if (nanoPictures && devicePictures) {
      // The two test clocks can advance at different speeds, or one can stand still. Put both
      // sources on the longer active timeline, keeping the picture's age on its own clock.
      long active = Math.max(elapsedNanos + (real - startedNanos), elapsed + (device - started));
      return (active - ((nanos ? real : device) - ns)) / 1000;
    }
    return ((nanos ? elapsedNanos : elapsed) + since) / 1000;
  }

  private synchronized void frame(Bitmap b, long timeNs) {
    if (surface == null || getState() != STATE_RECORDING || paused || failure != null) return;
    long us = timeUs(timeNs);
    if (us < 0) {
      // As Android's recorder does ("skip-frames-before", MediaCodecSource): times that count from 0 record nothing.
      if (!toldEarly) System.err.println("[apksim] MediaRecorder: a picture with a time from before start() is left out, as on a device");
      toldEarly = true;
      return;
    }
    if (pictures.count > 0 && us <= pictures.pts[pictures.count - 1]) return;
    byte[] unit = encoder.encode(b, us, pictures.count == 0);
    // A real-time encoder can skip a frame to stay within its bit rate (an empty unit) or fail. A recording keeps every
    // picture, unlike FrameStream, so a new encoder starts at this one with a keyframe, over the bit rate if need be.
    if (unit == null || unit.length == 0) {
      encoder.close();
      encoder = openEncoder();
      if (encoder != null) unit = encoder.encode(b, us, true);
    }
    if (unit == null || unit.length < 2) { failure = new IOException("H.264 encode failed"); return; }
    byte[] data = Arrays.copyOfRange(unit, 1, unit.length);
    if (pictures.count == 0) pictures.csd = new byte[][]{data};
    try {
      writer.write(pictures, data, us, unit[0] == 1);
    } catch (IOException e) {
      failure = e;
    }
  }

  @Implementation
  protected void stop() {
    Surface own = ownSurface();
    try {
      finish();
    } finally {
      dropFrames(own);
    }
  }

  private synchronized void finish() {
    if (getState() != STATE_RECORDING) throw new IllegalStateException("not recording");
    try {
      if (failure != null) throw failure;
      long us = timeUs();
      // Thread.sleep need not advance the device clock. Also cover the active time of pictures
      // stamped with nanoTime even when the device clock has already advanced one AAC block.
      long block = RecorderSound.BLOCK * 1_000_000L;
      long frameUs = audio == null ? 0 : Math.ceilDiv(block, audio.rate);
      if (us < frameUs || nanoPictures) {
        long realUs = (elapsedNanos + (paused ? 0 : System.nanoTime() - startedNanos)) / 1000;
        us = Math.max(us, realUs);
      }
      if (pictures != null && pictures.count > 0) pictures.endUs = Math.max(us, pictures.pts[pictures.count - 1] + 1);
      // Do not manufacture the first packet from encoder priming or a fraction of a block of silence.
      if (heard != null && us >= frameUs) {
        heard.finish(us);
      } else if (audio != null && us >= frameUs) {
        // One AAC-LC raw_data_block of silence, 1024 samples, one single or channel-pair element.
        byte[] silence = audio.channels == 1 ? new byte[]{1, 24, 32, 7} : new byte[]{33, 16, 4, 96, -116, 28};
        for (long i = 0; i * block / audio.rate < us; i++) writer.write(audio, silence, i * block / audio.rate, true);
        audio.endUs = us;
      }
      // Finalize the movie even on an empty track. Only MediaRecorder rejects missing tracks, not MediaMuxer.
      writer.stop();
      if (audio != null && (us < frameUs || audio.count == 0)) throw new IOException("no AAC packets");
      if (pictures != null && pictures.count == 0) throw new IOException("no video frames");
    } catch (IOException e) {
      throw new RuntimeException("stop failed.", e);
    } finally {
      clear();
      super.stop();
    }
  }

  @Implementation
  protected void reset() {
    Surface own = ownSurface();
    synchronized (this) {
      clear();
      super.reset();
    }
    dropFrames(own);
  }

  @Implementation
  protected void release() {
    Surface own = ownSurface();
    synchronized (this) {
      clear();
      super.release();
    }
    dropFrames(own);
  }

  /** The Surface made here (getSurface), or null. */
  private synchronized Surface ownSurface() {
    return surface == null || surface == persistent ? null : surface.surface;
  }

  /** Once [own] is closed: the pictures a Canvas drew into it. Without this object's lock, which a posted Canvas waits for. */
  private void dropFrames(Surface own) {
    if (own != null && ownSurface() != own) ShadowSimSurface.dropFrames(own);
  }

  private void clear() {
    if (surface != null && surface == persistent) surface.leave(taker);
    else if (surface != null) surface.close();
    if (encoder != null) encoder.close();
    if (catchUp != null) Microphone.forget(catchUp);
    catchUp = null;
    if (heard != null) heard.close();
    heard = null;
    if (writer != null) try { writer.close(); } catch (IOException ignored) {}
    surface = persistent = null;
    encoder = null;
    writer = null;
    pictures = audio = null;
    fd = null;
    path = null;
    failure = null;
    privacy = null;
    elapsedNanos = elapsed = rotation = 0;
    paused = sound = video = toldEarly = false;
    nanoPictures = devicePictures = false;
  }
}
