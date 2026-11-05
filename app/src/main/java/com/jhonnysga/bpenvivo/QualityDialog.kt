package com.jhonnysga.bpenvivo

import android.app.Activity
import android.os.Handler
import android.os.Looper
import androidx.appcompat.app.AlertDialog
import androidx.media3.common.C
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector

/**
 * Selector de calidad compartido (guía TV y reproductor a pantalla completa).
 *
 * SIEMPRE abre: si el stream ya reportó variantes usa las reales; si aún
 * está cargando o reconectando, ofrece las alturas estándar y la elección
 * queda guardada (se aplica en cuanto el video entra). Antes el diálogo
 * salía en silencio en ese caso y la tecla MENU parecía no funcionar.
 *
 * Auto-cierre: si nadie elige en [AUTO_DISMISS_MS], el diálogo se cierra
 * solo (en TV el menú de calidad se quedaba pegado sobre el video). El
 * temporizador se cancela al cerrarse el diálogo por cualquier vía.
 */
object QualityDialog {

    /** Tiempo sin elegir antes de que el menú se cierre solo. */
    private const val AUTO_DISMISS_MS = 10_000L

    fun show(
        activity: Activity,
        trackSelector: DefaultTrackSelector?,
        onChosen: (() -> Unit)? = null
    ) {
        val real = collectHeights(trackSelector)
        val heights = if (real.isNotEmpty()) real else QualityStore.FALLBACK_HEIGHTS

        data class Opt(val height: Int, val label: String)

        val opts = mutableListOf(Opt(-1, activity.getString(R.string.quality_auto)))
        heights.sortedDescending().forEach { h -> opts.add(Opt(h, "${h}p")) }

        val cur = QualityStore.current(activity)
        val checked = opts.indexOfFirst {
            if (cur == "auto") it.height == -1 else it.height.toString() == cur
        }.coerceAtLeast(0)

        val alert = AlertDialog.Builder(activity, R.style.QualityDialogTheme)
            .setTitle(R.string.quality_title)
            .setSingleChoiceItems(opts.map { it.label }.toTypedArray(), checked) { dialog, which ->
                val opt = opts[which]
                val q = if (opt.height == -1) "auto" else opt.height.toString()
                QualityStore.save(activity, q)
                trackSelector?.let { ts ->
                    ts.setParameters(QualityStore.apply(ts.buildUponParameters(), q).build())
                }
                onChosen?.invoke()
                dialog.dismiss()
            }
            .create()
        // Auto-cierre por inactividad: programado al mostrar; el
        // OnDismissListener lo cancela al cerrarse por cualquier vía
        // (elección, botón atrás o el propio temporizador).
        val handler = Handler(Looper.getMainLooper())
        val autoDismiss = Runnable { if (alert.isShowing) alert.dismiss() }
        alert.setOnDismissListener { handler.removeCallbacks(autoDismiss) }
        alert.show()
        handler.postDelayed(autoDismiss, AUTO_DISMISS_MS)
    }

    /** Alturas reales del stream según el selector de pistas (vacío si no hay). */
    private fun collectHeights(trackSelector: DefaultTrackSelector?): List<Int> {
        val mapped = trackSelector?.currentMappedTrackInfo ?: return emptyList()
        val seen = mutableSetOf<Int>()
        for (r in 0 until mapped.rendererCount) {
            if (mapped.getRendererType(r) != C.TRACK_TYPE_VIDEO) continue
            val groups = mapped.getTrackGroups(r)
            for (g in 0 until groups.length) {
                val group = groups.get(g)
                for (t in 0 until group.length) {
                    val h = group.getFormat(t).height
                    if (h > 0) seen.add(h)
                }
            }
        }
        return seen.toList()
    }
}
