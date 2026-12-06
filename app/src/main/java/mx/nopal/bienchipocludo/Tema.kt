package mx.nopal.bienchipocludo

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable

/** Una tonalidad de la app: color de acento, color de texto y el degradado del fondo. */
class Tono(
    val clave: String,
    val nombre: String,
    val emoji: String,
    val acento: Int,
    val primario: Int,
    val fondoClaro: IntArray,
    val fondoOscuro: IntArray,
)

private fun c(hex: String) = Color.parseColor(hex)

object Tonos {
    val todos = listOf(
        Tono("chicle", "Chicle", "🍬", c("#FF5FA2"), c("#6A3FB5"),
            intArrayOf(c("#FFE1F0"), c("#EDE3FF"), c("#DDF3FF")),
            intArrayOf(c("#2A1530"), c("#1E1838"), c("#121A2E"))),
        Tono("uva", "Uva", "🍇", c("#9B5CFF"), c("#4E2F8C"),
            intArrayOf(c("#EFE6FF"), c("#E3E8FF"), c("#F6E6FF")),
            intArrayOf(c("#1F1436"), c("#17142E"), c("#100E22"))),
        Tono("menta", "Menta", "🌿", c("#16B88A"), c("#1F6553"),
            intArrayOf(c("#DCFAEE"), c("#E3F6FF"), c("#F0FFE6")),
            intArrayOf(c("#0F2620"), c("#0F2226"), c("#0B1919"))),
        Tono("mandarina", "Mandarina", "🍊", c("#FF8A3D"), c("#94461A"),
            intArrayOf(c("#FFEAD6"), c("#FFF4D4"), c("#FFE2E2")),
            intArrayOf(c("#2B1B10"), c("#261712"), c("#1A1210"))),
        Tono("cielo", "Cielo", "☁️", c("#3D9BFF"), c("#21508F"),
            intArrayOf(c("#DDEFFF"), c("#E6E8FF"), c("#DEFBFF")),
            intArrayOf(c("#0F1A2E"), c("#101C33"), c("#0B1322"))),
        Tono("fresa", "Fresa", "🍓", c("#FF4D6D"), c("#8C1E3A"),
            intArrayOf(c("#FFE0E6"), c("#FFEFE0"), c("#FFE6F4")),
            intArrayOf(c("#2B1017"), c("#24111C"), c("#180B10"))),
    )

    fun buscar(clave: String?) = todos.firstOrNull { it.clave == clave } ?: todos.first()
}

/** Colores y fondos ya resueltos para el modo (claro/oscuro) y el tono elegidos. */
class Tema(val tono: Tono, val oscuro: Boolean, private val densidad: Float) {

    val acento = tono.acento
    val textoFuerte: Int = if (oscuro) c("#F4F0FF") else tono.primario
    val textoSuave: Int = if (oscuro) Color.argb(0xB3, 255, 255, 255) else conAlfa(tono.primario, 0xA6)
    val titulo: Int = if (oscuro) tono.acento else tono.primario
    val superficie: Int = if (oscuro) c("#2A2538") else Color.WHITE
    val borde: Int = if (oscuro) Color.argb(0x33, 255, 255, 255) else conAlfa(tono.primario, 0x26)
    val panel: Int = if (oscuro) Color.argb(0xE6, 0x1E, 0x1A, 0x2B) else Color.argb(0xCC, 255, 255, 255)
    val insignia: Int = if (oscuro) Color.argb(0x33, 255, 255, 255) else conAlfa(tono.acento, 0x22)

    private fun px(dp: Float) = dp * densidad

    fun fondo(): Drawable = GradientDrawable(
        GradientDrawable.Orientation.TL_BR,
        if (oscuro) tono.fondoOscuro else tono.fondoClaro,
    )

    fun redondo(color: Int, radioDp: Float, bordeColor: Int? = null, bordeDp: Float = 2f) =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = px(radioDp)
            if (bordeColor != null) setStroke(px(bordeDp).toInt().coerceAtLeast(1), bordeColor)
        }

    private fun estados(enfocado: Drawable, normal: Drawable) = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_focused), enfocado)
        addState(intArrayOf(), normal)
    }

    fun tarjeta() = estados(
        redondo(superficie, 18f, acento, 4f),
        redondo(superficie, 18f, borde, 2f),
    )

    fun pildora() = estados(
        redondo(acento, 26f),
        redondo(superficie, 26f, borde, 2f),
    )

    fun pildoraRegalo() = estados(
        redondo(acento, 26f),
        redondo(c("#FFD86B"), 26f, c("#FFB800"), 2f),
    )

    fun buscador() = estados(
        redondo(superficie, 26f, acento, 3f),
        redondo(superficie, 26f, borde, 2f),
    )

    /** Texto blanco cuando el botón está enfocado, del color del tema si no. */
    fun textoPildora() = ColorStateList(
        arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()),
        intArrayOf(Color.WHITE, textoFuerte),
    )

    companion object {
        fun conAlfa(color: Int, alfa: Int) =
            Color.argb(alfa, Color.red(color), Color.green(color), Color.blue(color))
    }
}
