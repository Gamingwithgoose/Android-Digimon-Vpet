package com.dmc.classic
import android.app.PendingIntent
import android.content.Intent
import android.graphics.*
import android.graphics.drawable.Icon
import androidx.wear.watchface.complications.data.*
import androidx.wear.watchface.complications.datasource.*

class PetComplication:ComplicationDataSourceService(){
 private fun data(frame:IntArray?):ComplicationData{
  val bmp=Bitmap.createBitmap(256,256,Bitmap.Config.ARGB_8888)
  val c=Canvas(bmp);c.drawColor(0xffb5c09a.toInt())
  val paint=Paint();paint.isFilterBitmap=false
  if(frame!=null){
   val lcd=Bitmap.createBitmap(32,24,Bitmap.Config.ARGB_8888);lcd.setPixels(frame,0,32,0,0,32,24)
   c.drawBitmap(lcd,Rect(0,4,32,20),Rect(0,64,256,192),paint)
   val ids=intArrayOf(R.drawable.icon_0,R.drawable.icon_1,R.drawable.icon_2,R.drawable.icon_3,R.drawable.icon_4,R.drawable.icon_5,R.drawable.icon_6,R.drawable.icon_7)
   val xs=intArrayOf(4,10,21,27)
   for(i in 0..7){val icon=getDrawable(ids[i])!!;icon.alpha=if(frame[(if(i<4)1 else 22)*32+xs[i%4]]==0xff252b20.toInt())255 else 40
    val x=32+64*(i%4);val y=if(i<4)35 else 221;icon.setBounds(x-23,y-23,x+23,y+23);icon.draw(c)}
  }else{paint.color=0xff252b20.toInt();paint.textSize=20f;paint.textAlign=Paint.Align.CENTER;c.drawText("Open Digimon",128f,128f,paint)}
  val tap=PendingIntent.getActivity(this,0,Intent(this,MainActivity::class.java),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
  return PhotoImageComplicationData.Builder(Icon.createWithBitmap(bmp),PlainComplicationText.Builder("Digimon LCD").build()).setTapAction(tap).build()
 }
 override fun onComplicationRequest(request:ComplicationRequest,listener:ComplicationRequestListener){listener.onComplicationData(data(PetService.pixels))}
 override fun getPreviewData(type:ComplicationType):ComplicationData=data(null)
}
