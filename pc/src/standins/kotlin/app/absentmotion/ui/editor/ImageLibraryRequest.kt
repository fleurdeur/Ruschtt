package app.absentmotion.ui.editor

import android.content.Context
import coil3.network.NetworkHeaders
import coil3.network.httpHeaders
import coil3.request.ImageRequest
import coil3.request.crossfade

internal fun imageLibraryRequest(context: Context, url: String, headers: NetworkHeaders, crossfade: Boolean): ImageRequest =
    ImageRequest.Builder(coil3.PlatformContext.INSTANCE).data(url).httpHeaders(headers).crossfade(crossfade).build()
