package com.dmc.classic

import com.digimon.glyph.emulator.E0C6200
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.security.MessageDigest
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterInputStream

/** P2 adapter for the pinned English V3/V1 firmware. The emulator owns every result. */
internal object NativeBattle {
    const val FIRMWARE = "770ff45d2ee5574acc323323b4dd8948d147c8b2cc5e6364f518057ade3f3aa1"
    private const val RECEIVE_POLL = 0x0b6a
    private const val SEND_ENTRY = 0x0b06
    private const val MAKE_PACKET = 0x04f3
    private const val PACKET_READY = 0x04fc
    private const val RECEIVE_PACKET = 0x0bb9
    private const val SEND_PACKET = 0x0b42
    private const val SEND_RETURN = 0x0140
    private const val RECEIVE_RETURN = 0x0142
    private const val RECEIVE_ABORT = 0x0b70
    private const val MENU_DISPATCH = 0x0200
    private const val MENU_RETURN = 0x013a
    private const val NATIVE_CANCEL = 0x030f
    private const val AFTER_RESULT_COUNTERS = 0x073f
    private const val WIRE_SECONDS = 2
    private const val RESULT_SECONDS = 24
    const val MAX_SNAPSHOT = 480

    fun waiting(cpu: E0C6200): Boolean =
        cpu.getMem(9) == 5 && cpu.getMem(10) == 2 && cpu.getMem(11) in 3..14

    fun checkpoint(cpu: E0C6200): Map<String, Any>? =
        if (waiting(cpu) && cpu.instructionAddress == RECEIVE_POLL) cpu.getState().takeIf { runCatching { checkCheckpoint(it) }.isSuccess } else null

    fun cancelWait(cpu: E0C6200, cycles: Double): Double {
        var elapsed = 0.0
        while (elapsed < cycles && waiting(cpu)) {
            cpu.routeExternalLink(RECEIVE_POLL, RECEIVE_ABORT, RECEIVE_RETURN)
            cpu.routeExternalLink(MENU_DISPATCH, NATIVE_CANCEL, MENU_RETURN, 0x00a, 0x009)
            elapsed += cpu.clock()
        }
        return elapsed + cpu.runForCycles(cycles - elapsed)
    }

    fun atResultBoundary(cpu: E0C6200): Boolean = cpu.instructionAddress == AFTER_RESULT_COUNTERS

    fun firmwareMatches(rom: ByteArray): Boolean =
        MessageDigest.getInstance("SHA-256").digest(rom).joinToString("") { "%02x".format(it) } == FIRMWARE

    fun snapshot(rom: ByteArray, bytes: ByteArray): Map<String, Any> {
        require(bytes.size in 1..MAX_SNAPSHOT)
        val template = E0C6200(rom).getState()
        val state = HashMap<String, Any>(template.size)
        DataInputStream(InflaterInputStream(ByteArrayInputStream(bytes))).use { input ->
            for ((key, value) in template.toSortedMap()) {
                state[key] = when (value) {
                    is Int -> input.readInt()
                    is Double -> input.readDouble()
                    is IntArray -> {
                        val array = IntArray(value.size)
                        for (index in array.indices step 2) {
                            val packed = input.readUnsignedByte()
                            array[index] = packed and 15
                            array[index + 1] = packed shr 4
                        }
                        array
                    }
                    else -> error("Unsupported CPU state field $key")
                }
            }
            require(input.read() == -1) { "Unexpected snapshot data" }
        }
        checkCheckpoint(state)
        E0C6200(rom).restoreState(state)
        return state
    }

    fun encode(state: Map<String, Any>): ByteArray {
        checkCheckpoint(state)
        val bytes = ByteArrayOutputStream()
        DataOutputStream(DeflaterOutputStream(bytes)).use { output ->
            for (value in state.toSortedMap().values) {
                when (value) {
                    is Int -> output.writeInt(value)
                    is Double -> output.writeDouble(value)
                    is IntArray -> for (index in value.indices step 2) {
                        output.writeByte(value[index] or (value[index + 1] shl 4))
                    }
                    else -> error("Unsupported CPU state field")
                }
            }
        }
        return bytes.toByteArray().also { require(it.size <= MAX_SNAPSHOT) }
    }

