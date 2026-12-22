package com.example

import com.example.data.model.MacFilterEntry
import com.example.data.model.MacFilterState
import com.example.data.model.SsidMacFilter
import com.example.data.network.HiLinkXmlParser
import com.example.data.network.LocalNetworkHelper
import com.example.data.network.ScramSha256
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HiLinkProtocolTest {

    @Test
    fun localHostGuard_allowsOnlyPrivateLanAddresses() {
        assertTrue(LocalNetworkHelper.isAllowedLocalHost("192.168.1.1"))
        assertTrue(LocalNetworkHelper.isAllowedLocalHost("http://192.168.8.1/"))
        assertTrue(LocalNetworkHelper.isAllowedLocalHost("10.0.0.1"))
        assertTrue(LocalNetworkHelper.isAllowedLocalHost("172.16.5.1"))
        assertTrue(LocalNetworkHelper.isAllowedLocalHost("localhost"))

        assertFalse(LocalNetworkHelper.isAllowedLocalHost("8.8.8.8"))
        assertFalse(LocalNetworkHelper.isAllowedLocalHost("google.com"))
        assertFalse(LocalNetworkHelper.isAllowedLocalHost("172.32.0.1"))
        assertFalse(LocalNetworkHelper.isAllowedLocalHost("192.169.1.1"))
    }

    @Test
    fun scramSha256_computesDeterministicHexProof() {
        val result1 = ScramSha256.computeClientProof(
            password = "testPassword123",
            saltHex = "0102030405060708",
            iterations = 100,
            firstNonce = "aabbccdd",
            serverNonce = "aabbccdd11223344"
        )
        val result2 = ScramSha256.computeClientProof(
            password = "testPassword123",
            saltHex = "0102030405060708",
            iterations = 100,
            firstNonce = "aabbccdd",
            serverNonce = "aabbccdd11223344"
        )
        assertEquals(64, result1.clientProofHex.length)
        assertEquals(64, result1.expectedServerSignatureHex.length)
        assertEquals(result1.clientProofHex, result2.clientProofHex)
    }

    @Test
    fun macFilterBuilder_preservesExistingBlockedEntriesAcrossBothBands() {
        val initial = MacFilterState(
            endpointUsed = "/api/wlan/multi-macfilter-settings",
            ssidFilters = listOf(
                SsidMacFilter(
                    index = "0",
                    status = 2,
                    entries = listOf(MacFilterEntry("AA:BB:CC:DD:EE:01", "OldPhone"))
                ),
                SsidMacFilter(
                    index = "1",
                    status = 0,
                    entries = listOf(MacFilterEntry("AA:BB:CC:DD:EE:02", "OldTablet"))
                )
            )
        )

        val blockedXml = HiLinkXmlParser.buildUpdatedMacFilterXml(
            currentState = initial,
            targetMac = "11:22:33:44:55:66",
            targetHostName = "GuestPC",
            block = true
        )

        // Verify both old entries AND new entry exist, and WifiMacFilterStatus=2 is enforced on both SSIDs
        assertTrue(blockedXml.contains("<WifiMacFilterStatus>2</WifiMacFilterStatus>"))
        assertTrue(blockedXml.contains("AA:BB:CC:DD:EE:01"))
        assertTrue(blockedXml.contains("AA:BB:CC:DD:EE:02"))
        assertTrue(blockedXml.contains("11:22:33:44:55:66"))
        assertTrue(blockedXml.contains("GuestPC"))
        assertEquals(2, "<Index>".toRegex().findAll(blockedXml).count())
        assertEquals(2, "<WifiMacFilterStatus>2</WifiMacFilterStatus>".toRegex().findAll(blockedXml).count())
    }

    @Test
    fun formatters_produceReadableArabicAndUnits() {
        assertEquals("2 س 5 د", LocalNetworkHelper.formatDurationArabic(7500))
        assertEquals("1.50 GB", LocalNetworkHelper.formatBytes((1.5 * 1024 * 1024 * 1024).toLong()))
    }

    @Test
    fun rebootXml_containsControlOne() {
        val xml = HiLinkXmlParser.buildRebootXml()
        assertEquals(
            """<?xml version="1.0" encoding="UTF-8"?><request><Control>1</Control></request>""",
            xml
        )
    }
}
