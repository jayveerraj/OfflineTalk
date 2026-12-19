package com.jayveerraj.walkietalkie.ui

import android.app.Activity
import android.graphics.Bitmap
import android.media.AudioManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.createBitmap
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.jayveerraj.walkietalkie.ChannelState
import com.jayveerraj.walkietalkie.JoinCode
import com.jayveerraj.walkietalkie.NetMode
import com.jayveerraj.walkietalkie.NetStatus
import com.jayveerraj.walkietalkie.R
import com.jayveerraj.walkietalkie.Speaker
import com.jayveerraj.walkietalkie.WalkieTalkie
import com.jayveerraj.walkietalkie.Group
import com.jayveerraj.walkietalkie.WifiCredentials
import com.jayveerraj.walkietalkie.call.CallManager
import com.jayveerraj.walkietalkie.net.ChannelKey
import com.jayveerraj.walkietalkie.net.Peer
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import kotlinx.coroutines.flow.MutableStateFlow

const val TAB_RADIO = 0
const val TAB_PEOPLE = 1
const val TAB_CHAT = 2

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WalkieTalkieApp(
    onTalk: () -> Unit,
    onRelease: () -> Unit,
    onScanQr: () -> Unit,
    onStartHotspot: () -> Unit,
    onJoinCall: () -> Unit,
    onTurnOn: () -> Unit,
    onTurnOff: () -> Unit,
    requestedTab: MutableStateFlow<Int?>,
    onAllowFinding: () -> Unit,
    onEnableBluetooth: () -> Unit,
    onEnableLocation: () -> Unit,
    onRecordVoice: () -> Boolean,
) {
    val call by WalkieTalkie.call.collectAsStateWithLifecycle()
    val activity = LocalContext.current as? Activity
    // During a call the volume keys change the call's volume.
    LaunchedEffect(call.active) {
        activity?.volumeControlStream = if (call.active) AudioManager.STREAM_VOICE_CALL else AudioManager.STREAM_MUSIC
    }
    if (call.active) {
        val channelNow by WalkieTalkie.channel.collectAsStateWithLifecycle()
        CallScreen(
            call,
            title = if (channelNow.isPrivate) stringResource(R.string.private_channel) else stringResource(R.string.channel_number, channelNow.number),
        )
        return
    }
    val running by WalkieTalkie.running.collectAsStateWithLifecycle()
    val settings by WalkieTalkie.settings.collectAsStateWithLifecycle()
    val channel by WalkieTalkie.channel.collectAsStateWithLifecycle()
    val peers by WalkieTalkie.peers.collectAsStateWithLifecycle()
    val speaker by WalkieTalkie.speaker.collectAsStateWithLifecycle()
    val transmitting by WalkieTalkie.transmitting.collectAsStateWithLifecycle()
    val level by WalkieTalkie.level.collectAsStateWithLifecycle()
    val net by WalkieTalkie.net.collectAsStateWithLifecycle()
    val hotspot by WalkieTalkie.hotspot.collectAsStateWithLifecycle()
    val joining by WalkieTalkie.joining.collectAsStateWithLifecycle()

    val snackbar = remember { SnackbarHostState() }
    var menuOpen by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var inviting by remember { mutableStateOf(false) }
    var choosingPrivate by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { WalkieTalkie.messages.collect { snackbar.showSnackbar(it) } }

    var tab by rememberSaveable { mutableIntStateOf(TAB_RADIO) }
    val requested by requestedTab.collectAsStateWithLifecycle()
    LaunchedEffect(requested) {
        requested?.let {
            tab = it
            requestedTab.value = null
        }
    }
    val sharing by Group.sharing.collectAsStateWithLifecycle()
    val relayOn by Group.relayOn.collectAsStateWithLifecycle()
    val unread by Group.chat.unread.collectAsStateWithLifecycle()
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val onScreen = lifecycle.isAtLeast(Lifecycle.State.STARTED)
    // The compass, fast Bluetooth scans and precise distance only run while the people screen is shown.
    DisposableEffect(tab, onScreen) {
        Group.setPeopleVisible(onScreen && tab == TAB_PEOPLE)
        Group.setChatVisible(onScreen && tab == TAB_CHAT)
        onDispose {
            Group.setPeopleVisible(false)
            Group.setChatVisible(false)
        }
    }

    val here = peers.filter { channel.ready && it.room == channel.room }
    val elsewhere = peers.size - here.size

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.app_name)) },
                actions = {
                    Box {
                        IconButton(onClick = { menuOpen = true }) {
                            Icon(Icons.Default.MoreVert, contentDescription = stringResource(R.string.more))
                        }
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.change_name)) },
                                onClick = { menuOpen = false; renaming = true },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.beeps)) },
                                trailingIcon = { Checkbox(checked = settings.beeps, onCheckedChange = null) },
                                onClick = { WalkieTalkie.setBeeps(!settings.beeps) },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.volume_keys)) },
                                trailingIcon = { Checkbox(checked = settings.volumeKeys, onCheckedChange = null) },
                                onClick = { WalkieTalkie.setVolumeKeys(!settings.volumeKeys) },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.share_location)) },
                                trailingIcon = { Checkbox(checked = sharing, onCheckedChange = null) },
                                onClick = { Group.setSharing(!sharing) },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.bluetooth_relay)) },
                                trailingIcon = { Checkbox(checked = relayOn, onCheckedChange = null) },
                                onClick = { Group.setRelay(!relayOn) },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.turn_off)) },
                                onClick = { menuOpen = false; onTurnOff() },
                            )
                        }
                    }
                },
            )
        },
        bottomBar = {
            Column {
                if (tab == TAB_RADIO) {
                    TalkPanel(
                        running = running,
                        ready = channel.ready,
                        transmitting = transmitting,
                        speaker = speaker,
                        level = level,
                        onTalk = onTalk,
                        onRelease = onRelease,
                    )
                }
                NavigationBar {
                    NavigationBarItem(
                        selected = tab == TAB_RADIO,
                        onClick = { tab = TAB_RADIO },
                        icon = { Icon(painterResource(R.drawable.ic_stat_radio), contentDescription = null) },
                        label = { Text(stringResource(R.string.tab_radio)) },
                    )
                    NavigationBarItem(
                        selected = tab == TAB_PEOPLE,
                        onClick = { tab = TAB_PEOPLE },
                        icon = { Icon(Icons.Default.LocationOn, contentDescription = null) },
                        label = { Text(stringResource(R.string.tab_people)) },
                    )
                    NavigationBarItem(
                        selected = tab == TAB_CHAT,
                        onClick = { tab = TAB_CHAT },
                        icon = {
                            BadgedBox(badge = { if (unread > 0) Badge { Text(if (unread > 99) "99+" else unread.toString()) } }) {
                                Icon(painterResource(R.drawable.ic_chat), contentDescription = null)
                            }
                        },
                        label = { Text(stringResource(R.string.tab_chat)) },
                    )
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
        contentWindowInsets = WindowInsets.systemBars.union(WindowInsets.displayCutout),
    ) { padding ->
        if (!running) {
            RadioOff(onTurnOn, Modifier.padding(padding))
            return@Scaffold
        }
        when (tab) {
            TAB_PEOPLE -> {
                PeopleScreen(padding, onAllowFinding, onEnableBluetooth, onEnableLocation)
                return@Scaffold
            }
            TAB_CHAT -> {
                ChatScreen(padding, onRecordVoice)
                return@Scaffold
            }
        }
        val direction = LocalLayoutDirection.current
        LazyColumn(
            state = rememberLazyListState(),
            contentPadding = PaddingValues(
                start = padding.calculateStartPadding(direction) + 16.dp,
                end = padding.calculateEndPadding(direction) + 16.dp,
                top = padding.calculateTopPadding() + 8.dp,
                bottom = padding.calculateBottomPadding() + 16.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "status") {
                StatusCard(
                    name = settings.name,
                    net = net,
                    hosting = hotspot != null,
                    joining = joining,
                    onRename = { renaming = true },
                    onHotspot = { if (hotspot == null) onStartHotspot() else WalkieTalkie.stopHotspot() },
                    onScan = onScanQr,
                    onInvite = { inviting = true },
                )
            }
            item(key = "channel") {
                ChannelCard(
                    channel = channel,
                    counts = peers.filter { !it.isPrivateRoom() }.groupingBy { it.room }.eachCount(),
                    onSelect = WalkieTalkie::setChannel,
                    onPrivate = { choosingPrivate = true },
                    onLeave = WalkieTalkie::leavePrivate,
                )
            }
            item(key = "call") {
                val inCall = here.filter { it.inCall }
                CallCard(
                    names = inCall.map { it.name?.takeIf(String::isNotBlank) ?: stringResource(R.string.someone) },
                    enabled = channel.ready && inCall.size < CallManager.MAX_PEERS,
                    onJoin = onJoinCall,
                )
            }
            item(key = "people-title") {
                Text(
                    stringResource(R.string.on_this_channel),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(start = 4.dp, top = 8.dp),
                )
            }
            if (here.isEmpty()) {
                item(key = "people-empty") {
                    Text(
                        if (channel.isPrivate) stringResource(R.string.nobody_here_private) else stringResource(R.string.nobody_here, channel.number),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp).animateItem(),
                    )
                }
            }
            items(here, key = { it.id }) { peer ->
                PersonRow(peer, talking = speaker?.id == peer.id, modifier = Modifier.animateItem())
            }
            if (elsewhere > 0) {
                item(key = "elsewhere") {
                    Text(
                        pluralStringResource(R.plurals.elsewhere, elsewhere, elsewhere),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp).animateItem(),
                    )
                }
            }
        }
    }

    if (renaming) {
        RenameDialog(settings.name, onDone = { name -> renaming = false; name?.let(WalkieTalkie::rename) })
    }
    if (inviting) {
        InviteDialog(channel, net, hotspot, onDismiss = { inviting = false })
    }
    if (choosingPrivate) {
        PrivateDialog(onDismiss = { choosingPrivate = false })
    }
}

