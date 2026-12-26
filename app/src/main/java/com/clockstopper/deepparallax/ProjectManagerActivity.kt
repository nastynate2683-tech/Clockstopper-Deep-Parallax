package com.clockstopper.deepparallax

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Saves and restores named snapshots of the current wallpaper scene. */
class ProjectManagerActivity : Activity() {
    private val prefs by lazy { getSharedPreferences("parallax", MODE_PRIVATE) }
    private val projectDir by lazy { File(filesDir, "projects").apply { mkdirs() } }
    private lateinit var rows: LinearLayout
    private lateinit var nameInput: EditText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(14))
            setBackgroundColor(Color.rgb(8, 7, 11))
        }
        root.addView(TextView(this).apply {
            text = "SCENE PROJECTS"
            textSize = 20f
            setTextColor(Color.rgb(255, 105, 125))
        }, LinearLayout.LayoutParams(-1, dp(42)))
        nameInput = EditText(this).apply {
            hint = "Project name"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
            setSingleLine(true)
        }
        root.addView(nameInput, LinearLayout.LayoutParams(-1, dp(52)))
        root.addView(Button(this).apply {
            text = "SAVE CURRENT SCENE"
            isAllCaps = false
            setOnClickListener { saveProject() }
        }, LinearLayout.LayoutParams(-1, dp(48)))
        root.addView(TextView(this).apply {
            text = "SAVED PROJECTS"
            setTextColor(Color.LTGRAY)
            textSize = 12f
        }, LinearLayout.LayoutParams(-1, dp(36)))
        val scroll = ScrollView(this)
        rows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(rows)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(Button(this).apply {
            text = "DONE"
            isAllCaps = false
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(-1, dp(48)))
        setContentView(root)
        refresh()
    }

    private fun saveProject() {
        val name = nameInput.text.toString().trim().ifBlank { "My Parallax Scene" }
        val snapshot = JSONObject().put("name", name).put("savedAt", System.currentTimeMillis())
        prefs.all.forEach { (key, value) ->
            when (value) {
                is Set<*> -> snapshot.put(key, JSONArray(value.map { it.toString() }))
                is String -> snapshot.put(key, value)
                is Boolean, is Int, is Long, is Float -> snapshot.put(key, value)
            }
        }
        val file = File(projectDir, "scene_${System.currentTimeMillis()}.json")
        file.writeText(snapshot.toString())
        nameInput.text.clear()
        Toast.makeText(this, "Project saved on this phone.", Toast.LENGTH_SHORT).show()
        refresh()
    }

    private fun loadProject(file: File) {
        try {
            val snapshot = JSONObject(file.readText())
            val editor = prefs.edit().clear()
            val keys = snapshot.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                if (key == "name" || key == "savedAt") continue
                when (val value = snapshot.get(key)) {
                    is JSONArray -> {
                        val set = mutableSetOf<String>()
                        for (i in 0 until value.length()) set.add(value.getString(i))
                        editor.putStringSet(key, set)
                    }
                    is Boolean -> editor.putBoolean(key, value)
                    is Int -> editor.putInt(key, value)
                    is Long -> editor.putLong(key, value)
                    is Double -> editor.putFloat(key, value.toFloat())
                    else -> if (value != JSONObject.NULL) editor.putString(key, value.toString())
                }
            }
            editor.apply()
            Toast.makeText(this, "Project loaded. Open wallpaper preview to see it.", Toast.LENGTH_LONG).show()
            finish()
        } catch (e: Exception) {
            Toast.makeText(this, "Could not load project: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun refresh() {
        rows.removeAllViews()
        val files = projectDir.listFiles { f -> f.isFile && f.extension == "json" }
            ?.sortedByDescending { it.lastModified() }.orEmpty()
        if (files.isEmpty()) {
            rows.addView(TextView(this).apply {
                text = "No saved projects yet."
                setTextColor(Color.LTGRAY)
            })
            return
        }
        files.forEach { file ->
            val name = try { JSONObject(file.readText()).optString("name", file.nameWithoutExtension) }
                catch (_: Exception) { file.nameWithoutExtension }
            val row = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(8), dp(6), dp(8), dp(6)) }
            row.addView(TextView(this).apply {
                text = name
                setTextColor(Color.WHITE)
                textSize = 15f
            })
            val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            actions.addView(Button(this@ProjectManagerActivity).apply {
                text = "LOAD"
                isAllCaps = false
                setOnClickListener { loadProject(file) }
            }, LinearLayout.LayoutParams(0, dp(44), 1f))
            actions.addView(Button(this@ProjectManagerActivity).apply {
                text = "DELETE"
                isAllCaps = false
                setOnClickListener { file.delete(); refresh() }
            }, LinearLayout.LayoutParams(0, dp(44), 1f))
            row.addView(actions)
            rows.addView(row)
        }
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}
