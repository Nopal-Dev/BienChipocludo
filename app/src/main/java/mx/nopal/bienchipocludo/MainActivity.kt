package mx.nopal.bienchipocludo

import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.StateListDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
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
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Dos modos:
 *  - INICIO: catálogo con tarjetas, buscador y vista previa en vivo del canal enfocado.
 *  - COMPLETO: el video en pantalla completa.
 *
 * Control en pantalla completa: ▲/▼ cambia canal · OK/◄/► muestra el canal ·
 *                               Atrás regresa al catálogo · ☰ ajustes
 */
@OptIn(UnstableApi::class)
class MainActivity : AppCompatActivity() {

    private enum class Modo { INICIO, COMPLETO }

    companion object {
        private const val K_IP = "ip_hdhr"
        private const val K_LISTA = "url_lista"
        private const val K_TRANSCODE = "transcode"
        private const val K_ULTIMO = "ultimo"
        private const val K_OSCURO = "tema_oscuro"
        private const val K_TONO = "tema_tono"
        private const val K_FUENTES_OFF = "fuentes_desactivadas"
        private const val K_FUENTES_FAIL = "fuentes_fallidas"
        private const val K_FUENTE_PREFERIDA = "fuente_preferida_"
        private const val K_ORDEN_FAVORITOS = "orden_favoritos"
        private const val K_PERFILES = "perfiles_lista"
        private const val K_PERFIL_ACTIVO = "perfil_activo"
        private const val K_PERFIL_DATOS = "perfil_datos_"
        private const val LISTA_OFICIAL_GRATUITA = "https://m3uplayerpro.com/free-streams/country/mexico/playlist.m3u"
        /** Todos los canales de México de repos públicos (se regenera cada semana en GitHub). */
        private const val LISTA_MEXICO_GITHUB =
            "https://raw.githubusercontent.com/Nopal-Dev/BienChipocludo/main/app/src/main/assets/canales_mexico.m3u"
        private const val NUMERO_INICIAL_INTERNET = 101
        // Cada lista numera en su propio bloque, para que los números no cambien
        // según cuál termine de cargar primero.
        private const val NUMERO_INICIAL_MEXICO = 1001
        private const val NUMERO_INICIAL_OFICIALES = 3001
        private const val NUMERO_INICIAL_EXTRA = 5001
        private const val K_FAVORITOS = "favoritos"
        private const val MS_MANTENER_OK = 800L
        private const val MS_CONFIRMAR_FUENTE = 10_000L
        private const val PAQUETE_VIX = "com.univision.prendetv"
        private const val VOLUMEN_PREVIA = 0.6f
    }

    private lateinit var inicio: View
    private lateinit var marcoVideo: FrameLayout
    private lateinit var vistaVideo: PlayerView
    private lateinit var aviso: TextView
    private lateinit var rejilla: RecyclerView
    private lateinit var buscador: EditText
    private lateinit var botonActualizar: TextView
    private lateinit var botonAjustes: TextView
    private lateinit var botonTema: TextView
    private lateinit var botonYoutube: TextView
    private lateinit var botonSalir: TextView
    private lateinit var titulo: TextView
    private lateinit var subtitulo: TextView
    private lateinit var climaHora: TextView
    private lateinit var panelInfo: View
    private lateinit var ayudaInfo: TextView
    private lateinit var tema: Tema
    private lateinit var sinResultados: TextView
    private lateinit var infoNumero: TextView
    private lateinit var infoNombre: TextView
    private lateinit var infoDetalle: TextView
    private lateinit var cartel: View
    private lateinit var cartelLogo: ImageView
    private lateinit var cartelNumero: TextView
    private lateinit var cartelNombre: TextView
    private lateinit var cartelFuente: TextView
    private lateinit var adaptador: AdaptadorCanales
    private lateinit var prefs: SharedPreferences

    private var reproductor: ExoPlayer? = null
    private var canales: List<Canal> = emptyList()          // favoritos primero
    private var canalesSinOrden: List<Canal> = emptyList()  // como vienen de las listas
    private var actual: Canal? = null          // lo que se está reproduciendo
    private var modo = Modo.INICIO
    private var reintentos = 0
    private var indiceFuenteActual = 0
    private var urlFuenteActual: String? = null
    private var urlEnPrueba: String? = null
    private var confirmacionFuentePendiente: Runnable? = null
    private var mantenerOkAtendido = false
    private var canalMantenido: Canal? = null   // canal cuyo panel abre el OK sostenido
    private var cargaActual: Job? = null
    private var seleccionInicialHecha = false
    private var versionNueva: Actualizador.Version? = null
    private var zonaHorariaInternet: String = TimeZone.getDefault().id
    private var ubicacionInternet: String = ""

    private val manejador = Handler(Looper.getMainLooper())
    private val ocultarCartel = Runnable { cartel.visibility = View.GONE }
    private val actualizarReloj = object : Runnable {
        override fun run() { pintarHoraClima(); manejador.postDelayed(this, 60_000L) }
    }
    private val actualizarClima = object : Runnable {
        override fun run() { consultarClimaPorInternet(); manejador.postDelayed(this, 30 * 60_000L) }
    }
    private val abrirConfigCanalPorMantenerOk = Runnable {
        val canal = canalMantenido ?: return@Runnable
        mantenerOkAtendido = true
        configurarSenalesCanal(canal)
    }
    private var previaPendiente: Canal? = null
    private val mostrarPrevia = Runnable { previaPendiente?.let { ponerEnVideo(it) } }

    // ================================================================ Ciclo de vida

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        inicio = findViewById(R.id.inicio)
        marcoVideo = findViewById(R.id.marcoVideo)
        vistaVideo = findViewById(R.id.reproductor)
        aviso = findViewById(R.id.aviso)
        rejilla = findViewById(R.id.rejilla)
        buscador = findViewById(R.id.buscador)
        botonActualizar = findViewById(R.id.botonActualizar)
        botonAjustes = findViewById(R.id.botonAjustes)
        botonTema = findViewById(R.id.botonTema)
        botonYoutube = findViewById(R.id.botonYoutube)
        botonSalir = findViewById(R.id.botonSalir)
        titulo = findViewById(R.id.titulo)
        subtitulo = findViewById(R.id.subtitulo)
        climaHora = findViewById(R.id.climaHora)
        panelInfo = findViewById(R.id.panelInfo)
        ayudaInfo = findViewById(R.id.ayudaInfo)
        sinResultados = findViewById(R.id.sinResultados)
        infoNumero = findViewById(R.id.infoNumero)
        infoNombre = findViewById(R.id.infoNombre)
        infoDetalle = findViewById(R.id.infoDetalle)
        cartel = findViewById(R.id.cartel)
        cartelLogo = findViewById(R.id.cartelLogo)
        cartelNumero = findViewById(R.id.cartelNumero)
        cartelNombre = findViewById(R.id.cartelNombre)
        cartelFuente = findViewById(R.id.cartelFuente)
        prefs = getSharedPreferences("tele", MODE_PRIVATE)
        aplicarPerfilActivoAlIniciar()

        // Esquinas redondas en la vista previa
        marcoVideo.outlineProvider = ViewOutlineProvider.BACKGROUND
        marcoVideo.clipToOutline = true

        adaptador = AdaptadorCanales(alEnfocar = ::alEnfocar, alElegir = ::alElegir)
        adaptador.favoritos = favoritos()
        rejilla.layoutManager = GridLayoutManager(this, 3)
        rejilla.adapter = adaptador
        rejilla.itemAnimator = null
        aplicarTema()

