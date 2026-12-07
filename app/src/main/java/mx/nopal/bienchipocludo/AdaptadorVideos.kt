package mx.nopal.bienchipocludo

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import coil.load

/**
 * Rejilla de videos de YouTube. Cuando te acercas al final pide la siguiente página
 * con [alLlegarAlFinal] (carga perezosa, igual que la rejilla de canales).
 */
class AdaptadorVideos(
    private val alEnfocar: (Video) -> Unit,
    private val alElegir: (Int) -> Unit,
    private val alLlegarAlFinal: () -> Unit,
) : RecyclerView.Adapter<AdaptadorVideos.Tarjeta>() {

    var videos: List<Video> = emptyList()
        private set

    var tema: Tema? = null
        set(valor) {
            field = valor
            notifyDataSetChanged()
        }

    fun reemplazar(lista: List<Video>) {
        videos = lista
        notifyDataSetChanged()
    }

    fun agregar(mas: List<Video>) {
        val nuevos = mas.filter { v -> videos.none { it.id == v.id } }
        if (nuevos.isEmpty()) return
        val antes = videos.size
        videos = videos + nuevos
        notifyItemRangeInserted(antes, nuevos.size)
    }

    class Tarjeta(vista: View) : RecyclerView.ViewHolder(vista) {
        val zonaMini: View = vista.findViewById(R.id.zonaMini)
        val miniatura: ImageView = vista.findViewById(R.id.miniatura)
        val duracion: TextView = vista.findViewById(R.id.duracion)
        val titulo: TextView = vista.findViewById(R.id.tituloVideo)
        val canal: TextView = vista.findViewById(R.id.canalVideo)
    }

    override fun onCreateViewHolder(padre: ViewGroup, tipo: Int): Tarjeta {
        val vista = LayoutInflater.from(padre.context).inflate(R.layout.item_video, padre, false)
        val t = Tarjeta(vista)
        vista.setOnClickListener {
            val pos = t.bindingAdapterPosition
            if (pos in videos.indices) alElegir(pos)
        }
        vista.setOnFocusChangeListener { v, enfocada ->
            val escala = if (enfocada) 1.08f else 1f
            v.animate().scaleX(escala).scaleY(escala)
                .translationZ(if (enfocada) 12f else 0f)
                .setDuration(160).start()
            if (enfocada) videos.getOrNull(t.bindingAdapterPosition)?.let(alEnfocar)
        }
        return t
    }

    override fun onBindViewHolder(t: Tarjeta, pos: Int) {
        val v = videos[pos]
        tema?.let { tm ->
            t.itemView.background = tm.tarjeta()
            t.titulo.setTextColor(tm.textoFuerte)
            t.canal.setTextColor(tm.textoSuave)
        }
        t.titulo.text = v.titulo
        t.canal.text = v.canal
        t.duracion.text = if (v.enVivo) "🔴 EN VIVO" else v.duracion
        t.duracion.visibility = if (t.duracion.text.isNullOrEmpty()) View.GONE else View.VISIBLE
        t.miniatura.load(v.miniatura) { crossfade(true) }
        t.itemView.scaleX = if (t.itemView.isFocused) 1.08f else 1f
        t.itemView.scaleY = t.itemView.scaleX
    }

    override fun onViewAttachedToWindow(t: Tarjeta) {
        if (t.bindingAdapterPosition >= videos.size - 8) t.itemView.post { alLlegarAlFinal() }
    }

    override fun getItemCount() = videos.size
}
