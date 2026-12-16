package androidx.media3.effect

class Presentation(val width: Int, val height: Int, val layout: Int) {
    companion object {
        const val LAYOUT_SCALE_TO_FIT = 0
        const val LAYOUT_STRETCH_TO_FIT = 1
        const val LAYOUT_FIT_TO_CONTAINER = 2

        @JvmStatic fun createForWidthAndHeight(width: Int, height: Int, layout: Int): Presentation =
            Presentation(width, height, layout)
    }
}

class ScaleAndRotateTransformation(val degrees: Float) {
    class Builder {
        private var degrees = 0f
        fun setRotationDegrees(degrees: Float): Builder = apply { this.degrees = degrees }
        fun build(): ScaleAndRotateTransformation = ScaleAndRotateTransformation(degrees)
    }
}
