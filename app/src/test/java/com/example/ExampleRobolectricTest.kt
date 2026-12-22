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

  @Test
  fun `parseTrafficStats populates both session and cumulative stats`() {
    val xml = """
      <response>
        <CurrentDownload>524288000</CurrentDownload>
        <CurrentUpload>104857600</CurrentUpload>
        <CurrentConnectTime>7200</CurrentConnectTime>
        <TotalDownload>10737418240</TotalDownload>
        <TotalUpload>2147483648</TotalUpload>
      </response>
    """.trimIndent()
    val stats = HiLinkXmlParser.parseTrafficStats(xml)
    assertTrue(stats.hasSessionStats)
    assertTrue(stats.hasCumulativeStats)
    assertTrue(stats.isAvailable)
    assertEquals(524288000L, stats.currentDownloadBytes)
    assertEquals(104857600L, stats.currentUploadBytes)
    assertEquals(7200L, stats.currentConnectSeconds)
    assertEquals(10737418240L, stats.totalDownloadBytes)
    assertEquals(2147483648L, stats.totalUploadBytes)
  }

  @Test
  fun `computeQuotaSummary calculates remaining when cycle data exists and marks unavailable otherwise`() {
    val plan = com.example.data.model.DataPlanSettings(quotaGb = 100.0, renewalDay = 15)
    val noCycle = com.example.data.model.TrafficStats(
      currentDownloadBytes = 1_000_000L,
      hasSessionStats = true,
      hasMonthlyStats = false,
      isAvailable = true
    )
    val missingSummary = com.example.data.network.LocalNetworkHelper.computeQuotaSummary(plan, noCycle)
    assertTrue(missingSummary != null && !missingSummary.hasCycleData)

    val gib = 1024L * 1024L * 1024L
    val withCycle = com.example.data.model.TrafficStats(
      monthDownloadBytes = 40L * gib,
      monthUploadBytes = 10L * gib,
      hasMonthlyStats = true,
      isMonthly = true,
      isAvailable = true
    )
    val okSummary = com.example.data.network.LocalNetworkHelper.computeQuotaSummary(plan, withCycle)
    assertTrue(okSummary != null && okSummary.hasCycleData)
    assertEquals(50L * gib, okSummary!!.consumedBytes)
    assertEquals(50L * gib, okSummary.remainingBytes)
    assertEquals(0L, okSummary.overageBytes)
    assertEquals(50.0, okSummary.usedPercent, 0.01)
  }

  @Test
  fun `parseConnectedDevices extracts real per-device traffic and leaves missing values null`() {
    val xml = """
      <response>
        <Hosts>
          <Host>
            <MacAddress>AA:BB:CC:DD:EE:01</MacAddress>
            <HostName>PhoneWithStats</HostName>
            <IpAddress>192.168.1.10</IpAddress>
            <RxBytes>10485760</RxBytes>
            <TxBytes>2097152</TxBytes>
          </Host>
          <Host>
            <MacAddress>AA:BB:CC:DD:EE:02</MacAddress>
            <HostName>PhoneNoStats</HostName>
            <IpAddress>192.168.1.11</IpAddress>
          </Host>
        </Hosts>
      </response>
    """.trimIndent()

    val devices = HiLinkXmlParser.parseConnectedDevices(xml, null, emptySet())
    val withStats = devices.first { it.hostName == "PhoneWithStats" }
    val noStats = devices.first { it.hostName == "PhoneNoStats" }

    assertTrue(withStats.hasTrafficData)
    assertEquals(10485760L, withStats.downloadBytes)
    assertEquals(2097152L, withStats.uploadBytes)
    assertTrue(!noStats.hasTrafficData)
    assertEquals(null, noStats.downloadBytes)
    assertEquals(null, noStats.uploadBytes)
  }
}
