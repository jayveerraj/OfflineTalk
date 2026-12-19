package com.jayveerraj.walkietalkie.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jayveerraj.walkietalkie.Group
import com.jayveerraj.walkietalkie.R
import com.jayveerraj.walkietalkie.people.Fix
import com.jayveerraj.walkietalkie.people.Geo
import com.jayveerraj.walkietalkie.people.Person
import com.jayveerraj.walkietalkie.people.Source
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/** Where everyone on this channel is: a list with arrows that point the way, or a map. */
@Composable
fun PeopleScreen(padding: PaddingValues, onAllowFinding: () -> Unit, onEnableBluetooth: () -> Unit, onEnableLocation: () -> Unit) {
    val people by Group.people.collectAsStateWithLifecycle()
    val fix by Group.tracker.fix.collectAsStateWithLifecycle()
    val satellites by Group.tracker.satellites.collectAsStateWithLifecycle()
    val heading by Group.compass.heading.collectAsStateWithLifecycle()
    val sharing by Group.sharing.collectAsStateWithLifecycle()
    val relayOn by Group.relayOn.collectAsStateWithLifecycle()
    val ringing by Group.ringer.ringing.collectAsStateWithLifecycle()
    var showMap by rememberSaveable { mutableStateOf(false) }
    // Ages and "last seen" move on by themselves.
    val now by produceState(System.currentTimeMillis()) {
        while (true) {
            delay(1000)
            value = System.currentTimeMillis()
        }
    }

    Column(Modifier.fillMaxSize().padding(padding)) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = !showMap, onClick = { showMap = false }, label = { Text(stringResource(R.string.people_list)) })
            FilterChip(
                selected = showMap,
                onClick = { showMap = true },
                label = { Text(stringResource(R.string.people_map)) },
                leadingIcon = { Icon(painterResource(R.drawable.ic_map), contentDescription = null, modifier = Modifier.size(18.dp)) },
            )
        }
        ringing?.let { RingingBanner(it) }
        if (showMap) {
            MapPanel(people, fix, now, Modifier.weight(1f).fillMaxWidth())
            return@Column
        }
        LazyColumn(
            Modifier.weight(1f),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "me") {
                MyStatus(fix, satellites, sharing, relayOn, now, onAllowFinding, onEnableBluetooth, onEnableLocation)
            }
            if (people.isEmpty()) {
                item(key = "empty") {
                    Text(
                        stringResource(R.string.people_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }
            }
            items(people, key = { it.person }) { person ->
                PersonCard(person, fix, heading, now, Modifier.animateItem())
            }
        }
    }
}

@Composable
private fun RingingBanner(from: String) {
    Surface(color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.ring_title, from), modifier = Modifier.weight(1f), color = MaterialTheme.colorScheme.onErrorContainer)
            Button(onClick = Group::stopRing) { Text(stringResource(R.string.ring_stop)) }
        }
    }
}

