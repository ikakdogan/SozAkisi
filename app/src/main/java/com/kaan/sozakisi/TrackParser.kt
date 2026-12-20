package com.kaan.sozakisi

const val YOUTUBE_PACKAGE = "com.google.android.youtube"
const val YTMUSIC_PACKAGE = "com.google.android.apps.youtube.music"

val SUPPORTED_PLAYERS = setOf(SPOTIFY_PACKAGE, YOUTUBE_PACKAGE, YTMUSIC_PACKAGE)

fun playerName(pkg: String?): String? = when (pkg) {
    SPOTIFY_PACKAGE -> "Spotify"
    YOUTUBE_PACKAGE -> "YouTube"
    YTMUSIC_PACKAGE -> "YouTube Music"
    else -> null
}

data class Track(val title: String, val artist: String, val durationMs: Long, val toleranceMs: Long)

/**
 * Oynatıcıdan gelen başlık ve sanatçıyı söz aramaya uygun hale getirir.
 * YouTube'da başlık genelde "Sanatçı - Şarkı (Official Video)" olur, kanal adı da "SanatçıVEVO" vb.
 */
object TrackParser {

    private val noise = Regex(
        """\s*[(\[][^)\]]*(official|video|audio|lyrics?|visuali[sz]er|hd|4k|remaster|mv|m/v|clip|music)[^)\]]*[)\]]""",
        RegexOption.IGNORE_CASE
    )
    private val dash = Regex("""\s+[-–—]\s+""")

    fun parse(pkg: String?, title: String, artist: String, durationMs: Long): Track {
        val cleanArtist = artist
            .removeSuffix(" - Topic")
            .replace(Regex("VEVO$", RegexOption.IGNORE_CASE), "")
            .trim()
        if (pkg != YOUTUBE_PACKAGE) return Track(title, cleanArtist, durationMs, 15_000)

        var t = title.replace(noise, "")
            .replace(Regex("""\s*[|｜].*$"""), "")   // "Şarkı | Kanal" kuyruğunu at
            .replace(Regex("""#\S+"""), "")         // hashtag'ler
            .trim()
        var a = cleanArtist
        val m = dash.find(t)
        if (m != null) {
            a = t.substring(0, m.range.first).trim()
            t = t.substring(m.range.last + 1).trim()
        }
        t = t.trim('"', '“', '”', '\'', ' ')
        // Videoda giriş/son kısmı olabildiği için süre toleransı geniş
        return Track(t.ifBlank { title }, a.ifBlank { cleanArtist }, durationMs, 90_000)
    }
}