    private fun checkCheckpoint(state: Map<String, Any>) {
        val ram = state.getValue("RAM") as IntArray
        require(state["STATE_VERSION"] == 2 && state["PC"] == RECEIVE_POLL && state["NPC"] == RECEIVE_POLL) { "Invalid native checkpoint PC/NPC" }
        require(state["HALT"] == 0 && state["RESET"] == 0 && state["IF"] == 0 && state["IX"] == 0xf62) { "Invalid native checkpoint registers" }
        require(ram[9] == 5 && ram[10] == 2 && ram[11] in 3..14)
    }

    // Select the virtual cable sender using the ROM's own packet constructor.
    // B06 is the native sender entry and 0140 is its native call-site continuation.
    private fun senderState(rom: ByteArray, source: Map<String, Any>): Map<String, Any> {
        val adapter = E0C6200(rom)
        adapter.restoreState(source + mapOf("PC" to MAKE_PACKET, "NPC" to MAKE_PACKET, "IX" to 0, "IY" to 0))
        repeat(128) {
            if (adapter.instructionAddress == PACKET_READY) {
                val ram = (source.getValue("RAM") as IntArray).copyOf()
                for (address in intArrayOf(8, 0x10, 0x11, 0x7b)) ram[address] = adapter.getMem(address)
                val sp = source.getValue("SP") as Int
                ram[sp] = SEND_RETURN and 15
                ram[(sp + 1) and 255] = (SEND_RETURN shr 4) and 15
                ram[(sp + 2) and 255] = SEND_RETURN shr 8
                return source + mapOf("PC" to SEND_ENTRY, "NPC" to SEND_ENTRY, "RAM" to ram)
            }
            adapter.clock()
        }
        error("Native firmware did not build its link packet")
    }

    private fun equipment(rom: ByteArray, state: Map<String, Any>): E0C6200 =
        E0C6200(rom).also { it.restoreState(state) }

    private fun nativeCounters(cpu: E0C6200) = IntArray(8) { cpu.getMem(0x90 + it) }

    internal data class Result(val senderWon: Boolean, val senderEdges: Int, val receiverEdges: Int)

    internal class Plan(
        private val senderRom: ByteArray,
        private val receiverRom: ByteArray,
        private val sender: Map<String, Any>,
        private val receiver: Map<String, Any>,
        private val senderCounters: IntArray,
        private val receiverCounters: IntArray,
        val result: Result,
    ) {
        fun checkpoint(senderSide: Boolean) = if (senderSide) sender else receiver

        fun matchesResult(live: E0C6200, senderSide: Boolean): Boolean {
            val won = senderSide == result.senderWon
            return live.getMem(0x79) == (if (won) 1 else 2) &&
                nativeCounters(live).contentEquals(if (senderSide) senderCounters else receiverCounters)
        }

        fun play(live: E0C6200, senderSide: Boolean): Wire {
            val remote = equipment(if (senderSide) receiverRom else senderRom, if (senderSide) receiver else sender)
            val local = checkpoint(senderSide)
            val ram = (local.getValue("RAM") as IntArray).copyOf()
            // The visible pet clock kept running during GATT negotiation.
            for (address in (0x1a..0x1f).toList() + waitTimers) ram[address] = live.getMem(address)
            live.restoreState(local + ("RAM" to ram))
            return if (senderSide) Wire(live, remote) else Wire(remote, live)
        }
    }

    /** Both replicas use the same emulated time ordering, without radio latency on P2. */
    internal class Wire(private val sender: E0C6200, private val receiver: E0C6200) : AutoCloseable {
        var senderEdges = 0
            private set
        var receiverEdges = 0
            private set
        var sent = false
            private set
        var received = false
            private set
        private var senderTime = 0.0
        private var receiverTime = 0.0
        private var connected = true
        val complete: Boolean get() = !connected