@Composable
private fun MyStatus(
    fix: Fix?,
    satellites: Int?,
    sharing: Boolean,
    relayOn: Boolean,
    now: Long,
    onAllowFinding: () -> Unit,
    onEnableBluetooth: () -> Unit,
    onEnableLocation: () -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.my_position), style = MaterialTheme.typography.titleMedium)
            val tracker = Group.tracker
            when {
                !tracker.permitted -> {
                    Text(stringResource(R.string.location_permission), style = MaterialTheme.typography.bodyMedium)
                    FilledTonalButton(onClick = onAllowFinding) { Text(stringResource(R.string.allow)) }
                }
                !sharing -> Text(stringResource(R.string.sharing_off), style = MaterialTheme.typography.bodyMedium)
                !tracker.enabled -> {
                    Text(stringResource(R.string.location_off), style = MaterialTheme.typography.bodyMedium)
                    FilledTonalButton(onClick = onEnableLocation) { Text(stringResource(R.string.turn_on_location)) }
                }
                fix == null || now - fix.time > STALE_MS -> Text(
                    stringResource(R.string.gps_searching, satellites ?: 0),
                    style = MaterialTheme.typography.bodyMedium,
                )
                else -> Text(
                    stringResource(R.string.gps_ok, fix.accuracy, satellites ?: 0),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            if (relayOn) {
                val relay = Group.relay
                when {
                    !relay.supported -> Unit
                    !relay.enabled -> Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.bluetooth_off), style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                        TextButton(onClick = onEnableBluetooth) { Text(stringResource(R.string.turn_on)) }
                    }
                    else -> Text(stringResource(R.string.bluetooth_relaying), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (Group.ranging.supported) {
                Text(stringResource(R.string.precise_supported), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun PersonCard(person: Person, me: Fix?, heading: Float?, now: Long, modifier: Modifier = Modifier) {
    val theirs = person.fix
    val distance = if (me != null && theirs != null) Geo.distance(me.lat, me.lon, theirs.lat, theirs.lon) else null
    val bearing = if (me != null && theirs != null) Geo.bearing(me.lat, me.lon, theirs.lat, theirs.lon) else null
    val precise = person.distance?.takeIf { now - person.distanceAt < FRESH_MS }
    val signal = person.rssi?.takeIf { now - person.rssiAt < FRESH_MS }
    val container = if (person.inRange) MaterialTheme.colorScheme.surfaceContainerHigh else MaterialTheme.colorScheme.surfaceContainerLow
    Card(modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = container)) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Arrow(bearing, heading, fresh = theirs != null && now - theirs.time < STALE_MS)
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    person.name?.takeIf { it.isNotBlank() } ?: stringResource(R.string.someone),
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val main = when {
                    precise != null -> stringResource(R.string.distance_precise, Geo.formatDistance(precise))
                    distance != null && bearing != null -> stringResource(R.string.distance_direction, Geo.formatDistance(distance), Geo.compassPoint(bearing))
                    signal != null -> stringResource(proximity(signal))
                    else -> stringResource(R.string.no_position)
                }
                Text(main, style = MaterialTheme.typography.headlineSmall)
                val details = buildList {
                    theirs?.let { add(stringResource(R.string.accuracy, it.accuracy)) }
                    if (signal != null && precise == null && distance != null) add(stringResource(proximity(signal)))
                    if (person.source == Source.BLUETOOTH && theirs != null) add(stringResource(R.string.via_bluetooth, person.hops))
                    theirs?.let { add(stringResource(R.string.position_age, ago(now - it.time))) }
                    if (!person.inRange) add(stringResource(R.string.last_heard, ago(now - person.heardAt)))
                    if (person.battery >= 0) add(stringResource(R.string.battery, person.battery))
                }
                Text(details.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.width(8.dp))
            FilledTonalButton(onClick = { Group.ringPerson(person.person) }, contentPadding = PaddingValues(horizontal = 12.dp)) {
                Icon(Icons.Default.Notifications, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.ring))
            }
        }
    }
}

/** Points the way to walk: the direction to them, turned by where the phone's top points. */
@Composable
private fun Arrow(bearing: Double?, heading: Float?, fresh: Boolean) {
    val target = if (bearing != null && heading != null) (bearing - heading).toFloat() else bearing?.toFloat() ?: 0f
    val angle by animateFloatAsState(target, label = "arrow")
    val color = when {
        bearing == null -> MaterialTheme.colorScheme.outline
        fresh -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.outline
    }
    Box(Modifier.size(56.dp), contentAlignment = Alignment.Center) {
        Surface(shape = CircleShape, color = color.copy(alpha = 0.12f), modifier = Modifier.fillMaxSize()) {}
        if (bearing != null) {
            Icon(
                painterResource(R.drawable.ic_navigation),
                contentDescription = null,
                tint = color,
                modifier = Modifier.size(36.dp).rotate(angle),
            )
        }
        if (bearing != null && heading == null) {
            // No compass reading: the arrow is relative to north, which is marked.
            Text("N", style = MaterialTheme.typography.labelSmall, color = color, modifier = Modifier.align(Alignment.TopCenter))
        }
    }
}

private fun proximity(rssi: Int) = when {
    rssi >= -60 -> R.string.proximity_very_close
    rssi >= -75 -> R.string.proximity_close
    else -> R.string.proximity_nearby
}

@Composable
fun ago(millis: Long): String {
    val seconds = (millis / 1000).coerceAtLeast(0)
    return when {
        seconds < 10 -> stringResource(R.string.just_now)
        seconds < 60 -> stringResource(R.string.ago_seconds, seconds.toInt())
        seconds < 3600 -> stringResource(R.string.ago_minutes, (seconds / 60.0).roundToInt())
        else -> stringResource(R.string.ago_hours, (seconds / 3600.0).roundToInt())
    }
}

private const val STALE_MS = 30_000L
private const val FRESH_MS = 15_000L
