package com.dmc.classic
import android.content.Context
import android.graphics.*
import kotlin.math.*
/** Original supplied shell, scaled without stretching. All positions are source pixels. */
internal class OrangePhoneShell(context:Context) {
 private val bitmap=BitmapFactory.decodeResource(context.resources,R.drawable.orange_phone_case)
 private val p=Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
 private val ys=floatArrayOf(96f,178f,260f)
 private val pins=intArrayOf(2,1,0)
 private fun scale(w:Int,h:Int)=min(w/505f,h/350f)
 private fun ox(w:Int,h:Int)=(w-505*scale(w,h))/2
 private fun oy(w:Int,h:Int)=(h-350*scale(w,h))/2
 fun lcd(w:Int,h:Int):RectF {
  val s=scale(w,h);val x=ox(w,h);val y=oy(w,h)
  // Opening x=51..226, y=95..263. A centered 168px square preserves LCD geometry.
  return RectF(x+54.5f*s,y+95f*s,x+222.5f*s,y+263f*s)
 }
 fun opening(w:Int,h:Int):RectF {
  val s=scale(w,h);val x=ox(w,h);val y=oy(w,h)
  return RectF(x+51*s,y+95*s,x+226*s,y+263*s)
 }
 fun pinAt(x:Float,y:Float,w:Int,h:Int):Int {
  val s=scale(w,h);if(s<=0)return -1
  val xx=(x-ox(w,h))/s;val yy=(y-oy(w,h))/s
  for(i in ys.indices)if(hypot(xx-407.5f,yy-ys[i])<=23f)return pins[i]
  return -1
 }
 fun resetZone(x:Float,y:Float,w:Int,h:Int):Boolean {
  val s=scale(w,h);if(s<=0)return false
  val xx=(x-ox(w,h))/s;val yy=(y-oy(w,h))/s
  return hypot(xx-283f,yy-166f)<=17f || (yy in 166f..199f && abs(xx-283f)<=14f)
 }
 fun draw(c:Canvas,w:Int,h:Int,pressed:Set<Int>){
  val s=scale(w,h);if(s<=0)return
  c.save();c.translate(ox(w,h),oy(w,h));c.scale(s,s)
  p.color=Color.WHITE;p.alpha=255;c.drawBitmap(bitmap,null,RectF(0f,0f,505f,350f),p)
  p.typeface=Typeface.create("sans-serif",Typeface.BOLD);p.textSize=18f;p.textAlign=Paint.Align.CENTER
  for(i in ys.indices){
   val y=ys[i]
   if(pins[i] in pressed){p.color=0x44000000;c.drawCircle(407.5f,y,19f,p)}

  }
  c.restore()
 }
}
