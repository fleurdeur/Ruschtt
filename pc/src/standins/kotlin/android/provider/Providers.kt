package android.provider

import android.net.Uri

/**
 * Desktop stand-ins for the provider constants shared code imports.
 * Android supplies these from the platform; on the PC the content:// URIs
 * route through the desktop ContentResolver (file / DeskGallery paths).
 */
object MediaStore {
    object MediaColumns {
        const val _ID = "_id"
        const val DISPLAY_NAME = "_display_name"
        const val SIZE = "_size"
        const val MIME_TYPE = "mime_type"
        const val RELATIVE_PATH = "relative_path"
        const val IS_PENDING = "is_pending"
        const val DATE_ADDED = "date_added"
        const val DATE_MODIFIED = "date_modified"
    }

    object Images {
        object Media {
            @JvmField val EXTERNAL_CONTENT_URI: Uri = Uri.parse("content://media/external/images/media")
            const val DISPLAY_NAME = "_display_name"
            const val MIME_TYPE = "mime_type"
            const val RELATIVE_PATH = "relative_path"
        }

        object Thumbnails {
            const val MINI_KIND = 1
            fun getThumbnail(cr: android.content.ContentResolver, origId: Long, kind: Int, options: Any?): android.graphics.Bitmap? = null
        }
    }

    object Video {
        object Media {
            @JvmField val EXTERNAL_CONTENT_URI: Uri = Uri.parse("content://media/external/video/media")
            const val DISPLAY_NAME = "_display_name"
            const val MIME_TYPE = "mime_type"
            const val RELATIVE_PATH = "relative_path"
        }

        object Thumbnails {
            const val MINI_KIND = 1
            fun getThumbnail(cr: android.content.ContentResolver, origId: Long, kind: Int, options: Any?): android.graphics.Bitmap? = null
        }
    }

    object Audio {
        object Media {
            @JvmField val EXTERNAL_CONTENT_URI: Uri = Uri.parse("content://media/external/audio/media")
            const val DISPLAY_NAME = "_display_name"
            const val MIME_TYPE = "mime_type"
        }
    }
}

object OpenableColumns {
    const val DISPLAY_NAME = "_display_name"
    const val SIZE = "_size"
}

object Settings {
    const val ACTION_APPLICATION_DETAILS_SETTINGS = "android.settings.APPLICATION_DETAILS_SETTINGS"

    object Global {
        const val ANIMATOR_DURATION_SCALE = "animator_duration_scale"

        fun getUriFor(name: String): Uri = Uri.parse("content://settings/global/$name")

        fun getFloat(resolver: android.content.ContentResolver, name: String, def: Float): Float = def

        fun getInt(resolver: android.content.ContentResolver, name: String, def: Int): Int = def
    }
}
