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

/** Rejilla de tarjetas del catálogo. Se maneja con las flechas del control y OK. */
class AdaptadorCanales(
    private val alEnfocar: (Canal) -> Unit,
    private val alElegir: (Canal) -> Unit,
) : RecyclerView.Adapter<AdaptadorCanales.Tarjeta>() {

    var canales: List<Canal> = emptyList()
        set(valor) {
            field = valor
            notifyDataSetChanged()
        }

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
        t.etiqueta.text = if (c.soloAntena) "🔒" else ""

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

    override fun getItemCount() = canales.size
}
