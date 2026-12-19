package com.jayveerraj.walkietalkie.net

import android.net.Network
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

/**
 * Carries call set-up and chat messages, which are too large for one UDP packet: one short TCP connection
 * per message, on the same port number as the radio. Messages are packets in the usual format.
 */
class Signaling(private val port: Int, private val onMessage: (ByteArray) -> Unit) {
    @Volatile private var server: ServerSocket? = null
    @Volatile private var network: Network? = null
    @Volatile private var running = false
    private val sender = Executors.newSingleThreadExecutor { Thread(it, "signal-send").apply { isDaemon = true } }
    private val readers = Executors.newCachedThreadPool { Thread(it, "signal-read").apply { isDaemon = true } }

    /** False if the port can't be opened; then calls can't be set up. */
    fun start(network: Network?): Boolean {
        this.network = network
        running = true
        val socket = try {
            ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(port), BACKLOG)
            }
        } catch (e: IOException) {
            return false
        }
        server = socket
        Thread({ acceptLoop(socket) }, "signal-accept").apply {
            isDaemon = true
            start()
        }
        return true
    }

    fun rebind(network: Network?) {
        this.network = network
    }

    fun send(bytes: ByteArray, address: InetAddress) {
        try {
            sender.execute { deliver(bytes, address) }
        } catch (e: RejectedExecutionException) {
            // Stopped.
        }
    }

    fun stop() {
        running = false
        runCatching { server?.close() }
        server = null
        // Lets queued messages (like hanging up) go out, but doesn't wait for them.
        sender.shutdown()
        readers.shutdownNow()
    }

    private fun deliver(bytes: ByteArray, address: InetAddress) {
        try {
            val socket = network?.socketFactory?.createSocket() ?: Socket()
            socket.use {
                it.soTimeout = TIMEOUT_MS
                it.connect(InetSocketAddress(address, port), TIMEOUT_MS)
                val output = DataOutputStream(it.getOutputStream())
                output.writeInt(bytes.size)
                output.write(bytes)
                output.flush()
            }
        } catch (e: IOException) {
            // The other phone is gone or unreachable; the call retries.
        } catch (e: SecurityException) {
        }
    }

    private fun acceptLoop(socket: ServerSocket) {
        while (running) {
            val client = try {
                socket.accept()
            } catch (e: IOException) {
                if (!running || socket.isClosed) return
                continue
            }
            try {
                readers.execute { read(client) }
            } catch (e: RejectedExecutionException) {
                runCatching { client.close() }
            }
        }
    }

    private fun read(client: Socket) {
        try {
            client.use {
                it.soTimeout = TIMEOUT_MS
                val input = DataInputStream(it.getInputStream())
                val size = input.readInt()
                if (size !in Packets.HEADER_SIZE..MAX_MESSAGE) return
                val bytes = ByteArray(size)
                input.readFully(bytes)
                onMessage(bytes)
            }
        } catch (e: IOException) {
        } catch (e: RuntimeException) {
            // A malformed message must never stop the radio.
        }
    }

    private companion object {
        const val TIMEOUT_MS = 3000
        const val BACKLOG = 16
        const val MAX_MESSAGE = 4 * 1024 * 1024
    }
}
