package moe.shizuku.manager.home

import android.Manifest.permission.WRITE_SECURE_SETTINGS
import android.app.Dialog
import android.content.DialogInterface
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch
import moe.shizuku.manager.R
import moe.shizuku.manager.adb.AdbMdns
import moe.shizuku.manager.adb.WadbAutoFetcher
import moe.shizuku.manager.databinding.AdbDialogBinding
import moe.shizuku.manager.starter.StarterActivity
import moe.shizuku.manager.utils.SettingsPage

@RequiresApi(Build.VERSION_CODES.R)
class AdbDialogFragment : DialogFragment() {

    private lateinit var binding: AdbDialogBinding
    private lateinit var adbMdns: AdbMdns
    private val port = MutableLiveData<Int>()
    private var launched = false

    private val localNetworkPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (!isAdded) return@registerForActivityResult
            if (granted) {
                adbMdns.start()
            } else {
                Toast.makeText(
                    requireContext(),
                    "Allow Nearby devices / Local network access to detect this phone's Wireless Debugging port",
                    Toast.LENGTH_LONG
                ).show()
            }
        }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val context = requireContext()
        binding = AdbDialogBinding.inflate(layoutInflater)
        adbMdns = AdbMdns(context, AdbMdns.TLS_CONNECT) {
            port.postValue(it.second)
        }

        val builder = MaterialAlertDialogBuilder(context).apply {
            setTitle(R.string.dialog_adb_discovery)
            setView(binding.root)
            setNegativeButton(android.R.string.cancel, null)
            setPositiveButton(R.string.development_settings, null)
        }
        val dialog = builder.create()
        dialog.setCanceledOnTouchOutside(false)
        dialog.setOnShowListener { onDialogShow(dialog) }
        return dialog
    }

    override fun onDismiss(dialog: DialogInterface) {
        super.onDismiss(dialog)
        adbMdns.stop()
    }

    private fun onDialogShow(dialog: AlertDialog) {
        val context = dialog.context
        if (context.checkSelfPermission(WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED) {
            runCatching { Settings.Global.putInt(context.contentResolver, "adb_wifi_enabled", 1) }
        }

        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            SettingsPage.Developer.HighlightWirelessDebugging.launch(context)
        }

        port.observe(this) {
            if (it > 65535 || it < 1) return@observe
            port.removeObservers(this)
            WadbAutoFetcher.cachePort(it)
            startAndDismiss(it)
        }

        // First try direct loopback reconnect (no LAN scan or permission prompt needed)
        lifecycleScope.launch {
            val cachedPort = WadbAutoFetcher.getReachableCachedPort()
            if (cachedPort != null && isAdded && !launched) {
                startAndDismiss(cachedPort)
                return@launch
            }
            if (!isAdded || launched) return@launch
            val perm = WadbAutoFetcher.localNetworkPermission()
            if (perm != null && !WadbAutoFetcher.hasLocalNetworkPermission(requireContext())) {
                localNetworkPermissionLauncher.launch(perm)
            } else {
                adbMdns.start()
            }
        }
    }

    private fun startAndDismiss(targetPort: Int) {
        if (launched) return
        val ctx = context ?: return
        launched = true
        adbMdns.stop()
        val intent = Intent(ctx, StarterActivity::class.java).apply {
            putExtra(StarterActivity.EXTRA_PORT, targetPort)
        }
        ctx.startActivity(intent)
        dismissAllowingStateLoss()
    }

    fun show(fragmentManager: FragmentManager) {
        if (fragmentManager.isStateSaved) return
        show(fragmentManager, javaClass.simpleName)
    }
}
