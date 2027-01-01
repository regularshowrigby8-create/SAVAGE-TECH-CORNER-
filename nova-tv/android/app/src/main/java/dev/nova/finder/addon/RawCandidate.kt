package dev.nova.finder.addon

/** Addon lane candidate: no origin (the base *is* the origin) and no rawHtml. */
data class RawCandidate(
    val url: String,
    val kind: Kind,
    val replay: Map<String, String>,
    val page: String,
) {
    enum class Kind { HLS, DASH, MP4, WEBM }
}

/** Write-then-rename so a kill mid-write cannot leave a half pool behind. */
internal fun atomicWrite(file: java.io.File, text: String) {
    file.parentFile?.mkdirs()
    val tmp = java.io.File(file.parentFile, file.name + ".tmp")
    tmp.writeText(text)
    if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
}
