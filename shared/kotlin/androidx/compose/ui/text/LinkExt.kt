package androidx.compose.ui.text

/**
 * Link annotation helpers. Android's text builder has pushLink/withLink as
 * members; the desktop builder does not, so shared call sites go through
 * these (members win where they exist). Click handling stays with the
 * platform text layout where available.
 */
@Suppress("EXTENSION_SHADOWED_BY_MEMBER")
fun AnnotatedString.Builder.pushLink(link: LinkAnnotation) {
    val url = when (link) {
        is LinkAnnotation.Clickable -> link.tag
        is LinkAnnotation.Url -> link.url
        else -> ""
    }
    addStringAnnotation("LINK", url, length, length)
}

@Suppress("EXTENSION_SHADOWED_BY_MEMBER")
fun AnnotatedString.Builder.withLink(link: LinkAnnotation, block: AnnotatedString.Builder.() -> Unit): AnnotatedString.Builder {
    val start = length
    block()
    val url = when (link) {
        is LinkAnnotation.Clickable -> link.tag
        is LinkAnnotation.Url -> link.url
        else -> ""
    }
    addStringAnnotation("LINK", url, start, length)
    return this
}

@Suppress("EXTENSION_SHADOWED_BY_MEMBER")
fun AnnotatedString.Builder.addLink(link: LinkAnnotation, start: Int, end: Int) {
    val url = when (link) {
        is LinkAnnotation.Clickable -> link.tag
        is LinkAnnotation.Url -> link.url
        else -> ""
    }
    addStringAnnotation("LINK", url, start, end)
}
