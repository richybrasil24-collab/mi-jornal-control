package com.mijornalcontrol.app

import android.app.Activity
import android.os.Bundle
import android.graphics.Color
import android.view.Gravity
import android.view.ViewGroup
import android.widget.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {
    private val prefs by lazy { getSharedPreferences("jornal", MODE_PRIVATE) }
    private lateinit var summary: TextView
    private lateinit var history: TextView
    private fun field(hint: String): EditText = EditText(this).apply {
        this.hint = hint
        textSize = 16f
        setPadding(24, 12, 24, 12)
        setSingleLine(true)
    }
    private fun button(label: String, action: () -> Unit) = Button(this).apply {
        text = label
        setOnClickListener { action() }
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 24, 24, 24)
            setBackgroundColor(Color.rgb(245, 247, 251))
        }
        val scroll = ScrollView(this)
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(content)
        val title = TextView(this).apply {
            text = "Mi Jornal Control"
            textSize = 26f; setTextColor(Color.rgb(22, 54, 91)); gravity = Gravity.CENTER
        }
        content.addView(title)
        content.addView(TextView(this).apply {
            text = "Controla tus horas, jornadas y pagos"; textSize = 14f; gravity = Gravity.CENTER
        })
        val rate = field("Tarifa por hora (ej.: 18.50)")
        rate.setText(prefs.getString("rate", ""))
        val currency = field("Moneda (ej.: BRL, USD, EUR)")
        currency.setText(prefs.getString("currency", "BRL"))
        content.addView(TextView(this).apply { text = "CONFIGURACIÓN"; textSize = 18f })
        content.addView(rate); content.addView(currency)
        content.addView(button("Guardar configuración") {
            prefs.edit().putString("rate", rate.text.toString())
                .putString("currency", currency.text.toString().ifBlank { "BRL" }).apply()
            refresh()
            Toast.makeText(this, "Configuración guardada", Toast.LENGTH_SHORT).show()
        })
        content.addView(TextView(this).apply { text = "REGISTRAR JORNADA"; textSize = 18f })
        val date = field("Fecha (dd/mm/aaaa)")
        date.setText(SimpleDateFormat("dd/MM/yyyy", Locale.getDefault()).format(Date()))
        val start = field("Hora de entrada (08:00)")
        val end = field("Hora de salida (17:00)")
        val pause = field("Descanso en minutos (60)")
        val note = field("Nota (opcional)")
        val holiday = CheckBox(this).apply { text = "Marcar como feriado" }
        listOf(date, start, end, pause, note).forEach { content.addView(it) }
        content.addView(holiday)
        content.addView(button("Guardar jornada") {
            val s = start.text.toString().split(":")
            val e = end.text.toString().split(":")
            try {
                val a = s[0].toInt() * 60 + s[1].toInt()
                var b = e[0].toInt() * 60 + e[1].toInt()
                if (b <= a) b += 1440
                val rest = pause.text.toString().toIntOrNull() ?: 0
                val hours = ((b - a - rest).coerceAtLeast(0)) / 60.0
                val entry = "${date.text} | ${"%.2f".format(Locale.US, hours)} h | ${if (holiday.isChecked) "Feriado" else "Normal"} | ${note.text}"
                val old = prefs.getString("history", "") ?: ""
                prefs.edit().putString("history", if (old.isBlank()) entry else "$entry\n$old").apply()
                refresh()
                Toast.makeText(this, "Jornada guardada", Toast.LENGTH_SHORT).show()
            } catch (_: Exception) {
                Toast.makeText(this, "Revisa las horas. Usa formato HH:MM", Toast.LENGTH_LONG).show()
            }
        })
        content.addView(TextView(this).apply { text = "RESUMEN"; textSize = 18f })
        summary = TextView(this).apply { textSize = 18f; setTextColor(Color.rgb(22, 54, 91)) }
        content.addView(summary)
        content.addView(TextView(this).apply { text = "HISTORIAL"; textSize = 18f })
        history = TextView(this).apply { textSize = 14f }
        content.addView(history)
        content.addView(button("Borrar historial") {
            prefs.edit().remove("history").apply(); refresh()
        })
        root.addView(scroll, ViewGroup.LayoutParams(-1, -1))
        setContentView(root)
        refresh()
    }
    private fun refresh() {
        val rows = (prefs.getString("history", "") ?: "").lines().filter { it.isNotBlank() }
        val hours = rows.sumOf { row ->
            Regex("\\|\\s*([0-9]+\\.[0-9]+)\\s*h").find(row)?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0
        }
        val rate = prefs.getString("rate", "")?.toDoubleOrNull() ?: 0.0
        val currency = prefs.getString("currency", "BRL") ?: "BRL"
        summary.text = "Jornadas: ${rows.size}\nHoras registradas: ${"%.2f".format(hours)}\nEstimado: $currency ${"%.2f".format(hours * rate)}"
        history.text = if (rows.isEmpty()) "Todavía no hay jornadas registradas." else rows.joinToString("\n\n")
    }
}
