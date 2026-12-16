package app.absentmotion.platform

import android.content.Context
import java.awt.Desktop
import java.net.URI

fun openExternalUrl(context: Context, url: String) {
    runCatching {
        if (Desktop.isDesktopSupported()) Desktop.getDesktop().browse(URI(url))
    }
}