        init {
            sender.applyLinkedPortDrive("P2", null)
            receiver.applyLinkedPortDrive("P2", null)
            sender.onPortDriveChange = { port, value ->
                if (port == "P2") {
                    senderEdges++
                    receiver.applyLinkedPortDrive(port, value)
                }
            }
            receiver.onPortDriveChange = { port, value ->
                if (port == "P2") {
                    receiverEdges++
                    sender.applyLinkedPortDrive(port, value)
                }
            }
        }

        fun advance(cycles: Double, senderSide: Boolean): Double {
            check(connected)
            val old = if (senderSide) senderTime else receiverTime
            val limit = sender.clockFrequency.toDouble() * WIRE_SECONDS
            val horizon = (old + cycles).coerceAtMost(limit)
            while (senderTime < horizon || receiverTime < horizon) {
                if (senderTime <= receiverTime) {
                    sent = sent || sender.instructionAddress == SEND_PACKET
                    senderTime += sender.clock()
                } else {
                    received = received || receiver.instructionAddress == RECEIVE_PACKET
                    receiverTime += receiver.clock()
                }
            }
            if (horizon >= limit) close()
            return (if (senderSide) senderTime else receiverTime) - old
        }

        override fun close() {
            if (!connected) return
            connected = false
            sender.onPortDriveChange = null
            receiver.onPortDriveChange = null
            sender.applyLinkedPortDrive("P2", null)
            receiver.applyLinkedPortDrive("P2", null)
        }
    }

    fun validate(rom: ByteArray, sender: Map<String, Any>, receiver: Map<String, Any>): Plan = validateMixed(rom, rom, sender, receiver)

    fun validateMixed(senderRom: ByteArray, receiverRom: ByteArray, sender: Map<String, Any>, receiver: Map<String, Any>): Plan {
        checkCheckpoint(sender)
        checkCheckpoint(receiver)
        val sending = senderState(senderRom, sender)
        val left = equipment(senderRom, sending)
        val right = equipment(receiverRom, receiver)
        val wire = Wire(left, right)
        wire.use { it.advance(WIRE_SECONDS * left.clockFrequency.toDouble(), true) }
        require(wire.sent && wire.received && wire.senderEdges == 74 && wire.receiverEdges == 74) {
            "Native P2 negotiation failed (%d/%d edges)".format(wire.senderEdges, wire.receiverEdges)
        }
        reachResult(left)
        reachResult(right)
        val senderWon = left.getMem(0x79) == 1
        require(left.getMem(0x79) == (if (senderWon) 1 else 2) &&
            right.getMem(0x79) == (if (senderWon) 2 else 1)) { "Native battle did not produce complementary results" }
        return Plan(senderRom, receiverRom, sending, receiver, nativeCounters(left), nativeCounters(right),
            Result(senderWon, wire.senderEdges, wire.receiverEdges))
    }

    private fun reachResult(cpu: E0C6200) {
        var remaining = RESULT_SECONDS * cpu.clockFrequency.toDouble()
        while (remaining > 0 && !atResultBoundary(cpu)) remaining -= cpu.clock()
        require(atResultBoundary(cpu)) { "Native battle did not reach its counter update" }
    }

    private val waitTimers = setOf(0x46, 0x47, 0x58, 0x59)

    fun petDifferences(current: Map<String, Any>, before: Map<String, Any>): String {
        val now = current.getValue("RAM") as IntArray
        val saved = before.getValue("RAM") as IntArray
        return (listOf(11) + (0x30..0x6f) + (0x90..0x97)).filter {
            it !in waitTimers && now[it] != saved[it]
        }.joinToString(",") { "%02x:%x>%x".format(it, saved[it], now[it]) }
    }

    fun samePetState(current: Map<String, Any>, before: Map<String, Any>): Boolean {
        val now = current.getValue("RAM") as IntArray
        val saved = before.getValue("RAM") as IntArray
        return now[11] == saved[11] &&
            (0x30..0x6f).all { it in waitTimers || now[it] == saved[it] } &&
            (0x90..0x97).all { now[it] == saved[it] }
    }
}
