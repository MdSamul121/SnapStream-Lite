package com.snapstream.lite.ui.tools

import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.documentfile.provider.DocumentFile
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.snapstream.lite.databinding.ActivityWhatsappStatusBinding
import java.io.File

/**
 * Lightweight WhatsApp Status Saver.
 * Reads .Statuses directly on Android 9- or via SAF DocumentTree on Android 10+.
 */
class WhatsAppStatusActivity : AppCompatActivity() {

    private lateinit var binding: ActivityWhatsappStatusBinding
    private val statusUris = mutableListOf<Uri>()

    private val folderPicker = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
            getSharedPreferences("snapstream_prefs", MODE_PRIVATE)
                .edit()
                .putString("wa_tree_uri", uri.toString())
                .apply()
            loadFromTreeUri(uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityWhatsappStatusBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.rvStatuses.layoutManager = GridLayoutManager(this, 3)

        binding.btnGrantFolder.setOnClickListener {
            val initialUri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                Uri.parse("content://com.android.externalstorage.documents/document/primary%3AAndroid%2Fmedia%2Fcom.whatsapp%2FWhatsApp%2FMedia%2F.Statuses")
            } else null
            folderPicker.launch(initialUri)
        }

        loadStatuses()
    }

    private fun loadStatuses() {
        val savedTree = getSharedPreferences("snapstream_prefs", MODE_PRIVATE)
            .getString("wa_tree_uri", null)
        if (savedTree != null) {
            val loaded = runCatching { loadFromTreeUri(Uri.parse(savedTree)) }.isSuccess
            if (loaded) return
            getSharedPreferences("snapstream_prefs", MODE_PRIVATE)
                .edit()
                .remove("wa_tree_uri")
                .apply()
        }

        val candidates = listOf(
            File(Environment.getExternalStorageDirectory(), "WhatsApp/Media/.Statuses"),
            File(Environment.getExternalStorageDirectory(), "Android/media/com.whatsapp/WhatsApp/Media/.Statuses")
        )

        statusUris.clear()
        for (dir in candidates) {
            if (dir.exists() && dir.canRead()) {
                dir.listFiles()
                    ?.filter { it.isFile && (it.name.endsWith(".jpg") || it.name.endsWith(".mp4")) }
                    ?.forEach { statusUris.add(Uri.fromFile(it)) }
            }
        }

        if (statusUris.isEmpty()) {
            binding.btnGrantFolder.visibility = View.VISIBLE
            binding.tvStatusHint.text = "Tap below to grant access to WhatsApp .Statuses folder"
        } else {
            binding.btnGrantFolder.visibility = View.GONE
        }
        binding.rvStatuses.adapter = StatusAdapter(statusUris) { saveStatus(it) }
    }

    private fun loadFromTreeUri(treeUri: Uri) {
        statusUris.clear()
        val doc = DocumentFile.fromTreeUri(this, treeUri)
        doc?.listFiles()
            ?.filter { it.name?.endsWith(".jpg") == true || it.name?.endsWith(".mp4") == true }
            ?.forEach { statusUris.add(it.uri) }

        binding.btnGrantFolder.visibility = if (statusUris.isEmpty()) View.VISIBLE else View.GONE
        binding.rvStatuses.adapter = StatusAdapter(statusUris) { saveStatus(it) }
    }

    private fun saveStatus(uri: Uri) {
        runCatching {
            val resolvedMime = contentResolver.getType(uri)
            val isVideo = resolvedMime?.startsWith("video/") == true ||
                uri.toString().lowercase().contains(".mp4")
            val name = "WA_Status_${System.currentTimeMillis()}.${if (isVideo) "mp4" else "jpg"}"
            val mime = if (isVideo) "video/mp4" else "image/jpeg"

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val collection = if (isVideo) {
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                } else {
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                }
                val relativePath = if (isVideo) "Movies/SnapStreamLite" else "Pictures/SnapStreamLite"
                val cv = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                    put(MediaStore.MediaColumns.MIME_TYPE, mime)
                    put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
                }
                val outUri = contentResolver.insert(collection, cv) ?: error("Cannot save")
                contentResolver.openOutputStream(outUri)?.use { out ->
                    contentResolver.openInputStream(uri)?.use { input -> input.copyTo(out) }
                }
            } else {
                val baseDir = if (isVideo) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_PICTURES
                val outDir = File(
                    Environment.getExternalStoragePublicDirectory(baseDir),
                    "SnapStreamLite"
                ).apply { mkdirs() }
                contentResolver.openInputStream(uri)?.use { input ->
                    File(outDir, name).outputStream().use { out -> input.copyTo(out) }
                }
            }
            Toast.makeText(this, "Saved to Gallery!", Toast.LENGTH_SHORT).show()
        }.onFailure {
            Toast.makeText(this, "Save failed: ${it.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private class StatusAdapter(
        private val items: List<Uri>,
        private val onSave: (Uri) -> Unit
    ) : RecyclerView.Adapter<StatusAdapter.VH>() {

        class VH(val iv: ImageView) : RecyclerView.ViewHolder(iv)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val iv = ImageView(parent.context).apply {
                layoutParams = ViewGroup.MarginLayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    320
                ).apply { setMargins(6, 6, 6, 6) }
                scaleType = ImageView.ScaleType.CENTER_CROP
                setBackgroundColor(0xFF131B2E.toInt())
            }
            return VH(iv)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val uri = items[position]
            holder.iv.load(uri)
            holder.iv.setOnClickListener { onSave(uri) }
        }

        override fun getItemCount(): Int = items.size
    }
}
