package mx.nopal.bienchipocludo

import android.content.SharedPreferences
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Pantalla única: el video ocupa todo y encima van el panel de canales,
 * el cartel del canal y los avisos.
 *
 * Control remoto (sin panel):  ▲/▼ cambia canal · OK o ◄ abre la lista ·
 *                              ► muestra el canal · ☰ ajustes · Atrás sale
 * Con el panel abierto:        ▲/▼ moverse · OK ver canal · Atrás o ► cerrar
 */
@OptIn(UnstableApi::class)
class MainActivity : AppCompatActivity() {

    companion object {
        private const val K_IP = "ip_hdhr"
        private const val K_LISTA = "url_lista"
        private const val K_TRANSCODE = "transcode"
        private const val K_ULTIMO = "ultimo"
        private const val NUMERO_INICIAL_INTERNET = 101
    }

    private lateinit var vistaVideo: PlayerView
    private lateinit var panel: View
    private lateinit var lista: RecyclerView
    private lateinit var aviso: TextView
    private lateinit var cartel: View
    private lateinit var cartelNumero: TextView
    private lateinit var cartelNombre: TextView
    private lateinit var cartelFuente: TextView
    private lateinit var adaptador: AdaptadorCanales
    private lateinit var prefs: SharedPreferences

    private var reproductor: ExoPlayer? = null
    private var canales: List<Canal> = emptyList()
    private var indice = -1
    private var reintentos = 0

    private val manejador = Handler(Looper.getMainLooper())
    private val ocultarCartel = Runnable { cartel.visibility = View.GONE }
    private val cambioPendiente = Runnable {
        reintentos = 0
        reproducir(indice, mostrar = false)
    }

    private val panelVisible get() = panel.visibility == View.VISIBLE

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        vistaVideo = findViewById(R.id.reproductor)
        panel = findViewById(R.id.panel)
        lista = findViewById(R.id.lista)
        aviso = findViewById(R.id.aviso)
        cartel = findViewById(R.id.cartel)
        cartelNumero = findViewById(R.id.cartel_numero)
        cartelNombre = findViewById(R.id.cartel_nombre)
        cartelFuente = findViewById(R.id.cartel_fuente)
        prefs = getSharedPreferences("tele", MODE_PRIVATE)

        adaptador = AdaptadorCanales { pos -> elegirEntrada(pos) }
        lista.layoutManager = LinearLayoutManager(this)
        lista.adapter = adaptador
        actualizarLista()

