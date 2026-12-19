package com.jayveerraj.walkietalkie.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.jayveerraj.walkietalkie.R
import com.jayveerraj.walkietalkie.WalkieTalkie
import com.jayveerraj.walkietalkie.call.CallState
import com.jayveerraj.walkietalkie.call.VideoFeed
import org.webrtc.RendererCommon
import org.webrtc.SurfaceViewRenderer

private class Tile(val key: Long, val name: String, val feed: VideoFeed?, val video: Boolean, val mirror: Boolean, val note: String?)

/** The full screen while in a call: everyone's picture (or initial) in a grid, and the call buttons. */
@Composable
fun CallScreen(state: CallState, title: String) {
    val view = LocalView.current
    DisposableEffect(Unit) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
    val connecting = stringResource(R.string.connecting)
    val tiles = buildList {
        add(Tile(0, stringResource(R.string.you), state.local, state.cameraOn && state.local != null, state.mirror, null))
        state.members.forEach {
            add(Tile(it.id, it.name, it.feed, it.cameraOn && it.feed != null, false, if (it.connected) null else connecting))
        }
    }
    Surface(color = CallBackground, contentColor = Color.White, modifier = Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().systemBarsPadding()) {
            Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(16.dp))
            if (state.members.isEmpty()) {
                Text(
                    stringResource(R.string.call_waiting),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White.copy(alpha = 0.7f),
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }
            Grid(tiles, Modifier.weight(1f).padding(8.dp))
            Controls(state)
        }
    }
}

@Composable
private fun Grid(tiles: List<Tile>, modifier: Modifier = Modifier) {
    val columns = if (tiles.size <= 2) 1 else 2
    Column(modifier) {
        tiles.chunked(columns).forEach { row ->
            Row(Modifier.weight(1f).fillMaxWidth()) {
                row.forEach { tile ->
                    key(tile.key) { TileView(tile, Modifier.weight(1f).fillMaxHeight().padding(4.dp)) }
                }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun TileView(tile: Tile, modifier: Modifier = Modifier) {
    Box(modifier.clip(RoundedCornerShape(16.dp)).background(TileBackground), contentAlignment = Alignment.Center) {
        val feed = tile.feed
        if (tile.video && feed != null) {
            key(feed) { VideoView(feed, tile.mirror, Modifier.fillMaxSize()) }
        } else {
            Box(Modifier.size(72.dp).background(MaterialTheme.colorScheme.primary, CircleShape), contentAlignment = Alignment.Center) {
                Text(
                    tile.name.trim().take(1).uppercase(),
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onPrimary,
                )
            }
        }
        Column(Modifier.align(Alignment.BottomStart).padding(8.dp)) {
            tile.note?.let { Label(it) }
            Label(tile.name)
        }
    }
}

@Composable
private fun Label(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .padding(top = 4.dp)
            .background(Color.Black.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
            .padding(horizontal = 8.dp, vertical = 2.dp),
    )
}

/** WebRTC draws into a SurfaceView; the feed is attached while the view exists, and detached before it is released. */
@Composable
private fun VideoView(feed: VideoFeed, mirror: Boolean, modifier: Modifier = Modifier) {
    val egl = WalkieTalkie.eglBase ?: return
    AndroidView(
        factory = { context ->
            SurfaceViewRenderer(context).apply {
                init(egl.eglBaseContext, null)
                setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FILL)
                setEnableHardwareScaler(true)
                feed.attach(this)
            }
        },
        update = { it.setMirror(mirror) },
        onRelease = {
            feed.detach(it)
            it.release()
        },
        modifier = modifier,
    )
}

@Composable
private fun Controls(state: CallState) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 16.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Control(
            painterResource(if (state.micOn) R.drawable.ic_mic else R.drawable.ic_mic_off),
            stringResource(if (state.micOn) R.string.mute else R.string.unmute),
            on = state.micOn,
            onClick = { WalkieTalkie.toggleMic() },
        )
        if (state.local != null) {
            Control(
                painterResource(if (state.cameraOn) R.drawable.ic_videocam else R.drawable.ic_videocam_off),
                stringResource(if (state.cameraOn) R.string.camera_off else R.string.camera_on),
                on = state.cameraOn,
                onClick = { WalkieTalkie.toggleCamera() },
            )
            Control(
                rememberVectorPainter(Icons.Default.Refresh),
                stringResource(R.string.switch_camera),
                on = true,
                enabled = state.cameraOn,
                onClick = { WalkieTalkie.switchCamera() },
            )
        }
        Control(
            painterResource(R.drawable.ic_volume_up),
            stringResource(if (state.speakerOn) R.string.speaker_off else R.string.speaker_on),
            on = state.speakerOn,
            onClick = { WalkieTalkie.toggleSpeaker() },
        )
        FilledIconButton(
            onClick = { WalkieTalkie.leaveCall() },
            modifier = Modifier.size(64.dp),
            colors = IconButtonDefaults.filledIconButtonColors(containerColor = HangUp, contentColor = Color.White),
        ) {
            Icon(painterResource(R.drawable.ic_call_end), contentDescription = stringResource(R.string.leave_call), modifier = Modifier.size(32.dp))
        }
    }
}

@Composable
private fun Control(icon: Painter, description: String, on: Boolean, onClick: () -> Unit, enabled: Boolean = true) {
    FilledIconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(52.dp),
        colors = IconButtonDefaults.filledIconButtonColors(
            containerColor = if (on) Color.White.copy(alpha = 0.18f) else Color.White,
            contentColor = if (on) Color.White else Color.Black,
            disabledContainerColor = Color.White.copy(alpha = 0.08f),
            disabledContentColor = Color.White.copy(alpha = 0.4f),
        ),
    ) {
        Icon(icon, contentDescription = description)
    }
}

private val CallBackground = Color(0xFF101014)
private val TileBackground = Color(0xFF26262C)
private val HangUp = Color(0xFFD93025)
