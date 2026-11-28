package dev.kira.core.net

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AddressTest {
    private fun cls(text: String) = AddressClassifier.classify(IpAddress.parse(text) ?: error("unparsed: $text"))

    @Test fun parsesStrictLiteralsOnly() {
        assertEquals("127.0.0.1", IpAddress.parse("127.0.0.1").toString())
        assertEquals("0:0:0:0:0:0:0:1", IpAddress.parse("::1").toString())
        assertEquals("2001:db8:0:0:0:0:2:1", IpAddress.parse("2001:db8::2:1").toString())
        assertEquals("0:0:0:0:0:ffff:7f00:1", IpAddress.parse("::ffff:127.0.0.1").toString())
        assertEquals("fe80:0:0:0:0:0:0:1", IpAddress.parse("[fe80::1%en0]").toString())
        listOf("2130706433", "0x7f.0.0.1", "0177.0.0.1", "127.1", "256.0.0.1", "1::2::3", "1:2:3:4:5:6:7:8:9", "")
            .forEach { assertNull(IpAddress.parse(it), it) }
    }

    @Test fun classifiesIpv4SpecialRanges() {
        assertEquals(AddressClass.LOOPBACK, cls("127.0.0.1"))
        assertEquals(AddressClass.LOOPBACK, cls("127.255.255.254"))
        assertEquals(AddressClass.PRIVATE, cls("10.1.2.3"))
        assertEquals(AddressClass.PRIVATE, cls("172.16.0.1"))
        assertEquals(AddressClass.PUBLIC, cls("172.32.0.1"))
        assertEquals(AddressClass.PRIVATE, cls("192.168.1.1"))
        assertEquals(AddressClass.LINK_LOCAL, cls("169.254.169.254"))
        assertEquals(AddressClass.SHARED_CGNAT, cls("100.64.0.1"))
        assertEquals(AddressClass.UNSPECIFIED, cls("0.0.0.0"))
        assertEquals(AddressClass.MULTICAST, cls("224.0.0.251"))
        assertEquals(AddressClass.BROADCAST, cls("255.255.255.255"))
        assertEquals(AddressClass.RESERVED, cls("240.0.0.1"))
        assertEquals(AddressClass.DOCUMENTATION, cls("203.0.113.9"))
        assertEquals(AddressClass.BENCHMARKING, cls("198.18.0.1"))
        assertEquals(AddressClass.PUBLIC, cls("8.8.8.8"))
        assertEquals(AddressClass.PUBLIC, cls("1.1.1.1"))
    }

    @Test fun classifiesIpv6IncludingEmbeddedIpv4() {
        assertEquals(AddressClass.LOOPBACK, cls("::1"))
        assertEquals(AddressClass.UNSPECIFIED, cls("::"))
        assertEquals(AddressClass.LOOPBACK, cls("::ffff:127.0.0.1"))
        assertEquals(AddressClass.LINK_LOCAL, cls("::ffff:169.254.169.254"))
        assertEquals(AddressClass.PUBLIC, cls("::ffff:8.8.8.8"))
        assertEquals(AddressClass.PRIVATE, cls("64:ff9b::10.0.0.1"))
        assertEquals(AddressClass.PRIVATE, cls("2002:c0a8:0101::1")) // 6to4 of 192.168.1.1
        assertEquals(AddressClass.UNIQUE_LOCAL, cls("fd00::1"))
        assertEquals(AddressClass.LINK_LOCAL, cls("fe80::1"))
        assertEquals(AddressClass.MULTICAST, cls("ff02::1"))
        assertEquals(AddressClass.DOCUMENTATION, cls("2001:db8::1"))
        assertEquals(AddressClass.RESERVED, cls("2001::1")) // Teredo
        assertEquals(AddressClass.PUBLIC, cls("2606:4700:4700::1111"))
    }
}
