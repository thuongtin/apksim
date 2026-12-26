package dev.apksim.composeapp

import android.Manifest
import android.graphics.Color
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaRecorder
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** MediaRecorder's sound is what the simulated microphone hears (`-e mic synthetic -- --mic synthetic`). */
@Suppress("DEPRECATION")
@RunWith(AndroidJUnit4::class)
class MediaRecorderSoundTest {
  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val context = instrumentation.targetContext
  private val wav = File(context.cacheDir, "recorder-mic.wav")

  @Before
  fun microphone() {
    assumeTrue(Build.FINGERPRINT == "robolectric" && InstrumentationRegistry.getArguments().getString("mic") == "synthetic")
    shell("pm grant ${context.packageName} ${Manifest.permission.RECORD_AUDIO}")
    // Half a second of silence, then a 1 kHz tone.
    hear(ShortArray(48_000 * 3) { if (it < 24_000) 0 else (10_000 * sin(2 * PI * 1000 * it / 48_000)).toInt().toShort() })
  }

  @After
  fun tidy() {
    shell("apksim mic synthetic")
    wav.delete()
  }

  @Test
  fun aMovieHasTheToneInStepWithItsPictures() {
    // `-e keep PATH` (a path on the Mac) leaves a copy to measure from outside.
    val file = File(context.cacheDir, "recorder-sound.mp4")
    record(file, video = true, millis = 1500)
    InstrumentationRegistry.getArguments().getString("keep")?.let { file.copyTo(File(it), overwrite = true) }
    // The edit list has players skip the AAC encoder's priming (2112 samples on a Mac), so the two tracks start together.
    val bytes = file.readBytes()
    val skipped = (0..bytes.size - 20).filter { String(bytes, it, 4) == "elst" }.map { ByteBuffer.wrap(bytes, it + 16, 4).int }
    assertTrue("edit lists start at $skipped", skipped.any { it in 1_000..3_000 })
    val (pcm, us) = sound(file)
    assertTrue("$us us of sound", us in 1_400_000..1_800_000)
    val onset = pcm.indexOfFirst { abs(it.toInt()) > 3000 }
    // The tone begins half a second in; a decoder that keeps the encoder's delay hears it that much later (under 50 ms).
    assertTrue("the tone at ${onset / 48} ms", onset / 48 in 470..600)
    assertTrue("silence before the tone", pcm.copyOf(20_000).all { abs(it.toInt()) < 500 })
    val tone = pcm.copyOfRange(onset + 4_800, onset + 4_800 + 24_000)
    val level = Math.sqrt(tone.sumOf { it.toDouble() * it } / tone.size)
    assertTrue("level $level", level in 5_000.0..9_000.0)
    val crossings = (1 until tone.size).count { tone[it - 1] < 0 && tone[it] >= 0 }
    assertTrue("$crossings cycles in half a second", crossings in 490..510)
  }

  @Test fun a64kRequestKeepsTheTone() = checkRate(64_000)
  @Test fun an88kRequestKeepsTheTone() = checkRate(88_200)
  @Test fun a96kRequestKeepsTheTone() = checkRate(96_000)

  private fun checkRate(rate: Int) {
    val file = File(context.cacheDir, "sound-$rate.mp4")
    record(file, video = true, millis = 1500, rate = rate)
    InstrumentationRegistry.getArguments().getString("keepRates")?.let { file.copyTo(File(it, file.name), overwrite = true) }
    val (pcm, us) = sound(file)
    assertTrue("$rate: $us us", us in 1_450_000..1_650_000)
    val onset = pcm.indexOfFirst { abs(it.toInt()) > 3000 }
    assertTrue("$rate: first loud sample $onset", onset in 22_560..28_800)
    val tone = pcm.copyOfRange(33_600, 57_600)
    val crossings = (1 until tone.size).count { tone[it - 1] < 0 && tone[it] >= 0 }
    assertTrue("$rate: $crossings cycles in half a second", crossings in 490..510)
  }