private fun Peer.isPrivateRoom() = room !in 1..JoinCode.CHANNELS

@Composable
private fun CallCard(names: List<String>, enabled: Boolean, onJoin: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconBadge(painterResource(R.drawable.ic_videocam), MaterialTheme.colorScheme.secondary, MaterialTheme.colorScheme.onSecondary)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.call_title), style = MaterialTheme.typography.titleMedium)
                    Text(
                        if (names.isEmpty()) stringResource(R.string.call_idle) else stringResource(R.string.call_in_progress, names.joinToString(", ")),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            FilledTonalButton(onClick = onJoin, enabled = enabled, modifier = Modifier.align(Alignment.End)) {
                Icon(Icons.Default.Call, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(if (names.isEmpty()) R.string.start_call else R.string.join_call))
            }
        }
    }
}

@Composable
private fun RadioOff(onTurnOn: () -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(painterResource(R.drawable.ic_stat_radio), contentDescription = null, modifier = Modifier.size(64.dp))
        Spacer(Modifier.height(16.dp))
        Text(stringResource(R.string.radio_off_title), style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(8.dp))
        Text(stringResource(R.string.radio_off_text), textAlign = TextAlign.Center)
        Spacer(Modifier.height(16.dp))
        Button(onClick = onTurnOn) { Text(stringResource(R.string.turn_on)) }
    }
}

