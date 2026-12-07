package mx.nopal.bienchipocludo

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray

/**
 * Sección YouTube con look de tele: menú lateral (Buscar, Inicio, Shorts, Suscripciones,
 * Tendencias, Me gusta, Historial, Cuenta), rejilla de miniaturas grandes y reproductor
 * oficial de YouTube (IFrame Player API) a pantalla completa o vertical para Shorts.
 *
 * Funciona en tres niveles:
 *  - sin nada: "Mis canales" con los feeds públicos de YouTube (a veces fallan);
 *  - con clave de API (🔑 o secreto YOUTUBE_API_KEY): buscador, tendencias, API estable;
 *  - con sesión (👤, varias cuentas): tus suscripciones y tus 👍.
 */
class YoutubeActivity : AppCompatActivity() {

    private enum class Seccion { BUSCAR, INICIO, SHORTS, SUSCRIPCIONES, CANAL, TENDENCIAS, ME_GUSTA, HISTORIAL }

    companion object {
        private const val K_CLAVE = "yt_clave"
        private const val K_HISTORIAL = "yt_historial"
        private const val K_CANALES = "yt_canales"
        private const val MAX_HISTORIAL = 60
        private const val MAX_VIDEOS = 200
        private const val VIGENCIA_CACHE_MS = 10 * 60 * 1000L
        private val ROJO = Color.parseColor("#FFFF0033")
    }

    private lateinit var prefs: SharedPreferences
    private lateinit var cuenta: CuentaYouTube
    private lateinit var catalogo: View
    private lateinit var menu: LinearLayout
    private lateinit var tituloSeccion: TextView
    private lateinit var seccionTexto: TextView
    private lateinit var buscador: EditText
    private lateinit var estado: TextView
    private lateinit var rejilla: RecyclerView
    private lateinit var distribucion: GridLayoutManager
    private lateinit var capaReproductor: View
    private lateinit var marcoWeb: FrameLayout
    private lateinit var web: WebView
    private lateinit var cartel: View
    private lateinit var cartelTitulo: TextView
    private lateinit var cartelCanal: TextView
    private lateinit var progreso: ProgressBar
    private lateinit var tiempo: TextView
    private lateinit var panelShort: View
    private lateinit var shortTitulo: TextView
    private lateinit var shortCanal: TextView
    private lateinit var aviso: TextView
    private lateinit var adaptador: AdaptadorYt

    private var seccion = Seccion.INICIO
    private var canalAbierto: CanalYt? = null
    private var textoBuscado = ""
    private var siguienteToken: String? = null
    private var cargando = false
    private var cola: List<Video> = emptyList()
    private var indiceActual = -1
    private var reproductorListo = false
    private val botonesMenu = LinkedHashMap<Seccion, View>()
    private val etiquetasMenu = mutableListOf<TextView>()
    private var menuAbierto = false

    /** Caché por sección (y cuenta) para no gastar cuota al ir y venir. */
    private class EnCache(val elementos: List<ElementoYt>, val cuando: Long, val llave: String)
    private val cache = HashMap<Seccion, EnCache>()

    private val manejador = Handler(Looper.getMainLooper())
    private val ocultarCartel = Runnable { cartel.visibility = View.GONE }
    private val ocultarAviso = Runnable { aviso.visibility = View.GONE }
    private val actualizarTiempo = object : Runnable {
        override fun run() {
            if (cartel.visibility != View.VISIBLE || capaReproductor.visibility != View.VISIBLE) return
            pedirTiempo()
            manejador.postDelayed(this, 1000)
        }
    }

    private val origen get() = "https://$packageName"

    private val clave: String
        get() = prefs.getString(K_CLAVE, "").orEmpty().trim().ifBlank { BuildConfig.YOUTUBE_API_KEY.trim() }

    /** Hay forma de usar la API oficial: con tu sesión o con la clave. */
    private val puedeUsarApi: Boolean get() = clave.isNotBlank() || cuenta.conectada

    /** Cliente de la API: con tu sesión si iniciaste, si no con la clave. Llamar en hilo de fondo. */
    private fun apiActual(): YouTubeApi =
        if (cuenta.conectada) YouTubeApi(clave, cuenta.tokenVigente()) else YouTubeApi(clave)

    private val llaveCache get() = (cuenta.activa?.id ?: "sin-sesion") + "|" + clave.takeLast(4)

