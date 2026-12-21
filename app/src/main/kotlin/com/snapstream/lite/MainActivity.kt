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
import com.snapstream.lite.data.remote.AppUpdateManager
import com.snapstream.lite.databinding.ActivityMainBinding
import com.snapstream.lite.ui.browser.BrowserFragment
import com.snapstream.lite.ui.downloads.DownloadsFragment
import com.snapstream.lite.ui.format.FormatBottomSheetDialog
import com.snapstream.lite.ui.home.HomeFragment
import com.snapstream.lite.ui.settings.SettingsFragment

/**
 * Main entry point for SnapStream Lite.
 * Uses native Android XML views + ViewBinding for minimal RAM and APK footprint.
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
        setupBottomNavigation()

        if (savedInstanceState == null) {
            switchFragment(HomeFragment())
        }

        if (intent?.getBooleanExtra("open_downloads", false) == true) {
            switchToDownloads()
        }

        handleShareIntent(intent)
        AppUpdateManager.checkInBackground(this, manual = false)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra("open_downloads", false)) {
            switchToDownloads()
        }
        handleShareIntent(intent)
        AppUpdateManager.checkInBackground(this, manual = false)
    }

    private fun setupBottomNavigation() {
        binding.bottomNav.setOnItemSelectedListener { item ->
            val fragment: Fragment = when (item.itemId) {
                R.id.nav_browser -> BrowserFragment()
                R.id.nav_downloads -> DownloadsFragment()
                R.id.nav_settings -> SettingsFragment()
                else -> HomeFragment()
            }
            switchFragment(fragment)
            true
        }
    }

    fun switchToDownloads() {
        binding.bottomNav.selectedItemId = R.id.nav_downloads
    }

    private fun switchFragment(fragment: Fragment) {
        supportFragmentManager.beginTransaction()
            .replace(R.id.fragment_container, fragment)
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
}
