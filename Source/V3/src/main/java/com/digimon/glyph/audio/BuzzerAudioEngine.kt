package com.digimon.glyph.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

/** Plays ordered PCM blocks, not a sampled snapshot of the last buzzer state. */
class BuzzerAudioEngine {
    private val queue=ArrayBlockingQueue<ShortArray>(512)
    private val timeline=BuzzerTimeline{ block ->
        if(enabled && running && !queue.offer(block))Log.w("ClassicAudio","PCM queue full")
    }
    @Volatile private var enabled=false
    @Volatile private var running=false
    private var thread:Thread?=null
    fun start(){
        if(running)return
        running=true
        thread=Thread(::audioLoop,"DigimonBuzzerAudio").apply{isDaemon=true;start()}
    }
    fun setEnabled(value:Boolean){enabled=value;if(!value)queue.clear()}
    fun onBuzzerChange(tick:Long,on:Boolean,hz:Int,gain:Float){timeline.change(tick,on,hz,gain)}
    fun advance(tick:Long){timeline.advance(tick);timeline.flush()}
    fun stop(){running=false;thread?.interrupt();thread?.join(500);thread=null;queue.clear()}
    private fun createTrack():AudioTrack {
        val rate=BuzzerTimeline.RATE
        val size=AudioTrack.getMinBufferSize(rate,AudioFormat.CHANNEL_OUT_MONO,AudioFormat.ENCODING_PCM_16BIT).coerceAtLeast(1920)
        return AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
            .setTransferMode(AudioTrack.MODE_STREAM).setBufferSizeInBytes(size)
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY).build().apply {
                // Request a shorter start threshold; hardware may clamp it.
                if(android.os.Build.VERSION.SDK_INT>=31){
                    val threshold=setStartThresholdInFrames((rate*60/1000).coerceAtMost(bufferSizeInFrames))
                    Log.i("ClassicAudio","Start threshold frames="+threshold+", buffer frames="+bufferSizeInFrames)
                }
            }
    }
    private fun audioLoop(){
        var track:AudioTrack?=null
        var playing=false
        var lastWrite=0L
        var primed=0
        var lastUnderruns=0
        try {
            while(running){
                try {
                val block=queue.poll(if(track==null) 5000L else 100L,TimeUnit.MILLISECONDS)
                if(block==null){
                    val elapsed=System.nanoTime()-lastWrite
                    if(playing && elapsed>=2_000_000_000L){track?.pause();track?.flush();playing=false;primed=0}
                    if(track!=null && elapsed>=15_000_000_000L){track.release();track=null}
                    continue
                }
                if(!enabled)continue
                if(track==null){track=createTrack();track.setVolume(0.55f);lastUnderruns=0}
                val t=track
                // Prime roughly 30 ms of PCM before starting. The emulator produces
                // 10-25 ms blocks, so immediate play can starve the audio mixer.
                if(!playing){
                    val written=t.write(block,0,block.size,AudioTrack.WRITE_NON_BLOCKING)
                    if(written<0){t.release();track=null;primed=0;continue}
                    primed+=written
                    if(primed>=(if(android.os.Build.VERSION.SDK_INT>=31) t.startThresholdInFrames else t.bufferSizeInFrames) || written<block.size){t.play();playing=true;primed=0}
                    if(written==block.size){lastWrite=System.nanoTime();continue}
                    var remaining=written
                    while(remaining<block.size && running){
                        val n=t.write(block,remaining,block.size-remaining,AudioTrack.WRITE_BLOCKING)
                        if(n<=0)break
                        remaining+=n
                    }
                    lastWrite=System.nanoTime()
                    continue
                }
                var offset=0
                while(offset<block.size && running){
                    val written=t.write(block,offset,block.size-offset,AudioTrack.WRITE_BLOCKING)
                    if(written<=0){Log.w("ClassicAudio","PCM write failed: "+written);t.release();track=null;playing=false;primed=0;break}
                    offset+=written
                }
                lastWrite=System.nanoTime()
                val underruns=t.underrunCount
                if(underruns!=lastUnderruns){Log.w("ClassicAudio","Audio underruns="+underruns);lastUnderruns=underruns}
                } catch(e: Exception) {
                    if(e is InterruptedException) throw e
                    Log.e("ClassicAudio","Recovering playback",e)
                    runCatching{track?.release()};track=null;playing=false;primed=0;queue.clear()
                    Thread.sleep(250)
                }
            }
        }catch(_:InterruptedException){}catch(t:Throwable){Log.e("ClassicAudio","Playback failure",t)}
        finally{runCatching{track?.release()}}
    }
}
