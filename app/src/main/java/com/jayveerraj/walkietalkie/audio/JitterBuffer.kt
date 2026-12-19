package com.jayveerraj.walkietalkie.audio

import java.util.TreeMap

/**
 * Puts the frames of one transmission back in order and smooths out uneven Wi-Fi delays. Playback
 * waits until [primed]; when it falls more than [maxDepth] frames behind, the oldest are dropped.
 * Frame numbers start at 0 for each transmission (at most a few thousand). Not thread-safe.
 */
class JitterBuffer(private val prefill: Int = 2, private val maxDepth: Int = 8) {
    private val frames = TreeMap<Int, ShortArray>()
    private var next = -1 // The frame number to play next; -1 before the first.

    val primed: Boolean get() = next >= 0 || frames.size >= prefill

    val isEmpty: Boolean get() = frames.isEmpty()

    fun reset() {
        frames.clear()
        next = -1
    }

    fun offer(index: Int, frame: ShortArray) {
        if (next >= 0 && index < next) return // Too late: already played or skipped.
        frames[index] = frame
        if (frames.size > maxDepth) {
            while (frames.size > maxDepth) frames.pollFirstEntry()
            if (next >= 0) next = maxOf(next, frames.firstKey())
        }
    }

    /**
     * The next frame, or null for a gap (play silence). A frame that is missing while later ones
     * are here was lost, so it is skipped; when nothing is here, playback waits for it.
     */
    fun poll(): ShortArray? {
        if (frames.isEmpty()) return null
        if (next < 0) next = frames.firstKey()
        return frames.remove(next++)
    }
}
