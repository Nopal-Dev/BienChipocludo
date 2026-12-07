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
    /** Video vertical corto (Shorts): se reproduce en el reproductor vertical. */
    val esShort: Boolean = false,
) {
    fun aJson(): JSONObject = JSONObject()
        .put("id", id).put("titulo", titulo).put("canal", canal)
        .put("mini", miniatura).put("dur", duracion).put("vivo", enVivo)
        .put("canalId", canalId).put("short", esShort)

    companion object {
        fun deJson(o: JSONObject) = Video(
            o.getString("id"), o.optString("titulo"), o.optString("canal"),
            o.optString("mini"), o.optString("dur"), o.optBoolean("vivo"),
            o.optString("canalId"), esShort = o.optBoolean("short"),
        )
    }
}

/** Un canal de YouTube que sigues. [id] puede venir vacío si solo se conoce el @usuario. */
data class CanalYt(val id: String, val nombre: String, val usuario: String = "", val avatar: String = "") {
    fun aJson(): JSONObject = JSONObject().put("id", id).put("nombre", nombre).put("usuario", usuario).put("avatar", avatar)

    companion object {
        fun deJson(o: JSONObject) = CanalYt(o.optString("id"), o.optString("nombre"), o.optString("usuario"), o.optString("avatar"))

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

    /** Últimos videos de un canal; los Shorts vienen marcados con [Video.esShort]. */
    fun videosDeCanal(canalId: String): List<Video> {
        val xml = descargar("https://www.youtube.com/feeds/videos.xml?channel_id=$canalId")
        return xml.split("<entry>").drop(1).mapNotNull { e ->
            val id = etiqueta(e, "yt:videoId") ?: return@mapNotNull null
            val enlace = Regex("""<link rel="alternate" href="([^"]+)"""").find(e)?.groupValues?.get(1).orEmpty()
            val esShort = "/shorts/" in enlace
            Video(
                id = id,
                titulo = etiqueta(e, "title").orEmpty(),
                canal = etiqueta(e, "name").orEmpty(),
                miniatura = "https://i.ytimg.com/vi/$id/" + if (esShort) "hqdefault.jpg" else "mqdefault.jpg",
                esShort = esShort,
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
class YouTubeApi(private val clave: String, private val token: String? = null) {

    /** Tus suscripciones (necesita sesión). Las más relevantes primero, hasta [maximo]. */
    fun suscripciones(maximo: Int = 50): List<CanalYt> {
        val res = mutableListOf<CanalYt>()
        var pagina: String? = null
        do {
            val o = pedir(
                "subscriptions", mapOf(
                    "part" to "snippet", "mine" to "true", "order" to "relevance",
                    "maxResults" to "50", "pageToken" to pagina,
                )
            )
            o.optJSONArray("items").objetos().forEach { s ->
                val sn = s.optJSONObject("snippet") ?: return@forEach
                val id = sn.optJSONObject("resourceId")?.optString("channelId").orEmpty()
                val avatar = sn.optJSONObject("thumbnails")?.let { t ->
                    listOf("medium", "high", "default").firstNotNullOfOrNull { k -> t.optJSONObject(k)?.optString("url")?.ifBlank { null } }
                }.orEmpty()
                if (id.isNotBlank()) res += CanalYt(id, sn.optString("title"), avatar = avatar)
            }
            pagina = o.optString("nextPageToken").ifBlank { null }
        } while (pagina != null && res.size < maximo)
        return res.take(maximo)
    }

    /** Videos a los que les diste 👍 (necesita sesión). */
    fun meGusta(pagina: String? = null): PaginaVideos {
        val o = pedir(
            "videos", mapOf(
                "part" to "snippet,contentDetails", "myRating" to "like",
                "maxResults" to "24", "pageToken" to pagina, "hl" to "es_419",
            )
        )
        return PaginaVideos(o.optJSONArray("items").objetos().map(::videoDeItem), o.optString("nextPageToken").ifBlank { null })
    }

    /** Tu canal / cuenta: ID, nombre y foto (necesita sesión). Null si la cuenta no tiene canal. */
    fun miPerfil(): CanalYt? {
        val o = pedir("channels", mapOf("part" to "snippet", "mine" to "true"))
        val item = o.optJSONArray("items").objetos().firstOrNull() ?: return null
        val sn = item.optJSONObject("snippet")
        val avatar = sn?.optJSONObject("thumbnails")?.let { t ->
            listOf("medium", "default").firstNotNullOfOrNull { k -> t.optJSONObject(k)?.optString("url")?.ifBlank { null } }
        }.orEmpty()
        return CanalYt(item.optString("id"), sn?.optString("title").orEmpty(), avatar = avatar)
    }

    /**
     * Shorts recientes de varios canales. Usa la lista automática de Shorts de cada canal
     * ("UUSH…", 1 unidad por canal); si YouTube no la da, toma de las subidas los de ≤ 60 s.
     */
    fun shortsDeCanales(ids: List<String>, porCanal: Int = 4): List<Video> {
        var algunaLista = false
        val res = ids.flatMap { id ->
            try {
                val o = pedir(
                    "playlistItems", mapOf(
                        "part" to "snippet,contentDetails",
                        "playlistId" to "UUSH" + id.removePrefix("UC"),
                        "maxResults" to porCanal.toString(),
                    )
                )
                algunaLista = true
                o.optJSONArray("items").objetos().mapNotNull { it -> itemDeLista(it, id, esShort = true) }
            } catch (e: IOException) {
                if (e.message?.contains("cuota") == true || e.message?.contains("clave") == true) throw e
                emptyList()   // canal sin Shorts
            }
        }
        if (res.isNotEmpty() || algunaLista) return res
        // Plan B: subidas normales filtradas por duración.
        return videosDeCanales(ids, porCanal = 10, soloShorts = true)
    }

    private fun itemDeLista(it: JSONObject, canalId: String, esShort: Boolean): Video? {
        val sn = it.optJSONObject("snippet") ?: return null
        val vid = sn.optJSONObject("resourceId")?.optString("videoId")?.ifBlank { null } ?: return null
        if (sn.optString("title") == "Private video" || sn.optString("title") == "Deleted video") return null
        return Video(
            id = vid,
            titulo = sn.optString("title"),
            canal = sn.optString("videoOwnerChannelTitle").ifBlank { sn.optString("channelTitle") },
            miniatura = "https://i.ytimg.com/vi/$vid/" + if (esShort) "hqdefault.jpg" else "mqdefault.jpg",
            canalId = canalId,
            publicado = it.optJSONObject("contentDetails")?.optString("videoPublishedAt")?.ifBlank { null }
                ?: sn.optString("publishedAt"),
            esShort = esShort,
        )
    }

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

    /** Canal a partir de su @usuario, link o ID (1 unidad). */
    fun resolverCanal(texto: String): CanalYt {
        val t = texto.trim()
        val id = Regex("""UC[\w-]{22}""").find(t)?.value
        val usuario = t.substringAfter("youtube.com/", t).removePrefix("@").substringBefore('/').substringBefore('?').trim()
        val o = pedir(
            "channels",
            if (id != null) mapOf("part" to "snippet", "id" to id)
            else mapOf("part" to "snippet", "forHandle" to "@$usuario"),
        )
        val item = o.optJSONArray("items").objetos().firstOrNull()
            ?: throw IOException(if (id != null) "No encontré ese canal" else "No encontré el canal @$usuario")
        val sn = item.optJSONObject("snippet")
        val avatar = sn?.optJSONObject("thumbnails")?.let { th ->
            listOf("medium", "default").firstNotNullOfOrNull { k -> th.optJSONObject(k)?.optString("url")?.ifBlank { null } }
        }.orEmpty()
        return CanalYt(item.optString("id"), sn?.optString("title").orEmpty(), if (id == null) usuario else "", avatar)
    }

    /**
     * Últimos videos de varios canales usando su lista de "subidas" (1 unidad por canal
     * + 1 por cada 50 videos para la duración). Quita los Shorts (60 s o menos).
     */
    fun videosDeCanales(ids: List<String>, porCanal: Int = 12, soloShorts: Boolean = false): List<Video> {
        val basicos = ids.flatMap { id ->
            try {
                val o = pedir(
                    "playlistItems", mapOf(
                        "part" to "snippet,contentDetails",
                        "playlistId" to "UU" + id.removePrefix("UC"),
                        "maxResults" to porCanal.toString(),
                    )
                )
                o.optJSONArray("items").objetos().mapNotNull { it ->
                    val sn = it.optJSONObject("snippet") ?: return@mapNotNull null
                    val vid = sn.optJSONObject("resourceId")?.optString("videoId")?.ifBlank { null } ?: return@mapNotNull null
                    Video(
                        id = vid,
                        titulo = sn.optString("title"),
                        canal = sn.optString("videoOwnerChannelTitle").ifBlank { sn.optString("channelTitle") },
                        miniatura = "https://i.ytimg.com/vi/$vid/mqdefault.jpg",
                        canalId = id,
                        publicado = it.optJSONObject("contentDetails")?.optString("videoPublishedAt")
                            ?.ifBlank { null } ?: sn.optString("publishedAt"),
                    )
                }
            } catch (e: IOException) {
                if (e.message?.contains("cuota") == true || e.message?.contains("clave") == true) throw e
                emptyList()   // canal sin videos o borrado: se salta
            }
        }
        // Duraciones (y quitar Shorts / privados), de 50 en 50.
        val duraciones = HashMap<String, String>()
        val segundos = HashMap<String, Int>()
        val vivos = HashSet<String>()
        basicos.map { it.id }.distinct().chunked(50).forEach { grupo ->
            val o = pedir("videos", mapOf("part" to "contentDetails,snippet", "id" to grupo.joinToString(",")))
            o.optJSONArray("items").objetos().forEach { v ->
                val iso = v.optJSONObject("contentDetails")?.optString("duration").orEmpty()
                duraciones[v.optString("id")] = duracionLegible(iso)
                segundos[v.optString("id")] = segundosDe(iso)
                if (v.optJSONObject("snippet")?.optString("liveBroadcastContent") == "live") vivos += v.optString("id")
            }
        }
        return basicos
            .filter { it.id in duraciones }                       // existe y es público
            .filter {
                val s = segundos[it.id] ?: 0
                if (soloShorts) it.id !in vivos && s in 1..60 else it.id in vivos || s > 60
            }
            .map {
                if (soloShorts) it.copy(esShort = true, miniatura = "https://i.ytimg.com/vi/${it.id}/hqdefault.jpg")
                else it.copy(duracion = duraciones[it.id].orEmpty(), enVivo = it.id in vivos)
            }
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
        // Con sesión se usa el token; si no, la clave de API.
        val consulta = (if (token != null) parametros else parametros + ("key" to clave))
            .filterValues { !it.isNullOrBlank() }
            .entries.joinToString("&") { (k, v) -> k + "=" + URLEncoder.encode(v, "UTF-8") }
        val con = URL(base + recurso + "?" + consulta).openConnection() as HttpURLConnection
        con.connectTimeout = 8000
        con.readTimeout = 8000
        con.setRequestProperty("User-Agent", Fuentes.AGENTE)
        if (token != null) con.setRequestProperty("Authorization", "Bearer $token")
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
        fun segundosDe(iso: String): Int {
            val m = Regex("""P(?:(\d+)D)?T?(?:(\d+)H)?(?:(\d+)M)?(?:(\d+)S)?""").matchEntire(iso) ?: return 0
            val (d, h, min, s) = m.destructured
            return ((d.toIntOrNull() ?: 0) * 24 + (h.toIntOrNull() ?: 0)) * 3600 +
                (min.toIntOrNull() ?: 0) * 60 + (s.toIntOrNull() ?: 0)
        }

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
