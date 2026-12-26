#include <jni.h>
#include <sys/system_properties.h>

JNIEXPORT jstring JNICALL Java_dev_apksim_slotprobe_Probe_density(JNIEnv *env, jclass cls) {
  char value[PROP_VALUE_MAX] = {0};
  __system_property_get("ro.sf.lcd_density", value);
  return (*env)->NewStringUTF(env, value);
}
