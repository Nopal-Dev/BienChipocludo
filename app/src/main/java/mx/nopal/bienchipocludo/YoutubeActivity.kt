package mx.nopal.bienchipocludo

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray

/**
 * Sección ▶ YouTube: tendencias de México, búsqueda, historial y un reproductor a
 * pantalla completa que se maneja con el control.
 *
 * El reproductor es el oficial de YouTube (IFrame Player API) dentro de un WebView.
 * Para buscar y ver tendencias se usa la YouTube Data API v3 con una clave gratuita
 * (🔑 en la pantalla, o el secreto YOUTUBE_API_KEY de GitHub al compilar).
 */
class YoutubeActivity : AppCompatActivity() {

    private enum class Lista { TENDENCIAS, BUSQUEDA, HISTORIAL }

    companion object {
        // Mismas preferencias que MainActivity (archivo "tele").
        private const val K_OSCURO = "tema_oscuro"
        private const val K_TONO = "tema_tono"
        private const val K_CLAVE = "yt_clave"
        private const val K_HISTORIAL = "yt_historial"
        private const val MAX_HISTORIAL = 40
    }

    private lateinit var prefs: SharedPreferences
    private lateinit var catalogo: View
    private lateinit var buscador: EditText
    private lateinit var seccion: TextView
    private lateinit var estado: TextView
    private lateinit var rejilla: RecyclerView
    private lateinit var capaReproductor: View
    private lateinit var web: WebView
    private lateinit var cartel: View
    private lateinit var cartelTitulo: TextView
    private lateinit var cartelCanal: TextView
    private lateinit var aviso: TextView
    private lateinit var adaptador: AdaptadorVideos
    private lateinit var botones: List<TextView>

    private var lista = Lista.TENDENCIAS
    private var textoBuscado = ""
    private var siguienteToken: String? = null
    private var cargando = false
    private var indiceActual = -1
    private var reproductorListo = false   // la página del reproductor ya cargó la API
    private var cola: List<Video> = emptyList()  // videos de la lista desde la que se abrió el reproductor

    private val manejador = Handler(Looper.getMainLooper())
    private val ocultarCartel = Runnable { cartel.visibility = View.GONE }
    private val ocultarAviso = Runnable { aviso.visibility = View.GONE }

    private val origen get() = "https://$packageName"

    private val clave: String
        get() = prefs.getString(K_CLAVE, "").orEmpty().trim().ifBlank { BuildConfig.YOUTUBE_API_KEY.trim() }

