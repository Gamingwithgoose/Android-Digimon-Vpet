package com.dmc.classic

import android.content.Context
import android.util.Log
import com.digimon.glyph.emulator.E0C6200
import java.util.concurrent.ConcurrentLinkedQueue

/** Serializes native CPU work on the pet engine thread. */
internal class BattleRuntime(
    context: Context,
    rom: ByteArray,
    private val cpu: E0C6200,
    private val save: () -> Unit,
) : AutoCloseable {
    private class Committed(val attempt: BattleAttempt, val plan: NativeBattle.Plan, val sender: Boolean)

    private class Playback(
        val wire: NativeBattle.Wire,
        val rollback: Map<String, Any>,
        val sender: Boolean,
        val plan: NativeBattle.Plan,
        var cycles: Double = 0.0,
        var resultReached: Boolean = false,
    )

    private val commits = ConcurrentLinkedQueue<Committed>()
    private val radio = BattleBle(context, rom) { attempt, plan, sender ->
        commits.add(Committed(attempt, plan, sender))
    }
    private val app = context.applicationContext
    private var attempt: BattleAttempt? = null
    private var captureAt = 0L
    private var entered = false
    private var retryAt = 0L
    private var cancelling = false
    private var idleLine = false

    // The native receiver first checks that the external cable is idle low.
    // The unconnected emulator otherwise pulls P2 high and skips its receive poll.
    private fun cableIdle(enabled: Boolean) {
        if (idleLine == enabled) return
        idleLine = enabled
        cpu.applyLinkedPortDrive("P2", if (enabled) 0 else null)
    }
    private var playback: Playback? = null
    val playing: Boolean get() = playback != null

    fun cancel() {
        attempt?.let {
            if (it.cancel()) radio.stop(it)
        }
    }

    fun cancelFromButton() {
        val wait = attempt ?: return
        if (!wait.committed && !wait.finalizing && NativeBattle.waiting(cpu)) {
            cancel()
            if (!wait.committed && !wait.finalizing) cancelling = true
        }
    }

    fun run(cycles: Double, visible: Boolean, now: Long): Double {
        if (cycles <= 0) return 0.0
        for (commit in generateSequence { commits.poll() }) {
            if (commit.attempt === attempt && attempt?.committed == true && playback == null) begin(commit)
        }
        playback?.let { return advance(it, cycles) }
        if (cancelling) {
            cableIdle(false)
            val elapsed = NativeBattle.cancelWait(cpu, cycles)
            cancelling = NativeBattle.waiting(cpu)
            return elapsed
        }
        if (!NativeBattle.waiting(cpu)) {
            cableIdle(false)
            cancel()
            attempt = null
            entered = false
            retryAt = 0L
            return cpu.runForCycles(cycles)
        }
        if (!visible || !BattleBle.permitted(app)) {
            cableIdle(false)
            cancel()
            return cpu.runForCycles(cycles)
        }
        cableIdle(true)
        if (entered && attempt?.negotiating == false && attempt?.committed == false) {
            if (retryAt == 0L) retryAt = now + 250
            if (now >= retryAt) { entered = false; retryAt = 0L }
        }
        if (!entered) {
            entered = true
            val next = BattleAttempt()
            attempt = next
            captureAt = now
            radio.start(next)
        }
        val wait = attempt ?: return cpu.runForCycles(cycles)
        if (!wait.open || now < captureAt) return cpu.runForCycles(cycles)
        var elapsed = 0.0
        while (elapsed < cycles) {
            val state = NativeBattle.checkpoint(cpu)
            if (state != null) {
                if (wait.checkpoint == null) Log.i(BattleBle.TAG, "Captured native receive checkpoint")
                wait.checkpoint = state
                captureAt = now + 125
                return elapsed + cpu.runForCycles(cycles - elapsed)
            }
            elapsed += cpu.clock()
        }
        return elapsed
    }

    private fun begin(commit: Committed) {
        val rollback = cpu.getState()
        val expected = commit.plan.checkpoint(commit.sender)
        if (!NativeBattle.waiting(cpu) || !NativeBattle.samePetState(rollback, expected)) {
            Log.w(BattleBle.TAG, "Discarded stale local battle checkpoint before playback")
            return
        }
        // Store a valid pre-battle state. Periodic autosaves resume after verified native results.
        save()
        cableIdle(false)
        val wire = commit.plan.play(cpu, commit.sender)
        playback = Playback(wire, rollback, commit.sender, commit.plan)
        Log.i(BattleBle.TAG, "Playing native battle")
    }

    private fun advance(battle: Playback, cycles: Double): Double {
        var elapsed = 0.0
        if (battle.wire.complete) {
            while (elapsed < cycles && !battle.resultReached) {
                battle.resultReached = NativeBattle.atResultBoundary(cpu)
                elapsed += cpu.clock()
            }
            elapsed += cpu.runForCycles(cycles - elapsed)
        } else {
            elapsed = battle.wire.advance(cycles, battle.sender)
        }
        battle.cycles += elapsed
        if (battle.wire.complete) {
            if (battle.wire.senderEdges != 74 || battle.wire.receiverEdges != 74) {
                rollback(battle, "live P2 dialogue diverged")
            } else if (battle.resultReached && battle.plan.matchesResult(cpu, battle.sender)) {
                save()
                playback = null
                Log.i(BattleBle.TAG, "Saved native battle result")
            } else if (battle.cycles >= cpu.clockFrequency * 30.0) {
                rollback(battle, "native result timed out")
            }
        }
        return elapsed
    }

    private fun rollback(battle: Playback, reason: String) {
        battle.wire.close()
        cpu.restoreState(battle.rollback)
        playback = null
        Log.w(BattleBle.TAG, "Restored pre-battle state: $reason")
    }

    override fun close() {
        cableIdle(false)
        cancel()
        playback?.let { rollback(it, "service stopped") }
        radio.close()
    }
}
