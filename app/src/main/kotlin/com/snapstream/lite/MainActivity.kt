package com.snapstream.lite

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import com.snapstream.lite.data.remote.AppUpdateManager
import com.snapstream.lite.databinding.ActivityMainBinding
import com.snapstream.lite.ui.browser.BrowserFragment
import com.snapstream.lite.ui.downloads.DownloadsFragment
import com.snapstream.lite.ui.format.FormatBottomSheetDialog
import com.snapstream.lite.ui.settings.SettingsFragment

/**
 * Main entry point for SnapStream Lite — modeled 1:1 after AB Download Manager Android.
 * Opens directly into the clean full-screen download list with floating bottom pill navigation.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* Permission result handled gracefully */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        requestNotificationPermissionIfNeeded()

        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction()
                .replace(R.id.fragment_container, DownloadsFragment(), TAG_HOME)
                .commit()
        }

        if (intent?.getBooleanExtra("open_downloads", false) == true) {
            switchToDownloads()
        }

        handleShareIntent(intent)
        AppUpdateManager.checkInBackground(this, manual = false)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra("open_downloads", false)) {
            switchToDownloads()
        }
        handleShareIntent(intent)
        AppUpdateManager.checkInBackground(this, manual = false)
    }

    fun switchToDownloads() {
        supportFragmentManager.popBackStack(null, FragmentManager.POP_BACK_STACK_INCLUSIVE)
    }

    fun openBrowser() {
        openSubScreen(BrowserFragment(), "browser")
    }

    fun openSettings() {
        openSubScreen(SettingsFragment(), "settings")
    }

    private fun openSubScreen(fragment: Fragment, name: String) {
        supportFragmentManager.beginTransaction()
            .replace(R.id.fragment_container, fragment, name)
            .addToBackStack(name)
            .commit()
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun handleShareIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return
            val urlRegex = Regex("""https?://\S+""")
            val url = urlRegex.find(sharedText)?.value ?: return
            FormatBottomSheetDialog.newInstance(url)
                .show(supportFragmentManager, "FormatBottomSheet")
        }
    }

    companion object {
        private const val TAG_HOME = "abdm_home"
    }
}
