package mx.nopal.bienchipocludo

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView

data class Entrada(val numero: String, val nombre: String, val detalle: String)

/** Lista del panel izquierdo. Se maneja con las flechas del control y OK. */
class AdaptadorCanales(
    private val alElegir: (Int) -> Unit,
) : RecyclerView.Adapter<AdaptadorCanales.Fila>() {

    var entradas: List<Entrada> = emptyList()
        set(valor) {
            field = valor
            notifyDataSetChanged()
        }

    /** Posición del canal que se está viendo (se marca en la lista). */
    var actual: Int = -1
        set(valor) {
            val anterior = field
            field = valor
            if (anterior in entradas.indices) notifyItemChanged(anterior)
            if (valor in entradas.indices) notifyItemChanged(valor)
        }

    class Fila(vista: View) : RecyclerView.ViewHolder(vista) {
        val numero: TextView = vista.findViewById(R.id.numero)
        val nombre: TextView = vista.findViewById(R.id.nombre)
        val detalle: TextView = vista.findViewById(R.id.detalle)
    }

    override fun onCreateViewHolder(padre: ViewGroup, tipo: Int): Fila {
        val vista = LayoutInflater.from(padre.context).inflate(R.layout.item_canal, padre, false)
        val fila = Fila(vista)
        vista.setOnClickListener {
            val pos = fila.bindingAdapterPosition
            if (pos != RecyclerView.NO_POSITION) alElegir(pos)
        }
        return fila
    }

    override fun onBindViewHolder(fila: Fila, pos: Int) {
        val e = entradas[pos]
        fila.numero.text = e.numero
        fila.nombre.text = e.nombre
        fila.detalle.text = e.detalle
        fila.itemView.isSelected = pos == actual
    }

    override fun getItemCount() = entradas.size
}
