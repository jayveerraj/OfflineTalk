package com.jayveerraj.walkietalkie

import com.jayveerraj.walkietalkie.audio.JitterBuffer
import com.jayveerraj.walkietalkie.audio.MuLaw
import com.jayveerraj.walkietalkie.chat.ChatEntry
import com.jayveerraj.walkietalkie.map.OfflineMaps
import com.jayveerraj.walkietalkie.net.ChannelKey
import com.jayveerraj.walkietalkie.net.ChatDigest
import com.jayveerraj.walkietalkie.net.Header
import com.jayveerraj.walkietalkie.net.LocalAddress
import com.jayveerraj.walkietalkie.net.LocalNetwork
import com.jayveerraj.walkietalkie.net.Message
import com.jayveerraj.walkietalkie.net.Packets
import com.jayveerraj.walkietalkie.net.Peer
import com.jayveerraj.walkietalkie.net.PeerTable
import com.jayveerraj.walkietalkie.net.Position
import com.jayveerraj.walkietalkie.net.ReplayWindow
import com.jayveerraj.walkietalkie.people.Fix
import com.jayveerraj.walkietalkie.people.Geo
import com.jayveerraj.walkietalkie.people.PeopleBook
import com.jayveerraj.walkietalkie.people.Source
import com.jayveerraj.walkietalkie.relay.RelayPacket
import java.net.Inet4Address
import java.net.InetAddress
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WalkieTalkieTest {
    private fun ip(text: String) = InetAddress.getByName(text) as Inet4Address

    private fun decode(bytes: ByteArray, key: ChannelKey?): Pair<Header, Message?> {
        val header = Packets.readHeader(bytes, bytes.size)!!
        return header to Packets.decodeBody(header, bytes, bytes.size, key)
    }

    // ---- Finding each other and chat ----

    @Test
    fun helloCarriesPositionAndChatSummaryAndStaysReadableWithout() {
        val hello = Message.Hello(
            "Asha", emptyList(), Packets.FLAG_HAS_MAP, person = 123456L,
            position = Position(23.0225051, 72.5713621, 8, 3), digest = ChatDigest(12, -99), battery = 64,
        )
        assertEquals(hello, decode(Packets.encode(key.room, 1L, 1, hello, key), key).second)
        // A hello from an older version has none of the extras.
        assertEquals(Message.Hello("Old", emptyList()), decode(Packets.encode(2, 1L, 1, Message.Hello("Old", emptyList()), null), null).second)
    }

    @Test
    fun chatAndRingMessagesRoundTrip() {
        val voice = ChatEntry(7L, 99L, "Ravi", 1_700_000_000_000L, ChatEntry.VOICE, "", ByteArray(30_000) { it.toByte() }, 4200)
        val text = ChatEntry(8L, 98L, "Asha", 1_700_000_001_000L, ChatEntry.TEXT, "Meet at the Ferris wheel 🎡", null, 0)
        val chat = decode(Packets.encode(key.room, 1L, 2, Message.Chat(listOf(voice, text)), key), key).second
        assertIs<Message.Chat>(chat)
        assertEquals(listOf(voice, text), chat.entries)
        val have = decode(Packets.encode(5, 1L, 3, Message.Have(longArrayOf(7L, -8L)), null), null).second
        assertIs<Message.Have>(have)
        assertContentEquals(longArrayOf(7L, -8L), have.ids)
        assertEquals(Message.Ring(555L), decode(Packets.encode(5, 1L, 4, Message.Ring(555L), null), null).second)
    }

    @Test
    fun chatSummaryIgnoresOrder() {
        assertEquals(ChatEntry.digest(listOf(1L, 2L, 3L)), ChatEntry.digest(listOf(3L, 1L, 2L)))
        assertNotEquals(ChatEntry.digest(listOf(1L, 2L, 3L)), ChatEntry.digest(listOf(1L, 2L)))
    }

    @Test
    fun relayPacketsFitAnAdvertisementAndCheckTheirCode() {
        val location = RelayPacket.Location(424242, 60000, 0, 23.0225051, 72.5713621, 12)
        val plain = RelayPacket.encode(location, 7, null)
        val sealed = RelayPacket.encode(location, key.room, key)
        assertTrue(plain.size <= 24 && sealed.size <= 24, "${plain.size} / ${sealed.size}")
        assertEquals(location, RelayPacket.decode(plain, 7, null))
        assertNull(RelayPacket.decode(plain, 8, null)) // Another channel.
        assertEquals(location, RelayPacket.decode(sealed, key.room, key))
        assertNull(RelayPacket.decode(sealed, key.room, otherKey))
        // Passed on: one more hop, still valid, until the limit.
        val relayed = RelayPacket.relayed(sealed)!!
        assertEquals(location.copy(hops = 1), RelayPacket.decode(relayed, key.room, key))
        assertNull(RelayPacket.relayed(RelayPacket.encode(location.copy(hops = RelayPacket.MAX_HOPS), 7, null)))
        val ring = RelayPacket.Ring(1, 2, 0, 3)
        assertEquals(ring, RelayPacket.decode(RelayPacket.encode(ring, key.room, key), key.room, key))
    }

    @Test
    fun distancesAndDirections() {
        assertEquals(111_195.0, Geo.distance(0.0, 0.0, 1.0, 0.0), 1.0)
        assertEquals(90.0, Geo.bearing(0.0, 0.0, 0.0, 1.0), 0.01)
        assertEquals("NE", Geo.compassPoint(40.0))
        assertEquals("N", Geo.compassPoint(355.0))
        assertEquals("850 m", Geo.formatDistance(850.4))
        assertEquals("1.2 km", Geo.formatDistance(1234.0))
        // 16-bit times survive wrapping around.
        val now = 1_700_000_065_000L
        for (millis in listOf(now - 3_600_000L, now - 1000L, now)) {
            assertEquals(millis / 1000 * 1000, Geo.fromTime16(Geo.time16(millis), now))
        }
    }

    @Test
    fun peopleKeepTheNewestPositionFromWifiOrBluetooth() {
        val book = PeopleBook()
        val peer = Peer(1, 4, "Ravi", ip("10.0.0.2"), 0, person = 77, position = Position(10.0, 20.0, 5, 2))
        book.fromWifi(listOf(peer), room = 4, me = 1, now = 100_000)
        assertEquals(Fix(10.0, 20.0, 5, 98_000), book.find(77)!!.fix)
        assertTrue(book.find(77)!!.inRange)
        assertFalse(book.fromRelay(77, Fix(11.0, 21.0, 5, 90_000), hops = 1, now = 101_000)) // Older.
        assertTrue(book.fromRelay(77, Fix(11.0, 21.0, 5, 120_000), hops = 2, now = 121_000))
        book.fromWifi(emptyList(), room = 4, me = 1, now = 122_000)
        val ravi = book.find(77)!!
        assertEquals(Source.BLUETOOTH, ravi.source)
        assertEquals(2, ravi.hops)
        assertFalse(ravi.inRange)
        assertEquals("Ravi", ravi.name)
        // Another channel and this phone itself are left out.
        book.fromWifi(listOf(peer.copy(room = 5, person = 78), peer.copy(person = 1)), room = 4, me = 1, now = 123_000)
        assertEquals(listOf(77L), book.list(123_000).map { it.person })
    }

    @Test
    fun mapTileCounts() {
        assertEquals(1L, OfflineMaps.tiles(-85.0, -180.0, 85.0, 179.9, 0))
        assertTrue(OfflineMaps.tiles(23.0, 72.5, 23.05, 72.6, 15) in 10L..100L)
    }

    // ---- Packets ----

    @Test
    fun helloRoundTripsOnPublicChannel() {
        val bytes = Packets.encode(3, 42L, 7, Message.Hello("Ravi", listOf(ip("192.168.43.5")), Packets.FLAG_IN_CALL), null)
        val (header, message) = decode(bytes, null)
        assertEquals(Header(Packets.HELLO, 3, 42L, 7), header)
        assertEquals(Message.Hello("Ravi", listOf(ip("192.168.43.5")), Packets.FLAG_IN_CALL), message)
    }

    @Test
    fun largeCallSignalRoundTripsOnPrivateChannel() {
        // A session description with video is several kilobytes, more than one UDP packet.
        val sdp = "v=0\r\n" + "a=candidate:1 1 udp 2122260223 192.168.43.1 40000 typ host\r\n".repeat(100)
        val bytes = Packets.encode(key.room, 9L, 3, Message.Signal(-77L, Packets.SIGNAL_OFFER, sdp), key)
        assertTrue(bytes.size > Packets.MAX_SIZE)
        val (header, message) = decode(bytes, key)
        assertEquals(Packets.SIGNAL, header.type)
        assertEquals(Message.Signal(-77L, Packets.SIGNAL_OFFER, sdp), message)
        assertNull(decode(bytes, otherKey).second)
    }

    @Test
    fun audioRoundTripsOnPrivateChannelAndNeedsTheKey() {
        val audio = ByteArray(640) { it.toByte() }
        val bytes = Packets.encode(key.room, -5L, 1000, Message.Audio(65535, 12, Packets.CODEC_ULAW_16K, audio), key)
        val (_, message) = decode(bytes, key)
        assertIs<Message.Audio>(message)
        assertEquals(65535, message.burst)
        assertEquals(12, message.index)
        assertContentEquals(audio, message.data)
        // The audio is not readable in the packet, and other codes (or none) can't open it.
        assertFalse(bytes.toList().windowed(audio.size).any { it == audio.toList() })
        assertNull(decode(bytes, otherKey).second)
        assertNull(decode(bytes, null).second)
    }

    @Test
    fun privatePacketWithChangedHeaderIsRejected() {
        val bytes = Packets.encode(key.room, 1L, 5, Message.End(3), key)
        bytes[19] = (bytes[19] + 1).toByte() // Sequence number, part of the nonce and the authenticated data.
        assertNull(decode(bytes, key).second)
    }

    @Test
    fun publicPacketIsNotAcceptedAsPrivate() {
        val bytes = Packets.encode(4, 1L, 5, Message.Bye, null)
        assertNull(decode(bytes, key).second)
    }

    @Test
    fun damagedPacketsAreIgnored() {
        assertNull(Packets.readHeader(ByteArray(10), 10))
        val bytes = Packets.encode(1, 1L, 1, Message.Hello("A", emptyList()), null)
        assertNull(Packets.readHeader(bytes.copyOf().also { it[0] = 'X'.code.toByte() }, bytes.size))
        val header = Packets.readHeader(bytes, bytes.size)!!
        assertNull(Packets.decodeBody(header, bytes, Packets.HEADER_SIZE + 2, null)) // Name cut off.
    }

    @Test
    fun longNamesAreCutWithoutBreakingCharacters() {
        val name = "🙂".repeat(40)
        val bytes = Packets.truncateUtf8(name, Packets.MAX_NAME_BYTES)
        assertTrue(bytes.size <= Packets.MAX_NAME_BYTES)
        assertEquals("🙂".repeat(15), String(bytes, Charsets.UTF_8))
    }

    // ---- Private channel keys ----

    @Test
    fun pbkdf2MatchesTheJavaImplementation() {
        val expected = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(PBEKeySpec("passwd".toCharArray(), "salt".toByteArray(), 1000, 64 * 8))
            .encoded
        assertContentEquals(expected, ChannelKey.pbkdf2("passwd".toByteArray(), "salt".toByteArray(), 1000, 64))
    }

    @Test
    fun codesMatchWhateverWayTheyAreTyped() {
        assertEquals("K7QM4XHTPR9W", ChannelKey.normalize("k7qm-4xht pr9w"))
        assertEquals(key.room, ChannelKey.derive(" k7qm 4xht-pr9w ").room)
        assertNotEquals(key.room, otherKey.room)
        assertTrue(Packets.isPrivate(key.room))
        assertFalse(Packets.isPrivate(16))
    }

    @Test
    fun generatedCodesAreReadable() {
        val code = ChannelKey.generate()
        assertEquals(12, code.length)
        assertTrue(code.none { it in "01IO" })
        assertEquals(code, ChannelKey.normalize(ChannelKey.format(code)))
        assertEquals("ABCD-EFGH-JKLM", ChannelKey.format("ABCDEFGHJKLM"))
    }

    @Test
    fun replaysAreDropped() {
        val window = ReplayWindow()
        assertTrue(window.accept(10))
        assertFalse(window.accept(10))
        assertTrue(window.accept(12))
        assertTrue(window.accept(11)) // Late but new.
        assertFalse(window.accept(11))
        assertTrue(window.accept(200))
        assertFalse(window.accept(100)) // Too old to tell.
        assertTrue(window.accept(-1)) // Counter wrapped to 0xFFFFFFFF: highest so far.
    }

    // ---- Audio ----

    @Test
    fun muLawKeepsSamplesClose() {
        assertEquals(0xFF.toByte(), MuLaw.encode(0.toShort()))
        assertEquals(0, MuLaw.decode(byteArrayOf(0xFF.toByte()))[0].toInt())
        for (sample in listOf(-32768, -20000, -1000, -50, 0, 50, 1000, 20000, 32767)) {
            val back = MuLaw.decode(MuLaw.encode(shortArrayOf(sample.toShort())))[0].toInt()
            // μ-law keeps about 3% precision, plus a little near silence.
            assertTrue(abs(back - sample.coerceIn(-32635, 32635)) <= abs(sample) / 16 + 16, "$sample -> $back")
            assertEquals(sample >= 0, back >= 0, "sign of $sample")
        }
    }

    @Test
    fun jitterBufferReordersAndSkipsLostFrames() {
        val buffer = JitterBuffer(prefill = 2, maxDepth = 8)
        val frame = { n: Int -> ShortArray(1) { n.toShort() } }
        buffer.offer(1, frame(1))
        assertFalse(buffer.primed)
        buffer.offer(0, frame(0))
        assertTrue(buffer.primed)
        assertEquals(0, buffer.poll()!![0].toInt())
        assertEquals(1, buffer.poll()!![0].toInt())
        assertNull(buffer.poll()) // Nothing yet: wait, don't skip.
        buffer.offer(3, frame(3))
        assertNull(buffer.poll()) // 2 was lost.
        assertEquals(3, buffer.poll()!![0].toInt())
        buffer.offer(2, frame(2)) // Too late.
        assertTrue(buffer.isEmpty)
    }

    @Test
    fun jitterBufferCatchesUpWhenTooFarBehind() {
        val buffer = JitterBuffer(prefill = 1, maxDepth = 3)
        buffer.offer(0, ShortArray(1))
        buffer.poll()
        for (i in 1..10) buffer.offer(i, ShortArray(1) { i.toShort() })
        assertEquals(8, buffer.poll()!![0].toInt())
    }

    // ---- QR codes ----

    @Test
    fun inviteRoundTrips() {
        val wifi = WifiCredentials("Ravi's phone; 5G", "p@ss word&=", WifiSecurity.SAE)
        val code = JoinCode(privateCode = "K7QM4XHTPR9W", wifi = wifi, hosts = listOf("192.168.43.1"))
        assertEquals(code, JoinCode.parse(code.encode()))
        assertEquals(JoinCode(channel = 7), JoinCode.parse(JoinCode(channel = 7).encode()))
    }

    @Test
    fun invalidInvitesAreRejected() {
        assertNull(JoinCode.parse("walkietalkie://join?c=17"))
        assertNull(JoinCode.parse("walkietalkie://join?k=abc"))
        assertNull(JoinCode.parse("https://example.com/join?c=3"))
        assertEquals(listOf("10.0.0.2"), JoinCode.parse("walkietalkie://join?c=1&h=10.0.0.2,300.1.1.1,x")!!.hosts)
    }

    @Test
    fun standardWifiQrCodesAreRead() {
        assertEquals(
            WifiCredentials("Camp;Net", "a:b\\c", WifiSecurity.WPA),
            JoinCode.parse("WIFI:T:WPA;S:Camp\\;Net;P:a\\:b\\\\c;H:false;;")!!.wifi,
        )
        assertEquals(WifiCredentials("Open", null, WifiSecurity.OPEN), WifiQr.parse("WIFI:S:Open;T:nopass;;"))
        assertEquals(WifiSecurity.SAE, WifiQr.parse("WIFI:T:SAE;S:x;P:12345678;;")!!.security)
        val wifi = WifiCredentials("Ravi's;phone", "x,y:z", WifiSecurity.WPA)
        assertEquals(wifi, WifiQr.parse(WifiQr.encode(wifi)))
        assertNull(WifiQr.parse("WIFI:T:WPA;P:secret;;"))
    }

    // ---- Peers and network ----

    @Test
    fun peersAreTrackedAndForgotten() {
        val table = PeerTable(timeoutMs = 1000)
        assertEquals(PeerTable.Change.NEW, table.seen(1, 3, "A", ip("10.0.0.2"), now = 0))
        assertEquals(PeerTable.Change.SAME, table.seen(1, 3, "A", ip("10.0.0.2"), now = 500))
        assertEquals(PeerTable.Change.CHANGED, table.seen(1, 4, "A", ip("10.0.0.2"), now = 600))
        // Joining a call is a change too, so the call and the screen update.
        assertEquals(PeerTable.Change.CHANGED, table.seen(1, 4, "A", ip("10.0.0.2"), now = 650, flags = Packets.FLAG_IN_CALL))
        assertTrue(table.find(1)!!.inCall)
        table.seen(2, 4, "B", ip("10.0.0.3"), now = 1200)
        assertEquals(setOf<InetAddress>(ip("10.0.0.2"), ip("10.0.0.3")), table.addresses(4))
        assertTrue(table.expire(now = 1700))
        assertEquals(listOf(2L), table.all().map { it.id })
    }

    @Test
    fun broadcastAndSubnetAddresses() {
        val address = LocalAddress(ip("192.168.43.17"), 24, "wlan0", null)
        assertEquals(ip("192.168.43.255"), LocalNetwork.directedBroadcast(address))
        assertEquals(ip("10.1.255.255"), LocalNetwork.directedBroadcast(LocalAddress(ip("10.1.2.3"), 16, "ap0", null)))
        val hosts = LocalNetwork.subnetHosts(address)
        assertEquals(253, hosts.size)
        assertFalse(ip("192.168.43.17") in hosts)
    }

    private companion object {
        val key = ChannelKey.derive("K7QM-4XHT-PR9W")
        val otherKey = ChannelKey.derive("K7QM-4XHT-PR9X")
    }
}
