package com.jayveerraj.walkietalkie.chat

import com.jayveerraj.walkietalkie.net.ChatDigest
import com.jayveerraj.walkietalkie.net.Message
import com.jayveerraj.walkietalkie.net.Peer
import com.jayveerraj.walkietalkie.net.Radio
import kotlinx.coroutines.flow.MutableStateFlow
import java.security.SecureRandom
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit

/**
 * The group chat of the current channel. Messages go straight to everyone in range. Phones also
 * compare short summaries of their messages, and send each other what is missing, so someone who
 * was out of range gets everything when they come back, even from phones that weren't there either.
 */
class ChatHub(
    private val store: ChatStore,
    private val me: () -> Pair<Long, String>,
    private val onIncoming: (ChatEntry) -> Unit,
) {
    val messages = MutableStateFlow<List<ChatEntry>>(emptyList())
    val unread = MutableStateFlow(0)

    @Volatile var radio: Radio? = null
    @Volatile var digest: ChatDigest? = null
        private set
    @Volatile private var room = 0
    @Volatile private var viewing = false
    private val random = SecureRandom()
    private val lastHave = HashMap<Long, Long>()
    private val executor = Executors.newSingleThreadScheduledExecutor { Thread(it, "chat").apply { isDaemon = true } }

    init {
        executor.scheduleWithFixedDelay({ guard(::refresh) }, 1, 1, TimeUnit.MINUTES)
        executor.scheduleWithFixedDelay({ guard { store.prune(System.currentTimeMillis() - KEEP_MS) } }, 0, 6, TimeUnit.HOURS)
    }

    fun setRoom(value: Int) = post {
        room = value
        lastHave.clear()
        unread.value = 0
        refresh()
    }

    /** The chat is on screen: new messages count as read. */
    fun setViewing(value: Boolean) {
        viewing = value
        if (value) unread.value = 0
    }

    fun sendText(text: String) {
        val clean = text.trim().take(ChatEntry.MAX_TEXT)
        if (clean.isEmpty()) return
        post { send(ChatEntry.TEXT, clean, null, 0) }
    }

    fun sendVoice(audio: ByteArray, durationMs: Int) = post { send(ChatEntry.VOICE, "", audio, durationMs) }

    fun audio(id: Long): ByteArray? = store.audio(id)

    fun onChat(entries: List<ChatEntry>) = post {
        val current = room
        if (current == 0) return@post
        val myPerson = me().first
        var added = 0
        for (entry in entries) {
            if (store.insert(current, entry)) {
                added++
                if (entry.sender != myPerson) {
                    if (!viewing) unread.value++
                    onIncoming(entry.withoutAudio())
                }
            }
        }
        if (added > 0) refresh()
    }

    /** Another phone listed its messages: send it those it doesn't have. */
    fun onHave(sender: Long, ids: LongArray) = post {
        val current = room
        if (current == 0) return@post
        val theirs = ids.toHashSet()
        val missing = store.ids(current, since()).filter { it !in theirs }
        if (missing.isEmpty()) return@post
        var batch = ArrayList<ChatEntry>()
        var size = 0
        for (entry in store.entries(missing)) {
            val entrySize = 100 + (entry.audio?.size ?: 0) + entry.text.length * 3
            if (batch.isNotEmpty() && size + entrySize > MAX_BATCH) {
                radio?.sendTcp(sender, Message.Chat(batch))
                batch = ArrayList()
                size = 0
            }
            batch += entry
            size += entrySize
        }
        if (batch.isNotEmpty()) radio?.sendTcp(sender, Message.Chat(batch))
    }

    /** Phones whose summary differs from this phone's get the list of messages here, now and then. */
    fun onPeers(peers: List<Peer>) = post {
        val current = room
        val mine = digest ?: return@post
        val now = System.currentTimeMillis()
        val outOfStep = peers.filter { it.room == current && it.digest != null && it.digest != mine }
        if (outOfStep.isEmpty()) return@post
        val ids = store.ids(current, since()).toLongArray()
        for (peer in outOfStep) {
            if (now - (lastHave[peer.id] ?: 0L) < HAVE_INTERVAL_MS) continue
            lastHave[peer.id] = now
            radio?.sendTcp(peer.id, Message.Have(ids))
        }
    }

    fun stop() {
        executor.shutdownNow()
    }

    private fun send(kind: Int, text: String, audio: ByteArray?, durationMs: Int) {
        val current = room
        if (current == 0) return
        val (person, name) = me()
        val entry = ChatEntry(random.nextLong(), person, name, System.currentTimeMillis(), kind, text, audio, durationMs)
        store.insert(current, entry)
        refresh()
        radio?.sendTcpToChannel(Message.Chat(listOf(entry)))
    }

    private fun refresh() {
        val current = room
        if (current == 0) {
            messages.value = emptyList()
            digest = null
            return
        }
        messages.value = store.recent(current)
        val (count, hash) = ChatEntry.digest(store.ids(current, since()))
        digest = ChatDigest(count, hash)
    }

    private fun since() = System.currentTimeMillis() - SYNC_MS

    private fun post(task: () -> Unit) {
        try {
            executor.execute { guard(task) }
        } catch (e: RejectedExecutionException) {
        }
    }

    private fun guard(task: () -> Unit) {
        try {
            task()
        } catch (e: RuntimeException) {
            // A damaged message or full storage must never stop the chat.
        }
    }

    private companion object {
        const val SYNC_MS = 48 * 60 * 60 * 1000L
        const val KEEP_MS = 7 * 24 * 60 * 60 * 1000L
        const val HAVE_INTERVAL_MS = 10_000L
        const val MAX_BATCH = 1_500_000
    }
}
