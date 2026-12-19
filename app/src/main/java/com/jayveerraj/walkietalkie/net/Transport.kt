package com.jayveerraj.walkietalkie.net

import android.net.Network
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress

/**
 * One UDP socket for everything. Bound to the Wi-Fi network when this phone has joined one, because
 * Android otherwise sends through mobile data when the Wi-Fi has no internet.
 */
class Transport(private val port: Int, private val onPacket: (ByteArray, Int, InetAddress) -> Unit) {
    @Volatile private var socket: DatagramSocket? = null
    @Volatile private var running = false
    private var thread: Thread? = null

    /** False if the port can't be opened. */
    fun start(network: Network?): Boolean {
        running = true
        val opened = open(network)
        socket = opened
        thread = Thread(::receiveLoop, "radio-receive").apply {
            isDaemon = true
            start()
        }
        return opened != null
    }

    fun rebind(network: Network?) {
        if (!running) return
        val old = socket
        socket = null
        old?.close()
        socket = open(network)
    }

    fun send(bytes: ByteArray, address: InetAddress) {
        try {
            socket?.send(DatagramPacket(bytes, bytes.size, address, port))
        } catch (e: IOException) {
            // Unreachable address or network gone; the next packet tries again.
        } catch (e: SecurityException) {
        }
    }

    fun stop() {
        running = false
        socket?.close()
        socket = null
        thread?.interrupt()
        thread = null
    }

    private fun open(network: Network?): DatagramSocket? {
        val candidate = try {
            DatagramSocket(null).apply {
                reuseAddress = true
                broadcast = true
                bind(InetSocketAddress(port))
            }
        } catch (e: IOException) {
            return null
        }
        if (network != null) {
            try {
                network.bindSocket(candidate)
            } catch (e: IOException) {
                // The network went away meanwhile; the unbound socket still works on hotspots.
            }
        }
        return candidate
    }

    private fun receiveLoop() {
        val buffer = ByteArray(Packets.MAX_SIZE + 100)
        val packet = DatagramPacket(buffer, buffer.size)
        while (running) {
            val current = socket
            if (current == null) {
                try {
                    Thread.sleep(100)
                } catch (e: InterruptedException) {
                    return
                }
                continue
            }
            try {
                packet.setLength(buffer.size)
                current.receive(packet)
                onPacket(buffer, packet.length, packet.address)
            } catch (e: IOException) {
                // Closed by rebind or stop; the loop picks up the new socket. Otherwise wait a little, so an error can't spin.
                if (socket === current) {
                    try {
                        Thread.sleep(50)
                    } catch (e: InterruptedException) {
                        return
                    }
                }
            } catch (e: RuntimeException) {
                // A malformed packet must never stop the radio.
            }
        }
    }
}
