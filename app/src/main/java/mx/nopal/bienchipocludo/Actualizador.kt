package mx.nopal.bienchipocludo

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import org.json.JSONObject
import java.io.File
import java.io.IOException

/** Busca, descarga e instala versiones nuevas publicadas en GitHub Releases. */
object Actualizador {

    private const val REPO = "Nopal-Dev/BienChipocludo"

    data class Version(val numero: Int, val nombre: String, val urlApk: String)

    fun versionActual(ctx: Context): Int {
        val info = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        return PackageInfoCompat.getLongVersionCode(info).toInt()
    }

    /** Última versión publicada (llamar en hilo de fondo). Las etiquetas son v1.0.N con N = versionCode. */
    fun ultima(): Version? {
        val o = JSONObject(Fuentes.descargarTexto("https://api.github.com/repos/$REPO/releases/latest"))
        val etiqueta = o.optString("tag_name", "")
        val numero = etiqueta.substringAfterLast('.').toIntOrNull() ?: return null
        val assets = o.optJSONArray("assets") ?: return null
        for (i in 0 until assets.length()) {
            val a = assets.getJSONObject(i)
            if (a.optString("name", "").endsWith(".apk")) {
                return Version(numero, etiqueta.removePrefix("v"), a.getString("browser_download_url"))
            }
        }
        return null
    }

    fun archivoDestino(ctx: Context): File {
        val dir = ctx.getExternalFilesDir(null) ?: ctx.cacheDir
        return File(dir, "BienChipocludo-nueva.apk")
    }

    /** Descarga el APK (llamar en hilo de fondo). [progreso] recibe 0..100, o -1 si no se sabe el tamaño. */
    fun descargar(url: String, destino: File, progreso: (Int) -> Unit) {
        val con = Fuentes.abrir(url, 20_000)
        try {
            val codigo = con.responseCode
            if (codigo !in 200..299) throw IOException("HTTP $codigo")
            val total = con.contentLength.toLong()
            var llevamos = 0L
            var ultimoAviso = -2
            destino.delete()
            con.inputStream.use { entrada ->
                destino.outputStream().use { salida ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = entrada.read(buf)
                        if (n < 0) break
                        salida.write(buf, 0, n)
                        llevamos += n
                        val pct = if (total > 0) ((llevamos * 100) / total).toInt() else -1
                        if (pct != ultimoAviso) {
                            ultimoAviso = pct
                            progreso(pct)
                        }
                    }
                }
            }
        } finally {
            con.disconnect()
        }
    }

    /** ¿El sistema deja que esta app instale APKs? (Android 8+ lo pide por app.) */
    fun puedeInstalar(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O || ctx.packageManager.canRequestPackageInstalls()

    fun instalar(ctx: Context, apk: File) {
        val uri: Uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            FileProvider.getUriForFile(ctx, ctx.packageName + ".archivos", apk)
        } else {
            Uri.fromFile(apk)
        }
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        ctx.startActivity(intent)
    }
}
