package dev.omnihub.thor.core

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** "12 GB": binary units with the familiar names, as OmniHub shows them. */
fun formatBytes(n: Long): String {
    val units = arrayOf("B", "KB", "MB", "GB", "TB")
    var v = n.toDouble()
    var u = 0
    while (v >= 1024 && u < units.size - 1) {
        v /= 1024
        u++
    }
    return if (u == 0) "$n B" else String.format(Locale.US, if (v < 10) "%.1f %s" else "%.0f %s", v, units[u])
}

fun formatDate(ms: Long): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(ms))

fun count(n: Int, word: String): String = if (n == 1) "1 $word" else "$n ${word}s"
