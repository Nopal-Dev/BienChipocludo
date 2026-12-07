package mx.nopal.bienchipocludo

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Un video de YouTube, con lo necesario para pintar su tarjeta. */
data class Video(
    val id: String,
    val titulo: String,
    val canal: String,
    val miniatura: String,
    val duracion: String = "",
    val enVivo: Boolean = false,
) {
    fun aJson(): JSONObject = JSONObject()
        .put("id", id).put("titulo", titulo).put("canal", canal)
        .put("mini", miniatura).put("dur", duracion).put("vivo", enVivo)

    companion object {
        fun deJson(o: JSONObject) = Video(
            o.getString("id"), o.optString("titulo"), o.optString("canal"),
            o.optString("mini"), o.optString("dur"), o.optBoolean("vivo"),
        )
    }
}

/** Una página de resultados y el token para pedir la siguiente (null si ya no hay más). */
class PaginaVideos(val videos: List<Video>, val siguiente: String?)

/**
 * Cliente mínimo de la YouTube Data API v3 (búsqueda y tendencias de México).
 * Llamar desde un hilo de fondo. Cuota gratis: 10,000 unidades al día;
 * una búsqueda cuesta ~101 y una página de tendencias ~1.
 */
class YouTubeApi(private val clave: String) {

    private val base = "https://www.googleapis.com/youtube/v3/"

    /** Tendencias de México (solo videos que se pueden reproducir dentro de otra app). */
    fun tendencias(token: String? = null): PaginaVideos {
        val o = pedir(
            "videos", mapOf(
                "part" to "snippet,contentDetails,status",
                "chart" to "mostPopular",
                "regionCode" to "MX",
                "hl" to "es_419",
                "maxResults" to "24",
                "pageToken" to token,
            )
        )
        val videos = o.optJSONArray("items").objetos()
            .filter { it.optJSONObject("status")?.optBoolean("embeddable", true) != false }
            .map(::videoDeItem)
        return PaginaVideos(videos, o.optString("nextPageToken").ifBlank { null })
    }

    fun buscar(texto: String, token: String? = null): PaginaVideos {
        val o = pedir(
            "search", mapOf(
                "part" to "snippet",
                "q" to texto,
                "type" to "video",
                "videoEmbeddable" to "true",
                "regionCode" to "MX",
                "relevanceLanguage" to "es",
                "maxResults" to "24",
                "pageToken" to token,
            )
        )
        val ids = o.optJSONArray("items").objetos()
            .mapNotNull { it.optJSONObject("id")?.optString("videoId")?.ifBlank { null } }
        return PaginaVideos(detalles(ids), o.optString("nextPageToken").ifBlank { null })
    }

    /** La búsqueda no trae duración: se piden los detalles de esos videos (cuesta 1 unidad). */
    private fun detalles(ids: List<String>): List<Video> {
        if (ids.isEmpty()) return emptyList()
        val o = pedir("videos", mapOf("part" to "snippet,contentDetails", "id" to ids.joinToString(","), "hl" to "es_419"))
        val porId = o.optJSONArray("items").objetos().map(::videoDeItem).associateBy { it.id }
        return ids.mapNotNull { porId[it] }
    }

    private fun videoDeItem(it: JSONObject): Video {
        val sn = it.optJSONObject("snippet") ?: JSONObject()
        val minis = sn.optJSONObject("thumbnails")
        val mini = listOf("medium", "high", "default")
            .firstNotNullOfOrNull { k -> minis?.optJSONObject(k)?.optString("url")?.ifBlank { null } }.orEmpty()
        val titulo = sn.optJSONObject("localized")?.optString("title")?.ifBlank { null } ?: sn.optString("title")
        return Video(
            id = it.optString("id"),
            titulo = titulo,
            canal = sn.optString("channelTitle"),
            miniatura = mini,
            duracion = duracionLegible(it.optJSONObject("contentDetails")?.optString("duration").orEmpty()),
            enVivo = sn.optString("liveBroadcastContent") == "live",
        )
    }

    private fun pedir(recurso: String, parametros: Map<String, String?>): JSONObject {
        val consulta = (parametros + ("key" to clave))
            .filterValues { !it.isNullOrBlank() }
            .entries.joinToString("&") { (k, v) -> k + "=" + URLEncoder.encode(v, "UTF-8") }
        val con = URL(base + recurso + "?" + consulta).openConnection() as HttpURLConnection
        con.connectTimeout = 8000
        con.readTimeout = 8000
        con.setRequestProperty("User-Agent", Fuentes.AGENTE)
        try {
            val codigo = con.responseCode
            val cuerpo = (if (codigo in 200..299) con.inputStream else con.errorStream)
                ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (codigo !in 200..299) throw IOException(mensajeDeError(codigo, cuerpo))
            return JSONObject(cuerpo)
        } finally {
            con.disconnect()
        }
    }

    private fun mensajeDeError(codigo: Int, cuerpo: String): String {
        val razon = try {
            JSONObject(cuerpo).getJSONObject("error").getJSONArray("errors").getJSONObject(0).optString("reason")
        } catch (_: Exception) { "" }
        return when (razon) {
            "quotaExceeded", "dailyLimitExceeded" -> "Ya se acabó la cuota de hoy de tu clave de YouTube. Se reinicia en la madrugada."
            "keyInvalid", "badRequest" -> "La clave de YouTube no es válida. Revísala en 🔑."
            "accessNotConfigured" -> "Activa \"YouTube Data API v3\" en el proyecto de Google Cloud de tu clave."
            else -> "YouTube respondió HTTP $codigo ${razon}".trim()
        }
    }

    companion object {
        /** "PT1H2M3S" -> "1:02:03" ; "PT4M5S" -> "4:05". */
        fun duracionLegible(iso: String): String {
            val m = Regex("""P(?:(\d+)D)?T?(?:(\d+)H)?(?:(\d+)M)?(?:(\d+)S)?""").matchEntire(iso) ?: return ""
            val (d, h, min, s) = m.destructured
            val horas = (d.toIntOrNull() ?: 0) * 24 + (h.toIntOrNull() ?: 0)
            val minutos = min.toIntOrNull() ?: 0
            val segundos = s.toIntOrNull() ?: 0
            if (horas == 0 && minutos == 0 && segundos == 0) return ""
            return if (horas > 0) "%d:%02d:%02d".format(horas, minutos, segundos)
            else "%d:%02d".format(minutos, segundos)
        }
    }
}

private fun JSONArray?.objetos(): List<JSONObject> =
    if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }
