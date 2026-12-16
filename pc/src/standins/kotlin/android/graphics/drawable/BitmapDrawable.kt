package android.graphics.drawable

import android.content.res.Resources
import android.graphics.Bitmap

/** Desktop stand-in for android.graphics.drawable.BitmapDrawable. */
class BitmapDrawable(res: Resources?, val bitmap: Bitmap?) : Drawable()
