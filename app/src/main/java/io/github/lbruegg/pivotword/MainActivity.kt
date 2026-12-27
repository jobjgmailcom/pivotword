package io.github.lbruegg.pivotword

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView

class MainActivity : Activity() {
    private class App(val packageName: String, val label: String) {
        override fun toString() = label
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val padding = (24 * resources.displayMetrics.density).toInt()
        val prefs = readerPrefs(this)
        val selected = prefs.readableApps
        val apps = launchableApps().sortedWith(
            compareBy({ it.packageName !in selected }, { it.label.lowercase() }),
        )
        val list = ListView(this).apply {
            choiceMode = ListView.CHOICE_MODE_MULTIPLE
            adapter = ArrayAdapter(context, android.R.layout.simple_list_item_multiple_choice, apps)
            apps.forEachIndexed { i, app -> setItemChecked(i, app.packageName in selected) }
            setOnItemClickListener { _, _, position, _ ->
                val name = apps[position].packageName
                val current = prefs.readableApps
                prefs.readableApps = if (isItemChecked(position)) current + name else current - name
            }
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            addView(TextView(context).apply {
                setText(R.string.intro)
                textSize = 18f
                setPadding(padding, padding, padding, padding / 2)
            })
            addView(Button(context).apply {
                setText(R.string.open_settings)
                setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
            }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = padding })
            addView(TextView(context).apply {
                setText(R.string.choose_apps)
                textSize = 18f
                setPadding(padding, padding, padding, padding / 2)
            })
            addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        })
    }

    private fun launchableApps(): List<App> {
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return packageManager.queryIntentActivities(launcher, 0)
            .map { App(it.activityInfo.packageName, it.loadLabel(packageManager).toString()) }
            .distinctBy { it.packageName }
            .filter { it.packageName != packageName }
    }
}
