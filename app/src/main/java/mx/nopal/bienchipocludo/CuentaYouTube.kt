package mx.nopal.bienchipocludo

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Inicio de sesión con Google al estilo tele (OAuth 2.0 para dispositivos de entrada
 * limitada), con varias cuentas: la app muestra un código, lo escribes en
 * google.com/device desde tu celular y la app recibe permiso de solo lectura.
 *
 * Necesita un "ID de cliente de OAuth" del tipo "TV y dispositivos de entrada limitada"
 * (secretos YOUTUBE_OAUTH_CLIENT_ID y YOUTUBE_OAUTH_CLIENT_SECRET al compilar).
 * Todas las llamadas de red: desde un hilo de fondo.
 */
class CuentaYouTube(private val prefs: SharedPreferences) {

    /** Una cuenta guardada en la tele. */
    data class Cuenta(
        val id: String,
        val nombre: String,
        val avatar: String,
        val refresh: String,
        val acceso: String = "",
        val expira: Long = 0,
    ) {
        fun aJson(): JSONObject = JSONObject()
            .put("id", id).put("nombre", nombre).put("avatar", avatar)
            .put("refresh", refresh).put("acceso", acceso).put("expira", expira)

        companion object {
            fun deJson(o: JSONObject) = Cuenta(
                o.optString("id"), o.optString("nombre"), o.optString("avatar"),
                o.optString("refresh"), o.optString("acceso"), o.optLong("expira"),
            )
        }
    }

    /** Lo que hay que mostrar en pantalla mientras esperas que autorices desde el celular. */
    class Codigo(val codigoDispositivo: String, val codigoUsuario: String, val url: String, val intervaloSeg: Int, val expiraSeg: Int)

    /** Tokens recién obtenidos; todavía no se sabe de qué cuenta son. */
    class Tokens(val acceso: String, val refresh: String, val expira: Long)

    sealed class Resultado {
        object Pendiente : Resultado()
        object MasLento : Resultado()
        class Listo(val tokens: Tokens) : Resultado()
        class Error(val mensaje: String) : Resultado()
    }

    companion object {
        private const val K_CUENTAS = "yt_cuentas"
        private const val K_ACTIVA = "yt_cuenta_activa"
        // Versión anterior (una sola cuenta): se migra sola.
        private const val K_REFRESH_VIEJO = "yt_refresh_token"
        private const val K_NOMBRE_VIEJO = "yt_cuenta_nombre"
        private const val ALCANCE = "https://www.googleapis.com/auth/youtube.readonly"

        val configurada: Boolean
            get() = BuildConfig.YOUTUBE_OAUTH_CLIENT_ID.isNotBlank() && BuildConfig.YOUTUBE_OAUTH_CLIENT_SECRET.isNotBlank()
    }

    init {
        migrarCuentaVieja()
    }

    // ---------------------------------------------------------------- Cuentas guardadas

    fun cuentas(): List<Cuenta> = try {
        val arr = JSONArray(prefs.getString(K_CUENTAS, "[]"))
        (0 until arr.length()).map { Cuenta.deJson(arr.getJSONObject(it)) }.filter { it.refresh.isNotBlank() }
    } catch (_: Exception) {
        emptyList()
    }

    private fun guardar(lista: List<Cuenta>) {
        val arr = JSONArray()
        lista.forEach { arr.put(it.aJson()) }
        prefs.edit().putString(K_CUENTAS, arr.toString()).apply()
    }

    val activa: Cuenta?
        get() {
            val todas = cuentas()
            val id = prefs.getString(K_ACTIVA, null)
            return todas.firstOrNull { it.id == id } ?: todas.firstOrNull()
        }

    val conectada: Boolean get() = activa != null

    val nombre: String get() = activa?.nombre.orEmpty()

    fun cambiarA(id: String) {
        prefs.edit().putString(K_ACTIVA, id).apply()
    }

    /** Guarda (o actualiza) la cuenta recién autorizada y la deja como activa. */
    fun agregar(id: String, nombre: String, avatar: String, tokens: Tokens) {
        val cuenta = Cuenta(id, nombre, avatar, tokens.refresh, tokens.acceso, tokens.expira)
        guardar(listOf(cuenta) + cuentas().filter { it.id != id })
        cambiarA(id)
    }

    private fun migrarCuentaVieja() {
        val refresh = prefs.getString(K_REFRESH_VIEJO, null) ?: return
        if (cuentas().none { it.refresh == refresh }) {
            val nombre = prefs.getString(K_NOMBRE_VIEJO, "").orEmpty().ifBlank { "Mi cuenta" }
            guardar(cuentas() + Cuenta("cuenta-vieja", nombre, "", refresh))
            if (prefs.getString(K_ACTIVA, null) == null) cambiarA("cuenta-vieja")
        }
        prefs.edit().remove(K_REFRESH_VIEJO).remove(K_NOMBRE_VIEJO)
            .remove("yt_access_token").remove("yt_access_expira").apply()
    }

    // ---------------------------------------------------------------- Autorización (código en el celular)

    fun pedirCodigo(): Codigo {
        val o = post(
            "https://oauth2.googleapis.com/device/code",
            mapOf("client_id" to BuildConfig.YOUTUBE_OAUTH_CLIENT_ID, "scope" to ALCANCE),
        )
        return Codigo(
            o.getString("device_code"),
            o.getString("user_code"),
            o.optString("verification_url").ifBlank { o.optString("verification_uri", "https://www.google.com/device") },
            o.optInt("interval", 5),
            o.optInt("expires_in", 1800),
        )
    }

