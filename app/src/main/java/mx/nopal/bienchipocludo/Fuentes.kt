package mx.nopal.bienchipocludo

import org.json.JSONArray
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.text.Normalizer

/** Un canal, venga de la antena (HDHomeRun) o de internet (lista M3U). */
data class Canal(
    val numero: String,
    val nombre: String,
    val url: String,
    val grupo: String,
    val antena: Boolean,
    val logo: String? = null,
    /** Palabras para reconocer este canal en la antena (solo tarjetas "antena:"). */
    val claves: List<String> = emptyList(),
    /** URLs de respaldo, en el orden en que deben probarse si falla la principal. */
    val alternativas: List<String> = emptyList(),
) {
    /** Tarjeta de un canal que solo existe por antena y no se encontró en el sintonizador. */
    val soloAntena: Boolean get() = url.startsWith("antena:") && alternativas.isEmpty()
}

/** Quita acentos y pasa a minúsculas, para buscar y comparar nombres. */
private val MARCAS_ACENTO = Regex("\\p{Mn}+")

fun normalizar(texto: String): String =
    Normalizer.normalize(texto, Normalizer.Form.NFD)
        .replace(MARCAS_ACENTO, "")
        .lowercase()
        .trim()

/** Une nombres equivalentes de distintas listas (p. ej. "Canal 5" y "Canal 5 (Mexico)"). */
private fun claveNombreCanal(nombre: String): String =
    normalizar(nombre)
        .removeSuffix(" (internet)")
        .removeSuffix(" (mexico)")

/** Todo lo que tiene que ver con conseguir la lista de canales. Llamar desde un hilo de fondo. */
object Fuentes {

    const val AGENTE = "BienChipocludo/1.0 (Android TV)"

    fun abrir(direccion: String, tiempoMs: Int = 8000): HttpURLConnection {
        val con = URL(direccion).openConnection() as HttpURLConnection
        con.connectTimeout = tiempoMs
        con.readTimeout = tiempoMs
        con.instanceFollowRedirects = true
        con.setRequestProperty("User-Agent", AGENTE)
        return con
    }

