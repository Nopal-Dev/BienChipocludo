package mx.nopal.bienchipocludo

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.widget.Toast

/**
 * Recibe la respuesta del instalador de Android. Cuando pide confirmación del usuario,
 * abre la ventana de "¿Instalar actualización?" del sistema.
 */
class ReceptorInstalacion : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirmar: Intent? = if (Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_INTENT)
                }
                if (confirmar != null) {
                    confirmar.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    try {
                        ctx.startActivity(confirmar)
                    } catch (e: Exception) {
                        Toast.makeText(ctx, "No pude abrir el instalador: ${e.message}", Toast.LENGTH_LONG).show()
                    }
                }
            }
            PackageInstaller.STATUS_SUCCESS -> Unit   // la app se reinicia ya actualizada
            PackageInstaller.STATUS_FAILURE_ABORTED -> Unit  // el usuario dijo que no
            else -> {
                val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()
                Toast.makeText(ctx, "No se pudo instalar la actualización 😿 $msg", Toast.LENGTH_LONG).show()
            }
        }
    }
}
