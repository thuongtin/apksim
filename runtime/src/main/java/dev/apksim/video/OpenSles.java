package dev.apksim.video;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.AudioTrack;
import dev.apksim.Microphone;
import java.nio.ByteBuffer;

/**
 * The sound of one OpenSL ES player or recorder (native/opensles.c, which calls this): an AudioTrack, so its volume
 * stream, muting, the `audio` command and a serve tab know it, or an AudioRecord on the simulated microphone. Where a
 * track would play all at once (`--audio off`, test runs on a host with no output) a {@link VirtualOut} keeps time
 * instead: the app's callbacks come as fast as sound plays, whether or not it is heard.
 */
final class OpenSles {
  private AudioTrack track;
  private VirtualOut clock;
  private AudioRecord record;
  private int frameBytes;

  private static int frameBytes(int channels, int encoding) {
    return channels * (encoding == AudioFormat.ENCODING_PCM_FLOAT ? 4 : encoding == AudioFormat.ENCODING_PCM_8BIT ? 1 : 2);
  }

  private static AudioFormat format(int rate, int channels, int encoding, boolean in) {
    AudioFormat.Builder f = new AudioFormat.Builder().setSampleRate(rate).setEncoding(encoding);
    int mask = in ? (channels == 1 ? AudioFormat.CHANNEL_IN_MONO : channels == 2 ? AudioFormat.CHANNEL_IN_STEREO : 0)
        : switch (channels) {
          case 1 -> AudioFormat.CHANNEL_OUT_MONO;
          case 2 -> AudioFormat.CHANNEL_OUT_STEREO;
          case 4 -> AudioFormat.CHANNEL_OUT_QUAD;
          case 6 -> AudioFormat.CHANNEL_OUT_5POINT1;
          case 8 -> AudioFormat.CHANNEL_OUT_7POINT1_SURROUND;
          default -> 0;
        };
    return (mask != 0 ? f.setChannelMask(mask) : f.setChannelIndexMask((1 << channels) - 1)).build();
  }

  /** A player's output, or null when there can be none in this format. */
  static OpenSles player(int rate, int channels, int encoding, int stream) {
    OpenSles s = new OpenSles();
    s.frameBytes = frameBytes(channels, encoding);
    int buffer = rate / 10 * s.frameBytes;
    if (!SimAudio.available() && !ShadowSimAudioTrack.virtualOutput()) {
      s.clock = new VirtualOut(rate, s.frameBytes, buffer);
      return s;
    }
    s.track = new AudioTrack(new AudioAttributes.Builder().setLegacyStreamType(stream).build(), format(rate, channels, encoding, false),
        buffer, AudioTrack.MODE_STREAM, android.media.AudioManager.AUDIO_SESSION_ID_GENERATE);
    if (s.track.getState() != AudioTrack.STATE_INITIALIZED) return null;
    s.track.setVolume(1f);  // opens the output here, as Realize does on a device: the process's first takes 0.4 s
    return s;
  }

  /** A recorder's input, or null: no microphone (`--mic`), no RECORD_AUDIO, or a format it does not have. */
  static OpenSles recorder(int rate, int channels, int encoding, int source) {
    if (!Microphone.present() || !Microphone.permitted()) return null;
    OpenSles s = new OpenSles();
    s.frameBytes = frameBytes(channels, encoding);
    s.record = new AudioRecord.Builder().setAudioSource(source).setAudioFormat(format(rate, channels, encoding, true))
        .setBufferSizeInBytes(rate / 10 * s.frameBytes).build();
    return s.record.getState() == AudioRecord.STATE_INITIALIZED ? s : null;
  }

  /** Plays or records. */
  void start() {
    if (clock != null) clock.play(true);
    else if (track != null) track.play();
    else record.startRecording();
  }

  /** Stops where it is: what a player had written stays. */
  void pause() {
    if (clock != null) clock.play(false);
    else if (track != null) track.pause();
    else record.stop();
  }

  /** Drops what was written and not played; {@link #played} is 0 again. Only while paused, as AudioTrack has it. */
  void flush() {
    if (clock != null) clock.flush();
    else track.flush();
  }

  /** Takes [bytes] of a direct buffer without waiting: opensles.c keeps less written than the output holds. */
  int write(ByteBuffer from, int bytes) {
    if (clock != null) return clock.write(bytes / frameBytes, false) * frameBytes;
    from.clear();
    return track.write(from, bytes, AudioTrack.WRITE_NON_BLOCKING);
  }

  /** Frames played since the last flush, its low 32 bits. */
  int played() {
    return clock != null ? (int) clock.played() : track.getPlaybackHeadPosition();
  }

  /** Waits for [bytes] of sound and puts them at the start of a direct buffer. */
  int read(ByteBuffer into, int bytes) {
    return record.read(into, bytes, AudioRecord.READ_BLOCKING);
  }

  void volume(float gain) {
    if (track != null) track.setVolume(gain);
  }

  void release() {
    if (clock != null) clock.close();
    if (track != null) track.release();
    if (record != null) record.release();
  }
}
