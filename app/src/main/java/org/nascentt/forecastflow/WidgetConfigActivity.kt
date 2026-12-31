package org.nascentt.forecastflow

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView

class WidgetConfigActivity : Activity() {
    private var widgetId = AppWidgetManager.INVALID_APPWIDGET_ID

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.rgb(13, 22, 38)
        window.navigationBarColor = Color.rgb(13, 22, 38)
        window.decorView.systemUiVisibility = 0

        widgetId = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            setResult(RESULT_CANCELED)
            finish()
            return
        }

        val preferences = getSharedPreferences("widget_preferences", MODE_PRIVATE)
        val key = "transparency_$widgetId"
        val start = preferences.getInt(key, DEFAULT_TRANSPARENCY)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(26), dp(28), dp(26), dp(24))
            setBackgroundColor(Color.rgb(13, 22, 38))
        }

        content.addView(TextView(this).apply {
            text = "Widget appearance"
            textSize = 25f
            setTextColor(Color.rgb(247, 249, 253))
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }, match())

        content.addView(TextView(this).apply {
            text = "Adjust this widget's card transparency. Each widget keeps its own setting."
            textSize = 15f
            setTextColor(Color.rgb(166, 183, 204))
            setPadding(0, dp(10), 0, dp(22))
        }, match())

        val value = TextView(this).apply {
            textSize = 17f
            setTextColor(Color.rgb(141, 226, 208))
        }
        content.addView(value, match())
        val slider = SeekBar(this).apply {
            max = 100
            progress = start.coerceIn(0, 100)
        }
        content.addView(slider, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(50)))
        fun updateLabel(progress: Int) {
            value.text = "Background transparency: $progress%"
        }
        updateLabel(slider.progress)
        slider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) = updateLabel(progress)
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })

        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, dp(28), 0, 0)
        }
        val cancel = Button(this).apply {
            text = "Cancel"
            setOnClickListener {
                setResult(RESULT_CANCELED)
                finish()
            }
        }
        val save = Button(this).apply {
            text = "Add widget"
            setOnClickListener {
                preferences.edit().putInt(key, slider.progress).apply()
                ForecastWidgetProvider.updateOne(applicationContext, widgetId)
                setResult(RESULT_OK, intent.putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId))
                finish()
            }
        }
        actions.addView(cancel)
        actions.addView(save)
        content.addView(actions, match())
        setContentView(content)
    }

    private fun match() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
    )

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val DEFAULT_TRANSPARENCY = 10
    }
}
