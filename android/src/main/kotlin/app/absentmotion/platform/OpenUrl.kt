package app.absentmotion.platform

import android.content.Context
import android.content.Intent
import android.net.Uri

fun openExternalUrl(context: Context, url: String) {
    runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }
}
