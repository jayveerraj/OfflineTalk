package com.jayveerraj.walkietalkie.chat

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/** The chat history of every channel, kept on this phone for a week. */
class ChatStore(context: Context) : SQLiteOpenHelper(context, "chat.db", null, 1) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE messages (id INTEGER PRIMARY KEY, room INTEGER NOT NULL, sender INTEGER NOT NULL, name TEXT NOT NULL, " +
                "time INTEGER NOT NULL, kind INTEGER NOT NULL, text TEXT NOT NULL, audio BLOB, duration INTEGER NOT NULL, received INTEGER NOT NULL)",
        )
        db.execSQL("CREATE INDEX messages_room_time ON messages (room, time)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    /** False if the message was already here. */
    @Synchronized
    fun insert(room: Int, entry: ChatEntry, received: Long = System.currentTimeMillis()): Boolean {
        val values = ContentValues().apply {
            put("id", entry.id)
            put("room", room)
            put("sender", entry.sender)
            put("name", entry.name)
            put("time", entry.time)
            put("kind", entry.kind)
            put("text", entry.text)
            put("audio", entry.audio)
            put("duration", entry.durationMs)
            put("received", received)
        }
        return writableDatabase.insertWithOnConflict("messages", null, values, SQLiteDatabase.CONFLICT_IGNORE) != -1L
    }

    /** The newest messages, oldest first, without their sound. */
    @Synchronized
    fun recent(room: Int, limit: Int = 500): List<ChatEntry> {
        val result = ArrayList<ChatEntry>()
        readableDatabase.rawQuery(
            "SELECT id, sender, name, time, kind, text, duration FROM messages WHERE room = ? ORDER BY time DESC, id DESC LIMIT ?",
            arrayOf(room.toString(), limit.toString()),
        ).use { cursor ->
            while (cursor.moveToNext()) {
                result += ChatEntry(cursor.getLong(0), cursor.getLong(1), cursor.getString(2), cursor.getLong(3), cursor.getInt(4), cursor.getString(5), null, cursor.getInt(6))
            }
        }
        return result.asReversed()
    }

    @Synchronized
    fun audio(id: Long): ByteArray? = readableDatabase.rawQuery("SELECT audio FROM messages WHERE id = ?", arrayOf(id.toString())).use {
        if (it.moveToFirst() && !it.isNull(0)) it.getBlob(0) else null
    }

    /** The IDs of the messages written since [since], which are kept in step with the other phones. */
    @Synchronized
    fun ids(room: Int, since: Long): List<Long> {
        val result = ArrayList<Long>()
        readableDatabase.rawQuery("SELECT id FROM messages WHERE room = ? AND time >= ?", arrayOf(room.toString(), since.toString())).use {
            while (it.moveToNext()) result += it.getLong(0)
        }
        return result
    }

    /** Whole messages, with their sound, to send to another phone. */
    @Synchronized
    fun entries(ids: Collection<Long>): List<ChatEntry> {
        val result = ArrayList<ChatEntry>()
        for (chunk in ids.chunked(200)) {
            readableDatabase.rawQuery(
                "SELECT id, sender, name, time, kind, text, audio, duration FROM messages WHERE id IN (${chunk.joinToString(",")})",
                null,
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    val audio = if (cursor.isNull(6)) null else cursor.getBlob(6)
                    result += ChatEntry(cursor.getLong(0), cursor.getLong(1), cursor.getString(2), cursor.getLong(3), cursor.getInt(4), cursor.getString(5), audio, cursor.getInt(7))
                }
            }
        }
        return result
    }

    @Synchronized
    fun prune(before: Long) {
        writableDatabase.delete("messages", "received < ?", arrayOf(before.toString()))
    }
}
