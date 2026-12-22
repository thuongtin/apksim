import java.nio.file.FileSystems
import java.nio.file.Files as NioFiles

plugins { java }
repositories { mavenCentral(); google() }
java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
// The last android-all with Apache's HTTP client in it: from Android 6 on it is a library an app asks for (below).
val legacyHttp: Configuration by configurations.creating { isTransitive = false }
sourceSets { main { java.srcDirs("runtime/src/main/java") } }
dependencies {
    implementation("org.robolectric:robolectric:4.18.1")
    implementation("junit:junit:4.13.2")
    compileOnly("org.robolectric:android-all:17-robolectric-16653203")
    runtimeOnly("org.robolectric:android-all-instrumented:17-robolectric-16653203-i7")
    // Robolectric brings 1.0.19; 1.0.20 is the same files plus native/linux/aarch64 (the arm64 Linux image).
    runtimeOnly("org.robolectric:nativeruntime-dist-compat:1.0.20")
    legacyHttp("org.robolectric:android-all:5.1.1_r9-robolectric-r2")
}
// org.apache.http.legacy, the shared library a device gives an app whose manifest names it (AppInfo, AppClasses): what
// the framework had of Apache's HTTP client until Android 6, without the classes it still has (they stay the
// framework's). Beside work/lib's jars, not among them: those are on every app's class path.
tasks.register<Jar>("legacyHttpJar") {
    from({ zipTree(legacyHttp.singleFile) }) {
        include("org/apache/http/**/*.class", "org/apache/commons/codec/**/*.class", "org/apache/commons/logging/**/*.class")
        include("android/net/http/*.class", "com/android/internal/http/**/*.class")
        exclude("android/net/http/HttpResponseCache.class", "android/net/http/SslCertificate*.class", "android/net/http/SslError.class")
        exclude("android/net/http/X509TrustManagerExtensions.class")
        exclude("org/apache/http/conn/ConnectTimeoutException.class", "org/apache/http/conn/ssl/**")
        exclude("org/apache/http/conn/scheme/HostNameResolver.class", "org/apache/http/conn/scheme/LayeredSocketFactory.class")
        exclude("org/apache/http/conn/scheme/SocketFactory.class", "org/apache/http/params/CoreConnectionPNames.class")
        exclude("org/apache/http/params/HttpConnectionParams.class", "org/apache/http/params/HttpParams.class")
    }
    includeEmptyDirs = false
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
    archiveFileName = "org.apache.http.legacy.jar"
    destinationDirectory = layout.projectDirectory.dir("work/lib/optional")
}
tasks.register<Copy>("deps") {
    finalizedBy("legacyHttpJar")
    // Delete any stale *.jar / *.aar left from an earlier Robolectric or android-all version, while keeping
    // unpacked .jar twins of resolved .aar files (setup.sh / linux-build unpack .aar -> .jar right after `deps`).
    val runtimeCp = configurations.runtimeClasspath
    fun keepNames(): Set<String> {
        val resolved = runtimeCp.get().files.map { it.name }.toSet()
        return resolved + resolved.filter { it.endsWith(".aar") }.map { it.removeSuffix(".aar") + ".jar" }
    }
    outputs.upToDateWhen {
        val keep = keepNames()
        fileTree("work/lib") { include("*.jar", "*.aar") }.files.all { it.name in keep }
    }
    doFirst {
        val keep = keepNames()
        fileTree("work/lib") { include("*.jar", "*.aar") }.files
            .filter { it.name !in keep }
            .forEach { delete(it) }
    }
    from(runtimeCp)
    into("work/lib")
    // The JVM's AOT cache skips every class of a signed jar, and Bouncy Castle's (~670 classes, loaded by Robolectric's
    // test environment in every launch and test process) is signed. Without its signature files the cache holds them:
    // ~75 ms of CPU and ~60 ms off each test process (issue 205). OpenJDK does not require JCE providers to be signed.
    doLast {
        fileTree("work/lib") { include("*.jar") }.forEach { jar ->
            FileSystems.newFileSystem(jar.toPath()).use { fs ->
                val meta = fs.getPath("META-INF")
                if (!NioFiles.isDirectory(meta)) return@use
                NioFiles.list(meta).use { s -> s.toList() }
                    .filter { Regex(".*\\.(SF|RSA|DSA|EC)").matches(it.fileName.toString()) }
                    .forEach { NioFiles.delete(it) }
            }
        }
    }
}
