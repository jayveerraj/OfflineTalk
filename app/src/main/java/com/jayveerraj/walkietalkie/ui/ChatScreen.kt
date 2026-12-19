package com.jayveerraj.walkietalkie.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jayveerraj.walkietalkie.Group
import com.jayveerraj.walkietalkie.R
import com.jayveerraj.walkietalkie.chat.ChatEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

/** The channel's group chat: text and voice messages, delivered later to people out of range. */
@Composable
fun ChatScreen(padding: PaddingValues, onRecordVoice: () -> Boolean) {
    val messages by Group.chat.messages.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()
    var playing by remember { mutableStateOf<Long?>(null) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) listState.animateScrollToItem(messages.size - 1)
    }

    Column(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()) {
        if (messages.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.chat_empty), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(messages, key = { it.id }) { entry ->
                    Bubble(entry, mine = entry.sender == Group.person, playing = playing == entry.id) {
                        if (playing == entry.id) {
                            Group.voice.stopPlaying()
                            playing = null
                        } else {
                            playing = entry.id
                            scope.launch {
                                val audio = withContext(Dispatchers.IO) { Group.chat.audio(entry.id) }
                                if (audio == null || !Group.voice.play(entry.id, audio) { playing = null }) playing = null
                            }
                        }
                    }
                }
            }
        }
        InputRow(onRecordVoice)
    }
}

@Composable
private fun Bubble(entry: ChatEntry, mine: Boolean, playing: Boolean, onPlay: () -> Unit) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = if (mine) Alignment.End else Alignment.Start) {
        Surface(
            shape = RoundedCornerShape(16.dp, 16.dp, if (mine) 4.dp else 16.dp, if (mine) 16.dp else 4.dp),
            color = if (mine) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.widthIn(max = 300.dp),
        ) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                if (!mine) Text(entry.name, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                if (entry.isVoice) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = onPlay) {
                            if (playing) Icon(painterResource(R.drawable.ic_pause), contentDescription = stringResource(R.string.chat_stop))
                            else Icon(Icons.Default.PlayArrow, contentDescription = stringResource(R.string.chat_play))
                        }
                        Text(stringResource(R.string.chat_voice_length, duration(entry.durationMs)), style = MaterialTheme.typography.bodyMedium)
                    }
                } else {
                    Text(entry.text, style = MaterialTheme.typography.bodyLarge)
                }
                Text(
                    DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(entry.time)),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.align(Alignment.End),
                )
            }
        }
    }
}

@Composable
private fun InputRow(onRecordVoice: () -> Boolean) {
    var text by rememberSaveable { mutableStateOf("") }
    var recording by remember { mutableStateOf(false) }
    var startedAt by remember { mutableLongStateOf(0L) }
    var elapsed by remember { mutableLongStateOf(0L) }
    val haptics = LocalHapticFeedback.current
    val record by rememberUpdatedState(onRecordVoice)

    LaunchedEffect(recording) {
        while (recording) {
            elapsed = System.currentTimeMillis() - startedAt
            delay(200)
        }
    }

    Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (recording) {
            Row(Modifier.weight(1f).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(12.dp).background(MaterialTheme.colorScheme.error, CircleShape))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.chat_recording, duration(elapsed.toInt())), style = MaterialTheme.typography.bodyLarge)
            }
        } else {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it.take(ChatEntry.MAX_TEXT) },
                placeholder = { Text(stringResource(R.string.chat_hint)) },
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(24.dp),
                maxLines = 4,
            )
        }
        Spacer(Modifier.width(8.dp))
        if (text.isNotBlank() && !recording) {
            FilledIconButton(onClick = {
                Group.chat.sendText(text)
                text = ""
            }, modifier = Modifier.size(52.dp)) {
                Icon(painterResource(R.drawable.ic_send), contentDescription = stringResource(R.string.chat_send))
            }
        } else {
            // Hold to record a voice message; release to send it.
            Surface(
                shape = CircleShape,
                color = if (recording) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(52.dp).pointerInput(Unit) {
                    detectTapGestures(onPress = {
                        if (!record()) return@detectTapGestures
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        startedAt = System.currentTimeMillis()
                        elapsed = 0
                        recording = true
                        try {
                            tryAwaitRelease()
                        } finally {
                            recording = false
                            Group.voice.stopRecording()?.let { (audio, length) -> Group.chat.sendVoice(audio, length) }
                        }
                    })
                },
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        painterResource(R.drawable.ic_mic),
                        contentDescription = stringResource(R.string.chat_hold_to_record),
                        tint = if (recording) MaterialTheme.colorScheme.onError else MaterialTheme.colorScheme.onPrimary,
                    )
                }
            }
        }
    }
}

private fun duration(millis: Int): String {
    val seconds = millis / 1000
    return "%d:%02d".format(seconds / 60, seconds % 60)
}
