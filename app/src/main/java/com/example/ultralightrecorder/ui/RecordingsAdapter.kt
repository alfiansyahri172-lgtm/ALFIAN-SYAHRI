package com.example.ultralightrecorder.ui

import android.graphics.Bitmap
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.example.ultralightrecorder.databinding.ItemRecordingBinding
import com.example.ultralightrecorder.storage.RecordingEntry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

class RecordingsAdapter(
    private val thumbnailLoader: (RecordingEntry) -> Bitmap?,
    private val onPlay: (RecordingEntry) -> Unit,
    private val onShare: (RecordingEntry) -> Unit,
    private val onDelete: (RecordingEntry) -> Unit,
    private val onDetails: (RecordingEntry) -> Unit
) : RecyclerView.Adapter<RecordingsAdapter.ViewHolder>() {

    private val items = mutableListOf<RecordingEntry>()
    private val thumbScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    fun submitList(newItems: List<RecordingEntry>) {
        items.clear()
        items.addAll(newItems)
        notifyDataSetChanged()
    }

    override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) {
        thumbScope.cancel()
        super.onDetachedFromRecyclerView(recyclerView)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemRecordingBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(items[position])
    }

    override fun getItemCount(): Int = items.size

    inner class ViewHolder(private val binding: ItemRecordingBinding) :
        RecyclerView.ViewHolder(binding.root) {

        private var boundId: Long = -1L

        fun bind(entry: RecordingEntry) {
            boundId = entry.id
            binding.tvFileName.text = entry.displayName
            val mb = entry.sizeBytes / (1024.0 * 1024.0)
            val sec = entry.durationMs / 1_000L
            binding.tvMeta.text = String.format(Locale.US, "%02d:%02d · %.1f MB", sec / 60, sec % 60, mb)

            binding.ivThumbnail.setImageBitmap(null)
            thumbScope.launch {
                val bmp = withContext(Dispatchers.IO) { thumbnailLoader(entry) }
                if (boundId == entry.id && bmp != null) {
                    binding.ivThumbnail.setImageBitmap(bmp)
                }
            }

            binding.root.setOnClickListener { onPlay(entry) }
            binding.btnShare.setOnClickListener { onShare(entry) }
            binding.btnDetails.setOnClickListener { onDetails(entry) }
            binding.btnDelete.setOnClickListener { onDelete(entry) }
        }
    }
}
