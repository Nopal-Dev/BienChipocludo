package mx.nopal.bienchipocludo

import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import coil.load
import coil.transform.CircleCropTransformation
import coil.transform.RoundedCornersTransformation

/** Lo que puede ir en la rejilla de YouTube. */
sealed class ElementoYt {
    class DeVideo(val video: Video) : ElementoYt()
    class DeCanal(val canal: CanalYt) : ElementoYt()
    /** Tarjeta "➕ Agregar canal" (solo sin sesión). */
    object Agregar : ElementoYt()
}

/**
 * Rejilla de la sección YouTube (look oscuro de tele). Cuando te acercas al final pide
 * la siguiente página con [alLlegarAlFinal] (carga perezosa).
 */
class AdaptadorYt(
    private val alElegir: (Int) -> Unit,
    private val alLlegarAlFinal: () -> Unit,
) : RecyclerView.Adapter<AdaptadorYt.Tarjeta>() {

    companion object {
        private const val TIPO_VIDEO = 0
        private const val TIPO_SHORT = 1
        private const val TIPO_CANAL = 2
        private val COLORES = intArrayOf(
            Color.parseColor("#C2185B"), Color.parseColor("#7B1FA2"), Color.parseColor("#1976D2"),
            Color.parseColor("#00897B"), Color.parseColor("#F57C00"), Color.parseColor("#5D4037"),
        )
    }

    var elementos: List<ElementoYt> = emptyList()
        private set

    fun reemplazar(lista: List<ElementoYt>) {
        elementos = lista
        notifyDataSetChanged()
    }

    fun agregar(mas: List<ElementoYt>) {
        val ids = elementos.mapNotNull { (it as? ElementoYt.DeVideo)?.video?.id }.toHashSet()
        val nuevos = mas.filter { it !is ElementoYt.DeVideo || it.video.id !in ids }
        if (nuevos.isEmpty()) return
        val antes = elementos.size
        elementos = elementos + nuevos
        notifyItemRangeInserted(antes, nuevos.size)
    }

    class Tarjeta(vista: View) : RecyclerView.ViewHolder(vista) {
        val miniatura: ImageView? = vista.findViewById(R.id.miniatura)
        val duracion: TextView? = vista.findViewById(R.id.duracion)
        val titulo: TextView? = vista.findViewById(R.id.tituloVideo)
        val canal: TextView? = vista.findViewById(R.id.canalVideo)
        val avatar: ImageView? = vista.findViewById(R.id.avatarCanal)
        val iniciales: TextView? = vista.findViewById(R.id.inicialesCanal)
        val nombre: TextView? = vista.findViewById(R.id.nombreCanal)
    }

    override fun getItemViewType(pos: Int) = when (val e = elementos[pos]) {
        is ElementoYt.DeVideo -> if (e.video.esShort) TIPO_SHORT else TIPO_VIDEO
        else -> TIPO_CANAL
    }

    private fun marco(v: View, radio: Float): Drawable {
        val d = v.resources.displayMetrics.density
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply {
                setColor(Color.parseColor("#33FFFFFF"))
                cornerRadius = radio * d
                setStroke((3 * d).toInt(), Color.WHITE)
            })
            addState(intArrayOf(), GradientDrawable().apply {
                setColor(Color.TRANSPARENT)
                cornerRadius = radio * d
            })
        }
    }

    override fun onCreateViewHolder(padre: ViewGroup, tipo: Int): Tarjeta {
        val layout = when (tipo) {
            TIPO_SHORT -> R.layout.item_short
            TIPO_CANAL -> R.layout.item_canal_yt
            else -> R.layout.item_video
        }
        val vista = LayoutInflater.from(padre.context).inflate(layout, padre, false)
        vista.background = marco(vista, if (tipo == TIPO_CANAL) 18f else 14f)
        val t = Tarjeta(vista)
        val d = vista.resources.displayMetrics.density
        t.duracion?.background = GradientDrawable().apply {
            setColor(Color.parseColor("#CC000000")); cornerRadius = 4 * d
        }
        vista.setOnClickListener {
            val pos = t.bindingAdapterPosition
            if (pos in elementos.indices) alElegir(pos)
        }
        vista.setOnFocusChangeListener { v, enfocada ->
            val escala = if (enfocada) 1.06f else 1f
            v.animate().scaleX(escala).scaleY(escala)
                .translationZ(if (enfocada) 10f else 0f)
                .setDuration(150).start()
        }
        return t
    }

    override fun onBindViewHolder(t: Tarjeta, pos: Int) {
        val d = t.itemView.resources.displayMetrics.density
        when (val e = elementos[pos]) {
            is ElementoYt.DeVideo -> {
                val v = e.video
                t.titulo?.text = v.titulo
                t.canal?.text = v.canal
                t.duracion?.text = if (v.enVivo) "🔴 EN VIVO" else v.duracion
                t.duracion?.visibility = if (t.duracion?.text.isNullOrEmpty()) View.GONE else View.VISIBLE
                t.miniatura?.load(v.miniatura) {
                    crossfade(true)
                    transformations(RoundedCornersTransformation(10 * d))
                }
            }
            is ElementoYt.DeCanal -> pintarCanal(t, e.canal.nombre, e.canal.avatar)
            ElementoYt.Agregar -> {
                pintarCanal(t, "Agregar canal", "")
                t.iniciales?.text = "＋"
            }
        }
        t.itemView.scaleX = if (t.itemView.isFocused) 1.06f else 1f
        t.itemView.scaleY = t.itemView.scaleX
    }

    private fun pintarCanal(t: Tarjeta, nombre: String, avatar: String) {
        t.nombre?.text = nombre
        t.iniciales?.text = nombre.split(' ').filter { it.isNotBlank() }.take(2)
            .joinToString("") { it.take(1).uppercase() }
        t.iniciales?.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(COLORES[nombre.hashCode().mod(COLORES.size)])
        }
        if (avatar.isBlank()) {
            t.avatar?.setImageDrawable(null)
        } else {
            t.avatar?.load(avatar) { crossfade(true); transformations(CircleCropTransformation()) }
        }
    }

    override fun onViewAttachedToWindow(t: Tarjeta) {
        if (t.bindingAdapterPosition >= elementos.size - 8) t.itemView.post { alLlegarAlFinal() }
    }

    override fun getItemCount() = elementos.size
}
