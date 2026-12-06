package mx.nopal.bienchipocludo

import org.json.JSONArray
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Un canal, venga de la antena (HDHomeRun) o de internet (lista M3U). */
data class Canal(
    val numero: String,
    val nombre: String,
    val url: String,
    val grupo: String,
    val antena: Boolean,
)

/** Todo lo que tiene que ver con conseguir la lista de canales. Llamar desde un hilo de fondo. */
object Fuentes {

    private const val AGENTE = "BienChipocludo/1.0 (Android TV)"

    fun descargarTexto(direccion: String, tiempoMs: Int = 8000): String {
        val con = URL(direccion).openConnection() as HttpURLConnection
        con.connectTimeout = tiempoMs
        con.readTimeout = tiempoMs
        con.instanceFollowRedirects = true
        con.setRequestProperty("User-Agent", AGENTE)
        try {
            val codigo = con.responseCode
            if (codigo !in 200..299) throw IOException("HTTP $codigo")
            return con.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            con.disconnect()
        }
    }

    // ---------------------------------------------------------------- Antena

    /**
     * Busca sintonizadores HDHomeRun en tu red usando el servicio de SiliconDust
     * (encuentra los equipos que salen a internet por tu misma conexión).
     * Regresa las direcciones de su lineup.json.
     */
    fun buscarHdhomerun(): List<String> {
        val arr = JSONArray(descargarTexto("https://ipv4-api.hdhomerun.com/discover", 6000))
        val res = mutableListOf<String>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val lineup = o.optString("LineupURL", "")
            val ip = o.optString("LocalIP", "")
            val esSintonizador = o.has("DeviceID")
            when {
                lineup.isNotBlank() -> res += lineup
                esSintonizador && ip.isNotBlank() -> res += "http://$ip/lineup.json"
            }
        }
        return res
    }

    /** Convierte lo que escribió el usuario ("192.168.1.50" o una URL) en la dirección del lineup. */
    fun lineupDesdeIp(texto: String): String {
        val base = if (texto.startsWith("http", ignoreCase = true)) texto.trimEnd('/') else "http://$texto"
        return if (base.endsWith(".json")) base else "$base/lineup.json"
    }

    /** Lee los canales que el HDHomeRun tiene sintonizados. */
    fun canalesHdhomerun(lineupUrl: String, transcode: String): List<Canal> {
        val arr = JSONArray(descargarTexto(lineupUrl))
        val res = mutableListOf<Canal>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            if (o.optInt("DRM", 0) == 1) continue
            var url = o.optString("URL", "")
            if (url.isBlank()) continue
            if (transcode.isNotBlank()) {
                url += (if ('?' in url) "&" else "?") + "transcode=$transcode"
            }
            res += Canal(
                numero = o.optString("GuideNumber", "?"),
                nombre = o.optString("GuideName", "Canal"),
                url = url,
                grupo = "Antena",
                antena = true,
            )
        }
        return ordenar(res)
    }

    fun ordenar(lista: List<Canal>): List<Canal> =
        lista.sortedWith(compareBy<Canal>({ numeroMayor(it.numero) }, { numeroMenor(it.numero) }))

    private fun numeroMayor(n: String) = n.substringBefore('.').toIntOrNull() ?: Int.MAX_VALUE
    private fun numeroMenor(n: String) = n.substringAfter('.', "0").toIntOrNull() ?: 0

    // ---------------------------------------------------------------- Internet (M3U)

    private val atributo = Regex("""([A-Za-z0-9_-]+)="([^"]*)"""")

    /**
     * Lee una lista M3U/M3U8 del tipo:
     *   #EXTINF:-1 tvg-logo="..." group-title="Cultura",Canal 22
     *   https://.../playlist.m3u8
     * Los canales sin tvg-chno se numeran desde [numeroInicial].
     */
    fun leerM3u(texto: String, numeroInicial: Int): List<Canal> {
        val res = mutableListOf<Canal>()
        var nombre: String? = null
        var grupo = ""
        var chno: String? = null
        var siguiente = numeroInicial

        for (cruda in texto.lineSequence()) {
            val linea = cruda.trim().removePrefix("﻿")
            when {
                linea.isEmpty() -> Unit
                linea.startsWith("#EXTINF", ignoreCase = true) -> {
                    val cuerpo = linea.substringAfter(':', "")
                    val coma = comaFueraDeComillas(cuerpo)
                    val attrs = if (coma >= 0) cuerpo.substring(0, coma) else cuerpo
                    nombre = if (coma >= 0) cuerpo.substring(coma + 1).trim() else "Canal"
                    val mapa = atributo.findAll(attrs)
                        .associate { it.groupValues[1].lowercase() to it.groupValues[2] }
                    grupo = mapa["group-title"] ?: ""
                    chno = mapa["tvg-chno"]
                }
                linea.startsWith("#") -> Unit
                else -> {
                    val n = nombre
                    if (n != null) {
                        val c = chno
                        val numero = if (!c.isNullOrBlank()) c else (siguiente++).toString()
                        res += Canal(numero, n.ifBlank { "Canal" }, linea, grupo.ifBlank { "Internet" }, false)
                    }
                    nombre = null
                    grupo = ""
                    chno = null
                }
            }
        }
        return res
    }

    private fun comaFueraDeComillas(s: String): Int {
        var enComillas = false
        for (i in s.indices) {
            val c = s[i]
            if (c == '"') enComillas = !enComillas
            else if (c == ',' && !enComillas) return i
        }
        return -1
    }
}
