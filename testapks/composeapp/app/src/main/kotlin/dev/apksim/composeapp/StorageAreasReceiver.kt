package dev.apksim.composeapp

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.ParcelFileDescriptor
import android.system.Os
import android.util.Log
import java.io.File

/**
 * The app's two storage areas, credential protected and device protected, for scripts/storage-areas-check.py. With
 * `--env STORAGE_AREAS=OP[,OP...]` (either engine) [ComposeApp] sends this receiver each OP in turn, an "other:" one to
 * the receiver in the app's other process, and what it answers is logged, "StorageAreas: OP KEY=VALUE" a line: `write:V`
 * puts a value under the same names in both areas, `read` says what is there, `move:V` takes preferences and a database
 * from one area to the other, `again` asks for the same once more, `moved` says where they are, `paths` the folders, `fill:N` and
 * `grow:N` a file and a database row of N MiB, `sizes` says how long they are.
 */
open class StorageAreasReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    val ce = context.applicationContext
    val de = ce.createDeviceProtectedStorageContext()
    val asked = intent.getStringExtra("op") ?: return
    val tag = asked.substringAfter(':', "v")
    val out = LinkedHashMap<String, String>()
    when (asked.substringBefore(':')) {
      "write" -> {
        write(ce, "ce-$tag")
        write(de, "de-$tag")
        shared(ce).forEach { (name, dir) -> File(dir, NAME).apply { parentFile?.mkdirs() }.writeText("$name-$tag") }
      }
      "read" -> {
        read(ce, "ce", out)
        read(de, "de", out)
        shared(ce).forEach { (name, dir) -> out[name] = text(File(dir, NAME)) }
      }
      // Preferences and a database made in one area, then taken into the other, as a direct boot aware app does.
      "move" -> {
        ce.getSharedPreferences(MOVED, Context.MODE_PRIVATE).edit().putString("k", "moved-$tag").commit()
        database(ce, MOVED, "moved-$tag")
        out["prefs"] = de.moveSharedPreferencesFrom(ce, MOVED).toString()
        out["database"] = de.moveDatabaseFrom(ce, MOVED).toString()
      }
      // The same again with nothing left to move, as such an app asks at every start.
      "again" -> {
        out["prefs"] = de.moveSharedPreferencesFrom(ce, MOVED).toString()
        out["database"] = de.moveDatabaseFrom(ce, MOVED).toString()
      }
      "moved" -> {
        for ((name, area) in listOf("ce" to ce, "de" to de)) {
          out["$name.prefs"] = area.getSharedPreferences(MOVED, Context.MODE_PRIVATE).getString("k", null) ?: "none"
          out["$name.database"] = if (area.getDatabasePath(MOVED).exists()) row(area, MOVED) else "none"
        }
      }
      // A slot with much in it, and a session that adds to it.
      "fill" -> out["bytes"] = big(ce, FILL, tag.toInt()).toString()
      // In a database, which a runtime may let grow past what files can.
      "grow" -> ce.openOrCreateDatabase(GROWN, Context.MODE_PRIVATE, null).use {
        it.execSQL("CREATE TABLE IF NOT EXISTS t (v BLOB)")
        it.execSQL("INSERT INTO t VALUES (zeroblob(${tag.toInt() shl 20}))")
      }
      "sizes" -> {
        for ((name, area) in listOf("ce" to ce, "de" to de)) out["$name.$FILL"] = File(area.filesDir, FILL).length().toString()
        out["ce.$GROWN"] = (ce.getDatabasePath(GROWN).length() shr 20).toString()
      }
      "paths" -> {
        out["ce"] = ce.dataDir.path
        out["de"] = de.dataDir.path
        out["info"] = ce.applicationInfo.deviceProtectedDataDir
        out["info.data"] = ce.applicationInfo.dataDir
        out["ce.files"] = ce.filesDir.path
        out["de.files"] = de.filesDir.path
        out["de.prefs"] = de.getDir("x", Context.MODE_PRIVATE).path
        out["de.database"] = de.getDatabasePath(NAME).path
        out["ce.isDeviceProtected"] = ce.isDeviceProtectedStorage.toString()
        out["de.isDeviceProtected"] = de.isDeviceProtectedStorage.toString()
        out["ce.canonical"] = ce.dataDir.canonicalPath
        out["de.canonical"] = de.dataDir.canonicalPath
        for ((name, area) in listOf("ce" to ce, "de" to de)) out["$name.descriptor"] = descriptorPath(File(area.filesDir, "fd"))
      }
    }
    val op = intent.getStringExtra("label") ?: asked
    for ((key, value) in out) Log.i(TAG, "$op $key=$value")
    Log.i(TAG, "$op done")
  }

  private fun big(area: Context, name: String, mebibytes: Int): Long {
    val file = File(area.filesDir, name)
    val chunk = ByteArray(1 shl 20) { 1 }
    file.outputStream().use { out -> repeat(mebibytes) { out.write(chunk) } }
    return file.length()
  }

  private fun write(area: Context, value: String) {
    for ((name, dir) in folders(area)) File(dir, NAME).writeText("$name-$value")
    area.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit().putString("k", value).commit()
    database(area, NAME, value)
  }

  private fun read(area: Context, prefix: String, out: MutableMap<String, String>) {
    for ((name, dir) in folders(area)) out["$prefix.$name"] = text(File(dir, NAME))
    out["$prefix.prefs"] = area.getSharedPreferences(NAME, Context.MODE_PRIVATE).getString("k", null) ?: "none"
    out["$prefix.database"] = if (area.getDatabasePath(NAME).exists()) row(area, NAME) else "none"
  }

  private fun folders(area: Context): Map<String, File> = mapOf("files" to area.filesDir, "cache" to area.cacheDir,
      "codeCache" to area.codeCacheDir, "noBackup" to area.noBackupFilesDir, "dir" to area.getDir("areas", Context.MODE_PRIVATE),
      // A folder of the app's own with the name a device has for the other area: nothing of the runtime's.
      "hidden" to File(area.dataDir, ".user_de/files").apply { mkdirs() })

  /** Shared storage, which the areas have nothing to do with. */
  @Suppress("DEPRECATION")
  private fun shared(context: Context): Map<String, File> = mapOf("externalFiles" to context.getExternalFilesDir(null)!!,
      "externalCache" to context.externalCacheDir!!, "media" to context.externalMediaDirs.first(), "obb" to context.obbDir)

  private fun database(area: Context, name: String, value: String) {
    area.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use {
      it.execSQL("CREATE TABLE IF NOT EXISTS t (v TEXT)")
      it.execSQL("DELETE FROM t")
      it.execSQL("INSERT INTO t VALUES (?)", arrayOf(value))
    }
  }

  private fun row(area: Context, name: String): String = area.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use { db ->
    db.rawQuery("SELECT v FROM t", null).use { if (it.moveToFirst()) it.getString(0) else "empty" }
  }

  /** "own" when an open file's name in /proc/self/fd is the path the app knows it by, as native code that asks reads it. */
  private fun descriptorPath(file: File): String {
    file.writeText("fd")
    return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use {
      val named = runCatching { Os.readlink("/proc/self/fd/${it.fd}") }.getOrElse { e -> e.javaClass.simpleName }
      if (named == file.path || named == file.canonicalPath) "own" else named
    }
  }

  private fun text(file: File) = if (file.exists()) file.readText() else "none"

  companion object {
    private const val TAG = "StorageAreas"

    fun send(context: Context, ops: String) {
      for (op in ops.split(',')) {
        val other = op.startsWith("other:")
        val to = if (other) OtherStorageAreasReceiver::class.java else StorageAreasReceiver::class.java
        context.sendBroadcast(Intent(context, to).putExtra("op", op.removePrefix("other:")).putExtra("label", op))
      }
    }

    private const val FILL = "bigFill"
    private const val GROWN = "bigGrown"
    const val NAME = "storage-areas"
    const val MOVED = "storage-areas-moved"
  }
}

/** The same in another process of the app's. */
class OtherStorageAreasReceiver : StorageAreasReceiver()