    // ================================================================ Ciclo de vida

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_youtube)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        prefs = getSharedPreferences("tele", MODE_PRIVATE)

        catalogo = findViewById(R.id.catalogoYt)
        buscador = findViewById(R.id.buscadorYt)
        seccion = findViewById(R.id.seccionYt)
        estado = findViewById(R.id.estadoYt)
        rejilla = findViewById(R.id.rejillaYt)
        capaReproductor = findViewById(R.id.capaReproductorYt)
        web = findViewById(R.id.webYt)
        cartel = findViewById(R.id.cartelYt)
        cartelTitulo = findViewById(R.id.cartelTituloYt)
        cartelCanal = findViewById(R.id.cartelCanalYt)
        aviso = findViewById(R.id.avisoYt)

        val tendencias = findViewById<TextView>(R.id.botonTendencias)
        val historial = findViewById<TextView>(R.id.botonHistorial)
        val botonClave = findViewById<TextView>(R.id.botonClaveYt)
        val volver = findViewById<TextView>(R.id.botonVolverTv)
        botones = listOf(tendencias, historial, botonClave, volver)
        tendencias.setOnClickListener { mostrarTendencias() }
        historial.setOnClickListener { mostrarHistorial() }
        botonClave.setOnClickListener { pedirClave() }
        volver.setOnClickListener { finish() }

        adaptador = AdaptadorVideos(
            alEnfocar = { },
            alElegir = { pos -> reproducir(adaptador.videos, pos) },
            alLlegarAlFinal = ::cargarMas,
        )
        rejilla.layoutManager = GridLayoutManager(this, 4)
        rejilla.adapter = adaptador
        rejilla.itemAnimator = null

        buscador.setOnEditorActionListener { _, accion, _ ->
            if (accion == EditorInfo.IME_ACTION_SEARCH || accion == EditorInfo.IME_ACTION_DONE) {
                ocultarTeclado()
                buscar(buscador.text.toString())
                true
            } else false
        }

        prepararWeb()
        aplicarTema()

        when {
            clave.isNotBlank() -> mostrarTendencias()
            historialGuardado().isNotEmpty() -> mostrarHistorial()
            else -> mostrarSinClave()
        }
    }

    override fun onPause() {
        super.onPause()
        js("pausar()")
        web.onPause()
    }

    override fun onResume() {
        super.onResume()
        web.onResume()
    }

    override fun onDestroy() {
        manejador.removeCallbacksAndMessages(null)
        web.destroy()
        super.onDestroy()
    }

    // ================================================================ Tema

    private fun aplicarTema() {
        val t = Tema(
            Tonos.buscar(prefs.getString(K_TONO, null)),
            prefs.getBoolean(K_OSCURO, false),
            resources.displayMetrics.density,
        )
        findViewById<View>(R.id.raizYt).background = t.fondo()
        window.setBackgroundDrawable(t.fondo())
        findViewById<TextView>(R.id.tituloYt).setTextColor(t.titulo)
        seccion.setTextColor(t.textoSuave)
        estado.setTextColor(t.textoFuerte)
        buscador.background = t.buscador()
        buscador.setTextColor(t.textoFuerte)
        buscador.setHintTextColor(t.textoSuave)
        for (b in botones) {
            b.background = t.pildora()
            b.setTextColor(t.textoPildora())
        }
        cartel.background = t.redondo(t.panel, 20f)
        cartelTitulo.setTextColor(t.textoFuerte)
        cartelCanal.setTextColor(t.textoSuave)
        aviso.background = t.redondo(t.panel, 20f)
        aviso.setTextColor(t.textoFuerte)
        adaptador.tema = t
    }

    // ================================================================ Listas

    private fun mostrarTendencias() {
        if (clave.isBlank()) { mostrarSinClave(); return }
        lista = Lista.TENDENCIAS
        seccion.text = "🔥 Tendencias en México"
        cargarPrimeraPagina { api -> api.tendencias() }
    }

    private fun buscar(texto: String) {
        val q = texto.trim()
        if (q.isEmpty()) return
        if (clave.isBlank()) { mostrarSinClave(); return }
        lista = Lista.BUSQUEDA
        textoBuscado = q
        seccion.text = "🔎 Resultados para “$q”"
        cargarPrimeraPagina { api -> api.buscar(q) }
    }

    private fun mostrarHistorial() {
        lista = Lista.HISTORIAL
        siguienteToken = null
        seccion.text = "🕘 Lo último que viste"
        val h = historialGuardado()
        adaptador.reemplazar(h)
        if (h.isEmpty()) mostrarEstado("Todavía no has visto videos aquí 🙂") else ocultarEstado()
        enfocarPrimero()
    }

    private fun mostrarSinClave() {
        seccion.text = ""
        adaptador.reemplazar(emptyList())
        mostrarEstado(
            "Para buscar y ver tendencias necesitas una clave gratis de YouTube 🔑\n\n" +
                "1. En la compu entra a console.cloud.google.com y crea un proyecto.\n" +
                "2. Activa \"YouTube Data API v3\".\n" +
                "3. En Credenciales crea una \"Clave de API\" y cópiala.\n" +
                "4. Pégala aquí en 🔑, o guárdala en GitHub como el secreto YOUTUBE_API_KEY\n" +
                "    para que venga incluida en el APK."
        )
        botones[2].requestFocus()
    }

    private fun cargarPrimeraPagina(pedir: (YouTubeApi) -> PaginaVideos) {
        cargando = true
        siguienteToken = null
        adaptador.reemplazar(emptyList())
        mostrarEstado("Cargando… 💫")
        val api = YouTubeApi(clave)
        val listaPedida = lista
        lifecycleScope.launch {
            val resultado = withContext(Dispatchers.IO) { runCatching { pedir(api) } }
            cargando = false
            if (lista != listaPedida) return@launch
            resultado.onSuccess { pagina ->
                siguienteToken = pagina.siguiente
                adaptador.reemplazar(pagina.videos)
                if (pagina.videos.isEmpty()) mostrarEstado("No encontré videos 🥺") else ocultarEstado()
                enfocarPrimero()
            }.onFailure { e ->
                mostrarEstado("😿 ${e.message ?: "No se pudo conectar con YouTube"}")
            }
        }
    }

    /** Carga perezosa: siguiente página cuando la rejilla se acerca al final. */
    private fun cargarMas() {
        val token = siguienteToken ?: return
        if (cargando || lista == Lista.HISTORIAL || clave.isBlank()) return
        cargando = true
        val api = YouTubeApi(clave)
        val listaPedida = lista
        val q = textoBuscado
        lifecycleScope.launch {
            val resultado = withContext(Dispatchers.IO) {
                runCatching { if (listaPedida == Lista.BUSQUEDA) api.buscar(q, token) else api.tendencias(token) }
            }
            cargando = false
            if (lista != listaPedida) return@launch
            resultado.onSuccess { pagina ->
                siguienteToken = pagina.siguiente
                adaptador.agregar(pagina.videos)
            }
        }
    }

    private fun mostrarEstado(texto: String) {
        estado.text = texto
        estado.visibility = View.VISIBLE
    }

    private fun ocultarEstado() {
        estado.visibility = View.GONE
    }

    private fun enfocarPrimero() {
        if (adaptador.itemCount == 0) return
        rejilla.scrollToPosition(0)
        rejilla.post {
            rejilla.findViewHolderForAdapterPosition(0)?.itemView?.requestFocus() ?: rejilla.requestFocus()
        }
    }

    // ================================================================ Historial

    private fun historialGuardado(): List<Video> = try {
        val arr = JSONArray(prefs.getString(K_HISTORIAL, "[]"))
        (0 until arr.length()).map { Video.deJson(arr.getJSONObject(it)) }
    } catch (_: Exception) {
        emptyList()
    }

    private fun guardarEnHistorial(v: Video) {
        val nuevo = (listOf(v) + historialGuardado().filter { it.id != v.id }).take(MAX_HISTORIAL)
        val arr = JSONArray()
        nuevo.forEach { arr.put(it.aJson()) }
        prefs.edit().putString(K_HISTORIAL, arr.toString()).apply()
    }

    // ================================================================ Clave

    private fun pedirClave() {
        val campo = EditText(this).apply {
            setText(prefs.getString(K_CLAVE, ""))
            hint = if (BuildConfig.YOUTUBE_API_KEY.isNotBlank()) "Usando la clave incluida en el APK" else "AIza…"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI
            maxLines = 1
        }
        val caja = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val d = resources.displayMetrics.density
            setPadding((22 * d).toInt(), (8 * d).toInt(), (22 * d).toInt(), 0)
            addView(TextView(context).apply {
                text = "Clave de API de YouTube Data API v3 (gratis en console.cloud.google.com)."
                textSize = 14f
            })
            addView(campo)
        }
        AlertDialog.Builder(this)
            .setTitle("🔑 Clave de YouTube")
            .setView(caja)
            .setPositiveButton("Guardar") { _, _ ->
                prefs.edit().putString(K_CLAVE, campo.text.toString().trim()).apply()
                mostrarTendencias()
            }
            .setNeutralButton("Borrar") { _, _ ->
                prefs.edit().remove(K_CLAVE).apply()
                if (clave.isBlank()) mostrarSinClave() else mostrarTendencias()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    // ================================================================ Reproductor

    @SuppressLint("SetJavaScriptEnabled")
    private fun prepararWeb() {
        web.setBackgroundColor(Color.BLACK)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.mediaPlaybackRequiresUserGesture = false
        web.webChromeClient = WebChromeClient()
        web.addJavascriptInterface(Puente(), "Android")
    }

    /** Página mínima con el reproductor oficial; el baseUrl le da a YouTube el Referer de la app. */
    private fun paginaReproductor(id: String) = """
        <!DOCTYPE html><html><head>
        <meta name="viewport" content="width=device-width, initial-scale=1">
        <style>html,body{margin:0;width:100%;height:100%;background:#000;overflow:hidden}
        #p{position:absolute;top:0;left:0;width:100%;height:100%}</style></head>
        <body><div id="p"></div>
        <script>
        var player = null;
        function onYouTubeIframeAPIReady() {
          player = new YT.Player('p', {
            width: '100%', height: '100%', videoId: '$id',
            playerVars: { autoplay: 1, controls: 0, rel: 0, playsinline: 1, fs: 0,
                          iv_load_policy: 3, modestbranding: 1, hl: 'es', origin: '$origen' },
            events: {
              onReady: function (e) { e.target.playVideo(); Android.evento('listo', 0); },
              onStateChange: function (e) { Android.evento('estado', e.data); },
              onError: function (e) { Android.evento('error', e.data); }
            }
          });
        }
        function cargar(id) { if (player) player.loadVideoById(id); }
        function alternar() {
          if (!player) return;
          if (player.getPlayerState() == 1) player.pauseVideo(); else player.playVideo();
        }
        function pausar() { if (player && player.pauseVideo) player.pauseVideo(); }
        function saltar(s) {
          if (!player) return;
          player.seekTo(Math.max(0, player.getCurrentTime() + s), true);
        }
        function tiempo() {
          if (!player || !player.getCurrentTime) return '';
          return player.getCurrentTime() + '|' + player.getDuration();
        }
        </script>
        <script src="https://www.youtube.com/iframe_api"></script>
        </body></html>
    """.trimIndent()

    private fun reproducir(lista: List<Video>, indice: Int) {
        val v = lista.getOrNull(indice) ?: return
        cola = lista
        indiceActual = indice
        guardarEnHistorial(v)
        ocultarTeclado()

        val abierto = capaReproductor.visibility == View.VISIBLE
        capaReproductor.visibility = View.VISIBLE
        catalogo.visibility = View.INVISIBLE
        if (abierto && reproductorListo) {
            js("cargar('${v.id}')")
        } else {
            reproductorListo = false
            web.loadDataWithBaseURL(origen, paginaReproductor(v.id), "text/html", "UTF-8", null)
        }
        mostrarCartel()
    }

    private fun cerrarReproductor() {
        js("pausar()")
        web.loadUrl("about:blank")
        reproductorListo = false
        capaReproductor.visibility = View.GONE
        cartel.visibility = View.GONE
        aviso.visibility = View.GONE
        catalogo.visibility = View.VISIBLE
        // Regresa el foco al video que estabas viendo, si está en la rejilla.
        val pos = adaptador.videos.indexOfFirst { it.id == cola.getOrNull(indiceActual)?.id }
        if (pos >= 0) {
            rejilla.scrollToPosition(pos)
            rejilla.post { rejilla.findViewHolderForAdapterPosition(pos)?.itemView?.requestFocus() }
        }
    }

    private fun otroVideo(direccion: Int) {
        if (cola.isEmpty()) return
        val sig = indiceActual + direccion
        if (sig !in cola.indices) {
            mostrarAviso(if (direccion > 0) "Ya no hay más videos en la lista" else "Es el primero de la lista")
            return
        }
        reproducir(cola, sig)
    }

    private fun mostrarCartel() {
        val v = cola.getOrNull(indiceActual) ?: return
        cartelTitulo.text = v.titulo
        cartelCanal.text = v.canal
        cartel.visibility = View.VISIBLE
        manejador.removeCallbacks(ocultarCartel)
        manejador.postDelayed(ocultarCartel, 4500)
        // Agrega el tiempo transcurrido cuando el reproductor lo sepa.
        web.evaluateJavascript("tiempo()") { r ->
            val partes = r.trim('"').split('|')
            val actual = partes.getOrNull(0)?.toDoubleOrNull() ?: return@evaluateJavascript
            val total = partes.getOrNull(1)?.toDoubleOrNull() ?: 0.0
            val tiempo = if (total > 0) "${reloj(actual)} / ${reloj(total)}" else reloj(actual)
            cartelCanal.text = "${v.canal}  ·  $tiempo"
        }
    }

    private fun reloj(seg: Double): String {
        val s = seg.toLong()
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, (s % 3600) / 60, s % 60)
        else "%d:%02d".format(s / 60, s % 60)
    }

    private fun mostrarAviso(texto: String, ms: Long = 1500) {
        aviso.text = texto
        aviso.visibility = View.VISIBLE
        manejador.removeCallbacks(ocultarAviso)
        if (ms > 0) manejador.postDelayed(ocultarAviso, ms)
    }

    private fun js(codigo: String) {
        if (capaReproductor.visibility == View.VISIBLE) web.evaluateJavascript(codigo, null)
    }

    private fun alEvento(tipo: String, valor: Int) {
        if (capaReproductor.visibility != View.VISIBLE) return
        when (tipo) {
            "listo" -> reproductorListo = true
            "estado" -> when (valor) {
                0 -> otroVideo(+1)                                   // terminó: sigue el próximo
                1 -> { manejador.removeCallbacks(ocultarAviso); aviso.visibility = View.GONE }
                2 -> mostrarAviso("⏸ En pausa", 0)
                3 -> mostrarAviso("Cargando… 💫", 0)
            }
            "error" -> videoNoDisponible(valor)
        }
    }

    private fun videoNoDisponible(codigo: Int) {
        val v = cola.getOrNull(indiceActual) ?: return
        aviso.visibility = View.GONE
        val motivo = when (codigo) {
            101, 150 -> "Quien subió este video no deja verlo fuera de YouTube."
            100 -> "Este video ya no existe o es privado."
            153 -> "YouTube rechazó el reproductor (error 153)."
            else -> "YouTube no pudo reproducir este video (error $codigo)."
        }
        AlertDialog.Builder(this)
            .setTitle("😿 ${v.titulo}")
            .setMessage(motivo)
            .setPositiveButton("Siguiente video") { _, _ -> otroVideo(+1) }
            .setNeutralButton("Abrir en la app de YouTube") { _, _ -> abrirEnAppYoutube(v) }
            .setNegativeButton("Cerrar") { _, _ -> cerrarReproductor() }
            .show()
    }

    private fun abrirEnAppYoutube(v: Video) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/watch?v=${v.id}")))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, "No encontré la app de YouTube en esta tele.", Toast.LENGTH_LONG).show()
        }
    }

    private inner class Puente {
        @JavascriptInterface
        fun evento(tipo: String, valor: Int) {
            runOnUiThread { alEvento(tipo, valor) }
        }
    }

    private fun ocultarTeclado() {
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager)
            .hideSoftInputFromWindow(buscador.windowToken, 0)
    }

    // ================================================================ Control remoto

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (capaReproductor.visibility != View.VISIBLE) return super.dispatchKeyEvent(event)

        val codigo = event.keyCode
        if (codigo == KeyEvent.KEYCODE_VOLUME_UP || codigo == KeyEvent.KEYCODE_VOLUME_DOWN ||
            codigo == KeyEvent.KEYCODE_VOLUME_MUTE || codigo == KeyEvent.KEYCODE_HOME
        ) return super.dispatchKeyEvent(event)
        if (event.action != KeyEvent.ACTION_DOWN) return true

        when (codigo) {
            KeyEvent.KEYCODE_BACK -> cerrarReproductor()
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                if (event.repeatCount == 0) { js("alternar()"); mostrarCartel() }
            }
            KeyEvent.KEYCODE_DPAD_LEFT -> { js("saltar(-10)"); mostrarAviso("⏪ 10 s"); mostrarCartel() }
            KeyEvent.KEYCODE_DPAD_RIGHT -> { js("saltar(10)"); mostrarAviso("⏩ 10 s"); mostrarCartel() }
            KeyEvent.KEYCODE_MEDIA_REWIND -> { js("saltar(-30)"); mostrarAviso("⏪ 30 s"); mostrarCartel() }
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> { js("saltar(30)"); mostrarAviso("⏩ 30 s"); mostrarCartel() }
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_CHANNEL_UP ->
                if (event.repeatCount == 0) otroVideo(+1)
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_CHANNEL_DOWN ->
                if (event.repeatCount == 0) otroVideo(-1)
            KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_INFO -> mostrarCartel()
        }
        return true
    }
}
