package mx.nopal.bienchipocludo

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat

/**
 * "Abrir la app al encender la tele".
 *
 * Al apagar la tele, la Fire TV casi nunca se apaga: se duerme. Por eso no basta con
 * abrir al arrancar el aparato; un servicio pequeño escucha cuando la pantalla "despierta"
 * y abre BienChipocludo. En Fire OS 8 (Android 11) además hace falta el permiso de
 * "mostrar sobre otras apps" para poder abrirse sola.
 */
object AutoInicio {
    const val K_ACTIVO = "auto_inicio"

    fun activo(ctx: Context) = ctx.getSharedPreferences("tele", Context.MODE_PRIVATE).getBoolean(K_ACTIVO, false)

    /** Android 10+ solo deja abrir apps "solas" si tienen el permiso de mostrarse sobre otras. */
    fun faltaPermiso(ctx: Context) = Build.VERSION.SDK_INT >= 29 && !Settings.canDrawOverlays(ctx)

    /** Enciende o apaga el servicio según el ajuste. */
    fun aplicar(ctx: Context) {
        val intent = Intent(ctx, ServicioAutoInicio::class.java)
        if (activo(ctx)) {
            try {
                if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(intent) else ctx.startService(intent)
            } catch (_: Exception) { }
        } else {
            ctx.stopService(intent)
        }
    }

    fun abrirApp(ctx: Context) {
        try {
            ctx.startActivity(
                Intent(ctx, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
            )
        } catch (_: Exception) { }
    }
}

/** Al prender (o reiniciar) la Fire TV: abre la app y deja escuchando cuando despierte. */
class ReceptorArranque : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (!AutoInicio.activo(ctx)) return
        AutoInicio.aplicar(ctx)
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == "android.intent.action.QUICKBOOT_POWERON") {
            Handler(Looper.getMainLooper()).postDelayed({ AutoInicio.abrirApp(ctx) }, 4000)
        }
    }
}

/** Servicio que espera a que la pantalla se encienda (la tele despierta) para abrir la app. */
class ServicioAutoInicio : Service() {

    private val manejador = Handler(Looper.getMainLooper())
    private val abrir = Runnable { AutoInicio.abrirApp(this) }

    private val alDespertar = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            // Espera tantito a que el launcher de Amazon termine de aparecer.
            manejador.removeCallbacks(abrir)
            manejador.postDelayed(abrir, 2500)
        }
    }

    override fun onCreate() {
        super.onCreate()
        val canal = "auto_inicio"
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(canal, "Abrir al encender", NotificationManager.IMPORTANCE_MIN))
        }
        val aviso: Notification = NotificationCompat.Builder(this, canal)
            .setSmallIcon(R.drawable.ic_tv)
            .setContentTitle("BienChipocludo")
            .setContentText("Se abrirá al encender la tele")
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setOngoing(true)
            .build()
        ServiceCompat.startForeground(
            this, 7, aviso,
            if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0,
        )
        val filtro = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_DREAMING_STOPPED)
        }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(alDespertar, filtro, Context.RECEIVER_NOT_EXPORTED)
        else registerReceiver(alDespertar, filtro)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!AutoInicio.activo(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        manejador.removeCallbacks(abrir)
        try { unregisterReceiver(alDespertar) } catch (_: Exception) { }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
