plugins {
  id("com.android.application") version "9.1.1"
}

android {
  namespace = "dev.apksim.gsi"
  compileSdk = 36

  defaultConfig {
    applicationId = "dev.apksim.gsi"
    minSdk = 26
    targetSdk = 36
    versionCode = 1
    versionName = "1.0"
  }

  buildTypes {
    // The same app with Google Maps in it, whose library loads code out of the Play services package.
    create("maps") {
      initWith(getByName("debug"))
      applicationIdSuffix = ".maps"
    }
  }

  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
  }
}

dependencies {
  implementation("com.google.android.gms:play-services-auth:21.5.1")
  implementation("androidx.credentials:credentials:1.6.0")
  implementation("androidx.credentials:credentials-play-services-auth:1.6.0")
  implementation("com.google.android.libraries.identity.googleid:googleid:1.2.1")
  implementation("com.google.firebase:firebase-auth:24.2.0")
  // Not for sign-in: other Play services APIs, which must fail with a status instead of hanging.
  implementation("com.google.android.gms:play-services-location:21.3.0")
  "mapsImplementation"("com.google.android.gms:play-services-maps:19.2.0")
  implementation("com.google.android.play:integrity:1.6.0")
  implementation("com.google.firebase:firebase-messaging:25.0.1")
}