        buscador.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun afterTextChanged(s: Editable?) = filtrar(s?.toString().orEmpty(), reiniciar = true)
        })
        buscador.setOnEditorActionListener { _, accion, _ ->
            if (accion == EditorInfo.IME_ACTION_SEARCH || accion == EditorInfo.IME_ACTION_DONE) {
                ocultarTeclado()
                enfocarTarjeta(0)
                true
            } else false
        }
        botonActualizar.setOnClickListener { buscarActualizacion(silencioso = false) }
        botonAjustes.setOnClickListener { abrirAjustes() }
        botonTema.setOnClickListener { abrirPersonalizar() }
        botonYoutube.setOnClickListener { startActivity(Intent(this, YoutubeActivity::class.java)) }
        botonSalir.setOnClickListener { finishAffinity() }

        recargar()
        pintarHoraClima()
        manejador.post(actualizarReloj)
        consultarClimaPorInternet()
        manejador.postDelayed(actualizarClima, 30 * 60_000L)
        buscarActualizacion(silencioso = true)
        AutoInicio.aplicar(this)   // si está activado "abrir al encender", deja el servicio escuchando
    }

    override fun onStart() {
        super.onStart()
        crearReproductor()
        actual?.let { reproducir(it) }
    }

    override fun onStop() {
        super.onStop()
        manejador.removeCallbacks(abrirConfigCanalPorMantenerOk)
        manejador.removeCallbacks(mostrarPrevia)
        vistaVideo.player = null
        reproductor?.release()
        reproductor = null
    }

    override fun onDestroy() {
        manejador.removeCallbacksAndMessages(null)
        super.onDestroy()
    }


    // ================================================================ Clima y hora por ubicación de internet

    /** Ubicación aproximada por IP, sin GPS ni permisos de ubicación. */
    private fun consultarClimaPorInternet() {
        // La hora se muestra siempre, aunque el proveedor de clima no responda.
        pintarHoraClima()
        lifecycleScope.launch {
            val resultado = withContext(Dispatchers.IO) {
                runCatching {
                    val geo = runCatching { pedirJson("https://ipwho.is/") }
                        .getOrElse { pedirJson("https://ipapi.co/json/") }
                    val ciudad = geo.optString("city").takeIf { it.isNotBlank() } ?: "Tu zona"
                    val region = geo.optString("region").takeIf { it.isNotBlank() }.orEmpty()
                    val lat = geo.optDouble("latitude", Double.NaN)
                    val lon = geo.optDouble("longitude", Double.NaN)
                    if (!lat.isFinite() || !lon.isFinite()) error("Ubicación IP sin coordenadas")
                    val zona = geo.optJSONObject("timezone")?.optString("id")
                        ?.takeIf { it.isNotBlank() }
                        ?: geo.optString("timezone").takeIf { it.contains("/") }
                        ?: TimeZone.getDefault().id
                    val clima = pedirJson(
                        "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon" +
                            "&current=temperature_2m,apparent_temperature,relative_humidity_2m,weather_code,is_day&timezone=auto"
                    ).getJSONObject("current")
                    val temp = clima.optDouble("temperature_2m", Double.NaN)
                    if (!temp.isFinite()) error("Temperatura no disponible")
                    val sensacion = clima.optDouble("apparent_temperature", temp).toInt()
                    val codigo = clima.optInt("weather_code", -1)
                    val humedad = clima.optInt("relative_humidity_2m", -1)
                    val dia = clima.optInt("is_day", 1) == 1
                    val icono = when (codigo) {
                        0 -> if (dia) "☀️" else "🌙"
                        1, 2 -> if (dia) "🌤" else "☁️"
                        3 -> "☁️"
                        45, 48 -> "🌫"
                        51, 53, 55, 56, 57 -> "🌦"
                        61, 63, 65, 66, 67, 80, 81, 82 -> "🌧"
                        71, 73, 75, 77, 85, 86 -> "❄️"
                        95, 96, 99 -> "⛈"
                        else -> "🌡"
                    }
                    val lugar = if (region.isNotBlank() && !region.equals(ciudad, true)) "$ciudad, $region" else ciudad
                    ClimaActual(icono, temp.toInt(), sensacion, humedad, lugar, zona)
                }
            }
            resultado.onSuccess {
                zonaHorariaInternet = it.zona
                climaHora.tag = it
                pintarHoraClima()
            }.onFailure {
                climaHora.text = "🕒 ${horaActual()}  ·  🌤 Clima no disponible"
                climaHora.contentDescription = "Hora actual ${horaActual()}. No se pudo consultar el clima por internet."
            }
        }
    }

    private data class ClimaActual(
        val icono: String, val temperatura: Int, val sensacion: Int,
        val humedad: Int, val lugar: String, val zona: String
    )

    private fun pedirJson(direccion: String): JSONObject {
        val conexion = (URL(direccion).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 8_000
            readTimeout = 8_000
            setRequestProperty("User-Agent", "BienChipocludo/1.0 (Android TV)")
        }
        return try {
            if (conexion.responseCode !in 200..299) error("HTTP ${conexion.responseCode}")
            JSONObject(conexion.inputStream.bufferedReader().use { it.readText() })
        } finally {
            conexion.disconnect()
        }
    }

    private fun horaActual(): String =
        SimpleDateFormat("HH:mm", Locale("es", "MX")).apply {
            timeZone = TimeZone.getTimeZone(zonaHorariaInternet)
        }.format(Date())

    private fun pintarHoraClima() {
        val hora = horaActual()
        val clima = climaHora.tag as? ClimaActual
        climaHora.text = if (clima == null) {
            "🕒 $hora  ·  🌤 Consultando clima…"
        } else {
            val humedad = if (clima.humedad >= 0) "  ·  💧${clima.humedad}%" else ""
            "🕒 $hora  ·  ${clima.icono} ${clima.temperatura}°  ·  ${clima.lugar}$humedad"
        }
        climaHora.contentDescription = clima?.let {
            "Hora $hora. ${it.lugar}: ${it.temperatura} grados, sensación ${it.sensacion} grados, humedad ${it.humedad} por ciento."
        } ?: "Hora actual $hora. Consultando clima."
    }

    // ================================================================ Reproductor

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
                    // No declaramos una fuente como buena por llegar brevemente a READY:
                    // debe mantenerse estable durante 10 segundos continuos.
                    confirmacionFuentePendiente?.let(manejador::removeCallbacks)
                    val canalConfirmado = actual
                    val urlConfirmada = urlFuenteActual
                    if (canalConfirmado != null && urlConfirmada != null) {
                        val confirmar = Runnable {
                            val sigueSiendoLaMisma = actual?.url == canalConfirmado.url &&
                                urlFuenteActual == urlConfirmada &&
                                reproductor?.playbackState == Player.STATE_READY &&
                                reproductor?.playWhenReady == true
                            if (sigueSiendoLaMisma) {
                                marcarFuenteFallida(urlConfirmada, false)
                                val clavePreferida = K_FUENTE_PREFERIDA + canalConfirmado.url
                                val anterior = prefs.getString(clavePreferida, null)
                                prefs.edit().putString(clavePreferida, urlConfirmada).apply()
                                if (anterior != urlConfirmada) {
                                    Toast.makeText(
                                        this@MainActivity,
                                        "✓ Señal estable guardada para ${canalConfirmado.nombre}. La usaré primero la próxima vez.",
                                        Toast.LENGTH_LONG
                                    ).show()
                                }
                                if (urlEnPrueba == urlConfirmada) urlEnPrueba = null
                            }
                            confirmacionFuentePendiente = null
                        }
                        confirmacionFuentePendiente = confirmar
                        manejador.postDelayed(confirmar, MS_CONFIRMAR_FUENTE)
                    }
                    if (urlEnPrueba != null && urlEnPrueba == urlFuenteActual) {
                        Toast.makeText(this@MainActivity, "La señal abrió. Estoy comprobando que se mantenga estable…", Toast.LENGTH_LONG).show()
                    }
                } else {
                    confirmacionFuentePendiente?.let(manejador::removeCallbacks)
                    confirmacionFuentePendiente = null
                }
            }
        })
        p.playWhenReady = true
        p.volume = if (modo == Modo.COMPLETO) 1f else VOLUMEN_PREVIA
        vistaVideo.player = p
        reproductor = p
    }

    private fun esHls(url: String): Boolean {
        val sinParametros = url.substringBefore('?').lowercase()
        return sinParametros.endsWith(".m3u8") || sinParametros.endsWith(".m3u") ||
            url.contains("format=m3u8")
    }

    private fun fuentesDelCanal(c: Canal): List<String> {
        val apagadas = prefs.getStringSet(K_FUENTES_OFF, emptySet()).orEmpty()
        val preferida = prefs.getString(K_FUENTE_PREFERIDA + c.url, null)
        return (listOf(c.url) + c.alternativas).distinct()
            .filter { it.startsWith("http", ignoreCase = true) && it !in apagadas }
            .sortedBy { if (it == preferida) 0 else 1 }
    }

    private fun marcarFuenteFallida(url: String, fallo: Boolean) {
        val fallidas = prefs.getStringSet(K_FUENTES_FAIL, emptySet()).orEmpty().toMutableSet()
        if (fallo) fallidas += url else fallidas -= url
        prefs.edit().putStringSet(K_FUENTES_FAIL, fallidas).apply()
    }

    private fun fuenteDesactivada(url: String): Boolean =
        url in prefs.getStringSet(K_FUENTES_OFF, emptySet()).orEmpty()

    private fun cambiarEstadoFuente(url: String, activa: Boolean) {
        val apagadas = prefs.getStringSet(K_FUENTES_OFF, emptySet()).orEmpty().toMutableSet()
        if (activa) apagadas -= url else apagadas += url
        prefs.edit().putStringSet(K_FUENTES_OFF, apagadas).apply()
    }

    private fun reproducir(c: Canal, indiceFuente: Int = 0, esPrueba: Boolean = false) {
        if (!esPrueba) urlEnPrueba = null
        actual = c
        val fuentes = fuentesDelCanal(c)
        if (fuentes.isEmpty()) {
            val aviso = if (c.soloAntena) {
                "${c.nombre} todavía no tiene una señal gratuita de internet compatible."
            } else {
                "Todas las señales de ${c.nombre} están apagadas. Entra a ⚙ → Configurar señales."
            }
            mostrarAviso(aviso)
            return
        }
        indiceFuenteActual = indiceFuente.coerceIn(0, fuentes.lastIndex)
        val url = fuentes[indiceFuenteActual]
        urlFuenteActual = url
        prefs.edit().putString(K_ULTIMO, c.url).apply()

        val item = MediaItem.Builder().setUri(url)
        if (esHls(url)) item.setMimeType(MimeTypes.APPLICATION_M3U8)
        reproductor?.let {
            it.setMediaItem(item.build())
            it.prepare()
            it.play()
        }
        mostrarAviso("Cargando ${c.nombre}… 💫")
    }

    private fun detener() {
        reproductor?.stop()
        reproductor?.clearMediaItems()
        actual = null
    }

    private fun alFallar(error: PlaybackException) {
        confirmacionFuentePendiente?.let(manejador::removeCallbacks)
        confirmacionFuentePendiente = null
        val p = reproductor ?: return
        if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
            p.seekToDefaultPosition()
            p.prepare()
            return
        }
        val c = actual ?: return
        urlFuenteActual?.let { marcarFuenteFallida(it, true) }
        if (urlEnPrueba != null && urlEnPrueba == urlFuenteActual) {
            urlEnPrueba = null
            mostrarAviso("⚠ La señal seleccionada de ${c.nombre} no pudo reproducirse.")
            return
        }
        val fuentes = fuentesDelCanal(c)
        if (fuentes.isEmpty()) {
            mostrarAviso("No hay señales activas para ${c.nombre}. Configúralas en ⚙.")
            return
        }
        val indiceFallo = fuentes.indexOf(urlFuenteActual).let { if (it >= 0) it else -1 }
        val siguienteFuente = if (indiceFallo >= 0) indiceFallo + 1 else 0
        if (siguienteFuente < fuentes.size) {
            indiceFuenteActual = siguienteFuente
            reintentos = 0
            val numero = indiceFuenteActual + 1
            mostrarAviso("Falló la señal. Probando respaldo $numero/${fuentes.size} de ${c.nombre}… 🔄")
            manejador.postDelayed({
                if (actual == c) reproducir(c, indiceFuenteActual)
            }, 1200)
            return
        }
        if (reintentos < 2) {
            reintentos++
            mostrarAviso("Reconectando ${c.nombre}… 🔄")
            manejador.postDelayed({ if (actual == c) reproducir(c, indiceFuenteActual) }, 3000)
            return
        }
        reintentos = 0
        val pista = if (c.antena) {
            "\nPuede que use video MPEG-2. Si tu HDHomeRun es EXTEND, prueba ⚙ → Transcodificar = mobile."
        } else {
            "\nPuede estar fuera del aire o haber cambiado de dirección."
        }
        mostrarAviso("😿 No se pudo ver ${c.nombre}$pista")
    }

    // ================================================================ Canales

    /**
     * Carga en dos pasos para que nunca se trabe:
     * 1) lo que viene dentro del APK aparece al instante;
     * 2) antena y listas de internet se bajan en paralelo y se agregan cuando llegan.
     */
    private fun recargar() {
        mostrarAviso("Buscando canales… 🔍")
        cargaActual?.cancel()
        seleccionInicialHecha = false
        cargaActual = lifecycleScope.launch {
            val incluidos = withContext(Dispatchers.Default) { cargarIncluidos() }
            publicar(incluidos, primeraVez = true)

            val (completos, avisos) = cargarTodo()
            publicar(completos, primeraVez = false)

            if (avisos.isNotEmpty()) {
                Toast.makeText(this@MainActivity, avisos.joinToString("\n"), Toast.LENGTH_LONG).show()
            }
        }
    }

    /** Pone una lista nueva en pantalla sin mover lo que estás viendo. */
    private fun publicar(nuevos: List<Canal>, primeraVez: Boolean) {
        canalesSinOrden = nuevos
        canales = ordenarFavoritos(nuevos)
        // El canal que se reproduce ahora puede venir como objeto nuevo (con más respaldos).
        actual = actual?.let { a -> canales.firstOrNull { it.nombre == a.nombre && it.url == a.url } ?: a }
        filtrar(buscador.text.toString(), reiniciar = primeraVez)

        if (seleccionInicialHecha) return
        val ultimo = prefs.getString(K_ULTIMO, null)
        val elegido = canales.firstOrNull { it.url == ultimo && fuentesDelCanal(it).isNotEmpty() }
            ?: canales.firstOrNull { fuentesDelCanal(it).isNotEmpty() }
        val pos = adaptador.canales.indexOf(elegido).coerceAtLeast(0)
        if (modo == Modo.INICIO) enfocarTarjeta(pos)
        if (elegido != null) {
            seleccionInicialHecha = true
            ponerEnVideo(elegido)
        } else if (!primeraVez) mostrarAviso("No encontré canales 🥺")
    }

    private fun leerAsset(nombre: String) = assets.open(nombre).bufferedReader().use { it.readText() }

    /** Solo lo que viene dentro del APK (sin red): tarda milisegundos. */
    private fun cargarIncluidos(): List<Canal> {
        val internet = mutableListOf<Canal>()
        try { internet += Fuentes.leerM3u(leerAsset("canales.m3u"), NUMERO_INICIAL_INTERNET) } catch (_: Exception) { }
        try { internet += Fuentes.leerM3u(leerAsset("canales_mexico.m3u"), NUMERO_INICIAL_MEXICO) } catch (_: Exception) { }
        return Fuentes.combinar(emptyList(), internet)
    }

    /** Antena + todas las listas; cada fuente se pide en paralelo y si una falla las demás siguen. */
    private suspend fun cargarTodo(): Pair<List<Canal>, List<String>> = withContext(Dispatchers.IO) {
        val avisos = java.util.Collections.synchronizedList(mutableListOf<String>())
        val ipManual = prefs.getString(K_IP, "").orEmpty().trim()
        val transcode = prefs.getString(K_TRANSCODE, "").orEmpty().trim()
        val urlLista = prefs.getString(K_LISTA, "").orEmpty().trim()

        coroutineScope {
            val antenaJob = async {
                val antena = mutableListOf<Canal>()
                val lineups = if (ipManual.isNotEmpty()) {
                    listOf(Fuentes.lineupDesdeIp(ipManual))
                } else {
                    // Sin sintonizador simplemente no hay canales de antena.
                    try { Fuentes.buscarHdhomerun() } catch (e: Exception) { emptyList() }
                }
                for (l in lineups) {
                    try {
                        antena += Fuentes.canalesHdhomerun(l, transcode)
                    } catch (e: Exception) {
                        avisos += "HDHomeRun no responde (${e.message})"
                    }
                }
                antena
            }
            val incluidaJob = async {
                try { Fuentes.leerM3u(leerAsset("canales.m3u"), NUMERO_INICIAL_INTERNET) } catch (e: Exception) {
                    avisos += "Lista incluida: ${e.message}"; emptyList<Canal>()
                }
            }
            // Canales de México de repos públicos (iptv-org, Free-TV). Primero la versión más
            // nueva de GitHub, para no tener que reinstalar; si no responde, la que viene en el APK.
            val mexicoJob = async {
                try {
                    val texto = try {
                        Fuentes.descargarTexto(LISTA_MEXICO_GITHUB, 5_000)
                            .takeIf { it.startsWith("#EXTM3U") } ?: error("lista vacía")
                    } catch (_: Exception) {
                        leerAsset("canales_mexico.m3u")
                    }
                    Fuentes.leerM3u(texto, NUMERO_INICIAL_MEXICO)
                } catch (e: Exception) {
                    avisos += "Canales de México: ${e.message}"; emptyList<Canal>()
                }
            }
            // Catálogo adicional curado: si la lista externa no responde, no pasa nada.
            val oficialesJob = async {
                try {
                    Fuentes.leerM3u(Fuentes.descargarTexto(LISTA_OFICIAL_GRATUITA, 5_000), NUMERO_INICIAL_OFICIALES)
                } catch (_: Exception) { emptyList<Canal>() }
            }
            val extraJob = async {
                if (urlLista.isEmpty()) emptyList<Canal>() else try {
                    Fuentes.leerM3u(Fuentes.descargarTexto(urlLista), NUMERO_INICIAL_EXTRA)
                } catch (e: Exception) {
                    avisos += "Lista M3U extra: ${e.message}"; emptyList<Canal>()
                }
            }
            val internet = incluidaJob.await() + mexicoJob.await() + oficialesJob.await() + extraJob.await()
            val todos = withContext(Dispatchers.Default) { Fuentes.combinar(antenaJob.await(), internet) }
            Pair(todos, avisos.toList())
        }
    }

    // ================================================================ Favoritos

    private fun favoritos(): Set<String> = prefs.getStringSet(K_FAVORITOS, emptySet()).orEmpty()

    private fun esFavorito(c: Canal) = claveFavorito(c) in favoritos()

    /** Orden manual y persistente de favoritos. */
    private fun ordenFavoritos(): MutableList<String> {
        val activos = favoritos()
        val guardado = prefs.getString(K_ORDEN_FAVORITOS, "").orEmpty()
            .split('\n').filter { it.isNotBlank() && it in activos }
        val orden = guardado.toMutableList()
        // Al migrar favoritos de versiones anteriores, conserva su orden actual en catálogo.
        canalesSinOrden.forEach { canal ->
            val clave = claveFavorito(canal)
            if (clave in activos && clave !in orden) orden.add(clave)
        }
        activos.forEach { if (it !in orden) orden.add(it) }
        return orden
    }

    private fun guardarOrdenFavoritos(orden: List<String>) {
        prefs.edit().putString(K_ORDEN_FAVORITOS, orden.joinToString("\n")).apply()
    }

    private fun ordenarFavoritos(lista: List<Canal>): List<Canal> {
        val f = favoritos()
        if (f.isEmpty()) return lista
        val posiciones = ordenFavoritos().withIndex().associate { it.value to it.index }
        val (fav, resto) = lista.partition { claveFavorito(it) in f }
        return fav.sortedBy { posiciones[claveFavorito(it)] ?: Int.MAX_VALUE } + resto
    }

    private fun moverFavorito(c: Canal, direccion: Int) {
        val clave = claveFavorito(c)
        if (clave !in favoritos()) return
        val orden = ordenFavoritos()
        val desde = orden.indexOf(clave)
        val hasta = (desde + direccion).coerceIn(0, orden.lastIndex)
        if (desde < 0 || desde == hasta) {
            Toast.makeText(this, "Ese favorito ya está en esa posición.", Toast.LENGTH_SHORT).show()
            return
        }
        val movido = orden.removeAt(desde)
        orden.add(hasta, movido)
        guardarOrdenFavoritos(orden)
        canales = ordenarFavoritos(canalesSinOrden)
        filtrar(buscador.text.toString(), reiniciar = false)
        Toast.makeText(this, "Orden de favoritos actualizado ⭐", Toast.LENGTH_SHORT).show()
    }

    private fun cambiarFavorito(c: Canal) {
        val f = favoritos().toMutableSet()
        val clave = claveFavorito(c)
        val agregado = if (f.remove(clave)) false else f.add(clave)
        val orden = ordenFavoritos().apply {
            if (agregado && clave !in this) add(clave)
            if (!agregado) remove(clave)
        }
        // Recordar dónde estabas para no brincar al principio de la lista.
        val posAntes = adaptador.canales.indexOf(c)
        val scrollAntes = rejilla.layoutManager?.onSaveInstanceState()
        prefs.edit().putStringSet(K_FAVORITOS, f).apply()
        guardarOrdenFavoritos(orden)
        adaptador.favoritos = f
        canales = ordenarFavoritos(canalesSinOrden)
        filtrar(buscador.text.toString(), reiniciar = false)
        if (modo == Modo.INICIO && posAntes >= 0) {
            // El canal se fue arriba (favoritos primero), pero el foco y el scroll se quedan donde estabas.
            rejilla.layoutManager?.onRestoreInstanceState(scrollAntes)
            val p = posAntes.coerceAtMost(adaptador.canales.size - 1)
            adaptador.mostrarHasta(p)
            rejilla.post {
                rejilla.layoutManager?.onRestoreInstanceState(scrollAntes)
                rejilla.post { rejilla.findViewHolderForAdapterPosition(p)?.itemView?.requestFocus() }
            }
        }
        Toast.makeText(
            this,
            if (agregado) "⭐ ${c.nombre} está en favoritos" else "${c.nombre} ya no está en favoritos",
            Toast.LENGTH_SHORT,
        ).show()
    }

    private fun filtrar(texto: String, reiniciar: Boolean) {
        val q = normalizar(texto)
        val lista = if (q.isEmpty()) canales else canales.filter { c ->
            normalizar(c.nombre).contains(q) ||
                normalizar(c.grupo).contains(q) ||
                c.numero.startsWith(q) ||
                c.numero.replace(".", "").startsWith(q.replace(".", ""))
        }
        if (reiniciar) adaptador.reiniciarPaginas()
        adaptador.canales = lista
        sinResultados.visibility = if (lista.isEmpty() && canales.isNotEmpty()) View.VISIBLE else View.GONE
    }

    private fun enfocarTarjeta(pos: Int) {
        val total = adaptador.canales.size
        if (total == 0) return
        val p = pos.coerceIn(0, total - 1)
        adaptador.mostrarHasta(p)   // carga perezosa: crea su página si todavía no existe
        rejilla.scrollToPosition(p)
        rejilla.post {
            rejilla.findViewHolderForAdapterPosition(p)?.itemView?.requestFocus()
                ?: rejilla.requestFocus()
        }
    }

    private fun alEnfocar(c: Canal) {
        infoNumero.text = c.numero
        infoNombre.text = c.nombre
        infoDetalle.text = when {
            fuentesDelCanal(c).isEmpty() -> "⚠ Sin señal gratuita de internet disponible · ${c.grupo}"
            c.antena -> "📡 HDHomeRun opcional · ${c.grupo}"
            else -> "🌐 Internet · ${c.grupo}"
        }
        // Espera tantito antes de cambiar la vista previa, por si sigues moviéndote.
        previaPendiente = c
        manejador.removeCallbacks(mostrarPrevia)
        manejador.postDelayed(mostrarPrevia, 650)
    }

    private fun alElegir(c: Canal) {
        manejador.removeCallbacks(mostrarPrevia)
        if (actual != c) {
            reintentos = 0
            reproducir(c)
        }
        entrarPantallaCompleta()
    }

    /** Pone el canal en el recuadro de video (vista previa o pantalla completa). */
    private fun ponerEnVideo(c: Canal) {
        if (actual != c) {
            reintentos = 0
            reproducir(c)
        }
    }

    /** Siguiente / anterior canal que sí se pueda ver. */
    private fun cambiar(direccion: Int) {
        val visibles = canales.filter { fuentesDelCanal(it).isNotEmpty() }
        if (visibles.isEmpty()) return
        val i = visibles.indexOf(actual)
        val n = visibles.size
        val sig = visibles[(((if (i < 0) 0 else i + direccion) % n) + n) % n]
        reintentos = 0
        reproducir(sig)
        mostrarCartel(sig)
    }

    // ================================================================ Modos

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun entrarPantallaCompleta() {
        modo = Modo.COMPLETO
        ocultarTeclado()
        inicio.visibility = View.GONE
        marcoVideo.layoutParams = (marcoVideo.layoutParams as FrameLayout.LayoutParams).apply {
            width = FrameLayout.LayoutParams.MATCH_PARENT
            height = FrameLayout.LayoutParams.MATCH_PARENT
            setMargins(0, 0, 0, 0)
        }
        marcoVideo.clipToOutline = false
        marcoVideo.setBackgroundColor(Color.BLACK)
        reproductor?.volume = 1f
        actual?.let { mostrarCartel(it) }
    }

    private fun salirDePantallaCompleta() {
        modo = Modo.INICIO
        cartel.visibility = View.GONE
        marcoVideo.layoutParams = (marcoVideo.layoutParams as FrameLayout.LayoutParams).apply {
            width = dp(400)
            height = dp(225)
            setMargins(dp(40), dp(112), 0, 0)
        }
        marcoVideo.setBackgroundResource(R.drawable.marco_video)
        marcoVideo.clipToOutline = true
        inicio.visibility = View.VISIBLE
        reproductor?.volume = VOLUMEN_PREVIA
        val pos = adaptador.canales.indexOf(actual)
        enfocarTarjeta(if (pos >= 0) pos else 0)
    }

    // ================================================================ Interfaz

    private fun mostrarAviso(texto: String) {
        aviso.text = texto
        aviso.visibility = View.VISIBLE
    }

    private fun mostrarCartel(c: Canal) {
        cartelNumero.text = c.numero
        cartelNombre.text = c.nombre
        cartelFuente.text = if (c.antena) "📡 HDHomeRun opcional" else "🌐 ${c.grupo}"
        cartelLogo.background.mutate().let { (it as? android.graphics.drawable.GradientDrawable)?.setColor(colorDe(c)) }
        if (c.logo != null) cartelLogo.load(c.logo) else cartelLogo.setImageDrawable(null)
        cartel.visibility = View.VISIBLE
        manejador.removeCallbacks(ocultarCartel)
        manejador.postDelayed(ocultarCartel, 4000)
    }

    private fun ocultarTeclado() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(buscador.windowToken, 0)
    }

    private fun abrirVix() {
        val lanzar = packageManager.getLaunchIntentForPackage(PAQUETE_VIX)
            ?: packageManager.getLeanbackLaunchIntentForPackage(PAQUETE_VIX)
        try {
            if (lanzar != null) {
                startActivity(lanzar)
            } else {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("amzn://apps/android?p=$PAQUETE_VIX")))
            }
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, "Busca la app ViX en la tienda de tu Fire TV", Toast.LENGTH_LONG).show()
        }
    }

    /** Selector de canal para administrar individualmente sus señales y respaldos. */
    private fun abrirSelectorCanalesSenales() {
        val disponibles = canales
        if (disponibles.isEmpty()) {
            Toast.makeText(this, "Primero carga el catálogo de canales.", Toast.LENGTH_SHORT).show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("🛠 Señales por canal")
            .setItems(disponibles.map { c ->
                if (c.soloAntena) "${c.numero} · ${c.nombre}  (sin señal de internet)"
                else "${c.numero} · ${c.nombre}  (${fuentesDelCanal(c).size}/${1 + c.alternativas.size} activas)"
            }.toTypedArray()) { _, cual ->
                configurarSenalesCanal(disponibles[cual])
            }
            .setNegativeButton("Cerrar", null)
            .show()
    }

    private fun textoBotonFavorito(c: Canal) =
        if (esFavorito(c)) "💔 Quitar de favoritos" else "⭐ Favorito"

    /** Panel de señales con tarjetas verticales legibles y orden manual de favoritos. */
    private fun configurarSenalesCanal(c: Canal) {
        val densidad = resources.displayMetrics.density
        fun px(v: Int) = (v * densidad).toInt()
        val fuentes = (listOf(c.url) + c.alternativas).distinct()
            .filter { it.startsWith("http", ignoreCase = true) }
        val fuentePredeterminada = prefs.getString(K_FUENTE_PREFERIDA + c.url, null) ?: fuentes.firstOrNull()
        val fallidas = prefs.getStringSet(K_FUENTES_FAIL, emptySet()).orEmpty()
        val contenido = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(18), px(10), px(18), px(14))
        }
        lateinit var dialogo: AlertDialog
        fun fondoControl(enfocado: Boolean) = android.graphics.drawable.GradientDrawable().apply {
            setColor(if (enfocado) tema.acento else tema.panel)
            cornerRadius = px(12).toFloat()
            setStroke(if (enfocado) px(3) else px(1), if (enfocado) Color.WHITE else tema.borde)
        }
        fun fondoConFoco() = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), fondoControl(true))
            addState(intArrayOf(), fondoControl(false))
        }
        fun accion(texto: String, ejecutar: () -> Unit): TextView =
            TextView(this).apply {
                text = texto
                textSize = 14f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                isFocusable = true
                isFocusableInTouchMode = true
                isClickable = true
                setTextColor(tema.textoFuerte)
                setPadding(px(12), px(12), px(12), px(12))
                background = fondoConFoco()
                setOnFocusChangeListener { _, enfocado ->
                    setTextColor(if (enfocado) Color.WHITE else tema.textoFuerte)
                }
                setOnClickListener { ejecutar() }
            }
        val barraSuperior = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        barraSuperior.addView(TextView(this).apply {
            text = "Administra las señales de ${c.nombre}. Puedes probarlas por separado; si una falla, el reproductor intentará la siguiente activa."
            textSize = 14f
            setTextColor(tema.textoFuerte)
            setPadding(0, 0, px(12), px(12))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        barraSuperior.addView(accion("✕  Cerrar") {
            dialogo.dismiss()
        }, LinearLayout.LayoutParams(px(112), LinearLayout.LayoutParams.WRAP_CONTENT))
        contenido.addView(barraSuperior)
        val accionesFavoritos = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        accionesFavoritos.addView(accion(if (esFavorito(c)) "💔 Quitar favorito" else "⭐ Agregar favorito") {
            cambiarFavorito(c)
            dialogo.dismiss()
            configurarSenalesCanal(c)
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        if (esFavorito(c)) {
            accionesFavoritos.addView(accion("↑ Subir") {
                moverFavorito(c, -1)
                dialogo.dismiss()
                configurarSenalesCanal(c)
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.65f).apply { marginStart = px(8) })
            accionesFavoritos.addView(accion("↓ Bajar") {
                moverFavorito(c, 1)
                dialogo.dismiss()
                configurarSenalesCanal(c)
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.65f).apply { marginStart = px(8) })
        }
        contenido.addView(accionesFavoritos)
        contenido.addView(View(this).apply {
            setBackgroundColor(0x33888888)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, px(1)).apply {
                topMargin = px(14); bottomMargin = px(10)
            }
        })
        if (fuentes.isEmpty()) contenido.addView(TextView(this).apply {
            text = "Todavía no hay una URL gratuita de internet registrada para este canal. No se bloqueará por requerir antena; simplemente falta una señal en línea compatible."
            textSize = 14f
            setTextColor(tema.textoSuave)
            setPadding(px(4), px(12), px(4), px(12))
        })
        fuentes.forEachIndexed { i, url ->
            val tarjeta = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(px(14), px(12), px(14), px(12))
                background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(tema.panel)
                    cornerRadius = px(14).toFloat()
                    setStroke(px(1), if (url == fuentePredeterminada) tema.acento else 0x33888888)
                }
            }
            tarjeta.addView(TextView(this).apply {
                text = (if (url == fuentePredeterminada) "★ SEÑAL PREDETERMINADA" else "SEÑAL ${i + 1}") +
                    (if (url in fallidas) "  ·  ⚠ Falló recientemente" else "  ·  Disponible")
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                setTextColor(if (url in fallidas) Color.rgb(190, 90, 40) else tema.acento)
            })
            tarjeta.addView(TextView(this).apply {
                text = url
                textSize = 12f
                setTextColor(tema.textoSuave)
                maxLines = 2
                setPadding(0, px(5), 0, px(8))
            })
            val controles = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val activa = CheckBox(this).apply {
                text = "Activa"
                textSize = 14f
                typeface = Typeface.DEFAULT_BOLD
                isFocusable = true
                isFocusableInTouchMode = true
                isChecked = !fuenteDesactivada(url)
                setTextColor(tema.textoFuerte)
                buttonTintList = ColorStateList(
                    arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                    intArrayOf(tema.acento, tema.textoSuave)
                )
                setPadding(px(10), px(8), px(10), px(8))
                background = fondoConFoco()
                setOnFocusChangeListener { _, enfocado ->
                    setTextColor(if (enfocado) Color.WHITE else tema.textoFuerte)
                }
                setOnCheckedChangeListener { _, marcada -> cambiarEstadoFuente(url, marcada) }
            }
            controles.addView(activa, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            controles.addView(accion(if (url == fuentePredeterminada) "✓ Predeterminada" else "Usar predet.") {
                prefs.edit().putString(K_FUENTE_PREFERIDA + c.url, url).apply()
                Toast.makeText(this, "Señal predeterminada actualizada.", Toast.LENGTH_SHORT).show()
                dialogo.dismiss()
                configurarSenalesCanal(c)
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.25f).apply { marginEnd = px(8) })
            controles.addView(accion("▶ Probar") {
                if (fuenteDesactivada(url)) Toast.makeText(this, "Activa la señal antes de probarla.", Toast.LENGTH_SHORT).show()
                else {
                    urlEnPrueba = url
                    reintentos = 0
                    reproducir(c, fuentesDelCanal(c).indexOf(url).coerceAtLeast(0), esPrueba = true)
                    Toast.makeText(this, "Probando esta señal de ${c.nombre}…", Toast.LENGTH_SHORT).show()
                }
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.8f))
            tarjeta.addView(controles)
            contenido.addView(tarjeta)
            if (i < fuentes.lastIndex) contenido.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(1, px(8)) })
        }
        val scroll = ScrollView(this).apply { isFillViewport = true; addView(contenido) }
        dialogo = AlertDialog.Builder(this)
            .setTitle("⚙ Señales · ${c.nombre}")
            .setView(scroll)
            .setNeutralButton("Limpiar fallos") { _, _ ->
                val nuevas = prefs.getStringSet(K_FUENTES_FAIL, emptySet()).orEmpty().toMutableSet()
                fuentes.forEach { nuevas.remove(it) }
                prefs.edit().putStringSet(K_FUENTES_FAIL, nuevas).apply()
                configurarSenalesCanal(c)
            }
            .setPositiveButton("Listo", null)
            .create()
        dialogo.show()
        dialogo.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialogo.window?.setLayout(minOf(px(820), resources.displayMetrics.widthPixels - px(48)), px(500))
        // En Android TV deja un control claramente seleccionado desde que abre el modal.
        dialogo.window?.decorView?.post { accionesFavoritos.getChildAt(0)?.requestFocus() }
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

        val ip = campo("IP del HDHomeRun (vacío = buscarlo solito)", K_IP, "192.168.1.50")
        val campoLista = campo("Lista M3U extra (opcional)", K_LISTA, "https://…/canales.m3u")
        val transcode = campo(
            "Transcodificar antena: vacío, mobile o heavy (solo HDHomeRun EXTEND)",
            K_TRANSCODE, "",
        )
        val autoInicio = CheckBox(this).apply {
            text = "📺 Abrir BienChipocludo al encender la tele"
            textSize = 16f
            isChecked = AutoInicio.activo(this@MainActivity)
            setPadding(8, 24, 0, 8)
        }
        contenedor.addView(autoInicio)
        contenedor.addView(TextView(this).apply {
            text = "🛠 Configurar señales por canal"
            textSize = 16f
            isFocusable = true
            setPadding(0, 28, 0, 16)
            setOnClickListener { abrirSelectorCanalesSenales() }
        })
        contenedor.addView(TextView(this).apply {
            text = "Versión ${Actualizador.versionActual(this@MainActivity)}"
            setPadding(0, 24, 0, 0)
        })

        AlertDialog.Builder(this)
            .setTitle("⚙ Ajustes")
            .setView(ScrollView(this).apply { addView(contenedor) })
            .setPositiveButton("Guardar") { _, _ ->
                prefs.edit()
                    .putString(K_IP, ip.text.toString().trim())
                    .putString(K_LISTA, campoLista.text.toString().trim())
                    .putString(K_TRANSCODE, transcode.text.toString().trim().lowercase())
                    .putBoolean(AutoInicio.K_ACTIVO, autoInicio.isChecked)
                    .apply()
                AutoInicio.aplicar(this)
                if (autoInicio.isChecked && AutoInicio.faltaPermiso(this)) pedirPermisoAutoInicio()
                recargar()
            }
            .setNeutralButton("↻ Recargar") { _, _ -> recargar() }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    /** Fire OS 8 (Android 11): para abrirse sola necesita "mostrar sobre otras apps". */
    private fun pedirPermisoAutoInicio() {
        AlertDialog.Builder(this)
            .setTitle("Falta un permisito 🔑")
            .setMessage(
                "Para que BienChipocludo se abra sola al encender la tele, dale el permiso de " +
                    "\"Mostrar sobre otras apps\".\n\nSi no se abre la pantalla del permiso: Configuración → " +
                    "Aplicaciones → Administrar aplicaciones instaladas → BienChipocludo → Permisos."
            )
            .setPositiveButton("Abrir permiso") { _, _ ->
                try {
                    startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                } catch (_: Exception) {
                    try { startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)) } catch (_: Exception) {
                        Toast.makeText(this, "Esta tele no tiene esa pantalla; busca el permiso en Configuración → Aplicaciones.", Toast.LENGTH_LONG).show()
                    }
                }
            }
            .setNegativeButton("Luego", null)
            .show()
    }

    // ================================================================ Tema

    private fun aplicarTema() {
        val t = Tema(
            Tonos.buscar(prefs.getString(K_TONO, null)),
            prefs.getBoolean(K_OSCURO, false),
            resources.displayMetrics.density,
        )
        tema = t
        findViewById<View>(R.id.raiz).background = t.fondo()
        window.setBackgroundDrawable(t.fondo())

        titulo.setTextColor(t.titulo)
        subtitulo.setTextColor(t.textoSuave)
        buscador.background = t.buscador()
        buscador.setTextColor(t.textoFuerte)
        buscador.setHintTextColor(t.textoSuave)
        for (b in listOf(botonActualizar, botonTema, botonAjustes)) {
            b.background = t.pildora()
            b.setTextColor(t.textoPildora())
        }
        botonYoutube.background = t.pildora()
        if (versionNueva != null) pintarBotonRegalo()

        panelInfo.background = t.redondo(t.panel, 20f)
        infoNumero.setTextColor(t.acento)
        infoNumero.background = t.redondo(t.insignia, 10f)
        infoNombre.setTextColor(t.textoFuerte)
        infoDetalle.setTextColor(t.textoSuave)
        ayudaInfo.setTextColor(t.textoSuave)
        sinResultados.setTextColor(t.textoFuerte)

        cartel.background = t.redondo(t.panel, 20f)
        cartelNumero.setTextColor(t.acento)
        cartelNombre.setTextColor(t.textoFuerte)
        cartelFuente.setTextColor(t.textoSuave)

        adaptador.tema = t
    }

    private fun pintarBotonRegalo() {
        botonActualizar.background = tema.pildoraRegalo()
        botonActualizar.setTextColor(
            ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()),
                intArrayOf(Color.WHITE, Color.parseColor("#5A3B00")),
            )
        )
    }

    /** Fondo de una opción del diálogo de personalizar: con borde oscuro al enfocarla. */
    private fun fondoOpcion(relleno: Int, bordeElegido: Int?): StateListDrawable {
        val normal = tema.redondo(relleno, 22f, bordeElegido, 4f)
        val foco = tema.redondo(relleno, 22f, Color.parseColor("#222222"), 4f)
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), foco)
            addState(intArrayOf(), normal)
        }
    }

    // ================================================================ Perfiles de uso

    /** Cada perfil guarda preferencias personales, sin duplicar URLs ni ajustes de conexión globales. */
    private fun clavesDePerfil(): Set<String> = prefs.all.keys.filter {
        it == K_OSCURO || it == K_TONO || it == K_FAVORITOS ||
            it == K_ORDEN_FAVORITOS || it == K_FUENTES_OFF ||
            it == K_FUENTES_FAIL || it.startsWith(K_FUENTE_PREFERIDA)
    }.toSet()

    private fun capturarPerfil(): String {
        val datos = JSONObject()
        for (clave in clavesDePerfil()) {
            when (val valor = prefs.all[clave]) {
                is Boolean -> datos.put(clave, valor)
                is String -> datos.put(clave, valor)
                is Set<*> -> datos.put(clave, JSONArray(valor.filterIsInstance<String>()))
            }
        }
        return datos.toString()
    }

    private fun nombresPerfiles(): MutableList<String> =
        prefs.getString(K_PERFILES, "").orEmpty().split("\n")
            .filter { it.isNotBlank() }.toMutableList()

    private fun guardarPerfil(nombre: String, activar: Boolean = true) {
        val perfiles = nombresPerfiles()
        if (nombre !in perfiles) perfiles.add(nombre)
        prefs.edit()
            .putString(K_PERFILES, perfiles.joinToString("\n"))
            .putString(K_PERFIL_DATOS + nombre, capturarPerfil())
            .apply()
        if (activar) prefs.edit().putString(K_PERFIL_ACTIVO, nombre).apply()
        Toast.makeText(this, "Perfil «$nombre» guardado 💾", Toast.LENGTH_SHORT).show()
    }

    private fun aplicarPerfil(nombre: String) {
        val json = try {
            JSONObject(prefs.getString(K_PERFIL_DATOS + nombre, "{}").orEmpty())
        } catch (_: Exception) {
            Toast.makeText(this, "No pude leer ese perfil.", Toast.LENGTH_LONG).show()
            return
        }
        val editor = prefs.edit()
        // Reemplaza solo las preferencias que pertenecen al perfil.
        clavesDePerfil().forEach { editor.remove(it) }
        val claves = json.keys()
        while (claves.hasNext()) {
            val clave = claves.next()
            when (val valor = json.get(clave)) {
                is Boolean -> editor.putBoolean(clave, valor)
                is String -> editor.putString(clave, valor)
                is JSONArray -> {
                    val conjunto = mutableSetOf<String>()
                    for (i in 0 until valor.length()) valor.optString(i).takeIf { it.isNotBlank() }?.let(conjunto::add)
                    editor.putStringSet(clave, conjunto)
                }
            }
        }
        editor.putString(K_PERFIL_ACTIVO, nombre).apply()
        aplicarTema()
        adaptador.favoritos = favoritos()
        canales = ordenarFavoritos(canalesSinOrden)
        filtrar(buscador.text.toString(), reiniciar = true)
        Toast.makeText(this, "Perfil «$nombre» activado ✨", Toast.LENGTH_SHORT).show()
    }

    private fun aplicarPerfilActivoAlIniciar() {
        val nombre = prefs.getString(K_PERFIL_ACTIVO, null) ?: return
        val json = try { JSONObject(prefs.getString(K_PERFIL_DATOS + nombre, "{}").orEmpty()) }
        catch (_: Exception) { return }
        val editor = prefs.edit()
        clavesDePerfil().forEach { editor.remove(it) }
        val claves = json.keys()
        while (claves.hasNext()) {
            val clave = claves.next()
            when (val valor = json.opt(clave)) {
                is Boolean -> editor.putBoolean(clave, valor)
                is String -> editor.putString(clave, valor)
                is JSONArray -> {
                    val conjunto = mutableSetOf<String>()
                    for (i in 0 until valor.length()) valor.optString(i).takeIf { it.isNotBlank() }?.let(conjunto::add)
                    editor.putStringSet(clave, conjunto)
                }
            }
        }
        editor.apply()
    }

    private fun abrirPerfiles() {
        val perfiles = nombresPerfiles()
        val activo = prefs.getString(K_PERFIL_ACTIVO, null)
        val opciones = perfiles.map { if (it == activo) "✓  $it (activo)" else it }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("👥 Perfiles de uso")
            .setItems(opciones) { _, cual ->
                val nombre = perfiles[cual]
                AlertDialog.Builder(this)
                    .setTitle(nombre)
                    .setItems(arrayOf("Usar este perfil", "Actualizar con la configuración actual", "Eliminar perfil")) { _, accion ->
                        when (accion) {
                            0 -> aplicarPerfil(nombre)
                            1 -> guardarPerfil(nombre, activar = nombre == activo)
                            2 -> confirmarEliminarPerfil(nombre)
                        }
                    }
                    .setNegativeButton("Volver", null)
                    .show()
            }
            .setPositiveButton("＋ Crear perfil") { _, _ -> pedirNombrePerfil() }
            .setNeutralButton("Guardar perfil actual") { _, _ ->
                val nombre = activo ?: "Mi perfil"
                guardarPerfil(nombre)
            }
            .setNegativeButton("Cerrar", null)
            .show()
    }

    private fun pedirNombrePerfil() {
        val campo = EditText(this).apply {
            hint = "Ej. Deportes, Infantil, Familiar"
            setSingleLine(true)
            setPadding(dp(20), dp(12), dp(20), dp(12))
        }
        AlertDialog.Builder(this)
            .setTitle("✨ Nuevo perfil")
            .setMessage("Se guardarán tus favoritos, el orden, el tema y las señales activadas o desactivadas.")
            .setView(campo)
            .setPositiveButton("Guardar") { _, _ ->
                val nombre = campo.text.toString().trim().take(28)
                if (nombre.isBlank()) {
                    Toast.makeText(this, "Ponle un nombre al perfil.", Toast.LENGTH_SHORT).show()
                } else {
                    guardarPerfil(nombre)
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun confirmarEliminarPerfil(nombre: String) {
        AlertDialog.Builder(this)
            .setTitle("Eliminar «$nombre»")
            .setMessage("Se borrará la configuración guardada de este perfil. No se puede deshacer.")
            .setPositiveButton("Eliminar") { _, _ ->
                val perfiles = nombresPerfiles().apply { remove(nombre) }
                val editor = prefs.edit().putString(K_PERFILES, perfiles.joinToString("\n"))
                    .remove(K_PERFIL_DATOS + nombre)
                if (prefs.getString(K_PERFIL_ACTIVO, null) == nombre) editor.remove(K_PERFIL_ACTIVO)
                editor.apply()
                Toast.makeText(this, "Perfil eliminado.", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun abrirPersonalizar() {
        val d = resources.displayMetrics.density
        fun px(v: Int) = (v * d).toInt()

        val raiz = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(24), px(4), px(24), 0)
        }
        val opcionesModo = mutableListOf<Pair<TextView, Boolean>>()
        val opcionesTono = mutableListOf<Pair<TextView, Tono>>()

        fun refrescar() {
            val oscuro = prefs.getBoolean(K_OSCURO, false)
            val elegido = Tonos.buscar(prefs.getString(K_TONO, null))
            for ((v, esOscuro) in opcionesModo) {
                val sel = esOscuro == oscuro
                v.background = fondoOpcion(if (sel) elegido.acento else Color.parseColor("#F1ECF8"), null)
                v.setTextColor(if (sel) Color.WHITE else elegido.primario)
            }
            for ((v, tono) in opcionesTono) {
                val sel = tono.clave == elegido.clave
                v.background = fondoOpcion(tono.acento, if (sel) tono.primario else null)
                v.text = (if (sel) "✓ " else "") + "${tono.emoji} ${tono.nombre}"
            }
        }

        fun encabezado(texto: String) = TextView(this).apply {
            text = texto
            textSize = 16f
            setTypeface(null, Typeface.BOLD)
            setPadding(0, px(14), 0, px(6))
        }

        fun opcion(texto: String, alElegir: () -> Unit) = TextView(this).apply {
            text = texto
            textSize = 15f
            gravity = Gravity.CENTER
            isFocusable = true
            setTextColor(Color.WHITE)
            setPadding(px(10), px(10), px(10), px(10))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                .apply { setMargins(px(5), px(5), px(5), px(5)) }
            setOnClickListener {
                alElegir()
                aplicarTema()   // se ve el cambio al instante detrás del diálogo
                refrescar()
            }
            setOnFocusChangeListener { v, enfocada ->
                val e = if (enfocada) 1.08f else 1f
                v.animate().scaleX(e).scaleY(e).setDuration(120).start()
            }
        }

        fun fila() = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }

        raiz.addView(encabezado("Perfiles de uso"))
        raiz.addView(opcion("👥 Administrar perfiles") { abrirPerfiles() }.apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        })

        raiz.addView(encabezado("Modo"))
        val filaModo = fila()
        for ((texto, oscuro) in listOf("☀️ Claro" to false, "🌙 Oscuro" to true)) {
            val v = opcion(texto) { prefs.edit().putBoolean(K_OSCURO, oscuro).apply() }
            opcionesModo += v to oscuro
            filaModo.addView(v)
        }
        raiz.addView(filaModo)

        raiz.addView(encabezado("Tono"))
        for (grupo in Tonos.todos.chunked(3)) {
            val f = fila()
            for (tono in grupo) {
                val v = opcion("") { prefs.edit().putString(K_TONO, tono.clave).apply() }
                opcionesTono += v to tono
                f.addView(v)
            }
            raiz.addView(f)
        }
        refrescar()

        AlertDialog.Builder(this)
            .setTitle("🎨 Personaliza tu BienChipocludo")
            .setView(raiz)
            .setPositiveButton("Listo 💖", null)
            .show()
        opcionesModo.firstOrNull { it.second == prefs.getBoolean(K_OSCURO, false) }?.first?.requestFocus()
    }

    // ================================================================ Actualizaciones

    private fun buscarActualizacion(silencioso: Boolean) {
        if (!silencioso) Toast.makeText(this, "Buscando actualización… 🔍", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            val nueva = try {
                withContext(Dispatchers.IO) { Actualizador.ultima() }
            } catch (e: Exception) {
                if (!silencioso) {
                    Toast.makeText(this@MainActivity, "No pude revisar GitHub: ${e.message}", Toast.LENGTH_LONG).show()
                }
                return@launch
            }
            val mia = Actualizador.versionActual(this@MainActivity)
            if (nueva != null && nueva.numero > mia) {
                versionNueva = nueva
                botonActualizar.text = "🎁 ¡Nueva versión!"
                pintarBotonRegalo()
                if (!silencioso) ofrecerActualizacion(nueva)
            } else if (!silencioso) {
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("✨ Todo al día")
                    .setMessage("Ya tienes la versión más nueva de BienChipocludo (1.0.$mia).")
                    .setPositiveButton("Ok", null)
                    .show()
            }
        }
    }

    private fun ofrecerActualizacion(v: Actualizador.Version) {
        AlertDialog.Builder(this)
            .setTitle("🎁 ¡Hay versión nueva!")
            .setMessage("BienChipocludo ${v.nombre} ya está en GitHub. ¿La descargo e instalo?")
            .setPositiveButton("¡Sí!") { _, _ -> descargarEInstalar(v) }
            .setNegativeButton("Luego", null)
            .show()
    }

    private fun descargarEInstalar(v: Actualizador.Version) {
        if (!Actualizador.puedeInstalar(this)) {
            pedirPermisoInstalar()
            return
        }
        val texto = TextView(this).apply {
            text = "Descargando… 0%"
            textSize = 18f
            setPadding(56, 32, 56, 16)
        }
        val progreso = AlertDialog.Builder(this)
            .setTitle("⬇ Descargando")
            .setView(texto)
            .setCancelable(false)
            .show()
        val destino = Actualizador.archivoDestino(this)
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    Actualizador.descargar(v.urlApk, destino) { pct ->
                        runOnUiThread {
                            texto.text = if (pct >= 0) "Descargando… $pct%" else "Descargando…"
                        }
                    }
                }
                texto.text = "Preparando instalación… ✨"
                val conSesion = withContext(Dispatchers.IO) {
                    runCatching { Actualizador.instalarConSesion(this@MainActivity, destino) }.isSuccess
                }
                progreso.dismiss()
                if (!conSesion) Actualizador.instalar(this@MainActivity, destino)
            } catch (e: Exception) {
                progreso.dismiss()
                Toast.makeText(this@MainActivity, "No se pudo descargar: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun pedirPermisoInstalar() {
        AlertDialog.Builder(this)
            .setTitle("Falta un permisito 🔑")
            .setMessage(
                "Para que BienChipocludo pueda instalar sus propias actualizaciones, actívale el permiso de " +
                    "instalar apps desconocidas.\n\nEn Fire TV: Configuración → Mi Fire TV → Opciones para " +
                    "desarrolladores → Instalar apps desconocidas → BienChipocludo.\n\nLuego vuelve a darle a Actualizar."
            )
            .setPositiveButton("Abrir ajustes") { _, _ ->
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        startActivity(
                            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName"))
                        )
                    } else {
                        startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS))
                    }
                } catch (e: Exception) {
                    try {
                        startActivity(Intent(Settings.ACTION_SETTINGS))
                    } catch (_: Exception) {
                    }
                }
            }
            .setNegativeButton("Luego", null)
            .show()
    }

    // ================================================================ Control remoto

    /** Canal de la tarjeta que tiene el foco (null si el foco está en el buscador o un botón). */
    private fun canalEnfocadoEnRejilla(): Canal? {
        if (modo != Modo.INICIO) return null
        val v = currentFocus ?: return null
        if (v.parent !== rejilla) return null
        return adaptador.canales.getOrNull(rejilla.getChildAdapterPosition(v))
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val esOk = event.keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
            event.keyCode == KeyEvent.KEYCODE_ENTER ||
            event.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER

        if (esOk) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                if (event.repeatCount == 0) {
                    mantenerOkAtendido = false
                    manejador.removeCallbacks(abrirConfigCanalPorMantenerOk)
                    // En pantalla completa: el canal que ves. En el catálogo: la tarjeta enfocada.
                    canalMantenido = if (modo == Modo.COMPLETO) actual else canalEnfocadoEnRejilla()
                    if (canalMantenido != null) {
                        manejador.postDelayed(abrirConfigCanalPorMantenerOk, MS_MANTENER_OK)
                    }
                } else if (mantenerOkAtendido) {
                    return true
                }
            } else if (event.action == KeyEvent.ACTION_UP) {
                manejador.removeCallbacks(abrirConfigCanalPorMantenerOk)
                if (mantenerOkAtendido) {
                    mantenerOkAtendido = false
                    return true
                }
            }
        }

        if (event.action != KeyEvent.ACTION_DOWN) return super.dispatchKeyEvent(event)

        if (modo == Modo.COMPLETO) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_BACK -> {
                    salirDePantallaCompleta(); return true
                }
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_CHANNEL_UP -> {
                    cambiar(+1); return true
                }
                KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                    cambiar(-1); return true
                }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER,
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_INFO -> {
                    actual?.let { mostrarCartel(it) }; return true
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

        // Catálogo
        when (event.keyCode) {
            KeyEvent.KEYCODE_MENU -> {
                abrirAjustes(); return true
            }
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                canalEnfocadoEnRejilla()?.let { cambiarFavorito(it); return true }
            }
            KeyEvent.KEYCODE_BACK -> {
                if (buscador.text.isNotEmpty()) {
                    buscador.setText("")
                    enfocarTarjeta(0)
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }
}
