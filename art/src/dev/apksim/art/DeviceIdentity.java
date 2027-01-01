package dev.apksim.art;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Launch declarations over apksim's own device ({@link OwnDevice}). No values come from the host. */
record DeviceIdentity(List<String> features, List<String> build, String serial, String biometrics,
                      Camera.Options camera, Microphone.Options mic, String audio, List<String> props) {
  DeviceIdentity(List<String> features, List<String> build, String serial) {
    this(features, build, serial, null, new Camera.Options("off", null), new Microphone.Options("off"), "on", List.of());
  }
  DeviceIdentity(List<String> features, List<String> build, String serial, String biometrics) {
    this(features, build, serial, biometrics, new Camera.Options("off", null), new Microphone.Options("off"), "on", List.of());
  }
  DeviceIdentity(List<String> features, List<String> build, String serial, Camera.Options camera) {
    this(features, build, serial, null, camera, new Microphone.Options("off"), "on", List.of());
  }
  DeviceIdentity(List<String> features, List<String> build, String serial, String biometrics, Camera.Options camera) {
    this(features, build, serial, biometrics, camera, new Microphone.Options("off"), "on", List.of());
  }
  DeviceIdentity(List<String> features, List<String> build, String serial, String biometrics, Camera.Options camera, List<String> props) {
    this(features, build, serial, biometrics, camera, new Microphone.Options("off"), "on", props);
  }
  DeviceIdentity(List<String> features, List<String> build, String serial, String biometrics,
                 Camera.Options camera, Microphone.Options mic, String audio) {
    this(features, build, serial, biometrics, camera, mic, audio, List.of());
  }
  /** What an app's other processes are told: the device command may have changed the screen since the launch. */
  static final String CHILD_KIND = "apksim.art.device-kind", CHILD_TEST = "apksim.art.test-run";
  static final DeviceIdentity DEFAULT = new DeviceIdentity(List.of(), List.of(), null);

  DeviceIdentity {
    features = List.copyOf(features);
    if (mic == null) mic = new Microphone.Options("off");
    if (audio == null) audio = "on";
    if (!audio.equals("on") && !audio.equals("mute") && !audio.equals("off"))
      throw new IllegalArgumentException("--audio takes on, mute or off");
    build = build.stream().map(spec -> {
      int eq = spec.indexOf('=');
      if (eq < 1) throw new IllegalArgumentException("--build takes FIELD=VALUE");
      return spec.substring(0, eq).toUpperCase(java.util.Locale.ROOT) + spec.substring(eq);
    }).toList();
    props = List.copyOf(props);
    for (String feature : features) Packages.validateFeature(feature);
    for (String field : build) parse(field);
    for (String prop : props) ArtProps.parse(prop);
    if (serial != null && serial.isBlank()) throw new IllegalArgumentException("--serial takes a nonempty value");
  }

  // Parse a separate set of arrays for each guest, including each method in a test worker.
  void initialize(Vm vm) {
    AndroidContext context = vm.framework.context;
    context.identity = this;
    for (String feature : features) Packages.overrideFeature(vm, feature);
    if (biometrics != null) Biometrics.of(vm).initial(biometrics);
    if (!props.isEmpty()) ArtProps.of(vm).initialize(props);
    describe(vm);
  }

  /** Whether this process runs tests, or is another process of an app that is tested. */
  static boolean testRun(Vm vm) {
    return vm.instrumentation != null || Boolean.getBoolean(CHILD_TEST);
  }

  /** Who the device is: again once the launch's --device and --skin are applied, which say of what kind it is. */
  void describe(Vm vm) {
    AndroidContext context = vm.framework.context;
    ArtProps artProps = ArtProps.of(vm);
    context.deviceKind = System.getProperty(CHILD_KIND, vm.framework.profile.kind());
    context.device = OwnDevice.lines(context.deviceKind);
    Map<String, String> own = OwnDevice.properties(context.device, testRun(vm));
    Map<String, Object> fields = new HashMap<>();
    ArtProps.buildFields(own, fields);
    artProps.applyBuildFields(fields);
    if (!build.isEmpty()) {
      for (String spec : build) fields.put(spec.substring(0, spec.indexOf('=')), parse(spec));
    }
    context.buildFields = Map.copyOf(fields);
    context.buildProperties = BuildProperties.snapshot(own, context.buildFields);
  }

  void appendTo(List<String> args) {
    camera.appendTo(args);
    mic.appendTo(args);
    if (!"on".equals(audio)) { args.add("--audio"); args.add(audio); }
    if (serial != null) { args.add("--serial"); args.add(serial); }
    for (String feature : features) { args.add("--feature"); args.add(feature); }
    for (String spec : build) { args.add("--build"); args.add(spec); }
    for (String prop : props) { args.add("--prop"); args.add(prop); }
  }

  private static Object parse(String spec) {
    int eq = spec.indexOf('=');
    String name = spec.substring(0, eq), value = spec.substring(eq + 1);
    try {
      return switch (name) {
        case "BOARD", "BOOTLOADER", "BRAND", "CPU_ABI", "CPU_ABI2", "DEVICE", "DISPLAY", "FINGERPRINT",
             "HARDWARE", "HOST", "ID", "MANUFACTURER", "MODEL", "ODM_SKU", "PRODUCT", "RADIO", "SKU",
             "SOC_MANUFACTURER", "SOC_MODEL", "STRONGBOX_MANUFACTURER", "STRONGBOX_MODEL", "TAGS", "TYPE", "USER",
             "VERSION.BASE_OS", "VERSION.CODENAME", "VERSION.INCREMENTAL", "VERSION.RELEASE",
             "VERSION.RELEASE_OR_CODENAME", "VERSION.RELEASE_OR_PREVIEW_DISPLAY", "VERSION.SECURITY_PATCH" -> value;
        case "TIME" -> Long.parseLong(value);
        case "VERSION.MEDIA_PERFORMANCE_CLASS", "VERSION.PREVIEW_SDK_INT" -> Integer.parseInt(value);
        case "SUPPORTED_ABIS", "SUPPORTED_32_BIT_ABIS", "SUPPORTED_64_BIT_ABIS" ->
            Arrays.stream(value.split(",")).map(String::trim).filter(s -> !s.isEmpty()).toArray(String[]::new);
        case "SERIAL" -> throw new IllegalArgumentException("use --serial instead of --build SERIAL");
        case "VERSION.SDK", "VERSION.SDK_INT", "VERSION.SDK_INT_FULL" ->
            throw new IllegalArgumentException("--build cannot change the framework API level");
        default -> throw new IllegalArgumentException("unsupported --build field " + name);
      };
    } catch (NumberFormatException invalid) {
      throw new IllegalArgumentException("--build " + name + " needs an integer");
    }
  }
}
