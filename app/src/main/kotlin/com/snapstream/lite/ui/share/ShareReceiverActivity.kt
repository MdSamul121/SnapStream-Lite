package com.snapstream.lite.ui.share

import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import com.snapstream.lite.ui.format.FormatBottomSheetDialog

/**
 * Transparent overlay activity for SnapTube-style Share Intent handling.
 * Pops up FormatBottomSheetDialog directly over the calling app (e.g. YouTube/Chrome)
 * and finishes cleanly when dismissed.
 */
class ShareReceiverActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val sharedText = if (intent?.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            intent.getStringExtra(Intent.EXTRA_TEXT)
        } else null

        val url = sharedText?.let { Regex("""https?://\S+""").find(it)?.value }
        if (url == null) {
            finish()
            return
        }

        supportFragmentManager.registerFragmentLifecycleCallbacks(
            object : FragmentManager.FragmentLifecycleCallbacks() {
                override fun onFragmentDestroyed(fm: FragmentManager, f: Fragment) {
                    if (f is FormatBottomSheetDialog && !isFinishing) {
                        finish()
                    }
                }
            },
            false
        )

        if (savedInstanceState == null) {
            FormatBottomSheetDialog.newInstance(url)
                .show(supportFragmentManager, "ShareFormatBottomSheet")
        }
    }
}