    // ================================================================ Ciclo de vida

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_youtube)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.setBackgroundDrawableResource(android.R.color.black)
        prefs = getSharedPreferences("tele", MODE_PRIVATE)
        cuenta = CuentaYouTube(prefs)

        catalogo = findViewById(R.id.catalogoYt)
        menu = findViewById(R.id.menuYt)
        tituloSeccion = findViewById(R.id.tituloSeccionYt)
        seccionTexto = findViewById(R.id.seccionYt)
        buscador = findViewById(R.id.buscadorYt)
        estado = findViewById(R.id.estadoYt)
        rejilla = findViewById(R.id.rejillaYt)
        capaReproductor = findViewById(R.id.capaReproductorYt)
        marcoWeb = findViewById(R.id.marcoWebYt)
        web = findViewById(R.id.webYt)
        cartel = findViewById(R.id.cartelYt)
        cartelTitulo = findViewById(R.id.cartelTituloYt)
        cartelCanal = findViewById(R.id.cartelCanalYt)
        progreso = findViewById(R.id.progresoYt)
        tiempo = findViewById(R.id.tiempoYt)
        panelShort = findViewById(R.id.panelShortYt)
        shortTitulo = findViewById(R.id.shortTituloYt)
        shortCanal = findViewById(R.id.shortCanalYt)
        aviso = findViewById(R.id.avisoYt)

        val d = resources.displayMetrics.density
        buscador.background = estadosFondo(
            GradientDrawable().apply { setColor(Color.parseColor("#FF272727")); cornerRadius = 24 * d; setStroke((2 * d).toInt(), Color.WHITE) },
            GradientDrawable().apply { setColor(Color.parseColor("#FF272727")); cornerRadius = 24 * d },
        )
        cartel.background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(Color.parseColor("#E6000000"), Color.TRANSPARENT))
        aviso.background = GradientDrawable().apply { setColor(Color.parseColor("#CC1F1F1F")); cornerRadius = 16 * d }

        adaptador = AdaptadorYt(alElegir = ::alElegir, alLlegarAlFinal = ::cargarMas)
        distribucion = GridLayoutManager(this, 4)
        rejilla.layoutManager = distribucion
        rejilla.adapter = adaptador
        rejilla.itemAnimator = null

        buscador.setOnEditorActionListener { _, accion, _ ->
            if (accion == EditorInfo.IME_ACTION_SEARCH || accion == EditorInfo.IME_ACTION_DONE) {
                ocultarTeclado()
                buscar(buscador.text.toString())
                true
            } else false
        }

        // El menú se expande cuando alguno de sus botones tiene el foco.
        window.decorView.viewTreeObserver.addOnGlobalFocusChangeListener { _, nuevo ->
            val enMenu = nuevo != null && nuevo.parent === menu
            if (enMenu != menuAbierto) expandirMenu(enMenu)
        }

        prepararWeb()
        construirMenu()
        abrir(Seccion.INICIO)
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

    private fun estadosFondo(enfocado: Drawable, normal: Drawable) =
        StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), enfocado)
            addState(intArrayOf(), normal)
        }

    // ================================================================ Menú lateral

    private fun construirMenu() {
        menu.removeAllViews()
        botonesMenu.clear()
        etiquetasMenu.clear()
        val nombreCuenta = cuenta.activa?.nombre?.ifBlank { null }
        if (puedeUsarApi) agregarAlMenu(Seccion.BUSCAR, "🔍", "Buscar")
        agregarAlMenu(Seccion.INICIO, "🏠", "Inicio")
        agregarAlMenu(Seccion.SHORTS, "⚡", "Shorts")
        agregarAlMenu(Seccion.SUSCRIPCIONES, "📺", "Suscripciones")
        if (puedeUsarApi) agregarAlMenu(Seccion.TENDENCIAS, "🔥", "Tendencias")
        if (cuenta.conectada) agregarAlMenu(Seccion.ME_GUSTA, "👍", "Me gusta")
        agregarAlMenu(Seccion.HISTORIAL, "🕘", "Historial")
        agregarAlMenu(null, "👤", nombreCuenta ?: "Iniciar sesión") { abrirCuenta() }
        agregarAlMenu(null, "🔑", "Clave de API") { pedirClave() }
        agregarAlMenu(null, "⬅", "Volver a la tele") { finish() }
        marcarSeccion()
        expandirMenu(menuAbierto)
    }

    private fun agregarAlMenu(destino: Seccion?, icono: String, texto: String, accion: (() -> Unit)? = null) {
        val d = resources.displayMetrics.density
        val fila = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isFocusable = true
            setPadding((12 * d).toInt(), (10 * d).toInt(), (12 * d).toInt(), (10 * d).toInt())
            background = estadosFondo(
                GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = 24 * d },
                GradientDrawable().apply { setColor(Color.TRANSPARENT); cornerRadius = 24 * d },
            )
        }
        val ico = TextView(this).apply {
            text = icono
            textSize = 19f
            gravity = Gravity.CENTER
            minWidth = (28 * d).toInt()
        }
        val etiqueta = TextView(this).apply {
            text = texto
            textSize = 16f
            setPadding((14 * d).toInt(), 0, 0, 0)
            maxLines = 1
            visibility = View.GONE
            setTextColor(Color.parseColor("#FFF1F1F1"))
        }
        fila.addView(ico)
        fila.addView(etiqueta)
        fila.setOnFocusChangeListener { _, enfocada ->
            etiqueta.setTextColor(if (enfocada) Color.parseColor("#FF0F0F0F") else Color.parseColor("#FFF1F1F1"))
        }
        fila.setOnClickListener { if (accion != null) accion() else destino?.let { abrir(it) } }
        // ► desde el menú: brinca a las miniaturas.
        fila.setOnKeyListener { _, codigo, ev ->
            if (ev.action == KeyEvent.ACTION_DOWN && codigo == KeyEvent.KEYCODE_DPAD_RIGHT) {
                enfocarContenido(); true
            } else false
        }
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.topMargin = (4 * d).toInt()
        menu.addView(fila, lp)
        etiquetasMenu += etiqueta
        if (destino != null) botonesMenu[destino] = fila
    }

    private fun expandirMenu(abrir: Boolean) {
        menuAbierto = abrir
        val d = resources.displayMetrics.density
        menu.layoutParams = menu.layoutParams.apply { width = ((if (abrir) 240 else 72) * d).toInt() }
        menu.setBackgroundColor(if (abrir) Color.parseColor("#F2181818") else Color.parseColor("#FF0F0F0F"))
        etiquetasMenu.forEach { it.visibility = if (abrir) View.VISIBLE else View.GONE }
    }

    /** Marca con un círculo rojo el ícono de la sección actual. */
    private fun marcarSeccion() {
        val actual = if (seccion == Seccion.CANAL) Seccion.SUSCRIPCIONES else seccion
        val d = resources.displayMetrics.density
        for ((s, v) in botonesMenu) {
            val ico = (v as LinearLayout).getChildAt(0) as TextView
            ico.background = if (s == actual) GradientDrawable().apply {
                shape = GradientDrawable.OVAL; setStroke((2 * d).toInt(), ROJO)
            } else null
        }
    }

    private fun enfocarMenu() {
        val actual = if (seccion == Seccion.CANAL) Seccion.SUSCRIPCIONES else seccion
        (botonesMenu[actual] ?: menu.getChildAt(0))?.requestFocus()
    }

    private fun enfocarContenido() {
        when {
            seccion == Seccion.BUSCAR && adaptador.itemCount == 0 -> buscador.requestFocus()
            adaptador.itemCount > 0 -> {
                val primero = distribucion.findFirstVisibleItemPosition().coerceAtLeast(0)
                rejilla.findViewHolderForAdapterPosition(primero)?.itemView?.requestFocus() ?: rejilla.requestFocus()
            }
        }
    }

    // ================================================================ Secciones

    private fun abrir(s: Seccion) {
        seccion = s
        siguienteToken = null
        marcarSeccion()
        buscador.visibility = if (s == Seccion.BUSCAR) View.VISIBLE else View.GONE
        distribucion.spanCount = when (s) {
            Seccion.SHORTS, Seccion.SUSCRIPCIONES -> 6
            else -> 4
        }
        when (s) {
            Seccion.BUSCAR -> {
                tituloSeccion.text = "Buscar"
                seccionTexto.text = "Escribe y presiona buscar en el teclado"
                if (textoBuscado.isBlank()) {
                    adaptador.reemplazar(emptyList()); ocultarEstado()
                    buscador.requestFocus()
                } else buscar(textoBuscado)
            }
            Seccion.INICIO -> cargarInicio()
            Seccion.SHORTS -> cargarShorts()
            Seccion.SUSCRIPCIONES -> cargarSuscripciones()
            Seccion.CANAL -> canalAbierto?.let { cargarCanal(it) }
            Seccion.TENDENCIAS -> {
                tituloSeccion.text = "Tendencias"
                seccionTexto.text = "Lo más visto en México"
                cargarPagina { api -> api.tendencias() }
            }
            Seccion.ME_GUSTA -> {
                tituloSeccion.text = "Videos que te gustaron"
                seccionTexto.text = "👤 ${cuenta.nombre}"
                cargarPagina { api -> api.meGusta() }
            }
            Seccion.HISTORIAL -> {
                tituloSeccion.text = "Historial"
                seccionTexto.text = "Lo último que viste aquí"
                val h = historialGuardado()
                adaptador.reemplazar(h.map { ElementoYt.DeVideo(it) })
                if (h.isEmpty()) mostrarEstado("Todavía no has visto videos aquí 🙂") else ocultarEstado()
                enfocarPrimero()
            }
        }
    }

    private fun alElegir(pos: Int) {
        when (val e = adaptador.elementos.getOrNull(pos)) {
            is ElementoYt.DeVideo -> {
                // La cola son los videos del mismo tipo (Shorts con Shorts) de la rejilla actual.
                val mismos = adaptador.elementos.mapNotNull { (it as? ElementoYt.DeVideo)?.video }
                    .filter { it.esShort == e.video.esShort }
                reproducir(mismos, mismos.indexOfFirst { it.id == e.video.id })
            }
            is ElementoYt.DeCanal -> {
                canalAbierto = e.canal
                abrir(Seccion.CANAL)
            }
            ElementoYt.Agregar -> pedirCanalNuevo()
            null -> Unit
        }
    }

    /** Muestra lo que haya en caché (si es reciente) o baja de nuevo. */
    private fun cargarConCache(s: Seccion, mensaje: String, bajar: suspend () -> Pair<List<ElementoYt>, String?>) {
        val c = cache[s]
        if (c != null && c.llave == llaveCache && System.currentTimeMillis() - c.cuando < VIGENCIA_CACHE_MS) {
            adaptador.reemplazar(c.elementos)
            if (c.elementos.isEmpty()) mostrarEstado("No hay nada por aquí 🥺") else ocultarEstado()
            enfocarPrimero()
            return
        }
        cargando = true
        adaptador.reemplazar(emptyList())
        mostrarEstado(mensaje)
        lifecycleScope.launch {
            val (elementos, error) = withContext(Dispatchers.IO) {
                try { bajar() } catch (e: Exception) { Pair(emptyList<ElementoYt>(), e.message) }
            }
            cargando = false
            if (seccion != s) return@launch
            if (elementos.isNotEmpty()) cache[s] = EnCache(elementos, System.currentTimeMillis(), llaveCache)
            adaptador.reemplazar(elementos)
            if (elementos.isEmpty()) mostrarEstado("😿 No encontré nada." + (error?.let { "\n\n$it" } ?: "")) else ocultarEstado()
            enfocarPrimero()
        }
    }

    // ---------------------------------------------------------------- Inicio

    private fun cargarInicio() {
        tituloSeccion.text = "Inicio"
        seccionTexto.text = when {
            cuenta.conectada -> "Lo nuevo de tus suscripciones · 👤 ${cuenta.nombre}"
            puedeUsarApi -> "Lo nuevo de tus canales · 👤 inicia sesión para ver tus suscripciones"
            else -> "Lo nuevo de tus canales (sin clave) · 👤 inicia sesión para ver tus suscripciones"
        }
        cargarConCache(Seccion.INICIO, "Buscando lo nuevo… 💫") {
            val (videos, error) = videosDeMisCanales(shorts = false)
            Pair(videos.map { ElementoYt.DeVideo(it) }, error)
        }
    }

    /** Canales de los que salen Inicio y Shorts: tus suscripciones o tu lista local. */
    private fun canalesFuente(api: YouTubeApi?): List<CanalYt> {
        if (cuenta.conectada && api != null) return api.suscripciones(50)
        val seguidos = canalesSeguidos()
        if (api == null) return seguidos
        val resueltos = seguidos.map { c ->
            if (c.id.isNotBlank()) c else try {
                api.resolverCanal("@" + c.usuario).let { r -> c.copy(id = r.id, avatar = r.avatar) }
            } catch (_: Exception) { c }
        }
        if (resueltos != seguidos) guardarCanales(resueltos)
        return resueltos
    }

    /** Videos (o Shorts) recientes de tus canales. Con API si se puede; si no, feeds públicos. */
    private suspend fun videosDeMisCanales(shorts: Boolean): Pair<List<Video>, String?> {
        var errorApi: String? = null
        if (puedeUsarApi) {
            try {
                val api = apiActual()
                val ids = canalesFuente(api).map { it.id }.filter { it.isNotBlank() }
                val videos = if (shorts) api.shortsDeCanales(ids, porCanal = 4)
                else api.videosDeCanales(ids, porCanal = if (cuenta.conectada) 6 else 12)
                val ordenados = videos.distinctBy { it.id }.sortedByDescending { it.publicado }.take(MAX_VIDEOS)
                if (ordenados.isNotEmpty()) return Pair(ordenados, null)
                if (ids.isEmpty()) errorApi = if (cuenta.conectada) "Tu cuenta no tiene suscripciones." else "No sigues ningún canal."
            } catch (e: Exception) {
                errorApi = e.message
            }
        }
        if (cuenta.conectada && errorApi != null) return Pair(emptyList(), errorApi)
        val todos = bajarFeeds(canalesSeguidos())
        val elegidos = todos.filter { it.esShort == shorts }.distinctBy { it.id }
            .sortedByDescending { it.publicado }.take(MAX_VIDEOS)
        val error = when {
            elegidos.isNotEmpty() -> null
            errorApi != null -> errorApi
            !puedeUsarApi -> "Los feeds públicos de YouTube no respondieron (a veces fallan por horas). Con una clave en 🔑 o iniciando sesión en 👤 funciona siempre."
            else -> null
        }
        return Pair(elegidos, error)
    }

    /** Feeds públicos de varios canales, en paralelo de 6 en 6. */
    private suspend fun bajarFeeds(canales: List<CanalYt>): List<Video> = coroutineScope {
        val turnos = Semaphore(6)
        canales.map { c ->
            async {
                turnos.withPermit {
                    val id = c.id.ifBlank {
                        try { FeedsYouTube.resolver("@" + c.usuario).id } catch (_: Exception) { "" }
                    }
                    if (id.isBlank()) emptyList() else try { FeedsYouTube.videosDeCanal(id) } catch (_: Exception) { emptyList() }
                }
            }
        }.awaitAll().flatten()
    }

    // ---------------------------------------------------------------- Shorts

    private fun cargarShorts() {
        tituloSeccion.text = "Shorts"
        seccionTexto.text = (if (cuenta.conectada) "De tus suscripciones" else "De tus canales") + " · al verlos, ▼ siguiente"
        cargarConCache(Seccion.SHORTS, "Buscando Shorts… ⚡") {
            val (videos, error) = videosDeMisCanales(shorts = true)
            Pair(videos.map { ElementoYt.DeVideo(it) }, error ?: if (videos.isEmpty()) "Tus canales no han subido Shorts recientemente." else null)
        }
    }

    // ---------------------------------------------------------------- Suscripciones / canal

    private fun cargarSuscripciones() {
        tituloSeccion.text = if (cuenta.conectada) "Suscripciones" else "Mis canales"
        seccionTexto.text = if (cuenta.conectada) "Tus suscripciones de YouTube · OK para ver un canal"
        else "OK para ver un canal · ☰ sobre un canal para quitarlo"
        if (cuenta.conectada) {
            cargarConCache(Seccion.SUSCRIPCIONES, "Cargando tus suscripciones… 💫") {
                val subs = apiActual().suscripciones(200).sortedBy { it.nombre.lowercase() }
                Pair(subs.map { ElementoYt.DeCanal(it) }, null)
            }
        } else {
            cache.remove(Seccion.SUSCRIPCIONES)
            val lista = listOf<ElementoYt>(ElementoYt.Agregar) + canalesSeguidos().map { ElementoYt.DeCanal(it) }
            adaptador.reemplazar(lista)
            ocultarEstado()
            enfocarPrimero()
        }
    }

    private fun cargarCanal(c: CanalYt) {
        tituloSeccion.text = c.nombre
        seccionTexto.text = "Videos recientes del canal · Atrás para regresar"
        cache.remove(Seccion.CANAL)
        cargarConCache(Seccion.CANAL, "Cargando ${c.nombre}… 💫") {
            val id = c.id.ifBlank {
                if (puedeUsarApi) apiActual().resolverCanal("@" + c.usuario).id else FeedsYouTube.resolver("@" + c.usuario).id
            }
            val videos = if (puedeUsarApi) {
                val api = apiActual()
                api.videosDeCanales(listOf(id), porCanal = 30) + api.shortsDeCanales(listOf(id), porCanal = 12)
            } else FeedsYouTube.videosDeCanal(id)
            // Primero los videos normales, luego los Shorts.
            val ordenados = videos.distinctBy { it.id }
                .sortedWith(compareBy<Video> { it.esShort }.thenByDescending { it.publicado })
            Pair(ordenados.map { ElementoYt.DeVideo(it) }, null)
        }
    }

    // ---------------------------------------------------------------- Buscar / tendencias / me gusta

    private fun buscar(texto: String) {
        val q = texto.trim()
        if (q.isEmpty() || !puedeUsarApi) return
        textoBuscado = q
        seccion = Seccion.BUSCAR
        tituloSeccion.text = "Buscar"
        seccionTexto.text = "Resultados para “$q”"
        cargarPagina { api -> api.buscar(q) }
    }

    private fun cargarPagina(pedir: (YouTubeApi) -> PaginaVideos) {
        cargando = true
        siguienteToken = null
        adaptador.reemplazar(emptyList())
        mostrarEstado("Cargando… 💫")
        val pedida = seccion
        lifecycleScope.launch {
            val resultado = withContext(Dispatchers.IO) { runCatching { pedir(apiActual()) } }
            cargando = false
            if (seccion != pedida) return@launch
            resultado.onSuccess { pagina ->
                siguienteToken = pagina.siguiente
                adaptador.reemplazar(pagina.videos.map { ElementoYt.DeVideo(it) })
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
        if (cargando || seccion !in setOf(Seccion.BUSCAR, Seccion.TENDENCIAS, Seccion.ME_GUSTA)) return
        cargando = true
        val pedida = seccion
        val q = textoBuscado
        lifecycleScope.launch {
            val resultado = withContext(Dispatchers.IO) {
                runCatching {
                    val api = apiActual()
                    when (pedida) {
                        Seccion.BUSCAR -> api.buscar(q, token)
                        Seccion.ME_GUSTA -> api.meGusta(token)
                        else -> api.tendencias(token)
                    }
                }
            }
            cargando = false
            if (seccion != pedida) return@launch
            resultado.onSuccess { pagina ->
                siguienteToken = pagina.siguiente
                adaptador.agregar(pagina.videos.map { ElementoYt.DeVideo(it) })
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
        if (currentFocus?.parent === menu) return   // si estás moviéndote en el menú, no te quita el foco
        rejilla.post { rejilla.findViewHolderForAdapterPosition(0)?.itemView?.requestFocus() }
    }

    // ================================================================ Mis canales (lista local, sin sesión)

    private fun canalesSeguidos(): List<CanalYt> {
        val texto = prefs.getString(K_CANALES, null) ?: return CanalYt.DE_FABRICA
        return try {
            val arr = JSONArray(texto)
            (0 until arr.length()).map { CanalYt.deJson(arr.getJSONObject(it)) }
        } catch (_: Exception) {
            CanalYt.DE_FABRICA
        }
    }

    private fun guardarCanales(canales: List<CanalYt>) {
        val arr = JSONArray()
        canales.forEach { arr.put(it.aJson()) }
        prefs.edit().putString(K_CANALES, arr.toString()).apply()
        cache.remove(Seccion.INICIO)
        cache.remove(Seccion.SHORTS)
    }

    private fun pedirCanalNuevo() {
        val campo = EditText(this).apply {
            hint = "@usuario o link del canal"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI
            maxLines = 1
        }
        val caja = LinearLayout(this).apply {
            val d = resources.displayMetrics.density
            setPadding((22 * d).toInt(), (8 * d).toInt(), (22 * d).toInt(), 0)
            addView(campo, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        AlertDialog.Builder(this)
            .setTitle("➕ Agregar canal")
            .setMessage("Escribe el @usuario como aparece en YouTube, por ejemplo @luisitocomunica.")
            .setView(caja)
            .setPositiveButton("Agregar") { _, _ -> agregarCanal(campo.text.toString()) }
            .setNeutralButton("Restaurar los de fábrica") { _, _ ->
                prefs.edit().remove(K_CANALES).apply()
                cache.clear()
                abrir(Seccion.SUSCRIPCIONES)
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun agregarCanal(texto: String) {
        if (texto.isBlank()) return
        Toast.makeText(this, "Buscando el canal…", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            val r = withContext(Dispatchers.IO) {
                runCatching {
                    if (puedeUsarApi) {
                        try { apiActual().resolverCanal(texto) } catch (_: Exception) { FeedsYouTube.resolver(texto) }
                    } else FeedsYouTube.resolver(texto)
                }
            }
            r.onSuccess { canal -> seguir(canal) }
                .onFailure { e -> Toast.makeText(this@YoutubeActivity, "😿 ${e.message}", Toast.LENGTH_LONG).show() }
        }
    }

    private fun seguir(canal: CanalYt) {
        val seguidos = canalesSeguidos()
        if (seguidos.any { it.id == canal.id }) {
            Toast.makeText(this, "Ya sigues ${canal.nombre}", Toast.LENGTH_SHORT).show()
            return
        }
        guardarCanales(listOf(canal) + seguidos)
        Toast.makeText(this, "⭐ Ahora sigues ${canal.nombre}", Toast.LENGTH_SHORT).show()
        if (seccion == Seccion.SUSCRIPCIONES && capaReproductor.visibility != View.VISIBLE) abrir(Seccion.SUSCRIPCIONES)
    }

    private fun quitarCanalEnfocado() {
        val v = currentFocus ?: return
        if (v.parent !== rejilla) return
        val c = (adaptador.elementos.getOrNull(rejilla.getChildAdapterPosition(v)) as? ElementoYt.DeCanal)?.canal ?: return
        AlertDialog.Builder(this)
            .setMessage("¿Dejar de seguir ${c.nombre}?")
            .setPositiveButton("Quitar") { _, _ ->
                guardarCanales(canalesSeguidos().filter { it != c })
                abrir(Seccion.SUSCRIPCIONES)
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    /** ☰ mientras ves un video: sigue (o deja de seguir) su canal en tu lista local. */
    private fun alternarSeguirCanalDelVideo() {
        val v = cola.getOrNull(indiceActual) ?: return
        if (cuenta.conectada) {
            mostrarAviso("Para suscribirte usa la app de YouTube 🙂", 2000)
            return
        }
        if (v.canalId.isBlank()) {
            mostrarAviso("No sé de qué canal es este video 🤔")
            return
        }
        val seguidos = canalesSeguidos()
        if (seguidos.any { it.id == v.canalId }) {
            guardarCanales(seguidos.filter { it.id != v.canalId })
            mostrarAviso("Dejaste de seguir ${v.canal}", 2000)
        } else {
            guardarCanales(listOf(CanalYt(v.canalId, v.canal)) + seguidos)
            mostrarAviso("⭐ Ahora sigues ${v.canal}", 2000)
        }
    }

    // ================================================================ Cuentas

    private fun abrirCuenta() {
        if (!CuentaYouTube.configurada) {
            AlertDialog.Builder(this)
                .setTitle("👤 Iniciar sesión")
                .setMessage(
                    "Para iniciar sesión falta configurar un \"ID de cliente de OAuth\" de Google " +
                        "(tipo \"TV y dispositivos de entrada limitada\") y guardarlo en GitHub como los secretos " +
                        "YOUTUBE_OAUTH_CLIENT_ID y YOUTUBE_OAUTH_CLIENT_SECRET. Los pasos están en el README."
                )
                .setPositiveButton("Ok", null)
                .show()
            return
        }
        val cuentas = cuenta.cuentas()
        if (cuentas.isEmpty()) { iniciarSesion(); return }
        val activa = cuenta.activa
        val opciones = cuentas.map { (if (it.id == activa?.id) "✓  " else "     ") + it.nombre.ifBlank { "Cuenta de Google" } } +
            listOf("➕  Agregar otra cuenta", "🚪  Cerrar sesión de ${activa?.nombre.orEmpty()}")
        AlertDialog.Builder(this)
            .setTitle("👤 Cuentas")
            .setItems(opciones.toTypedArray()) { _, cual ->
                when {
                    cual < cuentas.size -> {
                        cuenta.cambiarA(cuentas[cual].id)
                        alCambiarCuenta("Ahora usas ${cuentas[cual].nombre} 👋")
                    }
                    cual == cuentas.size -> iniciarSesion()
                    else -> activa?.let { a ->
                        lifecycleScope.launch {
                            withContext(Dispatchers.IO) { cuenta.cerrarSesion(a.id) }
                            alCambiarCuenta("Cerraste sesión de ${a.nombre}")
                        }
                    }
                }
            }
            .setNegativeButton("Cerrar", null)
            .show()
    }

    private fun alCambiarCuenta(mensaje: String) {
        Toast.makeText(this, mensaje, Toast.LENGTH_SHORT).show()
        cache.clear()
        construirMenu()
        abrir(Seccion.INICIO)
    }

    /**
     * Muestra un código y espera a que lo autorices desde el celular en google.com/device.
     * Revisa cada pocos segundos; si cierras la ventana se cancela.
     */
    private fun iniciarSesion() {
        val d = resources.displayMetrics.density
        val instrucciones = TextView(this).apply {
            text = "Pidiendo un código a Google… 💫"
            textSize = 16f
            setPadding((24 * d).toInt(), (12 * d).toInt(), (24 * d).toInt(), 0)
        }
        val codigoVista = TextView(this).apply {
            textSize = 40f
            setTypeface(typeface, Typeface.BOLD)
            letterSpacing = 0.12f
            gravity = Gravity.CENTER
            setPadding(0, (16 * d).toInt(), 0, (8 * d).toInt())
        }
        val caja = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(instrucciones)
            addView(codigoVista)
        }
        val dialogo = AlertDialog.Builder(this)
            .setTitle("👤 Agregar cuenta de YouTube")
            .setView(caja)
            .setNegativeButton("Cancelar", null)
            .show()

        val trabajo = lifecycleScope.launch {
            val codigo = withContext(Dispatchers.IO) { runCatching { cuenta.pedirCodigo() } }.getOrElse { e ->
                instrucciones.text = "😿 ${e.message}"
                return@launch
            }
            instrucciones.text = "1. En tu celular o compu entra a:\n     ${codigo.url.removePrefix("https://")}\n" +
                "2. Escribe este código y elige la cuenta:"
            codigoVista.text = codigo.codigoUsuario
            var espera = codigo.intervaloSeg.coerceAtLeast(5) * 1000L
            val limite = System.currentTimeMillis() + codigo.expiraSeg * 1000L
            while (System.currentTimeMillis() < limite) {
                delay(espera)
                when (val r = withContext(Dispatchers.IO) { cuenta.revisar(codigo) }) {
                    CuentaYouTube.Resultado.Pendiente -> Unit
                    CuentaYouTube.Resultado.MasLento -> espera += 5000
                    is CuentaYouTube.Resultado.Listo -> {
                        if (r.tokens.refresh.isBlank()) {
                            instrucciones.text = "😿 Google no dio permiso permanente. Quita el acceso de la app en tu cuenta de Google e intenta otra vez."
                            codigoVista.text = ""
                            return@launch
                        }
                        val perfil = withContext(Dispatchers.IO) {
                            runCatching { YouTubeApi(clave, r.tokens.acceso).miPerfil() }.getOrNull()
                        }
                        val id = perfil?.id?.ifBlank { null } ?: "google-${System.currentTimeMillis()}"
                        val nombre = perfil?.nombre?.ifBlank { null } ?: "Cuenta de Google"
                        cuenta.agregar(id, nombre, perfil?.avatar.orEmpty(), r.tokens)
                        dialogo.dismiss()
                        alCambiarCuenta("¡Hola, $nombre! 👋")
                        return@launch
                    }
                    is CuentaYouTube.Resultado.Error -> {
                        instrucciones.text = "😿 ${r.mensaje}"
                        codigoVista.text = ""
                        return@launch
                    }
                }
            }
            instrucciones.text = "El código caducó. Cierra y vuelve a intentarlo."
            codigoVista.text = ""
        }
        dialogo.setOnDismissListener { trabajo.cancel() }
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
                text = (if (BuildConfig.YOUTUBE_API_KEY.isNotBlank()) "✅ Este APK ya trae una clave incluida (termina en …${BuildConfig.YOUTUBE_API_KEY.takeLast(4)}). Solo escribe otra si quieres reemplazarla.\n\n" else "") +
                    "Opcional: con una clave de YouTube Data API v3 (gratis en console.cloud.google.com) se activan Buscar y Tendencias sin iniciar sesión."
                textSize = 14f
            })
            addView(campo)
        }
        AlertDialog.Builder(this)
            .setTitle("🔑 Clave de YouTube")
            .setView(caja)
            .setPositiveButton("Guardar") { _, _ ->
                prefs.edit().putString(K_CLAVE, campo.text.toString().trim()).apply()
                cache.clear(); construirMenu(); abrir(Seccion.INICIO)
            }
            .setNeutralButton("Borrar") { _, _ ->
                prefs.edit().remove(K_CLAVE).apply()
                cache.clear(); construirMenu(); abrir(Seccion.INICIO)
            }
            .setNegativeButton("Cancelar", null)
            .show()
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

    private val viendoShort get() = cola.getOrNull(indiceActual)?.esShort == true

    private fun reproducir(lista: List<Video>, indice: Int) {
        val v = lista.getOrNull(indice) ?: return
        cola = lista
        indiceActual = indice
        guardarEnHistorial(v)
        ocultarTeclado()

        // Shorts: video vertical al centro; normales: pantalla completa.
        val alto = resources.displayMetrics.heightPixels
        marcoWeb.layoutParams = (marcoWeb.layoutParams as FrameLayout.LayoutParams).apply {
            width = if (v.esShort) alto * 9 / 16 else FrameLayout.LayoutParams.MATCH_PARENT
            height = FrameLayout.LayoutParams.MATCH_PARENT
            gravity = Gravity.CENTER
        }

        val abierto = capaReproductor.visibility == View.VISIBLE
        capaReproductor.visibility = View.VISIBLE
        catalogo.visibility = View.INVISIBLE
        menu.visibility = View.INVISIBLE
        if (abierto && reproductorListo) {
            js("cargar('${v.id}')")
        } else {
            reproductorListo = false
            web.loadDataWithBaseURL(origen, paginaReproductor(v.id), "text/html", "UTF-8", null)
        }
        mostrarInfo()
    }

    private fun cerrarReproductor() {
        js("pausar()")
        web.loadUrl("about:blank")
        reproductorListo = false
        manejador.removeCallbacks(actualizarTiempo)
        capaReproductor.visibility = View.GONE
        cartel.visibility = View.GONE
        panelShort.visibility = View.GONE
        aviso.visibility = View.GONE
        catalogo.visibility = View.VISIBLE
        menu.visibility = View.VISIBLE
        val idActual = cola.getOrNull(indiceActual)?.id
        val pos = adaptador.elementos.indexOfFirst { (it as? ElementoYt.DeVideo)?.video?.id == idActual }
        if (pos >= 0) {
            rejilla.scrollToPosition(pos)
            rejilla.post { rejilla.findViewHolderForAdapterPosition(pos)?.itemView?.requestFocus() }
        }
    }

    private fun otroVideo(direccion: Int) {
        if (cola.isEmpty()) return
        val sig = indiceActual + direccion
        if (sig !in cola.indices) {
            mostrarAviso(if (direccion > 0) "Ya no hay más en la lista" else "Es el primero de la lista")
            return
        }
        reproducir(cola, sig)
    }

    /** Info del video: barra inferior (normales) o panel a la derecha (Shorts). */
    private fun mostrarInfo() {
        val v = cola.getOrNull(indiceActual) ?: return
        if (v.esShort) {
            cartel.visibility = View.GONE
            shortCanal.text = v.canal
            shortTitulo.text = v.titulo
            panelShort.visibility = View.VISIBLE
            return
        }
        panelShort.visibility = View.GONE
        cartelTitulo.text = v.titulo
        cartelCanal.text = v.canal
        cartel.visibility = View.VISIBLE
        manejador.removeCallbacks(ocultarCartel)
        manejador.postDelayed(ocultarCartel, 5000)
        manejador.removeCallbacks(actualizarTiempo)
        manejador.post(actualizarTiempo)
    }

    private fun pedirTiempo() {
        web.evaluateJavascript("tiempo()") { r ->
            val partes = r.trim('"').split('|')
            val actual = partes.getOrNull(0)?.toDoubleOrNull() ?: return@evaluateJavascript
            val total = partes.getOrNull(1)?.toDoubleOrNull() ?: 0.0
            if (total > 0) {
                progreso.progress = ((actual / total) * 1000).toInt().coerceIn(0, 1000)
                tiempo.text = "${reloj(actual)} / ${reloj(total)}"
            } else {
                progreso.progress = 0
                tiempo.text = reloj(actual)
            }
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
                2 -> mostrarAviso("⏸", 0)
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
            .setPositiveButton("Siguiente") { _, _ -> otroVideo(+1) }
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
        val codigo = event.keyCode
        if (capaReproductor.visibility != View.VISIBLE) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                val enMenu = currentFocus?.parent === menu
                when (codigo) {
                    KeyEvent.KEYCODE_BACK -> when {
                        seccion == Seccion.CANAL && !enMenu -> { abrir(Seccion.SUSCRIPCIONES); return true }
                        !enMenu -> { enfocarMenu(); return true }      // Atrás desde las miniaturas: al menú
                    }
                    KeyEvent.KEYCODE_MENU -> {
                        if (seccion == Seccion.SUSCRIPCIONES && !cuenta.conectada) quitarCanalEnfocado()
                        return true
                    }
                }
            }
            return super.dispatchKeyEvent(event)
        }

        if (codigo == KeyEvent.KEYCODE_VOLUME_UP || codigo == KeyEvent.KEYCODE_VOLUME_DOWN ||
            codigo == KeyEvent.KEYCODE_VOLUME_MUTE || codigo == KeyEvent.KEYCODE_HOME
        ) return super.dispatchKeyEvent(event)
        if (event.action != KeyEvent.ACTION_DOWN) return true

        when (codigo) {
            KeyEvent.KEYCODE_BACK -> cerrarReproductor()
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                if (event.repeatCount == 0) { js("alternar()"); mostrarInfo() }
            }
            KeyEvent.KEYCODE_DPAD_LEFT -> if (!viendoShort) { js("saltar(-10)"); mostrarAviso("⏪ 10 s"); mostrarInfo() }
            KeyEvent.KEYCODE_DPAD_RIGHT -> if (!viendoShort) { js("saltar(10)"); mostrarAviso("⏩ 10 s"); mostrarInfo() }
            KeyEvent.KEYCODE_MEDIA_REWIND -> { js("saltar(-30)"); mostrarAviso("⏪ 30 s"); mostrarInfo() }
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> { js("saltar(30)"); mostrarAviso("⏩ 30 s"); mostrarInfo() }
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_CHANNEL_DOWN ->
                if (event.repeatCount == 0) otroVideo(+1)
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_CHANNEL_UP ->
                if (event.repeatCount == 0) otroVideo(-1)
            KeyEvent.KEYCODE_MENU -> if (event.repeatCount == 0) alternarSeguirCanalDelVideo()
            KeyEvent.KEYCODE_INFO -> mostrarInfo()
        }
        return true
    }
}