  @Test fun realTimeOnEitherSideOfAPauseCountsWhenTheTestClockStandsStill() {
    val file = File(context.cacheDir, "sleep.m4a")
    val recorder = prepared(file, video = false)
    try {
      recorder.start()
      Thread.sleep(350)
      recorder.pause()
      Thread.sleep(400)
      recorder.resume()
      Thread.sleep(350)
      recorder.stop()
    } finally {
      recorder.release()
    }
    val (pcm, us) = sound(file)
    assertTrue("$us us without the pause", us in 670_000..990_000)
    assertTrue("not an empty AAC flush", pcm.any { it > 3000 })
  }

  @Test fun stoppingBeforeAnyAudioFails() = incomplete(video = false)
  @Test fun stoppingBeforeEitherTrackFails() = incomplete(video = true)
  @Test fun audioWithoutAPictureFails() = incomplete(video = true, waitForSound = true)
  @Test fun aPictureWithoutAudioFails() = incomplete(video = true, draw = true)

  private fun incomplete(video: Boolean, waitForSound: Boolean = false, draw: Boolean = false) {
    val file = File(context.cacheDir, "unfinished.mp4")
    val recorder = prepared(file, video, rate = 8000)
    val listeners = Thread.getAllStackTraces().keys
    try {
      val surface = if (draw) recorder.surface else null
      recorder.start()
      if (waitForSound) SystemClock.sleep(300)
      if (surface != null) {
        val canvas = surface.lockCanvas(null)
        canvas.drawColor(Color.RED)
        surface.unlockCanvasAndPost(canvas)
      }
      val error = assertThrows(RuntimeException::class.java) { recorder.stop() }
      assertTrue(error.toString(), error.message.orEmpty().contains("stop failed"))
    } finally {
      recorder.release()
    }
    assertTrue("movie box after failed stop", file.readBytes().decodeToString().contains("moov"))
    assertTrue("the app removes the unfinished file", file.delete())
    for (thread in Thread.getAllStackTraces().keys) {
      if (thread.name != "apksim-recorder-audio" || thread in listeners) continue
      thread.join(1000)
      assertTrue("listener still running after release", !thread.isAlive)
    }
  }

  @Test
  fun aLateSwitchDuringPauseSkipsOnlyTheRestOfThePause() {
    val file = File(context.cacheDir, "late-switch.m4a")
    val recorder = prepared(file, video = false)
    try {
      recorder.start()
      SystemClock.sleep(100)
      recorder.pause()
      SystemClock.sleep(700)
      assertTrue(shell("apksim mic file ${wav.path}").contains("mic: file"))
      SystemClock.sleep(200)
      recorder.resume()
      SystemClock.sleep(800)
      recorder.stop()
    } finally {
      recorder.release()
    }
    val (pcm, us) = sound(file)
    assertTrue("$us us of sound", us in 870_000..1_050_000)
    // 100 ms recorded before the pause, then 500 - 200 ms of the new input's silence.
    val onset = pcm.indexOfFirst { abs(it.toInt()) > 3000 }
    assertTrue("the tone at ${onset / 48} ms", onset / 48 in 370..490)
  }

  @Test
  fun pausedSoundIsLeftOut() {
    val file = File(context.cacheDir, "paused.m4a")
    record(file, video = false, millis = 800, pause = 600)
    val (pcm, us) = sound(file)
    assertTrue("$us us of sound", us in 750_000..1_000_000)
    // The pause (300 to 900 ms of the input) took the tone's start: it is there as soon as the recording goes on.
    val onset = pcm.indexOfFirst { abs(it.toInt()) > 3000 }
    assertTrue("the tone at ${onset / 48} ms", onset / 48 in 270..400)
  }

