package io.github.romanvht.byedpi.activities

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.card.MaterialCardView
import io.github.romanvht.byedpi.R
import io.github.romanvht.byedpi.services.RobloxMasqueVpnService

class MainActivity : AppCompatActivity() {
    private lateinit var statusCard: MaterialCardView
    private lateinit var statusText: TextView
    private lateinit var scopeText: TextView
    private lateinit var modeState: TextView
    private lateinit var statusIcon: ImageView

    private val vpnPermission = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) startMasqueService()
        else Toast.makeText(this, R.string.vpn_permission_denied, Toast.LENGTH_SHORT).show()
    }

    private val stateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val running = intent?.getBooleanExtra(RobloxMasqueVpnService.EXTRA_RUNNING, false) ?: false
            val error = intent?.getStringExtra(RobloxMasqueVpnService.EXTRA_ERROR)
            val launchRoblox = intent?.getBooleanExtra(RobloxMasqueVpnService.EXTRA_LAUNCH_ROBLOX, false) ?: false
            renderState(running)
            if (running && launchRoblox) openRoblox()
            if (!error.isNullOrBlank()) Toast.makeText(this@MainActivity, error, Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        statusCard = findViewById(R.id.status_button_card)
        statusText = findViewById(R.id.status_text)
        scopeText = findViewById(R.id.proxy_address)
        modeState = findViewById(R.id.roblox_mode_state)
        statusIcon = findViewById(R.id.status_button_icon)

        statusCard.setOnClickListener {
            val running = getSharedPreferences("roblox_masque_state", MODE_PRIVATE).getBoolean("running", false)
            if (running) stopMasqueService() else connect()
        }
        findViewById<View>(R.id.settings_button).setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle(R.string.app_name)
                .setMessage("Cloudflare WARP MASQUE routes Roblox only. Other apps stay on your normal connection. WARP selects its network location automatically.")
                .setPositiveButton(android.R.string.ok, null)
                .show()
        }
        findViewById<View>(R.id.editor_button).visibility = View.GONE
        findViewById<View>(R.id.test_proxy_button).visibility = View.GONE
        findViewById<View>(R.id.domain_lists_button).visibility = View.GONE
        findViewById<View>(R.id.strategy_button).visibility = View.GONE

        val filter = IntentFilter(RobloxMasqueVpnService.ACTION_STATE)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(stateReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else @Suppress("DEPRECATION") registerReceiver(stateReceiver, filter)
        renderState(getSharedPreferences("roblox_masque_state", MODE_PRIVATE).getBoolean("running", false))
    }

    private fun connect() {
        val installed = try {
            packageManager.getApplicationInfo("com.roblox.client", 0)
            true
        } catch (_: PackageManager.NameNotFoundException) { false }
        if (!installed) {
            Toast.makeText(this, R.string.roblox_not_installed, Toast.LENGTH_LONG).show()
            return
        }
        val prepare = VpnService.prepare(this)
        if (prepare != null) vpnPermission.launch(prepare) else startMasqueService()
    }

    private fun startMasqueService() {
        val intent = Intent(this, io.github.romanvht.byedpi.services.RobloxMasqueVpnService::class.java)
            .setAction(RobloxMasqueVpnService.ACTION_START)
        ContextCompat.startForegroundService(this, intent)
        statusText.setText(R.string.vpn_disconnected)
    }

    private fun openRoblox() {
        val launchIntent = packageManager.getLaunchIntentForPackage("com.roblox.client")
        if (launchIntent == null) {
            Toast.makeText(this, R.string.roblox_not_installed, Toast.LENGTH_LONG).show()
            return
        }
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        try {
            startActivity(launchIntent)
        } catch (error: Exception) {
            Toast.makeText(this, "WARP connected, but Roblox could not be opened: ${error.localizedMessage}", Toast.LENGTH_LONG).show()
        }
    }

    private fun stopMasqueService() {
        startService(Intent(this, RobloxMasqueVpnService::class.java).setAction(RobloxMasqueVpnService.ACTION_STOP))
        renderState(false)
    }

    private fun renderState(connected: Boolean) {
        statusText.setText(if (connected) R.string.vpn_connected else R.string.vpn_disconnected)
        scopeText.setText(R.string.roblox_scope_status)
        modeState.setText(if (connected) R.string.roblox_profile_active else R.string.roblox_profile_inactive)
        statusIcon.setImageResource(R.drawable.ic_power)
        statusCard.setCardBackgroundColor(if (connected) 0xFF167C75.toInt() else 0xFF263C55.toInt())
    }

    override fun onResume() {
        super.onResume()
        if (::statusText.isInitialized) {
            renderState(getSharedPreferences("roblox_masque_state", MODE_PRIVATE).getBoolean("running", false))
        }
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(stateReceiver) }
        super.onDestroy()
    }
}
