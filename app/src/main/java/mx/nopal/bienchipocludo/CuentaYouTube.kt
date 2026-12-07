package mx.nopal.bienchipocludo

import android.content.SharedPreferences
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Inicio de sesión con Google al estilo tele (OAuth 2.0 para dispositivos de entrada
 * limitada): la app muestra un código, lo escribes en google.com/device desde tu celular
 * y la app recibe permiso de solo lectura a tu cuenta de YouTube.
 *
 * Necesita un "ID de cliente de OAuth" del tipo "TV y dispositivos de entrada limitada"
 * (secretos YOUTUBE_OAUTH_CLIENT_ID y YOUTUBE_OAUTH_CLIENT_SECRET al compilar).
 * Todas las llamadas de red: desde un hilo de fondo.
 */
class CuentaYouTube(private val prefs: SharedPreferences) {

    /** Lo que hay que mostrar en pantalla mientras esperas que autorices desde el celular. */
    class Codigo(val codigoDispositivo: String, val codigoUsuario: String, val url: String, val intervaloSeg: Int, val expiraSeg: Int)

    sealed class Resultado {
        object Pendiente : Resultado()
        object MasLento : Resultado()
        object Listo : Resultado()
        class Error(val mensaje: String) : Resultado()
    }

    companion object {
        private const val K_REFRESH = "yt_refresh_token"
        private const val K_ACCESO = "yt_access_token"
        private const val K_EXPIRA = "yt_access_expira"
        private const val K_NOMBRE = "yt_cuenta_nombre"
        private const val ALCANCE = "https://www.googleapis.com/auth/youtube.readonly"

        val configurada: Boolean
            get() = BuildConfig.YOUTUBE_OAUTH_CLIENT_ID.isNotBlank() && BuildConfig.YOUTUBE_OAUTH_CLIENT_SECRET.isNotBlank()
    }

    val conectada: Boolean get() = !prefs.getString(K_REFRESH, null).isNullOrBlank()

    var nombre: String
        get() = prefs.getString(K_NOMBRE, "").orEmpty()
        set(valor) { prefs.edit().putString(K_NOMBRE, valor).apply() }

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
            guardarTokens(o)
            Resultado.Listo
        } catch (e: ErrorOAuth) {
            when (e.codigo) {
                "authorization_pending" -> Resultado.Pendiente
                "slow_down" -> Resultado.MasLento
                "access_denied" -> Resultado.Error("No diste permiso en el celular.")
                "expired_token" -> Resultado.Error("El código ya caducó. Intenta otra vez.")
                else -> Resultado.Error(e.message ?: e.codigo)
            }
        }
    }

    /** Token vigente (lo renueva si ya caducó). Null si no hay sesión. */
    fun tokenVigente(): String? {
        val refresh = prefs.getString(K_REFRESH, null) ?: return null
        val acceso = prefs.getString(K_ACCESO, null)
        if (!acceso.isNullOrBlank() && System.currentTimeMillis() < prefs.getLong(K_EXPIRA, 0) - 60_000) return acceso
        return try {
            val o = post(
                "https://oauth2.googleapis.com/token",
                mapOf(
                    "client_id" to BuildConfig.YOUTUBE_OAUTH_CLIENT_ID,
                    "client_secret" to BuildConfig.YOUTUBE_OAUTH_CLIENT_SECRET,
                    "refresh_token" to refresh,
                    "grant_type" to "refresh_token",
                ),
            )
            guardarTokens(o)
            o.getString("access_token")
        } catch (e: ErrorOAuth) {
            if (e.codigo == "invalid_grant") cerrarSesionLocal()   // quitaron el permiso o caducó
            throw IOException("Tu sesión de YouTube caducó. Vuelve a iniciar sesión en 👤.")
        }
    }

    fun cerrarSesion() {
        val token = prefs.getString(K_REFRESH, null)
        cerrarSesionLocal()
        if (token != null) try {
            post("https://oauth2.googleapis.com/revoke", mapOf("token" to token))
        } catch (_: Exception) { }
    }

    private fun cerrarSesionLocal() {
        prefs.edit().remove(K_REFRESH).remove(K_ACCESO).remove(K_EXPIRA).remove(K_NOMBRE).apply()
    }

    private fun guardarTokens(o: JSONObject) {
        val e = prefs.edit()
            .putString(K_ACCESO, o.getString("access_token"))
            .putLong(K_EXPIRA, System.currentTimeMillis() + o.optLong("expires_in", 3600) * 1000)
        o.optString("refresh_token").takeIf { it.isNotBlank() }?.let { e.putString(K_REFRESH, it) }
        e.apply()
    }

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
                val desc = json.optString("error_description")
                throw ErrorOAuth(err, mensajeAmigable(err, desc))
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