  @Test
  fun aSwitchedInputKeepsWhatWasHeardBefore() {
    val file = File(context.cacheDir, "switched.m4a")
    val recorder = prepared(file, video = false)
    try {
      recorder.start()
      SystemClock.sleep(1000)  // the tone has begun
      shell("apksim mic off")
      SystemClock.sleep(500)
      recorder.stop()
    } finally {
      recorder.release()
    }
    val (pcm, _) = sound(file)
    val heard = pcm.copyOfRange(30_000, 45_000)  // 625 to 937 ms: before the switch
    assertTrue("the tone before the switch: ${heard.maxOrNull()}", heard.any { it > 5_000 })
    assertTrue("silence after it", pcm.copyOfRange(55_000, pcm.size).all { abs(it.toInt()) < 500 })
  }

  @Test
  fun anInputSwitchedWhilePausedHasGoneOnSinceTheSwitch() {
    val file = File(context.cacheDir, "switched-paused.m4a")
    val recorder = prepared(file, video = false)
    try {
      recorder.start()
      SystemClock.sleep(100)
      recorder.pause()
      assertTrue(shell("apksim mic file ${wav.path}").contains("mic: file"))  // from its beginning, as a new input
      SystemClock.sleep(700)  // past its half second of silence
      recorder.resume()
      SystemClock.sleep(400)
      recorder.stop()
    } finally {
      recorder.release()
    }
    val (pcm, _) = sound(file)
    val onset = pcm.indexOfFirst { abs(it.toInt()) > 3000 }
    assertTrue("the tone at ${onset / 48} ms", onset / 48 in 70..220)
  }

  @Test
  fun maxAmplitudeFollowsTheInput() {
    val file = File(context.cacheDir, "amplitude.m4a")
    val recorder = prepared(file, video = false)
    try {
      recorder.start()
      assertEquals(0, recorder.maxAmplitude)  // the first call starts the measuring
      SystemClock.sleep(200)
      assertEquals(0, recorder.maxAmplitude)
      SystemClock.sleep(600)
      val loud = recorder.maxAmplitude
      assertTrue("$loud", loud in 9_900..10_000)
      recorder.stop()
    } finally {
      recorder.release()
    }
  }

  @Test
  fun aMicrophoneSwitchedOffIsRecordedAsSilence() {
    shell("apksim mic off")
    val file = File(context.cacheDir, "off.m4a")
    record(file, video = false, millis = 800)
    val (pcm, _) = sound(file)
    assertTrue(pcm.size > 30_000 && pcm.all { abs(it.toInt()) < 10 })
  }

  @Test
  fun theMicrophoneNeedsThePermissionAndARealSource() {
    val recorder = MediaRecorder()
    try {
      assertThrows(IllegalArgumentException::class.java) { recorder.setAudioSource(500) }
      shell("pm revoke ${context.packageName} ${Manifest.permission.RECORD_AUDIO}")
      val refused = assertThrows(RuntimeException::class.java) { recorder.setAudioSource(MediaRecorder.AudioSource.MIC) }
      assertEquals("setAudioSource failed.", refused.message)
      shell("pm grant ${context.packageName} ${Manifest.permission.RECORD_AUDIO}")
      assertThrows(RuntimeException::class.java) { recorder.setAudioSource(MediaRecorder.AudioSource.REMOTE_SUBMIX) }
      recorder.setAudioSource(MediaRecorder.AudioSource.CAMCORDER)
    } finally {
      recorder.release()
    }
  }

  private fun prepared(file: File, video: Boolean, rate: Int = 48_000): MediaRecorder {
    val recorder = MediaRecorder()
    recorder.setAudioSource(MediaRecorder.AudioSource.MIC)
    if (video) recorder.setVideoSource(MediaRecorder.VideoSource.SURFACE)
    recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
    recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
    recorder.setAudioSamplingRate(rate)
    recorder.setAudioChannels(1)
    recorder.setAudioEncodingBitRate(128_000)
    if (video) {
      recorder.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
      recorder.setVideoSize(320, 240)
      recorder.setVideoFrameRate(30)
    }
    recorder.setOutputFile(file)
    recorder.prepare()
    return recorder
  }

