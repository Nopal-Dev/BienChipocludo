package mx.nopal.bienchipocludo

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import coil.dispose
import coil.load

/** Colores pastelitos-pero-no-tanto para el fondo del logo (los logos blancos se siguen viendo). */
private val COLORES = intArrayOf(
    Color.parseColor("#7C5CBF"), Color.parseColor("#E8679C"), Color.parseColor("#3FA7A3"),
    Color.parseColor("#F0974A"), Color.parseColor("#5B8DEF"), Color.parseColor("#B95FD0"),
    Color.parseColor("#47A877"), Color.parseColor("#DE6B5E"), Color.parseColor("#4A4E8F"),
)

fun colorDe(c: Canal): Int = COLORES[c.nombre.hashCode().mod(COLORES.size)]

fun inicialesDe(nombre: String): String =
    nombre.split(' ', '-').filter { it.isNotBlank() }.take(2)
        .joinToString("") { it.take(1).uppercase() }.ifBlank { "📺" }

/** Clave de favorito: el nombre normalizado (sobrevive a cambios de URL y vale para antena e internet). */
fun claveFavorito(c: Canal): String = normalizar(c.nombre)

/**
 * Rejilla de tarjetas del catálogo. Se maneja con las flechas del control y OK.
 * Carga perezosa: solo crea las primeras [PAGINA] tarjetas y va agregando más
 * conforme te acercas al final, para que la Fire TV no se trabe con cientos de canales.
 */
class AdaptadorCanales(
    private val alEnfocar: (Canal) -> Unit,
    private val alElegir: (Canal) -> Unit,
) : RecyclerView.Adapter<AdaptadorCanales.Tarjeta>() {

    companion object {
        const val PAGINA = 30          // 10 filas de 3
        private const val ANTICIPO = 9 // cuando faltan 3 filas, carga la siguiente página
    }

    init {
        setHasStableIds(true)
    }

    /** Lista completa (ya filtrada); la rejilla solo muestra las primeras [mostrados]. */
    var canales: List<Canal> = emptyList()
        set(valor) {
            field = valor
            mostrados = minOf(maxOf(mostrados, PAGINA), valor.size)
            notifyDataSetChanged()
        }

    /** Cuántas tarjetas hay creadas ahorita. */
    var mostrados = 0
        private set

    /** Claves de los canales favoritos, para pintarles la ⭐. */
    var favoritos: Set<String> = emptySet()
        set(valor) {
            field = valor
            notifyDataSetChanged()
        }

    /** Asegura que la tarjeta [pos] exista (por ejemplo, para enfocar el último canal visto). */
    fun mostrarHasta(pos: Int) {
        val nuevo = minOf(canales.size, maxOf(mostrados, ((pos / PAGINA) + 1) * PAGINA))
        if (nuevo > mostrados) {
            val antes = mostrados
            mostrados = nuevo
            notifyItemRangeInserted(antes, nuevo - antes)
        }
    }

    /** Regresa a la primera página (al cambiar la búsqueda). */
    fun reiniciarPaginas() {
        mostrados = 0
    }

    override fun getItemId(pos: Int): Long = canales[pos].let { (it.nombre + "|" + it.url).hashCode().toLong() }

    /** Colores del tema actual; al cambiarlo se repintan todas las tarjetas. */
    var tema: Tema? = null
        set(valor) {
            field = valor
            notifyDataSetChanged()
        }

    class Tarjeta(vista: View) : RecyclerView.ViewHolder(vista) {
        val zonaLogo: View = vista.findViewById(R.id.zonaLogo)
        val logo: ImageView = vista.findViewById(R.id.logo)
        val iniciales: TextView = vista.findViewById(R.id.iniciales)
        val etiqueta: TextView = vista.findViewById(R.id.etiqueta)
        val nombre: TextView = vista.findViewById(R.id.nombre)
        val numero: TextView = vista.findViewById(R.id.numero)
    }

    override fun onCreateViewHolder(padre: ViewGroup, tipo: Int): Tarjeta {
        val vista = LayoutInflater.from(padre.context).inflate(R.layout.item_canal, padre, false)
        val t = Tarjeta(vista)
        vista.setOnClickListener {
            canales.getOrNull(t.bindingAdapterPosition)?.let(alElegir)
        }
        vista.setOnFocusChangeListener { v, enfocada ->
            // Brinquito al enfocar ✨
            val escala = if (enfocada) 1.1f else 1f
            v.animate().scaleX(escala).scaleY(escala)
                .translationZ(if (enfocada) 12f else 0f)
                .setDuration(160).start()
            if (enfocada) canales.getOrNull(t.bindingAdapterPosition)?.let(alEnfocar)
        }
        return t
    }

    override fun onBindViewHolder(t: Tarjeta, pos: Int) {
        val c = canales[pos]
        tema?.let { tm ->
            t.itemView.background = tm.tarjeta()
            t.nombre.setTextColor(tm.textoFuerte)
            t.numero.setTextColor(tm.acento)
            t.numero.background = tm.redondo(tm.insignia, 10f)
        }
        (t.zonaLogo.background.mutate() as? GradientDrawable)?.setColor(colorDe(c))
        t.nombre.text = c.nombre
        t.numero.text = when {
            c.soloAntena -> "📡 ${c.numero}"
            c.antena -> "📡 ${c.numero}"
            else -> "🌐 ${c.numero}"
        }
        val esFavorito = claveFavorito(c) in favoritos
        t.etiqueta.text = (if (esFavorito) "⭐" else "") + (if (c.soloAntena) "🔒" else "")

        t.iniciales.text = inicialesDe(c.nombre)
        t.iniciales.visibility = View.VISIBLE
        val logo = c.logo
        if (logo == null) {
            t.logo.dispose()
            t.logo.setImageDrawable(null)
        } else {
            t.logo.load(logo) {
                crossfade(true)
                listener(
                    onSuccess = { _, _ -> t.iniciales.visibility = View.INVISIBLE },
                    onError = { _, _ -> t.iniciales.visibility = View.VISIBLE },
                )
            }
        }
        t.itemView.scaleX = if (t.itemView.isFocused) 1.1f else 1f
        t.itemView.scaleY = t.itemView.scaleX
    }

    override fun onViewAttachedToWindow(t: Tarjeta) {
        // Al acercarse al final, crea la siguiente página (después del layout actual).
        val pos = t.bindingAdapterPosition
        if (pos >= mostrados - ANTICIPO && mostrados < canales.size) {
            val objetivo = mostrados
            t.itemView.post { if (mostrados == objetivo) mostrarHasta(objetivo) }
        }
    }

    override fun getItemCount() = mostrados
}
