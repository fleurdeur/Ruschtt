package android.graphics.drawable

import android.graphics.Canvas

open class Drawable {
    open fun setBounds(left: Int, top: Int, right: Int, bottom: Int) {}
    open fun draw(canvas: Canvas) {}
}
