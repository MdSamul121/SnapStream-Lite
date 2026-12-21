package com.snapstream.lite.ui.tools

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.snapstream.lite.data.local.AppDatabase
import com.snapstream.lite.data.local.DownloadStatus
import com.snapstream.lite.databinding.ActivityVaultBinding
import com.snapstream.lite.ui.player.PlayerActivity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.File

/**
 * Lightweight PIN-protected Private Vault.
 * Moves selected videos into private app storage with a .nomedia marker so they stay hidden from Gallery.
 */
class VaultActivity : AppCompatActivity() {

    private lateinit var binding: ActivityVaultBinding
    private lateinit var vaultDir: File

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityVaultBinding.inflate(layoutInflater)
        setContentView(binding.root)

        vaultDir = File(filesDir, "private_vault").apply {
            mkdirs()
            File(this, ".nomedia").createNewFile()
        }

        val prefs = getSharedPreferences("snapstream_prefs", MODE_PRIVATE)
        val savedPin = prefs.getString("vault_pin", null)
        binding.tvPinPrompt.text = if (savedPin == null) "Set a 4-digit Vault PIN" else "Enter 4-digit Vault PIN"
        binding.btnUnlock.text = if (savedPin == null) "Create PIN & Open" else "Unlock Vault"

        binding.btnUnlock.setOnClickListener {
            val entered = binding.etPin.text?.toString()?.trim() ?: ""
            if (entered.length != 4) {
                Toast.makeText(this, "Enter 4 digits", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (savedPin == null) {
                prefs.edit().putString("vault_pin", entered).apply()
                unlockVault()
            } else if (entered == savedPin) {
                unlockVault()
            } else {
                Toast.makeText(this, "Wrong PIN", Toast.LENGTH_SHORT).show()
            }
        }

        binding.btnHideLatest.setOnClickListener {
            hideLatestDownload()
        }
    }

    private fun unlockVault() {
        binding.layoutPinGate.visibility = View.GONE
        binding.layoutVaultContent.visibility = View.VISIBLE
        refreshVaultList()
    }

    private fun refreshVaultList() {
        val files = vaultDir.listFiles()
            ?.filter { it.isFile && !it.name.startsWith(".") }
            ?.sortedByDescending { it.lastModified() }
            ?: emptyList()

        binding.rvVault.layoutManager = LinearLayoutManager(this)
        binding.rvVault.adapter = VaultAdapter(files) { file ->
            startActivity(
                Intent(this, PlayerActivity::class.java)
                    .putExtra(PlayerActivity.EXTRA_FILE_PATH, file.absolutePath)
            )
        }
    }

    private fun hideLatestDownload() {
        lifecycleScope.launch {
            val dao = AppDatabase.getInstance(applicationContext).downloadDao()
            val completed = dao.observeCompleted().first()
            val latest = completed.firstOrNull { File(it.filePath).exists() }
            if (latest == null) {
                Toast.makeText(this@VaultActivity, "No downloaded files found", Toast.LENGTH_SHORT).show()
                return@launch
            }
            val src = File(latest.filePath)
            val dst = File(vaultDir, src.name)
            src.copyTo(dst, overwrite = true)
            src.delete()
            dao.deleteById(latest.id)
            refreshVaultList()
            Toast.makeText(this@VaultActivity, "Moved to Private Vault", Toast.LENGTH_SHORT).show()
        }
    }

    private class VaultAdapter(
        private val items: List<File>,
        private val onClick: (File) -> Unit
    ) : RecyclerView.Adapter<VaultAdapter.VH>() {

        class VH(val tv: TextView) : RecyclerView.ViewHolder(tv)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val tv = TextView(parent.context).apply {
                setPadding(24, 24, 24, 24)
                setTextColor(0xFFF8FAFC.toInt())
                textSize = 14f
            }
            return VH(tv)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val file = items[position]
            val mb = String.format("%.1f MB", file.length() / (1024f * 1024f))
            holder.tv.text = "🔒  ${file.name}  ($mb)"
            holder.tv.setOnClickListener { onClick(file) }
        }

        override fun getItemCount(): Int = items.size
    }
}
