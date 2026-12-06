package com.dmc.classic

import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicInteger

internal object BattleProtocol {
    const val VERSION: Byte = 2
    const val PART: Byte = 1
    const val PAGE: Byte = 2
    const val COMMIT: Byte = 3
    const val HEADER_SIZE = 27
    const val MAX_OFFER = HEADER_SIZE + NativeBattle.MAX_SNAPSHOT
    const val MAX_PAGE = 490
    private val firmware = NativeBattle.FIRMWARE.chunked(2).take(8).map { it.toInt(16).toByte() }.toByteArray()
    private val supported = listOf("0b2310a8a42e9bd245100ec87864b43eeff52fec73ec603268c4067af727657f", "770ff45d2ee5574acc323323b4dd8948d147c8b2cc5e6364f518057ade3f3aa1", "194969928b6a81d3503cc1ae5f2365b912b2f63cd0acb9b5b0728481cefa903a")
    fun peerFirmware(offer: ByteArray): String {
        require(offer.size >= HEADER_SIZE)
        val id = offer.copyOfRange(17,25).joinToString("") { "%02x".format(it) }
        return supported.singleOrNull { it.startsWith(id) } ?: error("Unsupported peer firmware")
    }
    private val random = SecureRandom()

    fun nonce(): Long = random.nextLong()

    fun sendFirst(local: Long, remote: Long): Boolean = java.lang.Long.compareUnsigned(local, remote) < 0

    fun encodeNonce(nonce: Long): ByteArray = ByteBuffer.allocate(8).putLong(nonce).array()

    fun decodeNonce(bytes: ByteArray?): Long? =
        bytes?.takeIf { it.size == 8 }?.let { ByteBuffer.wrap(it).long }

    fun offer(local: Long, remote: Long, snapshot: ByteArray): ByteArray {
        require(local != remote && snapshot.size in 1..NativeBattle.MAX_SNAPSHOT)
        return ByteBuffer.allocate(HEADER_SIZE + snapshot.size)
            .put(VERSION).putLong(local).putLong(remote).put(firmware)
            .putShort(snapshot.size.toShort()).put(snapshot).array()
    }

    fun expectedSize(prefix: ByteArray): Int? {
        if (prefix.size < HEADER_SIZE) return null
        require(prefix[0] == VERSION)
        val size = ByteBuffer.wrap(prefix, HEADER_SIZE - 2, 2).short.toInt()
        require(size in 1..NativeBattle.MAX_SNAPSHOT)
        return HEADER_SIZE + size
    }

    fun snapshot(offer: ByteArray, from: Long, to: Long): ByteArray {
        require(expectedSize(offer) == offer.size)
        val buffer = ByteBuffer.wrap(offer)
        require(buffer.get() == VERSION && buffer.long == from && buffer.long == to)
        val identity = ByteArray(firmware.size)
        buffer.get(identity)
        peerFirmware(offer)
        return offer.copyOfRange(HEADER_SIZE, offer.size)
    }

    fun commitment(first: ByteArray, second: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").run {
            update(VERSION)
            update(first)
            update(second)
            digest().copyOf(16)
        }

    /** Single-use, contiguous transfer. A fragment from an earlier attempt cannot be replayed. */
    class Assembly {
        var bytes = byteArrayOf()
            private set

        fun append(offset: Int, part: ByteArray): Boolean {
            require(offset == bytes.size && part.isNotEmpty() && offset + part.size <= MAX_OFFER)
            bytes += part
            val size = expectedSize(bytes) ?: return false
            require(bytes.size <= size)
            return bytes.size == size
        }
    }

    /** Require several recent close samples; a single high RSSI observation is insufficient. */
    class Proximity(
        private val threshold: Int = -62,
        private val sampleWindowMs: Long = 1500,
    ) {
        private val samples = ArrayDeque<Pair<Long, Int>>(4)

        init {
            require(threshold in -90..-20 && sampleWindowMs in 500..5000)
        }

        fun add(time: Long, rssi: Int) {
            prune(time)
            if (rssi !in -110..-1 || samples.lastOrNull()?.let { time - it.first < 40 } == true) return
            if (samples.size == 4) samples.removeFirst()
            samples.addLast(time to rssi)
        }

        fun close(time: Long): Boolean {
            prune(time)
            if (samples.size < 2) return false
            val levels = samples.map { it.second }.sorted()
            return levels[levels.size / 2] >= threshold && samples.last().second >= threshold - 4
        }

        fun recentNearby(time: Long): Boolean {
            prune(time)
            return samples.any { it.second >= threshold - 6 }
        }

        private fun prune(time: Long) {
            while (samples.firstOrNull()?.let { time - it.first > sampleWindowMs } == true) samples.removeFirst()
        }
    }
}

internal class BattleAttempt(val nonce: Long = BattleProtocol.nonce()) {
    private val state = AtomicInteger(OPEN)
    @Volatile var checkpoint: Map<String, Any>? = null
    val open: Boolean get() = state.get() == OPEN
    val negotiating: Boolean get() = state.get().let { it == OPEN || it == FINALIZING }
    val finalizing: Boolean get() = state.get() == FINALIZING
    val committed: Boolean get() = state.get() == COMMITTED

    fun cancel(): Boolean = state.compareAndSet(OPEN, CANCELLED)
    fun finalizeLink(): Boolean = state.compareAndSet(OPEN, FINALIZING)
    fun completeLink(): Boolean = state.compareAndSet(FINALIZING, COMMITTED)
    fun abandonLink(): Boolean = state.compareAndSet(FINALIZING, CANCELLED)
    fun commit(): Boolean = state.compareAndSet(OPEN, COMMITTED)

    private companion object {
        const val OPEN = 0
        const val CANCELLED = 1
        const val COMMITTED = 2
        const val FINALIZING = 3
    }
}
