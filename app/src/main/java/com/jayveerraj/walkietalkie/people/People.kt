package com.jayveerraj.walkietalkie.people

import com.jayveerraj.walkietalkie.net.Peer

enum class Source { WIFI, BLUETOOTH }

/**
 * What is known about someone on this channel. [fix] is their last GPS position, learned over Wi-Fi
 * or passed along over Bluetooth by [hops] other phones. [rssi] is their own Bluetooth signal as heard
 * here (stronger is closer), [distance] the precise Wi-Fi RTT distance in metres, where phones support it.
 */
data class Person(
    val person: Long,
    val name: String?,
    val fix: Fix? = null,
    val source: Source = Source.WIFI,
    val hops: Int = 0,
    val heardAt: Long = 0,
    val inRange: Boolean = false,
    val battery: Int = -1,
    val rssi: Int? = null,
    val rssiAt: Long = 0,
    val distance: Double? = null,
    val distanceAt: Long = 0,
)

/** Everyone on this channel heard from in the last hours, including people out of Wi-Fi range now. Thread-safe. */
class PeopleBook(private val keepMs: Long = KEEP_MS) {
    private val people = LinkedHashMap<Long, Person>()

    /** The phones on this Wi-Fi right now, from their hellos. */
    @Synchronized
    fun fromWifi(peers: List<Peer>, room: Int, me: Long, now: Long) {
        val here = peers.filter { it.room == room && it.person != 0L && it.person != me }.associateBy { it.person }
        for ((key, value) in people) if (value.inRange && key !in here) people[key] = value.copy(inRange = false)
        for (peer in here.values) {
            val old = people[peer.person]
            val fix = peer.position?.let { Fix(it.lat, it.lon, it.accuracy, now - it.ageSeconds * 1000L) }
            // Ages are whole seconds, so a fix may look up to a second older than the one from the last hello.
            val newer = fix != null && (old?.fix == null || fix.time >= old.fix.time - 1500)
            people[peer.person] = (old ?: Person(peer.person, peer.name)).copy(
                name = peer.name ?: old?.name,
                fix = if (newer) fix else old?.fix,
                source = if (newer) Source.WIFI else old?.source ?: Source.WIFI,
                hops = if (newer) 0 else old?.hops ?: 0,
                heardAt = now,
                inRange = true,
                battery = peer.battery,
            )
        }
    }

    /** A position passed along over Bluetooth. False if an equal or newer one is already known. */
    @Synchronized
    fun fromRelay(person: Long, fix: Fix, hops: Int, now: Long): Boolean {
        val old = people[person]
        if (old?.fix != null && fix.time <= old.fix.time) return false
        people[person] = (old ?: Person(person, null)).copy(
            fix = fix,
            source = Source.BLUETOOTH,
            hops = hops,
            heardAt = maxOf(old?.heardAt ?: 0L, minOf(fix.time, now)),
        )
        return true
    }

    /** Their phone's own Bluetooth signal, heard directly. */
    @Synchronized
    fun signal(person: Long, rssi: Int, now: Long) {
        val old = people[person] ?: Person(person, null)
        people[person] = old.copy(rssi = rssi, rssiAt = now, heardAt = maxOf(old.heardAt, now))
    }

    @Synchronized
    fun distance(person: Long, metres: Double, now: Long) {
        val old = people[person] ?: return
        people[person] = old.copy(distance = metres, distanceAt = now)
    }

    @Synchronized
    fun find(person: Long): Person? = people[person]

    @Synchronized
    fun list(now: Long): List<Person> {
        people.values.removeAll { now - it.heardAt > keepMs }
        return people.values.sortedWith(compareBy({ !it.inRange }, { it.name?.lowercase() ?: "\uFFFF" }))
    }

    @Synchronized
    fun clear() = people.clear()

    private companion object {
        const val KEEP_MS = 6 * 60 * 60 * 1000L
    }
}
