package com.jayveerraj.walkietalkie.net

import java.net.InetAddress

/**
 * Another phone running the app, as of its last hello. [name] is null for phones on another private
 * channel. [person] stays the same across restarts (0 from older versions); [position] is its GPS
 * position, [digest] its chat summary, [battery] 0 to 100 or -1.
 */
data class Peer(
    val id: Long,
    val room: Int,
    val name: String?,
    val address: InetAddress,
    val lastSeen: Long,
    val flags: Int = 0,
    val person: Long = 0,
    val position: Position? = null,
    val digest: ChatDigest? = null,
    val battery: Int = -1,
) {
    val inCall: Boolean get() = flags and Packets.FLAG_IN_CALL != 0
    val video: Boolean get() = flags and Packets.FLAG_VIDEO != 0
    val hasMap: Boolean get() = flags and Packets.FLAG_HAS_MAP != 0
}

/** The phones heard from recently. Thread-safe. */
class PeerTable(private val timeoutMs: Long) {
    enum class Change { NEW, CHANGED, SAME }

    private val peers = LinkedHashMap<Long, Peer>()

    @Synchronized
    fun seen(id: Long, room: Int, name: String?, address: InetAddress, now: Long, flags: Int = 0, hello: Message.Hello? = null): Change {
        val old = peers[id]
        val peer = Peer(
            id, room, name, address, now, flags,
            person = hello?.person ?: 0,
            position = hello?.position,
            digest = hello?.digest,
            battery = hello?.battery ?: -1,
        )
        peers[id] = peer
        return when {
            old == null -> Change.NEW
            old.copy(lastSeen = now) != peer -> Change.CHANGED
            else -> Change.SAME
        }
    }

    @Synchronized
    fun remove(id: Long): Boolean = peers.remove(id) != null

    /** Forgets phones not heard from for a while. True if any were removed. */
    @Synchronized
    fun expire(now: Long): Boolean = peers.values.removeAll { now - it.lastSeen > timeoutMs }

    @Synchronized
    fun all(): List<Peer> = peers.values.toList()

    @Synchronized
    fun find(id: Long): Peer? = peers[id]

    @Synchronized
    fun addresses(room: Int? = null): Set<InetAddress> =
        peers.values.filter { room == null || it.room == room }.mapTo(LinkedHashSet()) { it.address }

    @Synchronized
    fun isEmpty() = peers.isEmpty()

    @Synchronized
    fun clear() = peers.clear()
}
