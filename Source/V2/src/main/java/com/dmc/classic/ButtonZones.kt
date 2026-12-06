package com.dmc.classic

/** Touch geometry in the same 480-unit coordinate space as the LCD renderer. */
object ButtonZones {
 private const val SIZE=480f
 private const val CENTER=SIZE/2f
 private const val HALF_LCD=128f
 private const val LEFT=CENTER-HALF_LCD
 private const val RIGHT=CENTER+HALF_LCD
 private const val TOP=LEFT
 private const val BOTTOM=RIGHT
 @JvmStatic fun pinAt(x:Float,y:Float):Int = when {
  x<0f || x>=SIZE || y<0f || y>=SIZE -> -1
  y>=TOP && y<BOTTOM && x<LEFT -> 2
  y>=TOP && y<BOTTOM && x>=RIGHT -> 1
  y>=BOTTOM && x>=LEFT && x<RIGHT -> 0
  else -> -1
 }
}
