package com.dmc.classic
import android.content.Context
import android.graphics.*
/** Native firmware LCD pixels only. Preserve the landscape through transparent off pixels. */
class EnglishLcdRenderer(context: Context) {
 private val ink=0xff252b20.toInt()
 private val pixels=IntArray(32*24)
 private val bitmap=Bitmap.createBitmap(32,24,Bitmap.Config.ARGB_8888)
 private val paint=Paint().apply{isFilterBitmap=false;isAntiAlias=false}
 fun draw(c:Canvas,frame:IntArray,species:Int,dest:RectF){
  for(i in frame.indices)pixels[i]=if(frame[i]==ink)ink else Color.TRANSPARENT
  bitmap.setPixels(pixels,0,32,0,0,32,24)
  c.drawBitmap(bitmap,Rect(0,4,32,20),dest,paint)
 }
}
