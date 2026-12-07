package com.digimon.glyph.audio

import kotlin.math.roundToInt
import kotlin.math.sin

/** Oscillator-timed PCM. Called only by the emulation thread. */
class BuzzerTimeline(private val output: (ShortArray) -> Unit) {
    companion object {
        const val RATE = 24000
        const val OSC = 32768L
        private const val TAIL = 4L * OSC
    }
    private var cursor = 0L
    private var on = false
    private var frequency = 1024
    private var gain = 0f
    private var phase = 0.0
    private var tailUntil = 0L
    private var samples = ShortArray(1024)
    private var used = 0
    private fun sampleAt(t:Long) = t * RATE / OSC
    fun advance(tick: Long) {
        val end = maxOf(cursor,tick)
        val audibleEnd = if(on) end else minOf(end,tailUntil)
        if(audibleEnd > cursor){
            val count = (sampleAt(audibleEnd)-sampleAt(cursor)).toInt()
            val amp = if(on) 2200.0 * gain else 0.0
            val step = frequency.toDouble()/RATE
            repeat(count){
                if(used==samples.size)flush()
                samples[used++]=if(amp==0.0)0 else (sin(phase*2*Math.PI)*amp).roundToInt().toShort()
                if(on){phase+=step; if(phase>=1.0)phase-=1.0}
            }
        }
        cursor=end
    }
    fun change(tick:Long, active:Boolean, hz:Int, level:Float){
        advance(tick)
        if(active && !on)phase=0.0
        if(on && !active)tailUntil=tick+TAIL
        on=active
        frequency=hz.coerceIn(80,10000)
        gain=level.coerceIn(0f,1f)
    }
    fun flush(){
        if(used==0)return
        output(samples.copyOf(used))
        used=0
    }
}
