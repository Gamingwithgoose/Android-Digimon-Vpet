package com.dmc.classic
import android.app.Activity
import android.content.Intent
import android.os.*
import android.graphics.*
import android.view.*
class MainActivity:Activity(){
 private val h=Handler(Looper.getMainLooper())
 private lateinit var view:PetView
 private var resetDialog:android.app.AlertDialog?=null
 private fun confirmReset(){
  if(!PetService.visible || resetDialog!=null)return
  resetDialog=android.app.AlertDialog.Builder(this)
   .setTitle("Reset Digimon?")
   .setMessage("Your current pet and progress will be lost.")
   .setNegativeButton("Cancel",null)
   .setPositiveButton("Reset"){_,_->if(PetService.visible)PetService.resetRequested.set(true)}
   .create().also{d->d.setOnDismissListener{resetDialog=null};d.show()}
 }
 override fun onCreate(b:Bundle?){super.onCreate(b);requestedOrientation=android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE;window.decorView.systemUiVisibility=5894;startForegroundService(Intent(this,PetService::class.java));view=PetView();setContentView(view);if(Build.VERSION.SDK_INT>=33&&checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED)requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS),1)}
 private var askedForNearby = false
 private val tick=object:Runnable{override fun run(){
  if(view.needsRedraw())view.invalidate()
  if (Build.VERSION.SDK_INT >= 31 && PetService.battlePermissionWindow && !askedForNearby && !BattleBle.permitted(this@MainActivity)) {
   askedForNearby = true
   requestPermissions(BattleBle.permissions, 2)
  }
  h.postDelayed(this,33)
 }}
 override fun onResume(){super.onResume();PetService.visible=true;h.post(tick)}
 override fun onPause(){PetService.visible=false;view.release();h.removeCallbacks(tick);super.onPause()}
 inner class PetView:View(this@MainActivity){
  private val shell=YellowPhoneShell(this@MainActivity)
  private val colorSprites=EnglishLcdRenderer(this@MainActivity)
  private val landscape=BitmapFactory.decodeResource(resources,R.drawable.v1_landscape)
  private val lcd=Bitmap.createBitmap(32,24,Bitmap.Config.ARGB_8888)
  private val paint=Paint(3)
  private val icons=intArrayOf(R.drawable.icon_0,R.drawable.icon_1,R.drawable.icon_2,R.drawable.icon_3,R.drawable.icon_4,R.drawable.icon_5,R.drawable.icon_6,R.drawable.icon_7).map{context.getDrawable(it)!!}
  private val gameRect=Rect(0,4,32,20)
  private val dotsX=intArrayOf(4,10,21,27)
  private fun drawLcd(c:Canvas,frame:IntArray,x:Float,y:Float,q:Float){
   paint.isFilterBitmap=false;c.drawBitmap(landscape,null,RectF(x-q,y-q,x+q,y+q),paint)
   colorSprites.draw(c,frame,PetService.species,RectF(x-q,y-q*.5f,x+q,y+q*.5f))
   for(i in 0..7){
    val active=frame[(if(i<4)1 else 22)*32+dotsX[i%4]]==0xff252b20.toInt()
    val cx=x-q+(i%4+.5f)*q*.5f;val cy=y+if(i<4)-q*.73f else q*.73f
    val half=q*.18f;val icon=icons[i];icon.alpha=if(active)255 else 40
    icon.setBounds((cx-half).toInt(),(cy-half).toInt(),(cx+half).toInt(),(cy+half).toInt());icon.draw(c)
   }
  }
  private val touches=HashMap<Int,Int>()
  private var resetPointer=-1
  private var resetStartX=0f
  private var resetStartY=0f
  private fun resetZone(x:Float,y:Float):Boolean{
   val s=minOf(width,height).toFloat()
   if(s<=0f)return false
   val nx=(x-width/2f)*480f/s
   val ny=(y-height/2f)*480f/s
   return shell.resetZone(x,y,width,height)
  }
  private val resetHold=object:Runnable{
   private var started=0L
   fun begin(){started=SystemClock.uptimeMillis();h.postDelayed(this,50)}
   override fun run(){
    if(resetPointer<0 || !PetService.visible){cancelResetHold();return}
    if(SystemClock.uptimeMillis()-started>=5000L){cancelResetHold();confirmReset()}else h.postDelayed(this,50)
   }
  }
  private fun cancelResetHold(){resetPointer=-1;h.removeCallbacks(resetHold)}
  private fun pinAt(x:Float,y:Float):Int {
   val size=minOf(width,height).toFloat()
   if(size<=0f)return -1
   return shell.pinAt(x,y,width,height)
  }
  private fun pressPointer(e:MotionEvent,i:Int){
   val id=e.getPointerId(i);val pin=pinAt(e.getX(i),e.getY(i))
   if(pin>=0 && !touches.containsKey(id)){
    if(!touches.containsValue(pin))PetService.input.add(pin to true)
    touches[id]=pin;invalidate()
   }
  }
  private fun releasePointer(id:Int){
   val pin=touches.remove(id)?:return
   if(!touches.containsValue(pin))PetService.input.add(pin to false);invalidate()
  }
  private var last:IntArray?=null
  fun needsRedraw()=PetService.pixels!==last
  override fun onDraw(c:Canvas){
   c.drawColor(Color.BLACK)
   val opening=shell.opening(width,height)
   paint.color=0xff252b20.toInt();c.drawRect(opening,paint)
   val area=shell.lcd(width,height)
   val frame=PetService.pixels
   if(frame!=null){last=frame;drawLcd(c,frame,area.centerX(),area.centerY(),area.width()/2f)}
   else{paint.color=0xffe7decf.toInt();paint.textAlign=Paint.Align.CENTER;paint.textSize=area.width()*.065f;c.drawText(PetService.status,area.centerX(),area.centerY(),paint)}
   shell.draw(c,width,height,touches.values.toSet())
  }
  fun release(){cancelResetHold();for(pin in touches.values.toSet())PetService.input.add(pin to false);touches.clear()}
  override fun onTouchEvent(e:MotionEvent):Boolean{
   when(e.actionMasked){
    MotionEvent.ACTION_DOWN->{
     release()
     if(resetZone(e.x,e.y)){
      resetPointer=e.getPointerId(0);resetStartX=e.x;resetStartY=e.y;resetHold.begin()
     }else pressPointer(e,e.actionIndex)
    }
    MotionEvent.ACTION_POINTER_DOWN->{cancelResetHold();pressPointer(e,e.actionIndex)}
    MotionEvent.ACTION_MOVE->{if(resetPointer>=0){
     val i=e.findPointerIndex(resetPointer)
     if(i<0 || !resetZone(e.getX(i),e.getY(i)) || kotlin.math.abs(e.getX(i)-resetStartX)>24 || kotlin.math.abs(e.getY(i)-resetStartY)>24)cancelResetHold()
    }}
    MotionEvent.ACTION_POINTER_UP->{cancelResetHold();releasePointer(e.getPointerId(e.actionIndex))}
    MotionEvent.ACTION_UP->{releasePointer(e.getPointerId(e.actionIndex));release()}
    MotionEvent.ACTION_CANCEL->release()
   }
   return true
  }
 }
}
