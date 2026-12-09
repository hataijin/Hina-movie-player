package com.hina.player

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.DividerItemDecoration
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.hina.player.data.AddFavoriteResult
import com.hina.player.data.HinaStorage
import com.hina.player.databinding.ActivityMainBinding
import com.hina.player.databinding.ItemFavoriteFolderBinding
import com.hina.player.files.BrowserItem
import com.hina.player.files.VideoFileScanner
import com.hina.player.player.PlayerActivity
import com.hina.player.ui.FileBrowserAdapter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var storage: HinaStorage
    private lateinit var adapter: FileBrowserAdapter

    private var currentDirectory: File = VideoFileScanner.getUserStorageRoot()
    private var currentVideoFiles: List<File> = emptyList()
    private var hasAskedNotificationPermission = false

    private val legacyStoragePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        updatePermissionStateAndRefresh()
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* optional for background media notification */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        storage = (application as HinaApplication).storage

        applyWindowInsets()
        setupBrowserList()
        setupButtons()
        setupBackNavigation()

        // Restore last visited folder if it is still valid inside user storage
        val savedFolder = storage.getLastFolder()?.let { File(it) }
        currentDirectory = if (savedFolder != null &&
            savedFolder.exists() &&
            savedFolder.isDirectory &&
            VideoFileScanner.isInsideUserStorage(savedFolder)
        ) {
            savedFolder
        } else {
            VideoFileScanner.getUserStorageRoot()
        }
    }

    override fun onResume() {
        super.onResume()
        updatePermissionStateAndRefresh()
    }

    private fun applyWindowInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.rootContainer) { view, insets ->
            val sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(sysBars.left, sysBars.top, sysBars.right, sysBars.bottom)
            insets
        }
    }

    private fun setupBrowserList() {
        adapter = FileBrowserAdapter(
            onParentClick = { parentDir -> navigateTo(parentDir) },
            onFolderClick = { folder -> navigateTo(folder) },
            onFolderFavoriteToggle = { folder -> toggleFavorite(folder) },
            onVideoClick = { videoFile -> openVideoPlayer(videoFile, currentVideoFiles) },
            onVideoLongClick = { videoFile -> confirmDeleteFile(videoFile) },
        )
        binding.rvBrowser.layoutManager = LinearLayoutManager(this)
        binding.rvBrowser.adapter = adapter
        binding.rvBrowser.addItemDecoration(
            DividerItemDecoration(this, DividerItemDecoration.VERTICAL)
        )
    }

    private fun setupButtons() {
        binding.btnGrantPermission.setOnClickListener {
            requestStorageAccess()
        }

        binding.btnParentFolder.setOnClickListener {
            goToParentFolder()
        }

        binding.btnToggleCurrentFavorite.setOnClickListener {
            toggleFavorite(currentDirectory)
        }

        binding.btnLastPlayed.setOnClickListener {
            playLastPlayedVideo()
        }
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (!VideoFileScanner.isRoot(currentDirectory)) {
                        goToParentFolder()
                    } else {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                    }
                }
            }
        )
    }

    // --- Permissions (Req #1) ---

    private fun hasStorageAccess(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            val readOk = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.READ_EXTERNAL_STORAGE,
            ) == PackageManager.PERMISSION_GRANTED
            val writeOk = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.WRITE_EXTERNAL_STORAGE,
            ) == PackageManager.PERMISSION_GRANTED
            readOk && writeOk
        }
    }

    private fun requestStorageAccess() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                    data = Uri.parse("package:$packageName")
                }
                startActivity(intent)
            } catch (_: Exception) {
                val fallback = Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
                startActivity(fallback)
            }
        } else {
            legacyStoragePermissionLauncher.launch(
                arrayOf(
                    Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE,
                )
            )
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (hasAskedNotificationPermission) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                hasAskedNotificationPermission = true
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun updatePermissionStateAndRefresh() {
        if (hasStorageAccess()) {
            binding.permissionContainer.visibility = View.GONE
            binding.mainContent.visibility = View.VISIBLE
            requestNotificationPermissionIfNeeded()
            refreshAll()
        } else {
            binding.permissionContainer.visibility = View.VISIBLE
            binding.mainContent.visibility = View.GONE
        }
    }

    // --- Navigation & Favorites (Reqs #2, #3, #4) ---

    private fun navigateTo(directory: File) {
        if (!directory.exists() || !directory.isDirectory) {
            Toast.makeText(this, "폴더를 열 수 없습니다.", Toast.LENGTH_SHORT).show()
            return
        }
        if (!VideoFileScanner.isInsideUserStorage(directory)) {
            return
        }
        currentDirectory = directory
        storage.setLastFolder(VideoFileScanner.canonicalPathSafe(directory))
        refreshAll()
    }

    private fun goToParentFolder() {
        if (VideoFileScanner.isRoot(currentDirectory)) return
        val parent = currentDirectory.parentFile ?: return
        if (VideoFileScanner.isInsideUserStorage(parent)) {
            navigateTo(parent)
        }
    }

    private fun toggleFavorite(folder: File) {
        val path = VideoFileScanner.canonicalPathSafe(folder)
        if (storage.isFavorite(path)) {
            storage.removeFavorite(path)
            Toast.makeText(this, R.string.favorite_removed, Toast.LENGTH_SHORT).show()
            refreshAll()
        } else {
            when (storage.addFavorite(path)) {
                AddFavoriteResult.ADDED -> {
                    Toast.makeText(this, R.string.favorite_added, Toast.LENGTH_SHORT).show()
                    refreshAll()
                }
                AddFavoriteResult.LIMIT_REACHED -> {
                    Toast.makeText(this, R.string.favorites_limit_reached, Toast.LENGTH_SHORT).show()
                }
                AddFavoriteResult.ALREADY_EXISTS -> Unit
            }
        }
    }

    private fun refreshAll() {
        renderFavoritesPanel()
        renderCurrentFolderHeader()
        renderLastPlayedBar()
        loadDirectoryContents()
    }

    private fun renderFavoritesPanel() {
        val favorites = storage.getFavorites()
        binding.tvFavoriteCounter.text = "즐겨찾기 ${favorites.size}/${HinaStorage.MAX_FAVORITES}"
        binding.favoritesContainer.removeAllViews()

        if (favorites.isEmpty()) {
            binding.tvFavoritesEmpty.visibility = View.VISIBLE
            return
        }

        binding.tvFavoritesEmpty.visibility = View.GONE
        val currentCanonical = VideoFileScanner.canonicalPathSafe(currentDirectory)
        val inflater = LayoutInflater.from(this)

        favorites.forEach { favPath ->
            val favFile = File(favPath)
            val cardBinding = ItemFavoriteFolderBinding.inflate(
                inflater,
                binding.favoritesContainer,
                false,
            )
            val isRootFav = VideoFileScanner.isRoot(favFile)
            cardBinding.tvFavName.text = if (isRootFav) "내장 저장소" else favFile.name.ifBlank { favPath }
            cardBinding.tvFavPath.text = VideoFileScanner.getShortDisplayPath(favFile)

            val isCurrent = VideoFileScanner.canonicalPathSafe(favFile) == currentCanonical
            cardBinding.favoriteCardRoot.setBackgroundResource(
                if (isCurrent) R.drawable.bg_favorite_card_active else R.drawable.bg_favorite_card
            )

            cardBinding.favoriteCardRoot.setOnClickListener {
                if (favFile.exists() && favFile.isDirectory) {
                    navigateTo(favFile)
                } else {
                    storage.removeFavorite(favPath)
                    Toast.makeText(this, R.string.favorite_missing, Toast.LENGTH_SHORT).show()
                    refreshAll()
                }
            }

            cardBinding.btnRemoveFavorite.setOnClickListener {
                storage.removeFavorite(favPath)
                Toast.makeText(this, R.string.favorite_removed, Toast.LENGTH_SHORT).show()
                refreshAll()
            }

            binding.favoritesContainer.addView(cardBinding.root)
        }
    }

    private fun renderCurrentFolderHeader() {
        val isRoot = VideoFileScanner.isRoot(currentDirectory)
        binding.btnParentFolder.isEnabled = !isRoot
        binding.btnParentFolder.alpha = if (isRoot) 0.35f else 1.0f
        binding.tvCurrentPath.text = VideoFileScanner.getRelativeDisplayPath(currentDirectory)

        val isFav = storage.isFavorite(VideoFileScanner.canonicalPathSafe(currentDirectory))
        binding.btnToggleCurrentFavorite.setImageResource(
            if (isFav) R.drawable.ic_star_filled else R.drawable.ic_star_outline
        )
    }

    private fun loadDirectoryContents() {
        val targetDir = currentDirectory
        val favoritesSet = storage.getFavorites().toSet()

        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                val safeDir = if (targetDir.exists() && targetDir.isDirectory) {
                    targetDir
                } else {
                    VideoFileScanner.getUserStorageRoot()
                }
                val rawVideos = VideoFileScanner.listVideosInFolder(safeDir)
                val videoPaths = rawVideos.map { VideoFileScanner.canonicalPathSafe(it) }
                val progressMap = storage.getPositionsForPaths(videoPaths)
                val items = VideoFileScanner.scanDirectory(safeDir, favoritesSet, progressMap)
                Triple(safeDir, rawVideos, items)
            }

            val (resolvedDir, videos, items) = result
            currentDirectory = resolvedDir
            currentVideoFiles = videos
            adapter.submitList(items)

            val hasNonParentItems = items.any { it !is BrowserItem.ParentFolder }
            binding.tvEmptyFolder.visibility = if (hasNonParentItems) View.GONE else View.VISIBLE
        }
    }

    // --- File Deletion with Confirmation (Req #6) ---

    private fun confirmDeleteFile(videoFile: File) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.delete_dialog_title)
            .setMessage(getString(R.string.delete_dialog_message, videoFile.name))
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.delete_confirm) { _, _ ->
                deleteVideoFile(videoFile)
            }
            .show()
    }

    private fun deleteVideoFile(videoFile: File) {
        lifecycleScope.launch {
            val deleted = withContext(Dispatchers.IO) {
                val path = VideoFileScanner.canonicalPathSafe(videoFile)
                val ok = videoFile.delete()
                if (ok) {
                    storage.deletePosition(path)
                    storage.clearLastPlayedIfMatches(path)
                }
                ok
            }
            if (deleted) {
                Toast.makeText(this@MainActivity, R.string.file_deleted, Toast.LENGTH_SHORT).show()
                refreshAll()
            } else {
                Toast.makeText(this@MainActivity, R.string.file_delete_failed, Toast.LENGTH_SHORT).show()
            }
        }
    }

    // --- Last Played Quick Resume Bar (Req #13) ---

    private fun renderLastPlayedBar() {
        val last = storage.getLastPlayed()
        val file = last?.let { File(it.filePath) }
        if (file == null || !file.exists()) {
            binding.btnLastPlayed.isEnabled = false
            binding.btnLastPlayed.alpha = 0.55f
            binding.tvLastPlayedName.text = getString(R.string.last_played_none)
            binding.tvLastPlayedTime.text = ""
            return
        }

        binding.btnLastPlayed.isEnabled = true
        binding.btnLastPlayed.alpha = 1.0f
        binding.tvLastPlayedName.text = file.name

        val progress = storage.getPosition(file.absolutePath)
        binding.tvLastPlayedTime.text = if (progress != null && progress.positionMs > 0L) {
            VideoFileScanner.formatDuration(progress.positionMs)
        } else {
            "처음부터"
        }
    }

    private fun playLastPlayedVideo() {
        val last = storage.getLastPlayed() ?: return
        val videoFile = File(last.filePath)
        if (!videoFile.exists()) {
            Toast.makeText(this, R.string.last_played_missing, Toast.LENGTH_SHORT).show()
            storage.clearLastPlayedIfMatches(last.filePath)
            renderLastPlayedBar()
            return
        }

        lifecycleScope.launch {
            val folder = videoFile.parentFile ?: File(last.folderPath)
            val playlist = withContext(Dispatchers.IO) {
                val list = VideoFileScanner.listVideosInFolder(folder)
                if (list.any { VideoFileScanner.canonicalPathSafe(it) == VideoFileScanner.canonicalPathSafe(videoFile) }) {
                    list
                } else {
                    listOf(videoFile)
                }
            }
            openVideoPlayer(videoFile, playlist)
        }
    }

    // --- Open PlayerActivity in Landscape (Req #4) ---

    private fun openVideoPlayer(selectedFile: File, folderVideos: List<File>) {
        val playlistPaths = ArrayList<String>(folderVideos.size.coerceAtLeast(1))
        val selectedCanonical = VideoFileScanner.canonicalPathSafe(selectedFile)
        var startIndex = -1

        folderVideos.forEachIndexed { idx, file ->
            val path = VideoFileScanner.canonicalPathSafe(file)
            playlistPaths.add(path)
            if (path == selectedCanonical) {
                startIndex = idx
            }
        }
        if (startIndex < 0) {
            playlistPaths.add(selectedCanonical)
            startIndex = playlistPaths.lastIndex
        }

        val intent = PlayerActivity.createIntent(
            context = this,
            playlistPaths = playlistPaths,
            startIndex = startIndex,
        )
        startActivity(intent)
    }
}