  /** Records [millis] of the movie, with a [pause] after the first 300. Pictures are red, then green from 500 ms on. */
  private fun record(file: File, video: Boolean, millis: Long, pause: Long = 0, rate: Int = 48_000) {
    val recorder = prepared(file, video, rate)
    try {
      val surface = if (video) recorder.surface else null
      recorder.start()
      val start = SystemClock.elapsedRealtime()
      var paused = pause == 0L
      while (SystemClock.elapsedRealtime() - start < millis + pause) {
        val at = SystemClock.elapsedRealtime() - start
        if (!paused && at >= 300) {
          recorder.pause()
          SystemClock.sleep(pause)
          recorder.resume()
          paused = true
        }
        if (surface != null) {
          val canvas = surface.lockCanvas(null)
          canvas.drawColor(if (at < 500) Color.RED else Color.GREEN)
          surface.unlockCanvasAndPost(canvas)
        }
        SystemClock.sleep(10)
      }
      recorder.stop()
    } finally {
      recorder.release()
    }
  }

  /** The file's sound track decoded, and the track's duration. */
  private fun sound(file: File): Pair<ShortArray, Long> {
    val extractor = MediaExtractor()
    val out = ByteArrayOutputStream()
    try {
      extractor.setDataSource(file.path)
      val track = (0 until extractor.trackCount).first { mime(extractor.getTrackFormat(it)) == MediaFormat.MIMETYPE_AUDIO_AAC }
      val format = extractor.getTrackFormat(track)
      assertEquals(48_000, format.getInteger(MediaFormat.KEY_SAMPLE_RATE))
      extractor.selectTrack(track)
      val codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
      try {
        codec.configure(format, null, null, 0)
        codec.start()
        val info = MediaCodec.BufferInfo()
        var fed = false
        val until = SystemClock.elapsedRealtime() + 20_000
        while (true) {
          assertTrue("the decoder did not end", SystemClock.elapsedRealtime() < until)
          if (!fed) {
            val i = codec.dequeueInputBuffer(10_000)
            if (i >= 0) {
              val n = extractor.readSampleData(codec.getInputBuffer(i)!!, 0)
              if (n < 0) {
                codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                fed = true
              } else {
                codec.queueInputBuffer(i, 0, n, extractor.sampleTime, 0)
                extractor.advance()
              }
            }
          }
          val o = codec.dequeueOutputBuffer(info, 10_000)
          if (o < 0) continue
          val bytes = ByteArray(info.size)
          codec.getOutputBuffer(o)!!.apply { position(info.offset) }.get(bytes)
          out.write(bytes)
          codec.releaseOutputBuffer(o, false)
          if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
        }
      } finally {
        codec.release()
      }
      val pcm = ByteBuffer.wrap(out.toByteArray()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
      return ShortArray(pcm.remaining()).also { pcm.get(it) } to format.getLong(MediaFormat.KEY_DURATION)
    } finally {
      extractor.release()
    }
  }

  private fun mime(format: MediaFormat) = format.getString(MediaFormat.KEY_MIME)

  private fun hear(samples: ShortArray) {
    val b = ByteBuffer.allocate(44 + samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
    b.put("RIFF".toByteArray()).putInt(36 + samples.size * 2).put("WAVEfmt ".toByteArray()).putInt(16).putShort(1).putShort(1)
    b.putInt(48_000).putInt(96_000).putShort(2).putShort(16).put("data".toByteArray()).putInt(samples.size * 2)
    samples.forEach { b.putShort(it) }
    wav.writeBytes(b.array())
    val answer = shell("apksim mic file ${wav.path}")
    assertTrue(answer, answer.contains("mic: file"))
  }

  private fun shell(command: String): String =
    ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use { it.readBytes().decodeToString() }
}
