package com.clockstopper.deepparallax

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import java.io.File

/** Reorders saved object layers and adjusts their individual parallax travel. */
class LayerManagerActivity : Activity() {
    private val prefs by lazy { getSharedPreferences("parallax", MODE_PRIVATE) }
    private val paths = mutableListOf<String>()
    private lateinit var list: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(14))
            setBackgroundColor(Color.rgb(8, 7, 11))
        }
        val title = TextView(this).apply {
            text = "3D LAYER MANAGER"
            textSize = 20f
            setTextColor(Color.rgb(255, 105, 125))
            gravity = Gravity.CENTER
        }
        root.addView(title, LinearLayout.LayoutParams(-1, dp(48)))
        val help = TextView(this).apply {
            text = "Change which objects sit in front and how far each one moves. Higher travel makes an object feel closer."
            textSize = 12f
            setTextColor(Color.LTGRAY)
            gravity = Gravity.CENTER
        }
        root.addView(help, LinearLayout.LayoutParams(-1, -2))
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        val reset = Button(this).apply {
            text = "RESET ALL LAYER MOTION"
            isAllCaps = false
            setOnClickListener {
                paths.forEach { prefs.edit().putInt(speedKey(it), 100).apply() }
                renderRows()
            }
        }
        root.addView(reset, LinearLayout.LayoutParams(-1, dp(48)))
        val done = Button(this).apply {
            text = "DONE"
            isAllCaps = false
            setOnClickListener { finish() }
        }
        root.addView(done, LinearLayout.LayoutParams(-1, dp(48)))
        setContentView(root)
        reloadOrder()
        renderRows()
    }

    private fun reloadOrder() {
        val available = (prefs.getStringSet("layer_paths", emptySet()) ?: emptySet()).toSet()
        val saved = prefs.getString("layer_order", "").orEmpty()
            .split("|").filter { it.isNotBlank() && available.contains(it) }
        paths.clear()
        paths.addAll(saved.distinct())
        paths.addAll(available.filterNot { paths.contains(it) }.sorted())
        saveOrder()
    }

    private fun saveOrder() {
        prefs.edit().putString("layer_order", paths.joinToString("|")).apply()
    }

    private fun renderRows() {
        list.removeAllViews()
        if (paths.isEmpty()) {
            list.addView(TextView(this).apply {
                text = "No object layers yet. Use AI CUT OUT OBJECT on the main screen first."
                setTextColor(Color.LTGRAY)
                gravity = Gravity.CENTER
                textSize = 14f
            }, LinearLayout.LayoutParams(-1, dp(120)))
            return
        }
        paths.toList().forEachIndexed { index, path ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(9), dp(7), dp(9), dp(7))
                setBackgroundColor(Color.rgb(25, 14, 22))
            }
            val heading = TextView(this).apply {
                text = "LAYER ${index + 1}  •  ${File(path).name}"
                setTextColor(Color.WHITE)
                textSize = 12f
            }
            card.addView(heading)
            val value = TextView(this).apply {
                text = "MOVEMENT DISTANCE  •  ${prefs.getInt(speedKey(path), 100)}%"
                setTextColor(Color.rgb(255, 105, 125))
                textSize = 11f
            }
            card.addView(value)
            val slider = SeekBar(this).apply {
                max = 195
                progress = (prefs.getInt(speedKey(path), 100) - 25).coerceIn(0, 195)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                        val amount = progress + 25
                        value.text = "MOVEMENT DISTANCE  •  ${amount}%"
                        if (fromUser) prefs.edit().putInt(speedKey(path), amount).apply()
                    }
                    override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                    override fun onStopTrackingTouch(seekBar: SeekBar?) {}
                })
            }
            card.addView(slider)
            val controls = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            fun control(label: String, action: () -> Unit, weight: Float = 1f) {
                controls.addView(Button(this@LayerManagerActivity).apply {
                    text = label
                    isAllCaps = false
                    setOnClickListener { action() }
                }, LinearLayout.LayoutParams(0, dp(42), weight))
            }
            control("MOVE BACK", { if (index < paths.lastIndex) { paths.removeAt(index); paths.add(index + 1, path); saveOrder(); renderRows() } })
            control("MOVE FRONT", { if (index > 0) { paths.removeAt(index); paths.add(index - 1, path); saveOrder(); renderRows() } })
            control("REMOVE", { removeLayer(path) })
            card.addView(controls)
            val lp = LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(5), 0, dp(5)) }
            list.addView(card, lp)
        }
    }

    private fun removeLayer(path: String) {
        paths.remove(path)
        saveOrder()
        val layerSet = (prefs.getStringSet("layer_paths", emptySet()) ?: emptySet()).toMutableSet()
        layerSet.remove(path)
        val stamp = File(path).name.removePrefix("object_").removeSuffix(".png")
        val maskPath = File(File(filesDir, "parallax_layers"), "mask_${stamp}.png").absolutePath
        val maskSet = (prefs.getStringSet("layer_mask_paths", emptySet()) ?: emptySet()).toMutableSet()
        maskSet.remove(maskPath)
        prefs.edit().putStringSet("layer_paths", layerSet)
            .putStringSet("layer_mask_paths", maskSet).remove(speedKey(path)).apply()
        File(path).delete()
        File(maskPath).delete()
        Toast.makeText(this, "Layer removed. Its background repair remains in place.", Toast.LENGTH_SHORT).show()
        renderRows()
    }

    private fun speedKey(path: String) = "layer_motion_${path.hashCode()}"
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}