@Composable
private fun IconBadge(icon: Painter, containerColor: Color, contentColor: Color, size: Dp = 40.dp) {
    Box(Modifier.size(size).background(containerColor, CircleShape), contentAlignment = Alignment.Center) {
        Icon(icon, contentDescription = null, tint = contentColor, modifier = Modifier.size(size / 2))
    }
}

@Composable
private fun StatusCard(
    name: String,
    net: NetStatus,
    hosting: Boolean,
    joining: String?,
    onRename: () -> Unit,
    onHotspot: () -> Unit,
    onScan: () -> Unit,
    onInvite: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.animateContentSize().padding(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconBadge(painterResource(R.drawable.ic_phone), MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.onPrimary)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.this_phone),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                IconButton(onClick = onRename) {
                    Icon(Icons.Default.Edit, contentDescription = stringResource(R.string.change_name))
                }
            }
            Spacer(Modifier.height(12.dp))
            StatusChip(net)
            val note = Modifier.padding(top = 8.dp)
            if (joining != null) {
                Row(note, verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.joining_wifi, joining), style = MaterialTheme.typography.bodyMedium)
                }
            } else if (net.mode == NetMode.OFFLINE) {
                Text(stringResource(R.string.offline_hint), modifier = note, style = MaterialTheme.typography.bodyMedium)
            }
            if (hosting) {
                Text(
                    stringResource(R.string.hotspot_hint),
                    modifier = note,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (net.vpn) {
                Text(
                    stringResource(R.string.vpn_warning),
                    modifier = note,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val buttonPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                FilledTonalButton(onClick = onHotspot, modifier = Modifier.weight(1f), contentPadding = buttonPadding) {
                    Icon(painterResource(R.drawable.ic_hotspot), contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(if (hosting) R.string.stop_hotspot else R.string.hotspot), maxLines = 1)
                }
                FilledTonalButton(onClick = onScan, modifier = Modifier.weight(1f), contentPadding = buttonPadding) {
                    Icon(painterResource(R.drawable.ic_qr_scan), contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.scan), maxLines = 1)
                }
                FilledTonalButton(onClick = onInvite, modifier = Modifier.weight(1f), contentPadding = buttonPadding) {
                    Icon(painterResource(R.drawable.ic_qr), contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.invite), maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun StatusChip(net: NetStatus) {
    val (label, color) = when (net.mode) {
        NetMode.OFFLINE -> stringResource(R.string.status_offline) to MaterialTheme.colorScheme.error
        NetMode.HOTSPOT -> stringResource(R.string.status_hotspot, net.ip ?: "…") to Online
        NetMode.WIFI -> stringResource(R.string.status_wifi, net.ip ?: "…") to if (net.vpn) Warning else Online
    }
    val dot by animateColorAsState(color, animationSpec = tween(400), label = "status-dot")
    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surface) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Canvas(Modifier.size(8.dp)) { drawCircle(dot) }
            Spacer(Modifier.width(8.dp))
            Text(label, style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
private fun ChannelCard(
    channel: ChannelState,
    counts: Map<Int, Int>,
    onSelect: (Int) -> Unit,
    onPrivate: () -> Unit,
    onLeave: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.animateContentSize().padding(vertical = 12.dp)) {
            if (channel.isPrivate) {
                Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconBadge(rememberVectorPainter(Icons.Default.Lock), MaterialTheme.colorScheme.tertiary, MaterialTheme.colorScheme.onTertiary, size = 48.dp)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.private_channel), style = MaterialTheme.typography.titleLarge)
                        Text(
                            if (channel.ready) stringResource(R.string.private_code, ChannelKey.format(channel.privateCode.orEmpty()))
                            else stringResource(R.string.private_setting_up),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton(onClick = onLeave) { Text(stringResource(R.string.leave)) }
                }
                return@Column
            }
            Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { onSelect(if (channel.number <= 1) JoinCode.CHANNELS else channel.number - 1) }) {
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = stringResource(R.string.previous_channel))
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        stringResource(R.string.channel),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(channel.number.toString(), style = MaterialTheme.typography.displaySmall)
                }
                IconButton(onClick = { onSelect(if (channel.number >= JoinCode.CHANNELS) 1 else channel.number + 1) }) {
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = stringResource(R.string.next_channel))
                }
                Spacer(Modifier.weight(1f))
                OutlinedButton(onClick = onPrivate, modifier = Modifier.padding(end = 8.dp)) {
                    Icon(Icons.Default.Lock, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.make_private))
                }
            }
            val listState = rememberLazyListState(initialFirstVisibleItemIndex = (channel.number - 3).coerceAtLeast(0))
            LazyRow(
                state = listState,
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items((1..JoinCode.CHANNELS).toList(), key = { it }) { number ->
                    val count = counts[number] ?: 0
                    FilterChip(
                        selected = number == channel.number,
                        onClick = { onSelect(number) },
                        label = { Text(if (count > 0) "$number · $count" else "$number") },
                        leadingIcon = if (count > 0) {
                            { Icon(Icons.Default.Person, contentDescription = null, modifier = Modifier.size(16.dp)) }
                        } else {
                            null
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun PersonRow(peer: Peer, talking: Boolean, modifier: Modifier = Modifier) {
    val container by animateColorAsState(
        if (talking) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
        label = "person-container",
    )
    Card(modifier = modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = container)) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            IconBadge(
                rememberVectorPainter(Icons.Default.Person),
                MaterialTheme.colorScheme.secondaryContainer,
                MaterialTheme.colorScheme.onSecondaryContainer,
            )
            Spacer(Modifier.width(12.dp))
            Text(
                peer.name?.takeIf { it.isNotBlank() } ?: stringResource(R.string.someone),
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            AnimatedVisibility(visible = talking, enter = fadeIn(), exit = fadeOut()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(painterResource(R.drawable.ic_mic), contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.talking_now), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}

@Composable
private fun TalkPanel(
    running: Boolean,
    ready: Boolean,
    transmitting: Boolean,
    speaker: Speaker?,
    level: Float,
    onTalk: () -> Unit,
    onRelease: () -> Unit,
) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, tonalElevation = 2.dp) {
        Column(
            Modifier.fillMaxWidth().navigationBarsPadding().padding(top = 12.dp, bottom = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val label = when {
                !running -> stringResource(R.string.radio_is_off)
                transmitting -> stringResource(R.string.talking)
                speaker != null -> stringResource(R.string.is_talking, speaker.name)
                !ready -> stringResource(R.string.private_setting_up)
                else -> stringResource(R.string.hold_to_talk)
            }
            Text(label, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(12.dp))
            TalkButton(
                enabled = running,
                transmitting = transmitting,
                busy = speaker != null,
                level = level,
                onPress = onTalk,
                onRelease = onRelease,
            )
        }
    }
}

@Composable
private fun TalkButton(
    enabled: Boolean,
    transmitting: Boolean,
    busy: Boolean,
    level: Float,
    onPress: () -> Unit,
    onRelease: () -> Unit,
) {
    val press by rememberUpdatedState(onPress)
    val release by rememberUpdatedState(onRelease)
    val haptics = LocalHapticFeedback.current
    val shownLevel by animateFloatAsState(level, animationSpec = tween(80), label = "level")
    val color by animateColorAsState(
        when {
            !enabled -> MaterialTheme.colorScheme.outline
            transmitting -> MaterialTheme.colorScheme.error
            busy -> MaterialTheme.colorScheme.tertiary
            else -> MaterialTheme.colorScheme.primary
        },
        label = "talk-color",
    )
    val contentColor = when {
        !enabled -> MaterialTheme.colorScheme.surface
        transmitting -> MaterialTheme.colorScheme.onError
        busy -> MaterialTheme.colorScheme.onTertiary
        else -> MaterialTheme.colorScheme.onPrimary
    }
    val scale by animateFloatAsState(if (transmitting) 1.06f else 1f, label = "talk-scale")
    val description = stringResource(R.string.hold_to_talk)

    // Never keep sending when the button leaves the screen.
    DisposableEffect(Unit) { onDispose { release() } }

    Box(Modifier.size(196.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val ring = 0.74f + 0.26f * shownLevel
            drawCircle(color.copy(alpha = 0.18f), radius = size.minDimension / 2 * ring)
        }
        Box(
            Modifier
                .size(144.dp)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                }
                .clip(CircleShape)
                .background(color)
                .semantics {
                    role = Role.Button
                    contentDescription = description
                }
                .pointerInput(enabled) {
                    if (!enabled) return@pointerInput
                    detectTapGestures(
                        onPress = {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            press()
                            try {
                                tryAwaitRelease()
                            } finally {
                                release()
                            }
                        },
                    )
                },
            contentAlignment = Alignment.Center,
        ) {
            Icon(painterResource(R.drawable.ic_mic), contentDescription = null, tint = contentColor, modifier = Modifier.size(56.dp))
        }
    }
}

@Composable
private fun QrImage(bitmap: Bitmap) {
    Image(
        bitmap.asImageBitmap(),
        contentDescription = null,
        modifier = Modifier.size(220.dp).clip(MaterialTheme.shapes.medium),
    )
}

@Composable
private fun InviteDialog(channel: ChannelState, net: NetStatus, hotspot: WifiCredentials?, onDismiss: () -> Unit) {
    val code = remember(channel, net, hotspot) { WalkieTalkie.inviteCode() }
    val bitmap = remember(code) { qrBitmap(code.encode()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(painterResource(R.drawable.ic_qr), contentDescription = null) },
        title = { Text(stringResource(R.string.invite_title)) },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(stringResource(if (hotspot != null) R.string.invite_explain_hotspot else R.string.invite_explain))
                Spacer(Modifier.height(12.dp))
                QrImage(bitmap)
                Spacer(Modifier.height(12.dp))
                when {
                    hotspot?.password != null -> Text(
                        stringResource(R.string.invite_manual, hotspot.ssid, hotspot.password),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    hotspot != null -> Text(stringResource(R.string.invite_manual_open, hotspot.ssid), style = MaterialTheme.typography.bodySmall)
                    net.mode == NetMode.OFFLINE -> Text(
                        stringResource(R.string.invite_no_network),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
    )
}

@Composable
private fun PrivateDialog(onDismiss: () -> Unit) {
    var code by remember { mutableStateOf(ChannelKey.format(ChannelKey.generate())) }
    var error by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Default.Lock, contentDescription = null) },
        title = { Text(stringResource(R.string.private_channel)) },
        text = {
            Column {
                Text(stringResource(R.string.private_explain))
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = code,
                    onValueChange = {
                        code = it.take(ChannelKey.MAX_LENGTH + 10)
                        error = false
                    },
                    label = { Text(stringResource(R.string.private_hint)) },
                    isError = error,
                    supportingText = if (error) {
                        { Text(stringResource(R.string.private_too_short)) }
                    } else {
                        null
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
                    trailingIcon = {
                        IconButton(onClick = { code = ChannelKey.format(ChannelKey.generate()); error = false }) {
                            Icon(Icons.Default.Refresh, contentDescription = stringResource(R.string.private_new))
                        }
                    },
                    shape = MaterialTheme.shapes.small,
                )
            }
        },
        confirmButton = {
            Button(onClick = { if (WalkieTalkie.joinPrivate(code)) onDismiss() else error = true }) {
                Text(stringResource(R.string.private_use))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun RenameDialog(current: String, onDone: (String?) -> Unit) {
    var name by remember { mutableStateOf(current) }
    AlertDialog(
        onDismissRequest = { onDone(null) },
        icon = { Icon(Icons.Default.Edit, contentDescription = null) },
        title = { Text(stringResource(R.string.change_name)) },
        text = {
            Column {
                Text(stringResource(R.string.change_name_explain))
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(WalkieTalkie.MAX_NAME) },
                    singleLine = true,
                    shape = MaterialTheme.shapes.small,
                )
            }
        },
        confirmButton = { Button(onClick = { onDone(name) }) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton(onClick = { onDone(null) }) { Text(stringResource(R.string.cancel)) } },
    )
}

private fun qrBitmap(text: String): Bitmap {
    val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.MARGIN to 2))
    val scale = 8
    val bitmap = createBitmap(matrix.width * scale, matrix.height * scale, Bitmap.Config.RGB_565)
    val pixels = IntArray(bitmap.width * bitmap.height)
    for (y in 0 until bitmap.height) {
        for (x in 0 until bitmap.width) {
            pixels[y * bitmap.width + x] = if (matrix[x / scale, y / scale]) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
        }
    }
    bitmap.setPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
    return bitmap
}

private val Online = Color(0xFF34A853)
private val Warning = Color(0xFFF9A825)
