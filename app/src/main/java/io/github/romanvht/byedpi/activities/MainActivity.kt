package io.github.romanvht.byedpi.activities

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import io.github.romanvht.byedpi.R
import io.github.romanvht.byedpi.databinding.ActivityMainBinding
import io.github.romanvht.byedpi.services.RobloxMasqueVpnService

class MainActivity : AppCompatActivity() {
    private lateinit var binding: ActivityMainBinding

    private val vpnPermission = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) startMasqueService()
        else Toast.makeText(this, R.string.vpn_permission_denied, Toast.LENGTH_SHORT).show()
    }

    private val stateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val running = intent?.getBooleanExtra(RobloxMasqueVpnService.EXTRA_RUNNING, false) ?: false
            val error = intent?.getStringExtra(RobloxMasqueVpnService.EXTRA_ERROR)
            renderState(running)
            if (!error.isNullOrBlank()) Toast.makeText(this@MainActivity, error, Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.statusButtonCard.setOnClickListener {
            val running = getSharedPreferences("roblox_masque_state", MODE_PRIVATE).getBoolean("running", false)
            if (running) stopMasqueService() else connect()
        }
        binding.settingsButton.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Roblox Unblock")
                .setMessage("Cloudflare WARP MASQUE routes Roblox only. Other apps stay on your normal connection. WARP selects its network location automatically.")
                .setPositiveButton(android.R.string.ok, null)
                .show()
        }
        binding.editorButton.visibility = android.view.View.GONE
        binding.testProxyButton.visibility = android.view.View.GONE
        binding.domainListsButton.visibility = android.view.View.GONE
        binding.strategyButton.visibility = android.view.View.GONE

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
        val intent = Intent(this, RobloxMasqueVpnService::class.java).setAction(RobloxMasqueVpnService.ACTION_START)
        ContextCompat.startForegroundService(this, intent)
        binding.statusText.setText(R.string.vpn_disconnected)
    }

    private fun stopMasqueService() {
        startService(Intent(this, RobloxMasqueVpnService::class.java).setAction(RobloxMasqueVpnService.ACTION_STOP))
        renderState(false)
    }

    private fun renderState(connected: Boolean) {
        binding.statusText.setText(if (connected) R.string.vpn_connected else R.string.vpn_disconnected)
        binding.proxyAddress.setText(R.string.roblox_scope_status)
        binding.robloxModeState.setText(if (connected) R.string.roblox_profile_active else R.string.roblox_profile_inactive)
        binding.statusButtonIcon.setImageResource(R.drawable.ic_power)
        val color = if (connected) 0xFF167C75.toInt() else 0xFF263C55.toInt()
        binding.statusButtonCard.setCardBackgroundColor(color)
    }

    override fun onResume() {
        super.onResume()
        renderState(getSharedPreferences("roblox_masque_state", MODE_PRIVATE).getBoolean("running", false))
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(stateReceiver) }
        super.onDestroy()
    }
}
