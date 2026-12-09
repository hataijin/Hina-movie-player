package com.hina.player.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.hina.player.R
import com.hina.player.databinding.ItemBrowserFolderBinding
import com.hina.player.databinding.ItemBrowserParentBinding
import com.hina.player.databinding.ItemBrowserVideoBinding
import com.hina.player.files.BrowserItem
import com.hina.player.files.VideoFileScanner
import java.io.File

class FileBrowserAdapter(
    private val onParentClick: (File) -> Unit,
    private val onFolderClick: (File) -> Unit,
    private val onFolderFavoriteToggle: (File) -> Unit,
    private val onVideoClick: (File) -> Unit,
    private val onVideoLongClick: (File) -> Unit,
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private var items: List<BrowserItem> = emptyList()

    fun submitList(newItems: List<BrowserItem>) {
        items = newItems
        notifyDataSetChanged()
    }

    override fun getItemViewType(position: Int): Int {
        return when (items[position]) {
            is BrowserItem.ParentFolder -> TYPE_PARENT
            is BrowserItem.FolderItem -> TYPE_FOLDER
            is BrowserItem.VideoItem -> TYPE_VIDEO
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            TYPE_PARENT -> ParentViewHolder(
                ItemBrowserParentBinding.inflate(inflater, parent, false)
            )
            TYPE_FOLDER -> FolderViewHolder(
                ItemBrowserFolderBinding.inflate(inflater, parent, false)
            )
            else -> VideoViewHolder(
                ItemBrowserVideoBinding.inflate(inflater, parent, false)
            )
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val item = items[position]) {
            is BrowserItem.ParentFolder -> (holder as ParentViewHolder).bind(item)
            is BrowserItem.FolderItem -> (holder as FolderViewHolder).bind(item)
            is BrowserItem.VideoItem -> (holder as VideoViewHolder).bind(item)
        }
    }

    override fun getItemCount(): Int = items.size

    private inner class ParentViewHolder(
        private val binding: ItemBrowserParentBinding,
    ) : RecyclerView.ViewHolder(binding.root) {
        fun bind(item: BrowserItem.ParentFolder) {
            binding.root.setOnClickListener { onParentClick(item.directory) }
        }
    }

    private inner class FolderViewHolder(
        private val binding: ItemBrowserFolderBinding,
    ) : RecyclerView.ViewHolder(binding.root) {
        fun bind(item: BrowserItem.FolderItem) {
            binding.tvFolderName.text = item.name
            val parts = mutableListOf<String>()
            if (item.videoCount > 0) parts.add("동영상 ${item.videoCount}개")
            if (item.subFolderCount > 0) parts.add("폴더 ${item.subFolderCount}개")
            binding.tvFolderMeta.text = if (parts.isEmpty()) "비어 있음" else parts.joinToString(" · ")

            binding.btnFolderFavorite.setImageResource(
                if (item.isFavorite) R.drawable.ic_star_filled else R.drawable.ic_star_outline
            )
            binding.btnFolderFavorite.setOnClickListener {
                onFolderFavoriteToggle(item.file)
            }
            binding.root.setOnClickListener {
                onFolderClick(item.file)
            }
            binding.root.setOnLongClickListener {
                onFolderFavoriteToggle(item.file)
                true
            }
        }
    }

    private inner class VideoViewHolder(
        private val binding: ItemBrowserVideoBinding,
    ) : RecyclerView.ViewHolder(binding.root) {
        fun bind(item: BrowserItem.VideoItem) {
            binding.tvVideoName.text = item.name
            binding.tvVideoMeta.text = VideoFileScanner.formatFileSize(item.sizeBytes)
            binding.tvSubtitleBadge.visibility =
                if (item.hasExternalSubtitle) View.VISIBLE else View.GONE

            val progress = item.progress
            if (progress != null && progress.positionMs > 0L) {
                binding.tvResumeInfo.visibility = View.VISIBLE
                val posText = VideoFileScanner.formatDuration(progress.positionMs)
                binding.tvResumeInfo.text = if (progress.durationMs > 0L) {
                    "이어보기 $posText / ${VideoFileScanner.formatDuration(progress.durationMs)}"
                } else {
                    "이어보기 $posText"
                }

                if (progress.durationMs > 0L) {
                    binding.pbVideoProgress.visibility = View.VISIBLE
                    binding.pbVideoProgress.progress = progress.progressPercent
                } else {
                    binding.pbVideoProgress.visibility = View.GONE
                }
            } else {
                binding.tvResumeInfo.visibility = View.GONE
                binding.pbVideoProgress.visibility = View.GONE
            }

            binding.root.setOnClickListener {
                onVideoClick(item.file)
            }
            binding.root.setOnLongClickListener {
                onVideoLongClick(item.file)
                true
            }
        }
    }

    companion object {
        private const val TYPE_PARENT = 0
        private const val TYPE_FOLDER = 1
        private const val TYPE_VIDEO = 2
    }
}
