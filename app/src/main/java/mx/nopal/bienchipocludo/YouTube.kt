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
    val canalId: String = "",
    /** Fecha de publicación (ISO 8601), solo para ordenar "Mis canales". */
    val publicado: String = "",
) {
    fun aJson(): JSONObject = JSONObject()
        .put("id", id).put("titulo", titulo).put("canal", canal)
        .put("mini", miniatura).put("dur", duracion).put("vivo", enVivo)
        .put("canalId", canalId)

    companion object {
        fun deJson(o: JSONObject) = Video(
            o.getString("id"), o.optString("titulo"), o.optString("canal"),
            o.optString("mini"), o.optString("dur"), o.optBoolean("vivo"),
            o.optString("canalId"),
        )
    }
}

/** Un canal de YouTube que sigues. [id] puede venir vacío si solo se conoce el @usuario. */
data class CanalYt(val id: String, val nombre: String, val usuario: String = "") {
    fun aJson(): JSONObject = JSONObject().put("id", id).put("nombre", nombre).put("usuario", usuario)

    companion object {
        fun deJson(o: JSONObject) = CanalYt(o.optString("id"), o.optString("nombre"), o.optString("usuario"))

        /** Canales mexicanos que vienen de fábrica en "Mis canales". */
        val DE_FABRICA = listOf(
            CanalYt("UCFxHplbcoJK9m70c4VyTIxg", "MILENIO", "milenio"),
            CanalYt("", "N+", "nmas"),
            CanalYt("UCUP6qv-_EIL0hwTsJaKYnvw", "Azteca Noticias", "aztecanoticias"),
            CanalYt("", "Imagen Noticias", "imagennoticias"),
            CanalYt("", "Uno TV", "unotv"),
            CanalYt("UCo1nfa1JKNqtcUyLjLwTiIw", "Multimedios"),
            CanalYt("UCTIyEyDNHPrwVFPhpi5dm0A", "TUDN México", "tudnmexico"),
            CanalYt("UC3D3rXIt1zy-TC_wJ3V8Z_w", "Selección Nacional de México"),
            CanalYt("UCq49Dchmdahq2tS9TJCv7XQ", "TV Azteca Novelas y Series", "aztecanovelas"),
            CanalYt("", "Luisito Comunica", "luisitocomunica"),
            CanalYt("UCQZfFRohQ7UX-0CdXl-6pwQ", "Kimberly Loaiza"),
        )
    }
}

/**
 * Lo que se puede hacer SIN clave de API: los feeds públicos (RSS) que YouTube da para
 * cada canal, con sus ~15 videos más recientes. Llamar desde un hilo de fondo.
 */
object FeedsYouTube {

    private val ID_CANAL = Regex("""UC[\w-]{22}""")
    private const val NAVEGADOR =
        "Mozilla/5.0 (Linux; Android 9; AFTMM) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36"

    /** Últimos videos (sin Shorts) de un canal. */
    fun videosDeCanal(canalId: String): List<Video> {
        val xml = descargar("https://www.youtube.com/feeds/videos.xml?channel_id=$canalId")
        return xml.split("<entry>").drop(1).mapNotNull { e ->
            val id = etiqueta(e, "yt:videoId") ?: return@mapNotNull null
            val enlace = Regex("""<link rel="alternate" href="([^"]+)"""").find(e)?.groupValues?.get(1).orEmpty()
            if ("/shorts/" in enlace) return@mapNotNull null   // los Shorts son verticales: se ven feo en la tele
            Video(
                id = id,
                titulo = etiqueta(e, "title").orEmpty(),
                canal = etiqueta(e, "name").orEmpty(),
                miniatura = "https://i.ytimg.com/vi/$id/mqdefault.jpg",
                canalId = etiqueta(e, "yt:channelId") ?: canalId,
                publicado = etiqueta(e, "published").orEmpty(),
            )
        }
    }

    /**
     * Convierte lo que escribiste ("@luisitocomunica", un link del canal o un ID "UC…")
     * en un canal con su ID. Para los @usuario lee la página pública del canal.
     */
    fun resolver(texto: String): CanalYt {
        val t = texto.trim()
        ID_CANAL.find(t)?.let { m ->
            val id = m.value
            val nombre = try {
                etiqueta(descargar("https://www.youtube.com/feeds/videos.xml?channel_id=$id").substringBefore("<entry>"), "title")
            } catch (_: Exception) { null }
            return CanalYt(id, nombre ?: id)
        }
        val usuario = t.substringAfter("youtube.com/", t).removePrefix("@").substringBefore('/').substringBefore('?').trim()
        require(usuario.isNotBlank()) { "Escribe el @usuario del canal" }
        val html = descargar("https://www.youtube.com/@$usuario")
        val id = Regex("""<link rel="canonical" href="https://www\.youtube\.com/channel/(UC[\w-]{22})"""").find(html)?.groupValues?.get(1)
            ?: Regex("""\"externalId\":\"(UC[\w-]{22})\"""").find(html)?.groupValues?.get(1)
            ?: throw IOException("No encontré el canal @$usuario")
        val nombre = Regex("""<meta property="og:title" content="([^"]+)"""").find(html)?.groupValues?.get(1)
        return CanalYt(id, nombre?.let(::desescapar) ?: "@$usuario", usuario)
    }

    private fun etiqueta(xml: String, nombre: String): String? =
        Regex("<$nombre>(.*?)</$nombre>", RegexOption.DOT_MATCHES_ALL).find(xml)?.groupValues?.get(1)?.let(::desescapar)

    private fun desescapar(s: String) = s
        .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
        .replace("&#39;", "'").replace("&apos;", "'").replace("&amp;", "&")

    private fun descargar(direccion: String): String {
        val con = URL(direccion).openConnection() as HttpURLConnection
        con.connectTimeout = 8000
        con.readTimeout = 8000
        con.instanceFollowRedirects = true
        con.setRequestProperty("User-Agent", NAVEGADOR)
        con.setRequestProperty("Accept-Language", "es-MX,es;q=0.9")
        try {
            val codigo = con.responseCode
            if (codigo !in 200..299) throw IOException("YouTube respondió HTTP $codigo")
            return con.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            con.disconnect()
        }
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
            canalId = sn.optString("channelId"),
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