    /** Pregunta a Google si ya autorizaste en el celular. */
    fun revisar(codigo: Codigo): Resultado {
        return try {
            val o = post(
                "https://oauth2.googleapis.com/token",
                mapOf(
                    "client_id" to BuildConfig.YOUTUBE_OAUTH_CLIENT_ID,
                    "client_secret" to BuildConfig.YOUTUBE_OAUTH_CLIENT_SECRET,
                    "device_code" to codigo.codigoDispositivo,
                    "grant_type" to "urn:ietf:params:oauth:grant-type:device_code",
                ),
            )
            Resultado.Listo(
                Tokens(
                    o.getString("access_token"),
                    o.optString("refresh_token"),
                    System.currentTimeMillis() + o.optLong("expires_in", 3600) * 1000,
                )
            )
        } catch (e: ErrorOAuth) {
            when (e.codigo) {
                "authorization_pending" -> Resultado.Pendiente
                "slow_down" -> Resultado.MasLento
                "access_denied" -> Resultado.Error("No diste permiso en el celular. Si sale \"acceso bloqueado\", agrega ese Gmail como usuario de prueba en Google Cloud.")
                "expired_token" -> Resultado.Error("El código ya caducó. Intenta otra vez.")
                else -> Resultado.Error(e.message ?: e.codigo)
            }
        }
    }

    /** Token vigente de la cuenta activa (lo renueva si ya caducó). Null si no hay sesión. */
    fun tokenVigente(): String? {
        val c = activa ?: return null
        if (c.acceso.isNotBlank() && System.currentTimeMillis() < c.expira - 60_000) return c.acceso
        return try {
            val o = post(
                "https://oauth2.googleapis.com/token",
                mapOf(
                    "client_id" to BuildConfig.YOUTUBE_OAUTH_CLIENT_ID,
                    "client_secret" to BuildConfig.YOUTUBE_OAUTH_CLIENT_SECRET,
                    "refresh_token" to c.refresh,
                    "grant_type" to "refresh_token",
                ),
            )
            val nueva = c.copy(
                acceso = o.getString("access_token"),
                expira = System.currentTimeMillis() + o.optLong("expires_in", 3600) * 1000,
                refresh = o.optString("refresh_token").ifBlank { c.refresh },
            )
            guardar(cuentas().map { if (it.id == c.id) nueva else it })
            nueva.acceso
        } catch (e: ErrorOAuth) {
            if (e.codigo == "invalid_grant") quitar(c.id)   // caducó (modo prueba: 7 días) o quitaron el permiso
            throw IOException("La sesión de ${c.nombre} caducó. Vuelve a agregar la cuenta en 👤.")
        }
    }

    /** Cierra la sesión de una cuenta (y le avisa a Google). */
    fun cerrarSesion(id: String) {
        val c = cuentas().firstOrNull { it.id == id } ?: return
        quitar(id)
        try { post("https://oauth2.googleapis.com/revoke", mapOf("token" to c.refresh)) } catch (_: Exception) { }
    }

    private fun quitar(id: String) {
        val resto = cuentas().filter { it.id != id }
        guardar(resto)
        if (prefs.getString(K_ACTIVA, null) == id) {
            val e = prefs.edit()
            resto.firstOrNull()?.let { e.putString(K_ACTIVA, it.id) } ?: e.remove(K_ACTIVA)
            e.apply()
        }
    }

    // ---------------------------------------------------------------- Red

    private class ErrorOAuth(val codigo: String, mensaje: String) : IOException(mensaje)

    private fun post(direccion: String, campos: Map<String, String>): JSONObject {
        val cuerpo = campos.entries.joinToString("&") { (k, v) -> k + "=" + URLEncoder.encode(v, "UTF-8") }
        val con = URL(direccion).openConnection() as HttpURLConnection
        con.requestMethod = "POST"
        con.doOutput = true
        con.connectTimeout = 10_000
        con.readTimeout = 10_000
        con.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
        try {
            con.outputStream.use { it.write(cuerpo.toByteArray(Charsets.UTF_8)) }
            val codigo = con.responseCode
            val texto = (if (codigo in 200..299) con.inputStream else con.errorStream)
                ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            val json = try { JSONObject(texto.ifBlank { "{}" }) } catch (_: Exception) { JSONObject() }
            if (codigo !in 200..299) {
                val err = json.optString("error", "http_$codigo")
                throw ErrorOAuth(err, mensajeAmigable(err, json.optString("error_description")))
            }
            return json
        } finally {
            con.disconnect()
        }
    }

    private fun mensajeAmigable(err: String, desc: String) = when (err) {
        "invalid_client" -> "El ID de cliente de OAuth no es válido (revisa los secretos de GitHub)."
        "unauthorized_client" -> "El ID de cliente debe ser del tipo \"TV y dispositivos de entrada limitada\"."
        "invalid_scope" -> "Google no permitió el permiso de YouTube para este cliente."
        "org_internal" -> "La app solo admite cuentas de tu organización: cambia el público a \"Externo\"."
        else -> desc.ifBlank { err }
    }
}
