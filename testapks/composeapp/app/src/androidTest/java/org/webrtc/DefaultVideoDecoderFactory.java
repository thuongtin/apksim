package org.webrtc;

import java.util.ArrayList;
import java.util.List;

/**
 * A libwebrtc's decoder factory with every constructor one is known to have, for DecoderFactoryTest: the test app has no
 * libwebrtc. The classes here are as much of its Java API as that takes.
 */
public class DefaultVideoDecoderFactory implements VideoDecoderFactory {
  private final List<VideoDecoderFactory> factories = new ArrayList<>();

  public DefaultVideoDecoderFactory(EglBase.Context eglContext) {}

  public DefaultVideoDecoderFactory(VideoDecoderFactory hardwareVideoDecoderFactory) {
    factories.add(hardwareVideoDecoderFactory);
  }

  public DefaultVideoDecoderFactory(VideoDecoderFactory hardwareVideoDecoderFactory, VideoDecoderFactory platformSoftwareVideoDecoderFactory) {
    factories.add(hardwareVideoDecoderFactory);
    factories.add(platformSoftwareVideoDecoderFactory);
  }

  @Override
  public VideoDecoder createDecoder(VideoCodecInfo info) {
    for (VideoDecoderFactory f : factories) {
      VideoDecoder d = f.createDecoder(info);
      if (d != null) return d;
    }
    return null;
  }

  @Override
  public VideoCodecInfo[] getSupportedCodecs() {
    List<VideoCodecInfo> codecs = new ArrayList<>();
    for (VideoDecoderFactory f : factories) codecs.addAll(List.of(f.getSupportedCodecs()));
    return codecs.toArray(new VideoCodecInfo[0]);
  }
}