    fun descargarTexto(direccion: String, tiempoMs: Int = 8000): String {
        val con = abrir(direccion, tiempoMs)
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

    /**
     * Junta antena + internet:
     * - Las tarjetas "antena:" se cambian por el canal real del sintonizador si lo encuentra
     *   (con su logo bonito); si no, se quedan como tarjeta informativa.
     * - A los canales de antena sin logo les busca uno en la lista de internet por nombre.
     */
    fun combinar(antena: List<Canal>, internet: List<Canal>): List<Canal> {
        // Nombres y claves normalizados una sola vez: con cientos de canales, normalizar
        // dentro de los ciclos hacía que la Fire TV se trabara al cargar.
        val nombreAntena = antena.map { claveNombreCanal(it.nombre) }
        // Quita el sufijo que identifica las variantes online del mismo canal.
        val nombreInternet = internet.map { claveNombreCanal(it.nombre) }
        val clavesInternet = internet.map { c -> c.claves.filter { it.isNotBlank() }.map { normalizar(it) } }

        fun coincide(a: Int, t: Int): Boolean {
            val tarjeta = internet[t]
            if (antena[a].numero == tarjeta.numero && tarjeta.numero.contains('.')) return true
            val n = nombreAntena[a]
            if (clavesInternet[t].any { n.contains(it) }) return true
            return n == nombreInternet[t]
        }

        val resultado = mutableListOf<Canal>()
        val nombreResultado = mutableListOf<String>()
        // "antena|nombre" -> posición del primer canal (que no sea tarjeta solo-antena) con ese nombre.
        val indice = HashMap<String, Int>()

        fun agregar(c: Canal, nombre: String) {
            indice.putIfAbsent("${c.antena}|$nombre", resultado.size)
            resultado += c
            nombreResultado += nombre
        }

        for (a in antena.indices) {
            val pareja = internet.indices.firstOrNull { coincide(a, it) }
            val base = antena[a]
            if (pareja != null && base.logo == null) {
                val p = internet[pareja]
                agregar(base.copy(logo = p.logo, nombre = p.nombre), nombreInternet[pareja])
            } else {
                agregar(base, nombreAntena[a])
            }
        }

        for (t in internet.indices) {
            val c = internet[t]
            if (c.soloAntena) {
                if (antena.indices.any { coincide(it, t) }) continue
                val clave = "${c.antena}|${nombreInternet[t]}"
                if (clave !in indice) agregar(c, nombreInternet[t])
                continue
            }
            val existente = indice["${c.antena}|${nombreInternet[t]}"]
            if (existente != null) {
                val base = resultado[existente]
                resultado[existente] = if (base.soloAntena) {
                    // Sustituye el marcador sin URL por la señal online encontrada en otra lista.
                    c.copy(
                        numero = base.numero,
                        nombre = base.nombre,
                        logo = base.logo ?: c.logo,
                        grupo = base.grupo,
                        claves = base.claves,
                        alternativas = c.alternativas.distinct().filter { it != c.url },
                    )
                } else {
                    base.copy(
                        alternativas = (base.alternativas + c.url + c.alternativas)
                            .filter { it != base.url }.distinct()
                    )
                }
            } else {
                agregar(c, nombreInternet[t])
            }
        }
        return resultado
    }

    // ---------------------------------------------------------------- Internet (M3U)

    private val atributo = Regex("""([A-Za-z0-9_-]+)="([^"]*)"""")

    /**
     * Lee una lista M3U/M3U8 del tipo:
     *   #EXTINF:-1 tvg-chno="22.1" tvg-logo="..." group-title="Cultura",Canal 22
     *   https://.../playlist.m3u8
     * Los canales sin tvg-chno se numeran desde [numeroInicial].
     */
    fun leerM3u(texto: String, numeroInicial: Int): List<Canal> {
        val res = mutableListOf<Canal>()
        var nombre: String? = null
        var mapa: Map<String, String> = emptyMap()
        var alternativas = mutableListOf<String>()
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
                    mapa = atributo.findAll(attrs)
                        .associate { it.groupValues[1].lowercase() to it.groupValues[2] }
                    alternativas = mutableListOf()
                }
                linea.startsWith("#BC-TRY:", ignoreCase = true) -> {
                    linea.substringAfter(':').trim().takeIf { it.startsWith("http", ignoreCase = true) }
                        ?.let { alternativas += it }
                }
                linea.startsWith("#") -> Unit
                else -> {
                    val n = nombre
                    if (n != null) {
                        val chno = mapa["tvg-chno"]
                        val numero = if (!chno.isNullOrBlank()) chno else (siguiente++).toString()
                        // Si la entrada es una tarjeta informativa de antena pero trae #BC-TRY,
                        // la primera alternativa debe convertirse en la señal principal de Internet.
                        // De lo contrario MainActivity la clasifica como soloAntena y bloquea el OK.
                        val urlPrincipal = if (linea.startsWith("antena:", ignoreCase = true) && alternativas.isNotEmpty()) {
                            alternativas.first()
                        } else linea
                        val fuentesRespaldo = if (urlPrincipal != linea) alternativas.drop(1) else alternativas
                        res += Canal(
                            numero = numero,
                            nombre = n.ifBlank { "Canal" },
                            url = urlPrincipal,
                            grupo = mapa["group-title"].orEmpty().ifBlank { "Internet" },
                            antena = false,
                            logo = mapa["tvg-logo"]?.takeIf { it.isNotBlank() },
                            claves = mapa["antena-claves"].orEmpty().split('|').filter { it.isNotBlank() },
                            alternativas = fuentesRespaldo.distinct().filter { it != urlPrincipal },
                        )
                    }
                    nombre = null
                    mapa = emptyMap()
                    alternativas = mutableListOf()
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
