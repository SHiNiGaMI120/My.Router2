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

  @Test
  fun `parseMonthStatistics returns unavailable for blank tags`() {
    val xml = """
      <response>
        <CurrentMonthDownload></CurrentMonthDownload>
        <CurrentMonthUpload></CurrentMonthUpload>
      </response>
    """.trimIndent()
    val stats = HiLinkXmlParser.parseMonthStatistics(xml)
    assertTrue(!stats.isAvailable)
  }

  @Test
  fun `buildUpdatedMacFilterXml preserves empty ex macfilters format and extra fields across all ssids`() {
    val readXml = """
      <response>
        <Ssids>
          <Ssid>
            <Index>0</Index>
            <WifiMacFilterStatus>0</WifiMacFilterStatus>
            <macfilterimmediatework>1</macfilterimmediatework>
            <macfilters></macfilters>
          </Ssid>
          <Ssid>
            <Index>1</Index>
            <WifiMacFilterStatus>2</WifiMacFilterStatus>
            <macfilterimmediatework>0</macfilterimmediatework>
            <macfilters>
              <macfilter>
                <value>AA:BB:CC:DD:EE:01</value>
                <hostname>ExistingPhone</hostname>
              </macfilter>
            </macfilters>
          </Ssid>
        </Ssids>
      </response>
    """.trimIndent()

    val state = HiLinkXmlParser.parseMacFilterState(
      xml = readXml,
      endpointUsed = "/api/wlan/multi-macfilter-settings-ex",
      usedFallback = false
    )
    assertEquals(2, state.ssidFilters.size)
    assertEquals(com.example.data.model.MacSlotFormat.INDEXED_LIST_EX, state.ssidFilters[0].macSlotFormat)
    assertEquals("1", state.ssidFilters[0].extraFields["macfilterimmediatework"])
    assertEquals("0", state.ssidFilters[1].extraFields["macfilterimmediatework"])

    val payload = HiLinkXmlParser.buildUpdatedMacFilterXml(
      currentState = state,
      targetMac = "11:22:33:44:55:66",
      targetHostName = "Tablet",
      block = true,
      useExNestedFormat = true
    )

    assertTrue(payload.contains("<macfilters><macfilter><value>11:22:33:44:55:66</value><hostname>Tablet</hostname></macfilter></macfilters>"))
    assertTrue(payload.contains("<macfilterimmediatework>1</macfilterimmediatework>"))
    assertTrue(payload.contains("<macfilterimmediatework>0</macfilterimmediatework>"))
    assertTrue(payload.contains("<value>AA:BB:CC:DD:EE:01</value><hostname>ExistingPhone</hostname>"))
    assertTrue(payload.contains("<Index>0</Index><WifiMacFilterStatus>2</WifiMacFilterStatus>"))
    assertTrue(payload.contains("<Index>1</Index><WifiMacFilterStatus>2</WifiMacFilterStatus>"))
    assertTrue(!payload.contains("WifiMacFilterMac0"))
  }
}
