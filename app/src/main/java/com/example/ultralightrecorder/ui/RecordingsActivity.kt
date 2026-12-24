package com.example.ultralightrecorder.ui

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.ultralightrecorder.R
import com.example.ultralightrecorder.databinding.ActivityRecordingsBinding
import com.example.ultralightrecorder.settings.SettingsRepository
import com.example.ultralightrecorder.settings.SortOption
import com.example.ultralightrecorder.storage.MediaStoreRepository
import com.example.ultralightrecorder.storage.RecordingEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

class RecordingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityRecordingsBinding
    private lateinit var settingsRepo: SettingsRepository
    private lateinit var mediaStore: MediaStoreRepository
    private lateinit var adapter: RecordingsAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityRecordingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        settingsRepo = SettingsRepository(this)
        mediaStore = MediaStoreRepository(this)

        adapter = RecordingsAdapter(
            thumbnailLoader = { entry -> mediaStore.loadThumbnailLazy(entry) },
            onPlay = ::playRecording,
            onShare = ::shareRecording,
            onDelete = ::confirmDelete,
            onDetails = ::showDetails
        )

        binding.rvRecordings.layoutManager = LinearLayoutManager(this)
        binding.rvRecordings.adapter = adapter

        binding.spSort.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            listOf(getString(R.string.sort_date), getString(R.string.sort_name), getString(R.string.sort_size))
        )
        val initialSort = settingsRepo.loadSortOrder()
        binding.spSort.setSelection(SortOption.entries.indexOf(initialSort).coerceAtLeast(0))
        binding.spSort.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val chosen = SortOption.entries[position]
                settingsRepo.saveSortOrder(chosen)
                loadItems(chosen)
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
    }

    override fun onResume() {
        super.onResume()
        loadItems(settingsRepo.loadSortOrder())
    }

    override fun onDestroy() {
        mediaStore.clearThumbnailCache()
        super.onDestroy()
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    private fun loadItems(sort: SortOption) {
        val album = settingsRepo.load().albumName
        lifecycleScope.launch {
            val list = withContext(Dispatchers.IO) {
                mediaStore.listRecordings(album, sort)
            }
            adapter.submitList(list)
            binding.tvEmpty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
        }
    }

    private fun playRecording(entry: RecordingEntry) {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(entry.uri, "video/mp4")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            startActivity(intent)
        } catch (_: Throwable) {
            Toast.makeText(this, R.string.no_video_player, Toast.LENGTH_SHORT).show()
        }
    }

    private fun shareRecording(entry: RecordingEntry) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "video/mp4"
            putExtra(Intent.EXTRA_STREAM, entry.uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(intent, getString(R.string.action_share)))
    }

    private fun confirmDelete(entry: RecordingEntry) {
        AlertDialog.Builder(this)
            .setTitle(R.string.delete_title)
            .setMessage(getString(R.string.delete_confirm_format, entry.displayName))
            .setPositiveButton(R.string.action_delete) { _, _ ->
                lifecycleScope.launch {
                    val ok = withContext(Dispatchers.IO) { mediaStore.deleteRecording(entry) }
                    if (ok) {
                        loadItems(settingsRepo.loadSortOrder())
                    }
                }
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun showDetails(entry: RecordingEntry) {
        val sizeMb = entry.sizeBytes / (1024.0 * 1024.0)
        val durSec = entry.durationMs / 1_000L
        val dateStr = DateFormat.getDateTimeInstance().format(Date(entry.dateAddedSec * 1_000L))
        val text = getString(
            R.string.recording_details_format,
            entry.displayName,
            String.format("%.2f MB", sizeMb),
            String.format("%02d:%02d", durSec / 60, durSec % 60),
            dateStr
        )
        AlertDialog.Builder(this)
            .setTitle(R.string.action_details)
            .setMessage(text)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }
}
