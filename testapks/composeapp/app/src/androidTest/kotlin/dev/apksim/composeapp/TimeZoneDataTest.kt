@file:Suppress("DEPRECATION")

package dev.apksim.composeapp

import android.content.Context
import android.text.format.Time
import android.util.TimeUtils
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.TimeZone
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The time zone module's own files, which the framework reads without java.util.TimeZone: tzdata for
 * android.text.format.Time and tzlookup.xml for TimeUtils. Neither was found, so Time's constructor threw a
 * NullPointerException and TimeUtils an UnsatisfiedLinkError as it logged the missing file.
 */
@RunWith(AndroidJUnit4::class)
class TimeZoneDataTest {
  // Zones and years whose rules no release of the time zone data still changes.
  private val zones = listOf("UTC", "Asia/Ho_Chi_Minh", "Asia/Kolkata", "America/New_York", "Europe/London", "Australia/Sydney")
  private val dates = (2000..2030 step 5).flatMap { year -> listOf(1, 4, 7, 10).map { LocalDateTime.of(year, it, 15, 13, 45, 30) } }

  // An app may point java.io.tmpdir at a folder of its own: the module's files do not go there, where they would grow old.
  private val moved = File(ApplicationProvider.getApplicationContext<Context>().cacheDir, "moved-tmp")
  private val tmpdir: String? = System.getProperty("java.io.tmpdir")

  @Before
  fun moveTheTemporaryFolder() {
    moved.mkdirs()
    System.setProperty("java.io.tmpdir", moved.path)
  }

  @After
  fun nothingWentToTheMovedFolder() {
    tmpdir?.let { System.setProperty("java.io.tmpdir", it) }
    val files = moved.list()?.toList()
    moved.deleteRecursively()
    assertEquals(emptyList<String>(), files)
  }

  @Test
  fun aTimeIsInTheDefaultZone() {
    val time = Time()
    assertEquals(TimeZone.getDefault().id, time.timezone)
    val now = 1_700_000_000_000
    time.set(now)
    assertEquals(now, time.toMillis(false))
    assertEquals(ZonedDateTime.ofInstant(java.time.Instant.ofEpochMilli(now), ZoneId.systemDefault()).hour, time.hour)
  }

  @Test
  fun timeAgreesWithJavaTime() {
    for (zone in zones) for (date in dates) {
      val expected = date.atZone(ZoneId.of(zone))
      val time = Time(zone)
      time.set(expected.toInstant().toEpochMilli())
      val what = "$zone $date"
      assertEquals(what, date, LocalDateTime.of(time.year, time.month + 1, time.monthDay, time.hour, time.minute, time.second))
      assertEquals(what, expected.offset.totalSeconds.toLong(), time.gmtoff)
      assertEquals(what, if (expected.zone.rules.isDaylightSavings(expected.toInstant())) 1 else 0, time.isDst)
      time.isDst = -1
      assertEquals("$what back", expected.toInstant().toEpochMilli(), time.toMillis(false))
    }
  }

  @Test
  fun aTimeMovesToAnotherZone() {
    val time = Time("UTC")
    time.set(0, 0, 12, 15, 6, 2024)  // noon on July 15th
    time.switchTimezone("America/New_York")
    assertEquals(listOf(8, 15, 6), listOf(time.hour, time.monthDay, time.month))
    assertEquals("2024-07-15T08:00:00.000-04:00", time.format3339(false))
  }

  @Test
  fun aZoneIsFoundByItsOffsetAndCountry() {
    val july = 1_721_044_800_000  // 2024-07-15, summer time in New York
    assertEquals("America/New_York", TimeUtils.getTimeZone(-4 * 3600_000, true, july, "us")!!.id)
    assertEquals("Asia/Tokyo", TimeUtils.getTimeZone(9 * 3600_000, false, july, "jp")!!.id)
    assertNull("not an offset of Japan's", TimeUtils.getTimeZone(3600_000, false, july, "jp"))
  }

  @Test
  fun aCountryHasItsZones() {
    assertEquals(listOf("Asia/Tokyo"), TimeUtils.getTimeZoneIdsForCountryCode("jp"))
    assertTrue(TimeUtils.getTimeZoneIdsForCountryCode("US")!!.containsAll(listOf("America/New_York", "Pacific/Honolulu")))
    assertNull("no such country", TimeUtils.getTimeZoneIdsForCountryCode("zz"))
  }

  @Test
  fun theDataHasAVersion() {
    val version = TimeUtils.getTimeZoneDatabaseVersion()
    assertTrue(version, Regex("20\\d\\d[a-z]").matches(version))
  }
}
