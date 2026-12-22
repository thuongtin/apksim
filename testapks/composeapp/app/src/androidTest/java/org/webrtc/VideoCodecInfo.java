package org.webrtc;

import java.util.List;
import java.util.Map;

public class VideoCodecInfo {
  public final String name;
  public final Map<String, String> params;

  public VideoCodecInfo(String name, Map<String, String> params, List<Integer> scalabilityModes) {
    this.name = name;
    this.params = params;
  }
}
