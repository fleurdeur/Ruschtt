package android.app

import android.content.Context
import android.view.Window

open class Activity : Context() {
    open val window: Window get() = Window()
    open fun recreate() {}

    companion object {
        const val RESULT_OK = -1
        const val RESULT_CANCELED = 0
    }
}
