package com.mohnish.island

import android.app.Activity
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

object WidgetHost {
    private const val HOST_ID = 1024
    private var host: AppWidgetHost? = null

    fun host(context: Context): AppWidgetHost {
        if (host == null) {
            host = AppWidgetHost(context.applicationContext, HOST_ID).apply {
                startListening()
            }
        }
        return host!!
    }

    fun createView(context: Context, widgetId: Int): View {
        val manager = AppWidgetManager.getInstance(context)
        val info = manager.getAppWidgetInfo(widgetId)
            ?: return View(context)
        return try {
            host(context).createView(context, widgetId, info).apply {
                setAppWidget(widgetId, info)
            }
        } catch (e: Exception) {
            View(context)
        }
    }
}

class WidgetConfigActivity : ComponentActivity() {
    private lateinit var host: AppWidgetHost
    private lateinit var manager: AppWidgetManager
    private var pendingInfo: AppWidgetProviderInfo? = null
    private var pendingId: Int = AppWidgetManager.INVALID_APPWIDGET_ID

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Prefs.init(this)
        host = WidgetHost.host(this)
        manager = AppWidgetManager.getInstance(this)
        val providers = manager.installedProviders
            .sortedBy { it.loadLabel(packageManager).lowercase() }
        SettingsThemeState.sync()
        setContent {
          MohnishIslandTheme {
            val palette = LocalSettingsPalette.current
            var query by remember { mutableStateOf("") }
            Column(
                Modifier.fillMaxSize().background(palette.bg)
                    .padding(
                        start = 20.dp, end = 20.dp,
                        top = 48.dp, bottom = 20.dp
                    )
            ) {
                Text(
                    "Choose widget", fontSize = 24.sp,
                    fontWeight = FontWeight.Bold, color = palette.text
                )
                Spacer(Modifier.height(14.dp))
                SettingsSearchField(query, "Search widgets") { query = it }
                Spacer(Modifier.height(10.dp))
                if (Prefs.selectedWidgetId != 0) {
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
                            .background(palette.card)
                            .clickable {
                                try { host.deleteAppWidgetId(Prefs.selectedWidgetId) }
                                catch (e: Exception) { /* ignore */ }
                                Prefs.selectedWidgetId = 0
                                finish()
                            }
                            .padding(16.dp)
                    ) {
                        Text(
                            "No widget", color = palette.text,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                }
                LazyColumn {
                    items(providers.filter {
                        query.isBlank() ||
                            it.loadLabel(packageManager).contains(query, true) ||
                            it.provider.packageName.contains(query, true)
                    }) { info ->
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 4.dp)
                                .clip(RoundedCornerShape(18.dp))
                                .background(palette.card)
                                .clickable { bindWidget(info) }
                                .padding(16.dp)
                        ) {
                            Text(
                                info.loadLabel(packageManager),
                                color = palette.text,
                                fontWeight = FontWeight.Medium, fontSize = 16.sp
                            )
                        }
                    }
                }
            }
          }
        }
    }

    private fun bindWidget(info: AppWidgetProviderInfo) {
        pendingInfo = info
        pendingId = host.allocateAppWidgetId()
        val bound = try {
            manager.bindAppWidgetIdIfAllowed(pendingId, info.provider)
        } catch (e: Exception) { false }
        if (bound) {
            onBound()
        } else {
            val intent = Intent(AppWidgetManager.ACTION_APPWIDGET_BIND).apply {
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, pendingId)
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, info.provider)
            }
            @Suppress("DEPRECATION")
            startActivityForResult(intent, REQUEST_BIND)
        }
    }

    private fun onBound() {
        val info = pendingInfo ?: return
        if (info.configure != null) {
            val intent = Intent(AppWidgetManager.ACTION_APPWIDGET_CONFIGURE).apply {
                component = info.configure
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, pendingId)
            }
            @Suppress("DEPRECATION")
            startActivityForResult(intent, REQUEST_CONFIGURE)
        } else {
            saveAndFinish()
        }
    }

    private fun saveAndFinish() {
        Prefs.selectedWidgetId = pendingId
        Toast.makeText(this, "Widget selected", Toast.LENGTH_SHORT).show()
        setResult(Activity.RESULT_OK)
        finish()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        when (requestCode) {
            REQUEST_BIND -> {
                if (resultCode == Activity.RESULT_OK) onBound()
                else {
                    Toast.makeText(
                        this, "Widget not allowed", Toast.LENGTH_SHORT
                    ).show()
                    try { host.deleteAppWidgetId(pendingId) } catch (e: Exception) { /* ignore */ }
                }
            }
            REQUEST_CONFIGURE -> {
                if (resultCode == Activity.RESULT_OK) saveAndFinish()
                else {
                    Toast.makeText(
                        this, "Widget setup cancelled", Toast.LENGTH_SHORT
                    ).show()
                    try { host.deleteAppWidgetId(pendingId) } catch (e: Exception) { /* ignore */ }
                }
            }
        }
    }

    companion object {
        private const val REQUEST_BIND = 7001
        private const val REQUEST_CONFIGURE = 7002
    }
}
