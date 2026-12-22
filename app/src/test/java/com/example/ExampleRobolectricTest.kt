package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.network.HiLinkXmlParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

  @Test
  fun `read string from context`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val appName = context.getString(R.string.app_name)
    assertTrue("Expected non-blank app_name", appName.isNotBlank())
  }

  @Test
  fun `parseMonthStatistics sets monthly flag and bytes`() {
    val xml = """
      <response>
        <CurrentMonthDownload>2147483648</CurrentMonthDownload>
        <CurrentMonthUpload>1073741824</CurrentMonthUpload>
        <MonthDuration>3600</MonthDuration>
      </response>
    """.trimIndent()
    val stats = HiLinkXmlParser.parseMonthStatistics(xml)
    assertTrue(stats.isAvailable)
    assertTrue(stats.isMonthly)
    assertEquals(2147483648L, stats.totalDownloadBytes)
    assertEquals(1073741824L, stats.totalUploadBytes)
    assertEquals(3600L, stats.currentConnectSeconds)
  }
}
