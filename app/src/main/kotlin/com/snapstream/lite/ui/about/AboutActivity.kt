package com.snapstream.lite.ui.about

import android.content.Intent
import android.graphics.Outline
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.ViewOutlineProvider
import androidx.appcompat.app.AppCompatActivity
import com.snapstream.lite.databinding.ActivityAboutBinding

class AboutActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAboutBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityAboutBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // Circular crop for developer avatar without extra image library overhead
        binding.ivDevAvatar.clipToOutline = true
        binding.ivDevAvatar.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setOval(0, 0, view.width, view.height)
            }
        }

        binding.btnPortfolio.setOnClickListener { openUrl("https://arifur.cyou") }
        binding.btnTgChannel.setOnClickListener { openUrl("https://t.me/ArifurHack") }
        binding.btnTgGroup.setOnClickListener { openUrl("https://t.me/ArifurHackworld") }
        binding.btnVaultStore.setOnClickListener { openUrl("https://t.me/HackworldVaultBot?start=20") }
        binding.btnGithub.setOnClickListener { openUrl("https://github.com/biplobc384-dotcom/biplobc384-dot-com") }
        binding.btnFacebook.setOnClickListener { openUrl("https://www.facebook.com/fary.pol") }
        binding.btnDiscord.setOnClickListener { openUrl("https://discord.gg/jqFHknCmN") }

        binding.btnSupportDev.setOnClickListener { openUrl("https://t.me/arifur905") }
        binding.btnHireDev.setOnClickListener { openUrl("https://arifur.cyou") }
        binding.btnServiceHostmybot.setOnClickListener { openUrl("https://t.me/ArifurHack/568") }
        binding.btnServiceDevstore.setOnClickListener { openUrl("https://devonlinestore.ct.ws") }

        binding.btnCreditNewpipe.setOnClickListener { openUrl("https://github.com/TeamNewPipe/NewPipeExtractor") }
        binding.btnCreditOkhttp.setOnClickListener { openUrl("https://square.github.io/okhttp/") }
        binding.btnCreditMedia3.setOnClickListener { openUrl("https://developer.android.com/media/media3") }
        binding.btnCreditCoil.setOnClickListener { openUrl("https://coil-kt.github.io/coil/") }
    }

    private fun openUrl(url: String) {
        runCatching {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        }
    }
}
