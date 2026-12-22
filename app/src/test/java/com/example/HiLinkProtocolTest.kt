package com.example

import com.example.data.model.MacFilterEntry
import com.example.data.model.MacFilterState
import com.example.data.model.SsidMacFilter
import com.example.data.model.WifiBand
import com.example.data.network.HiLinkXmlParser
import com.example.data.network.LocalNetworkHelper
import com.example.data.network.ScramSha256
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
    fun macFilterBuilder_preservesOriginalStatusAndExistingEntries() {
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
            block = true,
            targetSsidIndices = setOf("0")
        )

        // Original WifiMacFilterStatus must be preserved (SSID 0 stays 2, SSID 1 stays 0)
        assertTrue(blockedXml.contains("<Index>0</Index><WifiMacFilterStatus>2</WifiMacFilterStatus>"))
        assertTrue(blockedXml.contains("<Index>1</Index><WifiMacFilterStatus>0</WifiMacFilterStatus>"))
        assertTrue(blockedXml.contains("AA:BB:CC:DD:EE:01"))
        assertTrue(blockedXml.contains("AA:BB:CC:DD:EE:02"))
        assertTrue(blockedXml.contains("11:22:33:44:55:66"))
        assertTrue(blockedXml.contains("GuestPC"))
        assertEquals(2, "<Index>".toRegex().findAll(blockedXml).count())
        assertEquals(1, "<WifiMacFilterStatus>2</WifiMacFilterStatus>".toRegex().findAll(blockedXml).count())
        assertEquals(1, "<WifiMacFilterStatus>0</WifiMacFilterStatus>".toRegex().findAll(blockedXml).count())
    }

    @Test
    fun macFilterAttempts_useOnlyLegacyFlatPayloadForAllNineSsids() {
        val ssids = (0..8).map { index ->
            SsidMacFilter(
                index = index.toString(),
                status = if (index == 0) 0 else 1,
                entries = listOf(MacFilterEntry("AA:BB:CC:DD:EE:${"%02X".format(index)}", "Device$index"))
            )
        }
        val attempts = HiLinkXmlParser.buildMacFilterAttemptPayloads(
            rawExXml = "<response/>",
            ssidFilters = ssids,
            targetSsidIndex = "0",
            targetMac = "11:22:33:44:55:66",
            targetHostName = "GuestPC",
            block = true
        )

        assertEquals(1, attempts.size)
        assertTrue(attempts.single().first.startsWith("E:"))
        val xml = attempts.single().second
        assertEquals(9, "<Index>".toRegex().findAll(xml).count())
        assertEquals(9, "<WifiMacFilterStatus>2</WifiMacFilterStatus>".toRegex().findAll(xml).count())
        assertTrue(xml.contains("<WifiMacFilterMac0>11:22:33:44:55:66</WifiMacFilterMac0>"))
        assertTrue(xml.contains("<wifihostname0>GuestPC</wifihostname0>"))
        assertFalse(xml.contains("<macfilters"))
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

    @Test
    fun pbkdf2HmacSha256_matchesStandardTestVectors() {
        val dk1 = ScramSha256.pbkdf2HmacSha256(
            password = "password".toByteArray(Charsets.UTF_8),
            salt = "salt".toByteArray(Charsets.UTF_8),
            iterations = 1,
            keyLengthBytes = 32
        )
        assertEquals(
            "120fb6cffcf8b32c43e7225256c4f837a86548c92ccc35480805987cb70be17b",
            ScramSha256.bytesToHex(dk1)
        )

        val dk2 = ScramSha256.pbkdf2HmacSha256(
            password = "password".toByteArray(Charsets.UTF_8),
            salt = "salt".toByteArray(Charsets.UTF_8),
            iterations = 2,
            keyLengthBytes = 32
        )
        assertEquals(
            "ae4d0c95af6b46d32d0adff928f06dd02a303f8ef3c251dfd6e2d85a95474c43",
            ScramSha256.bytesToHex(dk2)
        )
    }

    @Test
    fun scramNonceAndAuthXml_matchHiLinkFormat() {
        val nonce = ScramSha256.generateClientNonce()
        assertEquals(64, nonce.length)
        assertTrue(nonce.matches(Regex("^[0-9a-f]{64}$")))

        val xml = HiLinkXmlParser.buildAuthLoginXml(
            username = "admin",
            clientProofHex = "deadbeef",
            finalNonce = "servernonce123"
        )
        assertEquals(
            """<?xml version="1.0" encoding="UTF-8"?><request><username>admin</username><clientproof>deadbeef</clientproof><finalnonce>servernonce123</finalnonce></request>""",
            xml
        )
    }
}
