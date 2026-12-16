package io.github.ipmonitor

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.switchmaterial.SwitchMaterial
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {
    private lateinit var runtime: MonitorRuntime
    private var visibleScope: CoroutineScope? = null
    private lateinit var status: TextView
    private lateinit var history: TextView
    private lateinit var toggle: MaterialButton

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        runtime = MonitorRuntime.get(this)
        status = findViewById(R.id.status)
        history = findViewById(R.id.history)
        toggle = findViewById(R.id.toggle)
        // target 35 採邊到邊顯示，避免狀態列與導覽列遮住內容。
        val content = findViewById<View>(R.id.content)
        val padding = (20 * resources.displayMetrics.density).toInt()
        ViewCompat.setOnApplyWindowInsetsListener(content) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(padding + bars.left, padding + bars.top, padding + bars.right, padding + bars.bottom)
            insets
        }
        toggle.setOnClickListener {
            if (runtime.running.value) {
                runtime.stopMonitoring?.invoke()
                stopService(Intent(this, OverlayService::class.java))
            }
            else if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(this, R.string.permission_needed, Toast.LENGTH_LONG).show()
                requestOverlay()
            } else {
                try { ContextCompat.startForegroundService(this, Intent(this, OverlayService::class.java)) }
                catch (_: RuntimeException) { Toast.makeText(this, R.string.start_failed, Toast.LENGTH_LONG).show() }
            }
        }
        findViewById<View>(R.id.overlayPermission).setOnClickListener { requestOverlay() }
        findViewById<View>(R.id.notificationPermission).apply {
            visibility = if (Build.VERSION.SDK_INT >= 33) View.VISIBLE else View.GONE
            setOnClickListener {
                if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 10)
                } else {
                    startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
                }
            }
        }
        val p = runtime.prefs.settings.value
        bindSpinner(R.id.overlayStyle, listOf(getString(R.string.style_simple), getString(R.string.style_full)),
            p.overlayStyle.ordinal) { runtime.prefs.setOverlayStyle(OverlayStyle.entries[it]) }
        bindSwitch(R.id.queryIp, "queryIp", p.queryIp)
        bindSwitch(R.id.queryGeo, "queryGeo", p.queryGeo)
        bindSwitch(R.id.probeLatency, "probeLatency", p.probeLatency)
        bindSwitch(R.id.showPublicIp, "showPublicIp", p.showPublicIp)
        bindSwitch(R.id.showConnInfo, "showConnInfo", p.showConnInfo)
        bindSwitch(R.id.showLatency, "showLatency", p.showLatency)
        bindSwitch(R.id.ipChangeAlert, "ipChangeAlert", p.ipChangeAlert)
        bindSpinner(R.id.ipInterval, Prefs.IP_INTERVALS.map { getString(R.string.seconds, it) },
            Prefs.IP_INTERVALS.indexOf(p.ipPollSeconds)) { runtime.prefs.setIpInterval(Prefs.IP_INTERVALS[it]) }
        bindSpinner(R.id.latencyInterval, Prefs.LATENCY_INTERVALS.map { getString(R.string.seconds, it) },
            Prefs.LATENCY_INTERVALS.indexOf(p.latencyPollSeconds)) { runtime.prefs.setLatencyInterval(Prefs.LATENCY_INTERVALS[it]) }
        bindSpinner(R.id.textSize, listOf(getString(R.string.small), getString(R.string.medium), getString(R.string.large)),
            p.textSize.ordinal) { runtime.prefs.setTextSize(TextSize.entries[it]) }
        findViewById<SeekBar>(R.id.opacity).apply {
            progress = ((p.opacity - .4f) * 100).toInt()
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, value: Int, fromUser: Boolean) {
                    if (fromUser) runtime.prefs.setOpacity(.4f + value / 100f)
                }
                override fun onStartTrackingTouch(bar: SeekBar?) = Unit
                override fun onStopTrackingTouch(bar: SeekBar?) = Unit
            })
        }
        findViewById<View>(R.id.clearHistory).setOnClickListener {
            MaterialAlertDialogBuilder(this).setMessage(R.string.confirm_clear)
                .setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.confirm) { _, _ ->
                    visibleScope?.launch {
                        val result = withContext(Dispatchers.IO) { runtime.history.clear() }
                        runtime.mutableHistoryError.value = result.isFailure
                        runtime.mutableHistoryRevision.value += 1
                    }
                }.show()
        }
    }
    private fun requestOverlay() {
        startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
    }
    private fun bindSwitch(id: Int, key: String, initial: Boolean) {
        findViewById<SwitchMaterial>(id).apply {
            isSaveEnabled = false
            isChecked = initial
            setOnCheckedChangeListener { _, checked -> runtime.prefs.setFlag(key, checked) }
        }
    }
    private fun bindSpinner(id: Int, labels: List<String>, selected: Int, update: (Int) -> Unit) {
        findViewById<Spinner>(id).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_item, labels).apply {
                setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            }
            setSelection(selected)
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onNothingSelected(parent: AdapterView<*>?) = Unit
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, itemId: Long) = update(position)
            }
        }
    }
    override fun onStart() {
        super.onStart()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        visibleScope = scope
        scope.launch {
            combine(runtime.state, runtime.prefs.settings, runtime.running) { s, p, running -> Triple(s, p, running) }
                .collect { (s, p, running) ->
                    findViewById<SwitchMaterial>(R.id.queryGeo).apply {
                        isEnabled = p.queryIp
                        isChecked = p.queryGeo
                    }
                    findViewById<SwitchMaterial>(R.id.ipChangeAlert).apply {
                        isEnabled = p.queryIp
                        isChecked = p.ipChangeAlert
                    }
                    toggle.setText(if (running) R.string.stop else R.string.start)
                    val heading = getString(if (!running) R.string.stopped else if (s.online) R.string.online else R.string.offline)
                    val updated = if (s.lastUpdatedMillis > 0) StatusText.time(s.lastUpdatedMillis) else getString(R.string.never)
                    status.text = getString(R.string.status_line, heading, updated) + "\n" + StatusText.expanded(this@MainActivity, s, p)
                }
        }
        val reveal = findViewById<SwitchMaterial>(R.id.reveal)
        reveal.isSaveEnabled = false
        reveal.isChecked = false
        val visible = kotlinx.coroutines.flow.MutableStateFlow(false)
        reveal.setOnCheckedChangeListener { _, checked -> visible.value = checked }
        scope.launch {
            combine(runtime.historyRevision, runtime.historyError, visible) { _, error, show -> error to show }
                .collectLatest { (error, show) ->
                if (!show) {
                    history.setText(if (error) R.string.history_error else R.string.hidden)
                    return@collectLatest
                }
                val entries = withContext(Dispatchers.IO) { runtime.history.read() }
                history.text = if (error || entries.isFailure) getString(R.string.history_error) else {
                    entries.getOrThrow().asReversed().joinToString("\n\n") { entry ->
                        getString(R.string.history_entry, StatusText.time(entry.timeMillis), entry.oldIp, entry.newIp,
                            entry.country ?: getString(R.string.unknown), entry.isp ?: getString(R.string.unknown),
                            StatusText.connection(this@MainActivity, entry.connType),
                            getString(if (entry.vpnActive) R.string.vpn_on else R.string.vpn_off))
                    }.ifEmpty { getString(R.string.empty_history) }
                }
            }
        }
    }
    override fun onStop() {
        history.setText(R.string.hidden)
        visibleScope?.cancel()
        visibleScope = null
        super.onStop()
    }
}
