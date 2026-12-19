package com.jayveerraj.walkietalkie.net

import android.net.Network
import android.os.SystemClock
import java.net.Inet4Address
import java.net.InetAddress
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Finds the other phones and carries the voice. Every phone says "hello" every two seconds by
 * broadcast and directly to the phones it knows, and passes on the addresses it knows, so everyone
 * is found even on networks that block broadcasts. Voice goes directly to each phone on the same
 * channel: Wi-Fi retries direct packets, but not broadcasts.
 */
class Radio(private val listener: Listener) {
    interface Listener {
        fun onPeers(peers: List<Peer>)
        fun onAudio(sender: Long, burst: Int, index: Int, ulaw: ByteArray)
        fun onEnd(sender: Long, burst: Int)
        fun onSignal(sender: Long, kind: Int, payload: String)
    }

    /** The current channel. [room] is 0 while a private channel's key is still being made. */
    private class Tuning(val room: Int, val key: ChannelKey?)

    /** New for every start, so the encryption nonces (ID + counter) never repeat. */
    val id: Long = SecureRandom().nextLong().let { if (it == 0L) 1L else it }

    private val seq = AtomicInteger()
    private val peers = PeerTable(PEER_TIMEOUT_MS)
    private val transport = Transport(Packets.PORT, ::receive)
    private val signaling = Signaling(Packets.PORT, ::receiveSignal)
    private val executor = Executors.newSingleThreadScheduledExecutor { Thread(it, "radio").apply { isDaemon = true } }
    @Volatile private var tuning = Tuning(0, null)
    @Volatile private var name = ""
    @Volatile private var flags = 0
    @Volatile private var ownAddresses: Set<InetAddress> = emptySet()
    @Volatile private var localAddresses: List<LocalAddress> = emptyList()
    private val hints = ConcurrentHashMap<InetAddress, Long>()
    private val lastDirect = ConcurrentHashMap<InetAddress, Long>()
    // Used by the UDP and TCP receive threads.
    private val replay = object : LinkedHashMap<Long, ReplayWindow>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ReplayWindow>?) = size > 64
    }
    private var startedAt = 0L
    private var lastSweep = 0L

    /** False if the radio's port couldn't be opened. */
    fun start(network: Network?): Boolean {
        refreshAddresses()
        val ok = transport.start(network)
        signaling.start(network)
        startedAt = now()
        executor.scheduleWithFixedDelay(::tick, 0, HELLO_INTERVAL_MS, TimeUnit.MILLISECONDS)
        return ok
    }

    fun rebind(network: Network?) = post {
        transport.rebind(network)
        signaling.rebind(network)
        refreshAddresses()
        sendHello()
    }

    fun stop() {
        post { encode(Message.Bye)?.let(::sendEverywhere) }
        executor.shutdown()
        runCatching { executor.awaitTermination(500, TimeUnit.MILLISECONDS) }
        transport.stop()
        signaling.stop()
        peers.clear()
    }

    fun tune(room: Int, key: ChannelKey?) {
        tuning = Tuning(room, key)
        post(::sendHello)
        listener.onPeers(peers.all())
    }

    fun rename(name: String) {
        this.name = name
        post(::sendHello)
    }

    /** Tells the others this phone is in the call on this channel, and whether its camera is on. */
    fun setFlags(value: Int) {
        if (flags == value) return
        flags = value
        post(::sendHello)
    }

    /** Addresses from a QR code: said hello to directly for a while, in case broadcasts don't arrive. */
    fun addHints(ips: List<String>) {
        val until = now() + HINT_MS
        ips.mapNotNull { ip -> runCatching { InetAddress.getByName(ip) }.getOrNull() as? Inet4Address }
            .forEach { hints[it] = until }
        post(::sendHello)
    }

    fun findPeer(id: Long): Peer? = peers.find(id)

    fun peers(): List<Peer> = peers.all()

    /** Call set-up for one phone on this channel. False if it isn't known (any more). */
    fun sendSignal(target: Long, kind: Int, payload: String): Boolean {
        val peer = peers.find(target) ?: return false
        val bytes = encode(Message.Signal(target, kind, payload)) ?: return false
        signaling.send(bytes, peer.address)
        return true
    }

    fun sendAudio(burst: Int, index: Int, ulaw: ByteArray) {
        val bytes = encode(Message.Audio(burst, index, Packets.CODEC_ULAW_16K, ulaw)) ?: return
        sendToChannel(bytes)
    }

    fun sendEnd(burst: Int) {
        val bytes = encode(Message.End(burst)) ?: return
        sendToChannel(bytes)
    }

    private fun sendToChannel(bytes: ByteArray) {
        val targets = peers.addresses(tuning.room)
        // Nobody found yet: a broadcast may still reach someone.
        if (targets.isEmpty()) LocalNetwork.broadcastTargets(localAddresses).forEach { transport.send(bytes, it) }
        else targets.forEach { transport.send(bytes, it) }
    }

    private fun tick() {
        val now = now()
        refreshAddresses()
        if (peers.expire(now)) listener.onPeers(peers.all())
        hints.entries.removeAll { it.value < now }
        lastDirect.entries.removeAll { now - it.value > PEER_TIMEOUT_MS }
        sendHello()
        if (peers.isEmpty() && now - startedAt > SWEEP_AFTER_MS && now - lastSweep > SWEEP_INTERVAL_MS) {
            lastSweep = now
            val bytes = helloPacket() ?: return
            // Some networks block broadcasts: ask every address nearby directly.
            localAddresses.forEach { address -> LocalNetwork.subnetHosts(address).forEach { transport.send(bytes, it) } }
        }
    }

    private fun sendHello() {
        helloPacket()?.let(::sendEverywhere)
    }

    private fun sendEverywhere(bytes: ByteArray) {
        val targets = LinkedHashSet<InetAddress>()
        targets += LocalNetwork.broadcastTargets(localAddresses)
        targets += peers.addresses()
        targets += hints.keys
        targets.forEach { transport.send(bytes, it) }
    }

    private fun helloPacket(): ByteArray? {
        val gossip = peers.addresses().filterIsInstance<Inet4Address>().take(Packets.MAX_GOSSIP)
        return encode(Message.Hello(name, gossip, flags))
    }

    private fun encode(message: Message): ByteArray? {
        val current = tuning
        if (current.room == 0) return null
        return Packets.encode(current.room, id, seq.incrementAndGet(), message, current.key)
    }

    private fun sendHelloTo(address: InetAddress) {
        if (address in ownAddresses) return
        val now = now()
        val last = lastDirect[address]
        if (last != null && now - last < DIRECT_INTERVAL_MS) return
        lastDirect[address] = now
        post { helloPacket()?.let { transport.send(it, address) } }
    }

    private fun receive(bytes: ByteArray, length: Int, from: InetAddress) {
        val header = Packets.readHeader(bytes, length) ?: return
        if (header.sender == id) return
        val current = tuning
        val now = now()
        if (current.room == 0 || header.room != current.room) {
            // Another channel: only counted, so the channel list can show where people are.
            when {
                header.type == Packets.BYE && !Packets.isPrivate(header.room) -> if (peers.remove(header.sender)) listener.onPeers(peers.all())
                header.type != Packets.HELLO -> Unit
                Packets.isPrivate(header.room) -> seen(header.sender, header.room, null, from, now)
                else -> {
                    val hello = Packets.decodeBody(header, bytes, length, null) as? Message.Hello ?: return
                    seen(header.sender, header.room, hello.name, from, now, hello.flags)
                    gossip(hello)
                }
            }
            return
        }
        val message = Packets.decodeBody(header, bytes, length, current.key) ?: return
        if (current.key != null && !fresh(header)) return
        when (message) {
            is Message.Hello -> {
                seen(header.sender, header.room, message.name, from, now, message.flags)
                gossip(message)
            }
            is Message.Audio -> if (message.codec == Packets.CODEC_ULAW_16K) listener.onAudio(header.sender, message.burst, message.index, message.data)
            is Message.End -> listener.onEnd(header.sender, message.burst)
            Message.Bye -> if (peers.remove(header.sender)) listener.onPeers(peers.all())
            is Message.Signal -> Unit // Only accepted over TCP.
        }
    }

    private fun receiveSignal(bytes: ByteArray) {
        val header = Packets.readHeader(bytes, bytes.size) ?: return
        if (header.type != Packets.SIGNAL || header.sender == id) return
        val current = tuning
        if (current.room == 0 || header.room != current.room) return
        val message = Packets.decodeBody(header, bytes, bytes.size, current.key) as? Message.Signal ?: return
        if (message.target != id || (current.key != null && !fresh(header))) return
        listener.onSignal(header.sender, message.kind, message.payload)
    }

    private fun fresh(header: Header): Boolean = synchronized(replay) {
        replay.getOrPut(header.sender) { ReplayWindow() }.accept(header.seq)
    }

    private fun seen(id: Long, room: Int, name: String?, from: InetAddress, now: Long, flags: Int = 0) {
        val change = peers.seen(id, room, name, from, now, flags)
        if (change == PeerTable.Change.NEW) sendHelloTo(from)
        if (change != PeerTable.Change.SAME) listener.onPeers(peers.all())
    }

    private fun gossip(hello: Message.Hello) {
        if (hello.peers.isEmpty()) return
        val known = peers.addresses()
        hello.peers.filter { it !in known && it !in ownAddresses }.forEach(::sendHelloTo)
    }

    private fun refreshAddresses() {
        val addresses = LocalNetwork.addresses()
        localAddresses = addresses
        ownAddresses = addresses.mapTo(HashSet()) { it.address }
    }

    private fun post(task: () -> Unit) {
        try {
            executor.execute(task)
        } catch (e: RejectedExecutionException) {
            // Stopped.
        }
    }

    private fun now() = SystemClock.elapsedRealtime()

    private companion object {
        const val HELLO_INTERVAL_MS = 2000L
        const val PEER_TIMEOUT_MS = 8000L
        const val SWEEP_AFTER_MS = 5000L
        const val SWEEP_INTERVAL_MS = 20_000L
        const val DIRECT_INTERVAL_MS = 5000L
        const val HINT_MS = 120_000L
    }
}
