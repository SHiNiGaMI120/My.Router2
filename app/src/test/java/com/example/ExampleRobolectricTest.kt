package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.DataPlanSettings
import com.example.data.model.MacSlotFormat
import com.example.data.model.TrafficStats
import com.example.data.network.HiLinkXmlParser
import com.example.data.network.LocalNetworkHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
  fun `parseMonthStatistics keeps monthly stats separate from session and cumulative stats`() {
    val xml = """
      <response>
        <CurrentMonthDownload>2147483648</CurrentMonthDownload>
        <CurrentMonthUpload>1073741824</CurrentMonthUpload>
        <MonthDuration>3600</MonthDuration>
        <MonthLastClearTime>2026-12-15</MonthLastClearTime>
      </response>
    """.trimIndent()
    val stats = HiLinkXmlParser.parseMonthStatistics(xml)
    assertTrue(stats.isAvailable)
    assertTrue(stats.isMonthly)
    assertTrue(stats.hasMonthlyStats)
    assertFalse(stats.hasSessionStats)
    assertFalse(stats.hasCumulativeStats)
    assertEquals(2147483648L, stats.monthDownloadBytes)
    assertEquals(1073741824L, stats.monthUploadBytes)
    assertEquals(3600L, stats.monthDurationSeconds)
    assertEquals("2026-12-15", stats.monthStartDate)
    assertEquals(0L, stats.totalDownloadBytes)
    assertEquals(0L, stats.currentConnectSeconds)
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
    assertFalse(stats.isAvailable)
  }

  @Test
  fun `parseMonthStatistics accepts alternative monthly field names`() {
    val xml = """
      <response>
        <MonthDownload>5368709120</MonthDownload>
        <CurrentMonthTx>1073741824</CurrentMonthTx>
        <CurrentMonthDuration>86400</CurrentMonthDuration>
        <StartDay>2026-12-01</StartDay>
      </response>
    """.trimIndent()
    val stats = HiLinkXmlParser.parseMonthStatistics(xml)
    assertTrue(stats.hasMonthlyStats)
    assertTrue(stats.isAvailable)
    assertEquals(5368709120L, stats.monthDownloadBytes)
    assertEquals(1073741824L, stats.monthUploadBytes)
    assertEquals(86400L, stats.monthDurationSeconds)
    assertEquals("2026-12-01", stats.monthStartDate)
  }

  @Test
  fun `buildUpdatedMacFilterXml preserves empty ex macfilters format status and extra fields`() {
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
    assertTrue(state.parseComplete)
    assertEquals(2, state.ssidFilters.size)
    assertEquals(MacSlotFormat.INDEXED_LIST_EX, state.ssidFilters[0].macSlotFormat)
    assertEquals("1", state.ssidFilters[0].extraFields["macfilterimmediatework"])
    assertEquals("0", state.ssidFilters[1].extraFields["macfilterimmediatework"])

    val payload = HiLinkXmlParser.buildUpdatedMacFilterXml(
      currentState = state,
      targetMac = "11:22:33:44:55:66",
      targetHostName = "Tablet",
      block = true,
      targetSsidIndices = setOf("0")
    )

    assertTrue(payload.contains("<macfilters><macfilter><value>11:22:33:44:55:66</value><hostname>Tablet</hostname></macfilter></macfilters>"))
    assertTrue(payload.contains("<macfilterimmediatework>1</macfilterimmediatework>"))
    assertTrue(payload.contains("<macfilterimmediatework>0</macfilterimmediatework>"))
    assertTrue(payload.contains("<value>AA:BB:CC:DD:EE:01</value><hostname>ExistingPhone</hostname>"))
    assertTrue(payload.contains("<Index>0</Index><WifiMacFilterStatus>0</WifiMacFilterStatus>"))
    assertTrue(payload.contains("<Index>1</Index><WifiMacFilterStatus>2</WifiMacFilterStatus>"))
    assertFalse(payload.contains("WifiMacFilterMac0"))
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
  fun `computeQuotaSummary checks cycle match and rejects invalid or huge quota`() {
    assertNull(LocalNetworkHelper.computeQuotaSummary(DataPlanSettings(quotaGb = Double.NaN, renewalDay = 15), TrafficStats(hasMonthlyStats = true, isAvailable = true)))
    assertNull(LocalNetworkHelper.computeQuotaSummary(DataPlanSettings(quotaGb = Double.POSITIVE_INFINITY, renewalDay = 15), TrafficStats(hasMonthlyStats = true, isAvailable = true)))
    assertNull(LocalNetworkHelper.computeQuotaSummary(DataPlanSettings(quotaGb = 999_999.0, renewalDay = 15), TrafficStats(hasMonthlyStats = true, isAvailable = true)))

    val plan = DataPlanSettings(quotaGb = 100.0, renewalDay = 15)
    val noCycle = TrafficStats(
      currentDownloadBytes = 1_000_000L,
      hasSessionStats = true,
      hasMonthlyStats = false,
      isAvailable = true
    )
    val missingSummary = LocalNetworkHelper.computeQuotaSummary(plan, noCycle)
    assertTrue(missingSummary != null && !missingSummary.hasCycleData)

    val gib = 1024L * 1024L * 1024L
    val unmatchedCycle = TrafficStats(
      monthDownloadBytes = 40L * gib,
      monthUploadBytes = 10L * gib,
      monthStartDate = "2026-12-01",
      hasMonthlyStats = true,
      isMonthly = true,
      isAvailable = true
    )
    val unmatchedSummary = LocalNetworkHelper.computeQuotaSummary(plan, unmatchedCycle)
    assertTrue(unmatchedSummary != null && unmatchedSummary.hasCycleData && !unmatchedSummary.isCycleMatchedToRenewalDay)

    val matchedCycle = unmatchedCycle.copy(monthStartDate = "2026-12-15")
    val okSummary = LocalNetworkHelper.computeQuotaSummary(plan, matchedCycle)
    assertTrue(okSummary != null && okSummary.hasCycleData && okSummary.isCycleMatchedToRenewalDay)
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
    assertFalse(noStats.hasTrafficData)
    assertNull(noStats.downloadBytes)
    assertNull(noStats.uploadBytes)
    assertNull(noStats.associatedTimeSeconds)
  }

  @Test
  fun `macFilterBuilder rejects incomplete XML and preserves field order and empty slots`() {
    val broken = "<response><Ssids><Ssid><Index>0</Index><WifiMacFilterStatus>2"
    val brokenState = HiLinkXmlParser.parseMacFilterState(
      xml = broken,
      endpointUsed = "/api/wlan/multi-macfilter-settings-ex",
      usedFallback = false
    )
    assertFalse(brokenState.parseComplete)
    assertTrue(!brokenState.parseError.isNullOrBlank())

    val legacySlotsXml = """
      <response>
        <Ssids>
          <Ssid>
            <Index>0</Index>
            <CustomFirst>keep</CustomFirst>
            <WifiMacFilterStatus>2</WifiMacFilterStatus>
            <WifiMacFilterMac0>AA:BB:CC:DD:EE:01</WifiMacFilterMac0>
            <WifiMacFilterMac1></WifiMacFilterMac1>
            <WifiMacFilterMac2></WifiMacFilterMac2>
            <wifihostname0>Existing</wifihostname0>
            <wifihostname1></wifihostname1>
            <wifihostname2></wifihostname2>
            <CustomLast>stay</CustomLast>
          </Ssid>
        </Ssids>
      </response>
    """.trimIndent()
    val state = HiLinkXmlParser.parseMacFilterState(
      xml = legacySlotsXml,
      endpointUsed = "/api/wlan/multi-macfilter-settings",
      usedFallback = true
    )
    assertTrue(state.parseComplete)
    val payload = HiLinkXmlParser.buildUpdatedMacFilterXmlForSingleSsid(
      ssid = state.ssidFilters.first(),
      isFlatResponse = state.isFlatResponse,
      targetMac = "11:22:33:44:55:66",
      targetHostName = "NewPhone",
      block = true
    )

    val idxCustomFirst = payload.indexOf("<CustomFirst>keep</CustomFirst>")
    val idxStatus = payload.indexOf("<WifiMacFilterStatus>2</WifiMacFilterStatus>")
    val idxMac0 = payload.indexOf("<WifiMacFilterMac0>AA:BB:CC:DD:EE:01</WifiMacFilterMac0>")
    val idxMac1 = payload.indexOf("<WifiMacFilterMac1>11:22:33:44:55:66</WifiMacFilterMac1>")
    val idxMac2Empty = payload.indexOf("<WifiMacFilterMac2></WifiMacFilterMac2>")
    val idxCustomLast = payload.indexOf("<CustomLast>stay</CustomLast>")

    assertTrue(idxCustomFirst in 0 until idxStatus)
    assertTrue(idxStatus < idxMac0)
    assertTrue(idxMac0 < idxMac1)
    assertTrue(idxMac1 < idxMac2Empty)
    assertTrue(idxMac2Empty < idxCustomLast)
  }

  @Test
  fun `xmlParser rejects DOCTYPE and ENTITY declarations`() {
    val withDoctype = """<!DOCTYPE foo [<!ENTITY xxe "bad">]><response><CurrentDownload>100</CurrentDownload></response>"""
    assertTrue(HiLinkXmlParser.parseFlatMap(withDoctype).isEmpty())
    assertTrue(HiLinkXmlParser.parseFlatMapAll(withDoctype).isEmpty())
    assertFalse(HiLinkXmlParser.parseMacFilterState(withDoctype, "/api/test", false).parseComplete)
  }

  @Test
  fun `parseFlatMap is case insensitive and parseFlatMapAll keeps duplicates`() {
    val xml = "<response><Item>first</Item><ITEM>second</ITEM><Empty></Empty></response>"
    val flat = HiLinkXmlParser.parseFlatMap(xml)
    assertEquals("first", flat["item"])
    assertEquals("first", flat["ITEM"])
    assertEquals("first", flat["Item"])

    val all = HiLinkXmlParser.parseFlatMapAll(xml)
    assertEquals(listOf("first", "second"), all["item"])
  }

  @Test
  fun `parseConnectedDevices does not guess band or LeaseTime duration`() {
    val xml = """
      <response>
        <Hosts>
          <Host>
            <MacAddress>AA:BB:CC:DD:EE:99</MacAddress>
            <HostName>UnknownDevice</HostName>
            <IpAddress>192.168.1.50</IpAddress>
            <InterfaceType>Wireless</InterfaceType>
            <Layer2Interface>ssid0</Layer2Interface>
            <LeaseTime>86400</LeaseTime>
          </Host>
        </Hosts>
      </response>
    """.trimIndent()
    val devices = HiLinkXmlParser.parseConnectedDevices(xml, null, emptySet())
    assertEquals(1, devices.size)
    assertEquals(com.example.data.model.WifiBand.UNKNOWN, devices[0].band)
    assertNull(devices[0].associatedTimeSeconds)
  }

  @Test
  fun `patchRawMacFilterXml keeps all fields order empty slots and other ssids verbatim`() {
    val rawLegacy = """<?xml version="1.0" encoding="UTF-8"?><response><Ssids><Ssid><Index>0</Index><ExtraA>keep0</ExtraA><WifiMacFilterStatus>0</WifiMacFilterStatus><WifiMacFilterMac0>AA:BB:CC:DD:EE:01</WifiMacFilterMac0><WifiMacFilterMac1></WifiMacFilterMac1><WifiMacFilterMac2></WifiMacFilterMac2><wifihostname0>Phone1</wifihostname0><wifihostname1></wifihostname1><wifihostname2></wifihostname2><ExtraZ>end0</ExtraZ></Ssid><Ssid><Index>1</Index><ExtraA>keep1</ExtraA><WifiMacFilterStatus>0</WifiMacFilterStatus><WifiMacFilterMac0></WifiMacFilterMac0><wifihostname0></wifihostname0></Ssid></Ssids></response>"""
    val patched = HiLinkXmlParser.patchRawMacFilterXml(
      rawXml = rawLegacy,
      targetSsidIndex = "0",
      targetMac = "11:22:33:44:55:66",
      targetHostName = "GuestPhone",
      block = true
    )

    assertTrue(patched.startsWith("""<?xml version="1.0" encoding="UTF-8"?><request><Ssids>"""))
    assertTrue(patched.endsWith("</Ssids></request>"))
    // Target SSID 0 switched to blacklist (2) and inserted in first empty slot (Mac1/hostname1)
    assertTrue(patched.contains("<Index>0</Index><ExtraA>keep0</ExtraA><WifiMacFilterStatus>2</WifiMacFilterStatus>"))
    assertTrue(patched.contains("<WifiMacFilterMac0>AA:BB:CC:DD:EE:01</WifiMacFilterMac0><WifiMacFilterMac1>11:22:33:44:55:66</WifiMacFilterMac1><WifiMacFilterMac2></WifiMacFilterMac2>"))
    assertTrue(patched.contains("<wifihostname0>Phone1</wifihostname0><wifihostname1>GuestPhone</wifihostname1><wifihostname2></wifihostname2><ExtraZ>end0</ExtraZ>"))
    // Untouched SSID 1 preserved byte-for-byte
    assertTrue(patched.contains("<Ssid><Index>1</Index><ExtraA>keep1</ExtraA><WifiMacFilterStatus>0</WifiMacFilterStatus><WifiMacFilterMac0></WifiMacFilterMac0><wifihostname0></wifihostname0></Ssid>"))

    val rawEx = """<response><Ssids><Ssid><Index>0</Index><macfilterimmediatework>1</macfilterimmediatework><WifiMacFilterStatus>0</WifiMacFilterStatus><macfilters/></Ssid><Ssid><Index>1</Index><WifiMacFilterStatus>1</WifiMacFilterStatus><macfilters><macfilter><value>AA:AA:AA:AA:AA:AA</value><hostname>KeepMe</hostname></macfilter></macfilters></Ssid></Ssids></response>"""
    val patchedEx = HiLinkXmlParser.patchRawMacFilterXml(
      rawXml = rawEx,
      targetSsidIndex = "0",
      targetMac = "22:33:44:55:66:77",
      targetHostName = "Tablet",
      block = true
    )
    assertTrue(patchedEx.contains("<Index>0</Index><macfilterimmediatework>1</macfilterimmediatework><WifiMacFilterStatus>2</WifiMacFilterStatus><macfilters><macfilter><value>22:33:44:55:66:77</value><hostname>Tablet</hostname></macfilter></macfilters>"))
    assertTrue(patchedEx.contains("<Ssid><Index>1</Index><WifiMacFilterStatus>1</WifiMacFilterStatus><macfilters><macfilter><value>AA:AA:AA:AA:AA:AA</value><hostname>KeepMe</hostname></macfilter></macfilters></Ssid>"))
    assertTrue(HiLinkXmlParser.isExMacFilterXml(patchedEx))
    assertFalse(HiLinkXmlParser.isExMacFilterXml(patched))
  }

  @Test
  fun `buildLegacySingleSsidMacFilterXml emits exact legacy single-SSID format without ex tags`() {
    val legacyXml = """
      <response>
        <Ssids>
          <Ssid>
            <Index>0</Index>
            <WifiMacFilterStatus>0</WifiMacFilterStatus>
            <WifiMacFilterMac0>AA:BB:CC:DD:EE:01</WifiMacFilterMac0>
            <WifiMacFilterMac1></WifiMacFilterMac1>
            <WifiMacFilterMac2></WifiMacFilterMac2>
            <WifiMacFilterMac3></WifiMacFilterMac3>
            <wifihostname0>Existing</wifihostname0>
            <wifihostname1></wifihostname1>
            <wifihostname2></wifihostname2>
            <wifihostname3></wifihostname3>
          </Ssid>
        </Ssids>
      </response>
    """.trimIndent()
    val state = HiLinkXmlParser.parseMacFilterState(
      xml = legacyXml,
      endpointUsed = "/api/wlan/multi-macfilter-settings",
      usedFallback = false
    )
    val target = state.ssidFilters.first()
    val payload = HiLinkXmlParser.buildLegacySingleSsidMacFilterXml(
      ssid = target,
      targetMac = "11:22:33:44:55:66",
      targetHostName = "NewPhone",
      block = true
    )

    val expected = """<?xml version="1.0" encoding="UTF-8"?><request><Ssids><Ssid><Index>0</Index><WifiMacFilterStatus>2</WifiMacFilterStatus><WifiMacFilterMac0>AA:BB:CC:DD:EE:01</WifiMacFilterMac0><WifiMacFilterMac1>11:22:33:44:55:66</WifiMacFilterMac1><WifiMacFilterMac2></WifiMacFilterMac2><WifiMacFilterMac3></WifiMacFilterMac3><wifihostname0>Existing</wifihostname0><wifihostname1>NewPhone</wifihostname1><wifihostname2></wifihostname2><wifihostname3></wifihostname3></Ssid></Ssids></request>"""
    assertEquals(expected, payload)
    assertFalse(HiLinkXmlParser.isExMacFilterXml(payload))
  }

  @Test
  fun `buildSingleMacFilterXml produces exact single mac-filter request body`() {
    val payload = HiLinkXmlParser.buildSingleMacFilterXml(
      targetHostName = "MyPhone",
      targetMac = "aa:bb:cc:dd:ee:ff"
    )
    assertEquals(
      """<?xml version="1.0" encoding="UTF-8"?><request><wifihostname>MyPhone</wifihostname><WifiMacFilterMac>AA:BB:CC:DD:EE:FF</WifiMacFilterMac></request>""",
      payload
    )
  }

  @Test
  fun `extractSanitizedMacFilterStructure shows tags order index and status without MACs or names`() {
    val xml = """
      <response>
        <wifimacfilterstatus>2</wifimacfilterstatus>
        <enable>1</enable>
        <Ssids>
          <Ssid>
            <Index>0</Index>
            <WifiMacFilterStatus>2</WifiMacFilterStatus>
            <macfilterimmediatework>1</macfilterimmediatework>
            <macfilters>
              <macfilter>
                <value>AA:BB:CC:DD:EE:01</value>
                <hostname>SecretPhone</hostname>
              </macfilter>
            </macfilters>
          </Ssid>
          <Ssid>
            <Index>1</Index>
            <WifiMacFilterStatus>0</WifiMacFilterStatus>
            <macfilters></macfilters>
          </Ssid>
        </Ssids>
      </response>
    """.trimIndent()

    val outline = HiLinkXmlParser.extractSanitizedMacFilterStructure(xml)
    assertTrue(outline.contains("<wifimacfilterstatus>2</wifimacfilterstatus>"))
    assertTrue(outline.contains("<enable>1</enable>"))
    assertTrue(outline.contains("<Index>0</Index>"))
    assertTrue(outline.contains("<WifiMacFilterStatus>2</WifiMacFilterStatus>"))
    assertTrue(outline.contains("<Index>1</Index>"))
    assertTrue(outline.contains("<WifiMacFilterStatus>0</WifiMacFilterStatus>"))
    assertTrue(outline.contains("<macfilterimmediatework>***</macfilterimmediatework>"))
    assertTrue(outline.contains("<value>***</value>"))
    assertTrue(outline.contains("<hostname>***</hostname>"))
    assertTrue(outline.contains("<macfilters></macfilters>"))
    assertFalse(outline.contains("AA:BB:CC:DD:EE:01"))
    assertFalse(outline.contains("SecretPhone"))
  }

  @Test
  fun `real H153-381 wifimacblacklist schema parses root status ignores whitelist and appends next slot in SSID0`() {
    val rawXml = """<?xml version="1.0" encoding="UTF-8"?><response><wifimacfilterstatus>2</wifimacfilterstatus><enable>1</enable><Ssids><Ssid><Index>0</Index><wifimacwhitelist><WifiMacFilterMac0>FF:EE:DD:CC:BB:AA</WifiMacFilterMac0><wifihostname0>AllowedDevice</wifihostname0></wifimacwhitelist><wifimacblacklist><WifiMacFilterMac0>AA:BB:CC:DD:EE:01</WifiMacFilterMac0><wifihostname0>Blocked1</wifihostname0></wifimacblacklist></Ssid><Ssid><Index>1</Index><wifimacwhitelist/><wifimacblacklist/></Ssid></Ssids></response>"""

    val state = HiLinkXmlParser.parseMacFilterState(
      xml = rawXml,
      endpointUsed = "/api/wlan/multi-macfilter-settings-ex",
      usedFallback = false
    )
    assertTrue(state.parseComplete)
    assertEquals(2, state.ssidFilters.size)
    // Inherits root <wifimacfilterstatus>2</wifimacfilterstatus>
    assertEquals(2, state.ssidFilters[0].status)
    assertEquals(2, state.ssidFilters[1].status)
    // Only blacklist entry is treated as blocked (whitelist MAC is NOT included)
    val blocked = state.allBlockedDevices()
    assertEquals(1, blocked.size)
    assertEquals("AA:BB:CC:DD:EE:01", blocked[0].macAddress)
    assertEquals("Blocked1", blocked[0].hostName)

    assertTrue(HiLinkXmlParser.isWhitelistBlacklistExXml(rawXml))
    val patched = HiLinkXmlParser.patchWhitelistBlacklistMacFilterXml(
      rawXml = rawXml,
      targetSsidIndex = "0",
      targetMac = "11:22:33:44:55:66",
      targetHostName = "NewBlocked",
      block = true
    )

    val expected = """<?xml version="1.0" encoding="UTF-8"?><request><wifimacfilterstatus>2</wifimacfilterstatus><enable>1</enable><Ssids><Ssid><Index>0</Index><wifimacwhitelist><WifiMacFilterMac0>FF:EE:DD:CC:BB:AA</WifiMacFilterMac0><wifihostname0>AllowedDevice</wifihostname0></wifimacwhitelist><wifimacblacklist><WifiMacFilterMac0>AA:BB:CC:DD:EE:01</WifiMacFilterMac0><wifihostname0>Blocked1</wifihostname0><WifiMacFilterMac1>11:22:33:44:55:66</WifiMacFilterMac1><wifihostname1>NewBlocked</wifihostname1></wifimacblacklist></Ssid><Ssid><Index>1</Index><wifimacwhitelist/><wifimacblacklist/></Ssid></Ssids></request>"""
    assertEquals(expected, patched)

    // Verify empty <wifimacblacklist/> creates slot 0
    val emptyXml = """<response><wifimacfilterstatus>0</wifimacfilterstatus><enable>0</enable><Ssids><Ssid><Index>0</Index><wifimacwhitelist/><wifimacblacklist/></Ssid></Ssids></response>"""
    val patchedEmpty = HiLinkXmlParser.patchWhitelistBlacklistMacFilterXml(
      rawXml = emptyXml,
      targetSsidIndex = "0",
      targetMac = "22:33:44:55:66:77",
      targetHostName = "FirstBlock",
      block = true
    )
    assertEquals(
      """<request><wifimacfilterstatus>2</wifimacfilterstatus><enable>0</enable><Ssids><Ssid><Index>0</Index><wifimacwhitelist/><wifimacblacklist><WifiMacFilterMac0>22:33:44:55:66:77</WifiMacFilterMac0><wifihostname0>FirstBlock</wifihostname0></wifimacblacklist></Ssid></Ssids></request>""",
      patchedEmpty
    )

    // Verify unblock removes ONLY matching slot from wifimacblacklist and preserves whitelist & other entries
    val unblocked = HiLinkXmlParser.patchWhitelistBlacklistMacFilterXml(
      rawXml = patched,
      targetSsidIndex = "0",
      targetMac = "11:22:33:44:55:66",
      targetHostName = "NewBlocked",
      block = false
    )
    assertTrue(unblocked.contains("<wifimacwhitelist><WifiMacFilterMac0>FF:EE:DD:CC:BB:AA</WifiMacFilterMac0><wifihostname0>AllowedDevice</wifihostname0></wifimacwhitelist>"))
    assertTrue(unblocked.contains("<wifimacblacklist><WifiMacFilterMac0>AA:BB:CC:DD:EE:01</WifiMacFilterMac0><wifihostname0>Blocked1</wifihostname0></wifimacblacklist>"))
    assertFalse(unblocked.contains("11:22:33:44:55:66"))
  }

  @Test
  fun `wifimacblacklist entries appear in blocked list across any SSID even if root status trails or is not 2`() {
    val xml = """
      <response>
        <Ssids>
          <Ssid>
            <Index>0</Index>
            <wifimacwhitelist>
              <WifiMacFilterMac0>99:88:77:66:55:44</WifiMacFilterMac0>
              <wifihostname0>WhitelistOnly</wifihostname0>
            </wifimacwhitelist>
            <wifimacblacklist/>
          </Ssid>
          <Ssid>
            <Index>3</Index>
            <wifimacwhitelist/>
            <wifimacblacklist>
              <WifiMacFilterMac0>AA:BB:CC:11:22:33</WifiMacFilterMac0>
              <wifihostname0>BlockedOnSsid3</wifihostname0>
            </wifimacblacklist>
          </Ssid>
        </Ssids>
        <wifimacfilterstatus>0</wifimacfilterstatus>
      </response>
    """.trimIndent()

    val state = HiLinkXmlParser.parseMacFilterState(
      xml = xml,
      endpointUsed = "/api/wlan/multi-macfilter-settings-ex",
      usedFallback = false
    )
    assertTrue(state.parseComplete)
    assertEquals(0, state.ssidFilters[0].status)
    assertEquals(0, state.ssidFilters[1].status)
    assertTrue(state.ssidFilters[1].hasExplicitBlacklist)

    val blocked = state.allBlockedDevices()
    assertEquals(1, blocked.size)
    assertEquals("AA:BB:CC:11:22:33", blocked[0].macAddress)
    assertEquals("BlockedOnSsid3", blocked[0].hostName)
    assertEquals(listOf("3"), blocked[0].appliedSsidIndices)
  }

  @Test
  fun `buildMacFilterAttemptPayloads builds deduplicated A-E payloads with sequential renumbering`() {
    val rawXml = """<?xml version="1.0" encoding="UTF-8"?><response><wifimacfilterstatus>2</wifimacfilterstatus><enable>1</enable><Ssids><Ssid><Index>0</Index><wifimacwhitelist><WifiMacFilterMac0>FF:EE:DD:CC:BB:AA</WifiMacFilterMac0><wifihostname0>Allowed</wifihostname0></wifimacwhitelist><wifimacblacklist><WifiMacFilterMac0>AA:BB:CC:DD:EE:01</WifiMacFilterMac0><wifihostname0>First</wifihostname0><WifiMacFilterMac2>AA:BB:CC:DD:EE:02</WifiMacFilterMac2><wifihostname2>Third</wifihostname2></wifimacblacklist></Ssid><Ssid><Index>1</Index><wifimacwhitelist/><wifimacblacklist><WifiMacFilterMac3>AA:BB:CC:DD:EE:09</WifiMacFilterMac3><wifihostname3>OtherSsid</wifihostname3></wifimacblacklist></Ssid></Ssids></response>"""
    val state = HiLinkXmlParser.parseMacFilterState(rawXml, "/api/wlan/multi-macfilter-settings-ex", false)

    // Block on SSID0
    val blockPayloads = HiLinkXmlParser.buildMacFilterAttemptPayloads(
      rawExXml = rawXml,
      ssidFilters = state.ssidFilters,
      targetSsidIndex = "0",
      targetMac = "11:22:33:44:55:66",
      targetHostName = "NewDev",
      block = true
    )
    assertEquals(5, blockPayloads.size)
    assertTrue(blockPayloads[0].first.startsWith("A:"))
    assertTrue(blockPayloads[1].first.startsWith("B:"))
    assertTrue(blockPayloads[2].first.startsWith("C:"))
    assertTrue(blockPayloads[3].first.startsWith("D:"))
    assertTrue(blockPayloads[4].first.startsWith("E:"))

    val a = blockPayloads[0].second
    assertFalse(a.startsWith("<?xml"))
    assertTrue(a.contains("<wifimacblacklist><WifiMacFilterMac0>AA:BB:CC:DD:EE:01</WifiMacFilterMac0><wifihostname0>First</wifihostname0><WifiMacFilterMac1>AA:BB:CC:DD:EE:02</WifiMacFilterMac1><wifihostname1>Third</wifihostname1><WifiMacFilterMac2>11:22:33:44:55:66</WifiMacFilterMac2><wifihostname2>NewDev</wifihostname2></wifimacblacklist>"))
    // Other SSID blacklist also renumbered from 0 with no gaps
    assertTrue(a.contains("<Index>1</Index><wifimacwhitelist/><wifimacblacklist><WifiMacFilterMac0>AA:BB:CC:DD:EE:09</WifiMacFilterMac0><wifihostname0>OtherSsid</wifihostname0></wifimacblacklist>"))
    assertTrue(a.contains("<enable>1</enable>"))
    assertTrue(a.contains("<wifimacfilterstatus>2</wifimacfilterstatus>"))

    val b = blockPayloads[1].second
    assertTrue(b.contains("<enable>1</enable>"))
    assertTrue(b.contains("<wifimacfilterstatus>2</wifimacfilterstatus>"))
    assertTrue(b.contains("<Index>0</Index>"))
    assertFalse(b.contains("<Index>1</Index>"))

    val c = blockPayloads[2].second
    assertFalse(c.contains("<enable>"))
    assertTrue(c.contains("<Index>0</Index>"))
    assertTrue(c.contains("<Index>1</Index>"))

    val d = blockPayloads[3].second
    assertEquals("""<?xml version="1.0" encoding="UTF-8"?>$a""", d)

    val e = blockPayloads[4].second
    assertTrue(e.startsWith("""<?xml version="1.0" encoding="UTF-8"?><request><Ssids>"""))
    assertTrue(e.contains("<Index>0</Index><WifiMacFilterStatus>2</WifiMacFilterStatus>"))
    assertTrue(e.contains("<Index>1</Index><WifiMacFilterStatus>2</WifiMacFilterStatus>"))
    assertTrue(e.contains("<WifiMacFilterMac2>11:22:33:44:55:66</WifiMacFilterMac2>"))
    assertTrue(e.contains("<wifihostname2>NewDev</wifihostname2>"))
    assertTrue(e.contains("<WifiMacFilterMac0>AA:BB:CC:DD:EE:09</WifiMacFilterMac0>"))
    assertFalse(e.contains("wifimacblacklist"))
    assertEquals(blockPayloads.size, blockPayloads.map { it.second }.toSet().size)

    // Unblock first entry on SSID0 and ensure remaining entry renumbers to 0
    val unblockPayloads = HiLinkXmlParser.buildMacFilterAttemptPayloads(
      rawExXml = rawXml,
      ssidFilters = state.ssidFilters,
      targetSsidIndex = "0",
      targetMac = "AA:BB:CC:DD:EE:01",
      targetHostName = "First",
      block = false
    )
    val unblockA = unblockPayloads.first().second
    assertFalse(unblockA.contains("AA:BB:CC:DD:EE:01"))
    assertTrue(unblockA.contains("<wifimacblacklist><WifiMacFilterMac0>AA:BB:CC:DD:EE:02</WifiMacFilterMac0><wifihostname0>Third</wifihostname0></wifimacblacklist>"))
  }

  @Test
  fun `buildMacFilterAttemptPayloads deduplicates B and C when single SSID and no enable`() {
    val minimalXml = """<response><wifimacfilterstatus>2</wifimacfilterstatus><Ssids><Ssid><Index>0</Index><wifimacwhitelist/><wifimacblacklist/></Ssid></Ssids></response>"""
    val state = HiLinkXmlParser.parseMacFilterState(minimalXml, "/api/wlan/multi-macfilter-settings-ex", false)
    val payloads = HiLinkXmlParser.buildMacFilterAttemptPayloads(
      rawExXml = minimalXml,
      ssidFilters = state.ssidFilters,
      targetSsidIndex = "0",
      targetMac = "AA:BB:CC:DD:EE:FF",
      targetHostName = "Phone",
      block = true
    )
    // A, B, and C are identical so only A, D, E remain
    assertEquals(3, payloads.size)
    assertTrue(payloads[0].first.startsWith("A:"))
    assertTrue(payloads[1].first.startsWith("D:"))
    assertTrue(payloads[2].first.startsWith("E:"))
  }
}
