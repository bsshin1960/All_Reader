package com.roc.allviewer

import android.app.Activity
import android.content.res.ColorStateList
import android.view.View
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup

/** 확대·도구 창(그림 3-1 화면 3). */
class ZoomSheet(private val activity: Activity, private val view: PdfDocumentView) {

    companion object {
        private val STEPS = floatArrayOf(
            0.25f, 0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f, 2.5f, 3f, 4f, 5f, 6f, 8f, 10f, 12f,
            16f, 20f, 25f, 30f, 40f, 50f
        )
        private val PRESETS = intArrayOf(50, 100, 200, 400, 800, 1600, 3000, 5000)
        private const val SEEK_MAX = 1000
        private val RANGE = Math.log((PdfDocumentView.MAX_ZOOM / PdfDocumentView.MIN_ZOOM).toDouble())

        /** 밀대 위치(0~1000) ↔ 배율: 로그 눈금이라 낮은 배율은 촘촘하게, 높은 배율은 성기게 움직인다. */
        fun zoomOf(progress: Int): Float =
            (PdfDocumentView.MIN_ZOOM * Math.exp(RANGE * progress / SEEK_MAX)).toFloat()

        fun progressOf(z: Float): Int =
            (Math.log((z / PdfDocumentView.MIN_ZOOM).toDouble()) / RANGE * SEEK_MAX).toInt().coerceIn(0, SEEK_MAX)

        fun nextStep(z: Float): Float = STEPS.firstOrNull { it > z + 0.001f } ?: PdfDocumentView.MAX_ZOOM
        fun prevStep(z: Float): Float = STEPS.lastOrNull { it < z - 0.001f } ?: 0.25f
    }

    private val dialog = BottomSheetDialog(activity)
    private val value: TextView
    private val seek: SeekBar
    private val presetChips = ArrayList<Pair<Int, Chip>>()
    private var updating = false
    private lateinit var lockLabel: TextView

    private fun refreshLock() {
        val on = (activity as? ViewerActivity)?.zoomLocked == true
        lockLabel.text = if (on) "배율 고정 ✓" else "배율 고정"
    }

    init {
        val v = activity.layoutInflater.inflate(R.layout.sheet_zoom, null)
        dialog.setContentView(v)
        value = v.findViewById(R.id.zoomValue)
        seek = v.findViewById(R.id.zoomSeek)
        seek.max = SEEK_MAX

        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser && !updating) {
                    val z = zoomOf(progress)
                    view.setZoomCentered(z)
                    value.text = "${Math.round(z * 100f)}%"
                }
            }

            override fun onStartTrackingTouch(sb: SeekBar?) {
                view.beginLiveZoom()
            }

            override fun onStopTrackingTouch(sb: SeekBar?) {
                view.endLiveZoom()
            }
        })

        val group = v.findViewById<ChipGroup>(R.id.presetGroup)
        val bg = ContextCompat.getColorStateList(activity, R.color.chip_bg)
        val fg = ContextCompat.getColorStateList(activity, R.color.chip_text)
        val density = activity.resources.displayMetrics.density
        for (p in PRESETS) {
            val chip = Chip(activity)
            chip.id = View.generateViewId()
            chip.text = if (p == 100) "100% (폭 맞춤)" else "$p%"
            chip.textSize = 15f
            chip.isCheckable = true
            chip.isCheckedIconVisible = false
            chip.chipBackgroundColor = bg
            chip.setTextColor(fg)
            chip.chipStrokeWidth = 1f * density
            chip.chipStrokeColor = ColorStateList.valueOf(0xFFC9D3E2.toInt())
            chip.setOnClickListener { view.animateZoomCentered(p / 100f) }
            group.addView(chip)
            presetChips.add(Pair(p, chip))
        }
        // 그림 보기: 그림 1화소 = 화면 1화소(가장 선명한 원본 크기)
        view.nativeZoom?.let { nz ->
            val z = nz.coerceIn(0.25f, 50f)
            val chip = Chip(activity)
            chip.id = View.generateViewId()
            chip.text = "원본 크기 (${Math.round(z * 100)}%)"
            chip.textSize = 15f
            chip.isCheckedIconVisible = false
            chip.chipBackgroundColor = bg
            chip.setTextColor(fg)
            chip.chipStrokeWidth = 1f * density
            chip.chipStrokeColor = ColorStateList.valueOf(0xFFC9D3E2.toInt())
            chip.setOnClickListener { view.animateZoomCentered(z) }
            group.addView(chip, 0)
        }

        v.findViewById<View>(R.id.zoomMinus).setOnClickListener { view.animateZoomCentered(prevStep(view.zoom)) }
        v.findViewById<View>(R.id.zoomPlus).setOnClickListener { view.animateZoomCentered(nextStep(view.zoom)) }
        v.findViewById<View>(R.id.zoomReset).setOnClickListener { view.animateZoomCentered(1f) }

        v.findViewById<View>(R.id.fTextSize).setOnClickListener { Ui.toast(activity, Feature.TEXT_MODE.message) }
        val va = activity as? ViewerActivity
        lockLabel = v.findViewById(R.id.fLock)
        lockLabel.setOnClickListener { va?.toggleZoomLock(); refreshLock() }
        v.findViewById<View>(R.id.fRotate).setOnClickListener { dialog.dismiss(); va?.rotateScreen() }
        v.findViewById<View>(R.id.fPrint).setOnClickListener { dialog.dismiss(); va?.printDoc() }
        v.findViewById<View>(R.id.fShare).setOnClickListener { dialog.dismiss(); va?.shareDoc() }
    }

    fun update(z: Float) {
        val pct = Math.round(z * 100f)
        updating = true
        value.text = "$pct%"
        if (!seek.isPressed) seek.progress = progressOf(z)
        for ((p, chip) in presetChips) chip.isChecked = (p == pct)
        updating = false
    }

    fun show() {
        refreshLock()
        dialog.show()
    }
}
