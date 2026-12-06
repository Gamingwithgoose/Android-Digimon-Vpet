package com.dmc.classic
import android.app.*
import android.content.*
import android.os.*
import android.graphics.Bitmap
import android.util.Log
import com.digimon.glyph.emulator.*
import com.digimon.glyph.audio.BuzzerAudioEngine
import java.util.concurrent.ConcurrentLinkedQueue

class PetService : Service() {
 companion object {
  private const val PREVIOUS_FIRMWARE_HASH = "794416627af1d0f13c9a042c244bef9be11a85559c4f25b54d131743377e7f3a"
  private const val BLANKET_FIRMWARE_HASH = "8de607fe8f18af24e10348b66eb48e9e1bef846ebfda7b5a9384040cb4bb098b"
  @Volatile var pixels: IntArray? = null
  @Volatile var species: Int = 0
  @Volatile var status = "Starting classic firmware"
  @Volatile var visible = false
  @Volatile var clockScreen = false
  @Volatile var battlePermissionWindow = false
  val resetRequested = java.util.concurrent.atomic.AtomicBoolean(false)
  val input = ConcurrentLinkedQueue<Pair<Int,Boolean>>()
 }
 @Volatile private var running = false
 private var worker: Thread? = null
 private var lock: PowerManager.WakeLock? = null
 override fun onBind(i: Intent?) = null
 override fun onStartCommand(i:Intent?, flags:Int, id:Int):Int {
  val nm=getSystemService(NotificationManager::class.java)
  nm.createNotificationChannel(NotificationChannel("engine","Classic pet engine",NotificationManager.IMPORTANCE_LOW).apply{setSound(null,null);enableVibration(false)})
  nm.cancel(62)
  nm.deleteNotificationChannel("care")
  val open=PendingIntent.getActivity(this,0,Intent(this,MainActivity::class.java),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
  startForeground(61,Notification.Builder(this,"engine").setSmallIcon(android.R.drawable.ic_menu_recent_history).setContentTitle("Digimon V3 · V1 Roster running").setContentIntent(open).setOngoing(true).build())
  if(worker!=null)return START_STICKY
  lock=getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"DMC:Classic").apply{acquire()}
  running=true
  worker=Thread({
   val audio=BuzzerAudioEngine()
   var battle: BattleRuntime? = null
   try {
    val rom=assets.open("digimon.bin").use{it.readBytes()}
    RomCatalog.identify(rom)
    val name="DigimonV3V1Firmware"
    val hash=RomCatalog.hash(rom)
    val cpu=E0C6200(rom)
    val saves=StateManager(this)
    val restored=if(hash==NativeBattle.FIRMWARE) {
     saves.restoreWaitPatchedFirmware(cpu,name,hash,BLANKET_FIRMWARE_HASH)
    } else if(hash==BLANKET_FIRMWARE_HASH) {
     saves.restoreRelinkedFirmware(cpu,name,hash,PREVIOUS_FIRMWARE_HASH)
    } else {
     saves.restoreAutosave(cpu,name,hash)
    }
    check(restored || !saves.hasAnySavedPet()) { "Stored pet could not be restored" }
    for(pin in 0..2)cpu.pinRelease("K0",pin)
    if (hash == NativeBattle.FIRMWARE) {
     battle = BattleRuntime(this, rom, cpu) { saves.saveAutosave(cpu, name, hash, true) }
    }
    try {audio.start();audio.setEnabled(true);cpu.onBuzzerChange={on,hz,gain->audio.onBuzzerChange(cpu.buzzerClockTicks(),on,hz,gain)}}catch(t:Throwable){Log.e("Classic","audio",t)}
    val display=DisplayBridge()
    var gen=-1L
    var lastSave=SystemClock.elapsedRealtime()
    var lastFace=lastSave
    var deadline=System.nanoTime()
    var lastFrame=0L
    var cycleDebt=0.0
    val down=LongArray(3)
    val pendingUp=LongArray(3)
    status=if(restored)"Restored" else "New pet"
    Log.i("Classic","ROM "+name+" restored="+restored)
    while(running){
     val now=SystemClock.elapsedRealtime()
     battlePermissionWindow = battle != null && visible && cpu.getMem(9) == 5 && cpu.getMem(10) in 1..2
     // Native firmware mode 1, submode 0 is the settled clock screen.
     clockScreen=cpu.getMem(0x09)==1 && cpu.getMem(0x0a)==0
     if(resetRequested.getAndSet(false) && visible && (clockScreen || packageName.endsWith(".blepeer"))){
      battle?.cancel()
      input.clear();down.fill(0);pendingUp.fill(0)
      cpu.resetCpu()
      for(pin in 0..2)cpu.pinRelease("K0",pin)
      clockScreen=false;gen=-1L;cycleDebt=0.0
      saves.saveAutosave(cpu,name,hash,true)
      lastSave=now;lastFace=now
      Log.i("Classic","Confirmed native pet reset")
     }
     while(true){val event=input.poll()?:break;val pin=event.first
      if (pin == 0 && event.second) battle?.cancelFromButton()
      if (battle?.playing == true && event.second) continue
      if(event.second){cpu.pinSet("K0",pin,0);down[pin]=now;pendingUp[pin]=0}
      else pendingUp[pin]=maxOf(now,down[pin]+70)
     }
     for(pin in 0..2)if(pendingUp[pin]>0&&now>=pendingUp[pin]){cpu.pinRelease("K0",pin);pendingUp[pin]=0}
     val quantum=if(visible || pendingUp.any{it>0} || input.isNotEmpty())5L else 10L
     cycleDebt+=cpu.clockFrequency*quantum/1000.0
     cycleDebt-=battle?.run(cycleDebt,visible,now) ?: cpu.runForCycles(cycleDebt)
     audio.advance(cpu.buzzerClockTicks())
     if(visible || pixels==null || now-lastFrame>=1000){lastFrame=now;cpu.getDisplaySnapshot(gen)?.let {snap->gen=snap.generation;val bitmap=display.renderFullDebugFrame(snap.vramData);val out=IntArray(32*24);bitmap.getPixels(out,0,32,0,0,32,24);species=cpu.getMem(0x0B);pixels=out}}
     if(now-lastFace>=60000){lastFace=now;try{androidx.wear.watchface.complications.datasource.ComplicationDataSourceUpdateRequester.create(this,ComponentName(this,PetComplication::class.java)).requestUpdateAll()}catch(t:Throwable){Log.w("Classic","face update",t)}}
     if(now-lastSave>=60000 && battle?.playing != true){saves.saveAutosave(cpu,name,hash,true);lastSave=now}
     deadline+=quantum*1000000L
     val n=System.nanoTime()
     if(deadline>n)Thread.sleep((deadline-n)/1000000L,((deadline-n)%1000000L).toInt()) else if(n-deadline>1000000000L)deadline=n
    }
    battle?.close()
    battle = null
    saves.saveAutosave(cpu,name,hash,true)
   }catch(t:Throwable){status="Engine error";Log.e("Classic","engine",t)}finally{
    battlePermissionWindow = false
    battle?.close()
    audio.stop();lock?.let{if(it.isHeld)it.release()};stopSelf()
   }
  },"ClassicEngine").apply{start()}
  return START_STICKY
 }
 override fun onDestroy(){running=false;super.onDestroy()}
}

