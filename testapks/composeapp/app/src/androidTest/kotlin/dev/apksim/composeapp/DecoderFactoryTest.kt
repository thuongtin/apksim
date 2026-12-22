package dev.apksim.composeapp

import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.EglBase
import org.webrtc.VideoCodecInfo
import org.webrtc.VideoDecoder
import org.webrtc.VideoDecoderFactory

/**
 * An app's libwebrtc makes its decoder factory with any constructor that its version has. apksim gives it a subclass of its
 * own, which had two of the three: NoSuchMethodError at the first call of an app whose libwebrtc has the other.
 */
@RunWith(AndroidJUnit4::class)
class DecoderFactoryTest {
  private class Named(private val codec: String) : VideoDecoderFactory {
    override fun createDecoder(info: VideoCodecInfo): VideoDecoder? =
      if (info.name == codec) object : VideoDecoder { override fun getImplementationName() = codec } else null

    override fun getSupportedCodecs() = arrayOf(VideoCodecInfo(codec, emptyMap(), emptyList()))
  }

  /** The app's own codecs in their order; apksim lists H.264 ahead of them where it can decode it. */
  private fun codecs(f: VideoDecoderFactory) = f.supportedCodecs.map { it.name }.filter { it != "H264" }

  @Test
  fun aDecoderFactoryIsMadeFromAnEglContext() {
    assertEquals(emptyList<String>(), codecs(DefaultVideoDecoderFactory(null as EglBase.Context?)))
  }

  @Test
  fun aDecoderFactoryIsMadeFromAHardwareOne() {
    assertEquals(listOf("VP8"), codecs(DefaultVideoDecoderFactory(Named("VP8"))))
  }

  @Test
  fun aDecoderFactoryIsMadeFromAHardwareAndASoftwareOne() {
    val factory = DefaultVideoDecoderFactory(Named("VP8"), Named("VP9"))
    assertEquals(listOf("VP8", "VP9"), codecs(factory))
    assertEquals("VP9", factory.createDecoder(VideoCodecInfo("VP9", emptyMap(), emptyList()))?.implementationName)
    // On apksim it is apksim's own, or these tests would pass with the app's class and check nothing.
    if (Build.FINGERPRINT == "robolectric") assertEquals("dev.apksim.video.SimVideoDecoderFactory", factory.javaClass.name)
  }
}