        recargar()
    }

    override fun onStart() {
        super.onStart()
        crearReproductor()
        if (indice >= 0) reproducir(indice, mostrar = false)
    }

    override fun onStop() {
        super.onStop()
        manejador.removeCallbacks(cambioPendiente)
        vistaVideo.player = null
        reproductor?.release()
        reproductor = null
    }

    override fun onDestroy() {
        manejador.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    // ---------------------------------------------------------------- Reproductor

    private fun crearReproductor() {
        if (reproductor != null) return
        val http = DefaultHttpDataSource.Factory()
            .setUserAgent("Mozilla/5.0 (Linux; Android TV) BienChipocludo/1.0")
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(10_000)
            .setReadTimeoutMs(15_000)
        val fabrica = DefaultMediaSourceFactory(DefaultDataSource.Factory(this, http))

        val p = ExoPlayer.Builder(this).setMediaSourceFactory(fabrica).build()
        p.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) = alFallar(error)

            override fun onPlaybackStateChanged(estado: Int) {
                if (estado == Player.STATE_READY) {
                    aviso.visibility = View.GONE
                    reintentos = 0
                }
            }
        })
        p.playWhenReady = true
        vistaVideo.player = p
        reproductor = p
    }

    private fun esHls(url: String): Boolean {
        val sinParametros = url.substringBefore('?').lowercase()
        return sinParametros.endsWith(".m3u8") || sinParametros.endsWith(".m3u") ||
            url.contains("format=m3u8")
    }

    private fun reproducir(i: Int, mostrar: Boolean = true) {
        if (canales.isEmpty()) return
        val n = canales.size
        indice = ((i % n) + n) % n
        val c = canales[indice]
        prefs.edit().putString(K_ULTIMO, c.url).apply()
        adaptador.actual = indice

        val item = MediaItem.Builder().setUri(c.url)
        if (esHls(c.url)) item.setMimeType(MimeTypes.APPLICATION_M3U8)

        reproductor?.let {
            it.setMediaItem(item.build())
            it.prepare()
            it.play()
        }
        aviso.visibility = View.GONE
        if (mostrar) mostrarCartel(c)
    }

    private fun alFallar(error: PlaybackException) {
        val p = reproductor ?: return
        if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
            p.seekToDefaultPosition()
            p.prepare()
            return
        }
        val c = canales.getOrNull(indice) ?: return
        if (reintentos < 2) {
            reintentos++
            mostrarAviso("Reconectando ${c.nombre}…")
            manejador.postDelayed({
                if (canales.getOrNull(indice) == c) reproducir(indice, mostrar = false)
            }, 3000)
            return
        }
        reintentos = 0
        val pista = if (c.antena) {
            "\n\nSi es de antena y no se ve, puede que el canal use video MPEG-2. " +
                "Si tu HDHomeRun es modelo EXTEND, prueba ☰ Ajustes → Transcodificar = mobile."
        } else {
            "\n\nEl canal puede estar fuera del aire o haber cambiado de dirección."
        }
        mostrarAviso("No se pudo reproducir ${c.nombre}\n(${error.errorCodeName})$pista")
    }

    // ---------------------------------------------------------------- Canales

    private fun recargar() {
        mostrarAviso("Buscando canales…")
        lifecycleScope.launch {
            val (nuevos, avisos) = cargarTodo()
            canales = nuevos
            actualizarLista()

            if (canales.isEmpty()) {
                mostrarAviso(
                    "No encontré canales.\n" + avisos.joinToString("\n") +
                        "\n\nPresiona OK para abrir el menú."
                )
                return@launch
            }
            val ultimo = prefs.getString(K_ULTIMO, null)
            val i = canales.indexOfFirst { it.url == ultimo }.coerceAtLeast(0)
            reintentos = 0
            reproducir(i)
            if (avisos.isNotEmpty()) {
                Toast.makeText(this@MainActivity, avisos.joinToString("\n"), Toast.LENGTH_LONG).show()
            }
        }
    }

    /** Junta canales de antena + lista incluida + lista extra del usuario. */
    private suspend fun cargarTodo(): Pair<List<Canal>, List<String>> = withContext(Dispatchers.IO) {
        val avisos = mutableListOf<String>()
        val ipManual = prefs.getString(K_IP, "").orEmpty().trim()
        val transcode = prefs.getString(K_TRANSCODE, "").orEmpty().trim()
        val urlLista = prefs.getString(K_LISTA, "").orEmpty().trim()

        // Antena
        val antena = mutableListOf<Canal>()
        val lineups = if (ipManual.isNotEmpty()) {
            listOf(Fuentes.lineupDesdeIp(ipManual))
        } else {
            // Si no hay sintonizador o falla la búsqueda, simplemente no hay canales de antena.
            try { Fuentes.buscarHdhomerun() } catch (e: Exception) { emptyList() }
        }
        for (l in lineups) {
            try {
                antena += Fuentes.canalesHdhomerun(l, transcode)
            } catch (e: Exception) {
                avisos += "HDHomeRun: no responde (${e.message})"
            }
        }

        // Internet
        val internet = mutableListOf<Canal>()
        try {
            val incluida = assets.open("canales.m3u").bufferedReader().use { it.readText() }
            internet += Fuentes.leerM3u(incluida, NUMERO_INICIAL_INTERNET)
        } catch (e: Exception) {
            avisos += "Lista incluida: ${e.message}"
        }
        if (urlLista.isNotEmpty()) {
            try {
                val extra = Fuentes.descargarTexto(urlLista)
                internet += Fuentes.leerM3u(extra, NUMERO_INICIAL_INTERNET + internet.size)
            } catch (e: Exception) {
                avisos += "Lista M3U extra: ${e.message}"
            }
        }

        Pair(Fuentes.ordenar(antena) + internet, avisos)
    }

    private fun actualizarLista() {
        val filas = canales.map {
            Entrada(it.numero, it.nombre, if (it.antena) "Antena" else it.grupo)
        } + listOf(
            Entrada("↻", "Recargar canales", "Busca otra vez el sintonizador y las listas"),
            Entrada("☰", "Ajustes", "HDHomeRun, lista M3U, transcodificar"),
        )
        adaptador.entradas = filas
        adaptador.actual = indice
    }

    private fun elegirEntrada(pos: Int) {
        when {
            pos < canales.size -> {
                manejador.removeCallbacks(cambioPendiente)
                reintentos = 0
                reproducir(pos)
                ocultarPanel()
            }
            pos == canales.size -> {
                ocultarPanel()
                recargar()
            }
            else -> abrirAjustes()
        }
    }

    private fun cambiar(direccion: Int) {
        if (canales.isEmpty()) return
        val n = canales.size
        indice = (((indice + direccion) % n) + n) % n
        adaptador.actual = indice
        mostrarCartel(canales[indice])
        // Espera un momento por si sigues cambiando (zapping rápido).
        manejador.removeCallbacks(cambioPendiente)
        manejador.postDelayed(cambioPendiente, 400)
    }

    // ---------------------------------------------------------------- Interfaz

    private fun mostrarAviso(texto: String) {
        aviso.text = texto
        aviso.visibility = View.VISIBLE
    }

    private fun mostrarCartel(c: Canal) {
        cartelNumero.text = c.numero
        cartelNombre.text = c.nombre
        cartelFuente.text = if (c.antena) "Antena · HDHomeRun" else "Internet · ${c.grupo}"
        cartel.visibility = View.VISIBLE
        manejador.removeCallbacks(ocultarCartel)
        manejador.postDelayed(ocultarCartel, 4000)
    }

    private fun mostrarPanel() {
        panel.visibility = View.VISIBLE
        val pos = indice.coerceAtLeast(0)
        lista.scrollToPosition(pos)
        lista.post {
            val fila = lista.findViewHolderForAdapterPosition(pos)?.itemView
            if (fila != null) fila.requestFocus() else lista.requestFocus()
        }
    }

    private fun ocultarPanel() {
        panel.visibility = View.GONE
    }

    private fun abrirAjustes() {
        val contenedor = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(56, 24, 56, 0)
        }

        fun campo(etiqueta: String, clave: String, pista: String): EditText {
            contenedor.addView(TextView(this).apply {
                text = etiqueta
                setPadding(0, 24, 0, 4)
            })
            val e = EditText(this).apply {
                setText(prefs.getString(clave, ""))
                hint = pista
                setSingleLine(true)
            }
            contenedor.addView(e)
            return e
        }

        val ip = campo("IP del HDHomeRun (déjalo vacío para buscarlo solo)", K_IP, "192.168.1.50")
        val campoLista = campo("Lista M3U extra (opcional)", K_LISTA, "https://…/canales.m3u")
        val transcode = campo(
            "Transcodificar antena: vacío, mobile o heavy (solo HDHomeRun EXTEND)",
            K_TRANSCODE, "",
        )

        AlertDialog.Builder(this)
            .setTitle("Ajustes")
            .setView(ScrollView(this).apply { addView(contenedor) })
            .setPositiveButton("Guardar") { _, _ ->
                prefs.edit()
                    .putString(K_IP, ip.text.toString().trim())
                    .putString(K_LISTA, campoLista.text.toString().trim())
                    .putString(K_TRANSCODE, transcode.text.toString().trim().lowercase())
                    .apply()
                ocultarPanel()
                recargar()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    // ---------------------------------------------------------------- Control remoto

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action != KeyEvent.ACTION_DOWN) return super.dispatchKeyEvent(event)

        if (panelVisible) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    ocultarPanel(); return true
                }
                KeyEvent.KEYCODE_MENU -> {
                    abrirAjustes(); return true
                }
            }
            return super.dispatchKeyEvent(event)
        }

        when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_DPAD_LEFT -> {
                mostrarPanel(); return true
            }
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_CHANNEL_UP -> {
                cambiar(+1); return true
            }
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                cambiar(-1); return true
            }
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_INFO -> {
                canales.getOrNull(indice)?.let { mostrarCartel(it) }; return true
            }
            KeyEvent.KEYCODE_MENU -> {
                abrirAjustes(); return true
            }
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                reproductor?.let { it.playWhenReady = !it.playWhenReady }; return true
            }
        }
        return super.dispatchKeyEvent(event)
    }
}
