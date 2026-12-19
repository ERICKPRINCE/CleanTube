package com.example.cleantube

import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.example.cleantube.diag.Diag
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** The menus and confirmations behind the round Download button and the status icons on the Downloads screen. */
class DownloadMenus(
    private val activity: AppCompatActivity,
    private val repository: OfflineRepository,
    private val play: (OfflineItem) -> Unit
) {
    fun show(item: OfflineItem, state: DownloadButtonState) {
        when (state) {
            DownloadButtonState.DOWNLOADING -> showRunning(item, paused = false)
            DownloadButtonState.PAUSED -> showRunning(item, paused = true)
            DownloadButtonState.DOWNLOADED -> showFinished(item)
            DownloadButtonState.FAILED, DownloadButtonState.DOWNLOAD -> showFailed(item)
        }
    }

    fun showRunning(item: OfflineItem, paused: Boolean) {
        val first = if (paused) {
            DownloadSheets.MenuEntry(activity.getString(R.string.download_menu_resume), R.drawable.ic_dl_play, false) {
                control(item, OfflineDownloadService.ACTION_RESUME)
            }
        } else {
            DownloadSheets.MenuEntry(activity.getString(R.string.download_menu_pause), R.drawable.ic_dl_pause, false) {
                control(item, OfflineDownloadService.ACTION_PAUSE)
            }
        }
        val cancel = DownloadSheets.MenuEntry(activity.getString(R.string.download_menu_cancel), R.drawable.ic_dl_close, true) {
            confirmCancel(item)
        }
        DownloadSheets.showMenu(activity, item.title, listOf(first, cancel))
    }

    fun showFinished(item: OfflineItem) {
        val playEntry = DownloadSheets.MenuEntry(activity.getString(R.string.download_menu_play), R.drawable.ic_dl_play, false) {
            play(item)
        }
        val delete = DownloadSheets.MenuEntry(activity.getString(R.string.download_menu_delete), R.drawable.ic_dl_trash, true) {
            confirmDelete(item)
        }
        DownloadSheets.showMenu(activity, item.title, listOf(playEntry, delete))
    }

    fun showFailed(item: OfflineItem) {
        val again = DownloadSheets.MenuEntry(activity.getString(R.string.download_menu_retry), R.drawable.ic_dl_retry, false) {
            retry(item)
        }
        val delete = DownloadSheets.MenuEntry(activity.getString(R.string.download_menu_delete), R.drawable.ic_dl_trash, true) {
            confirmDelete(item)
        }
        DownloadSheets.showMenu(activity, item.title, listOf(again, delete))
    }

    /** A failed download starts again through the same Resume action the service already has. */
    fun retry(item: OfflineItem) {
        Toast.makeText(activity, R.string.download_retrying, Toast.LENGTH_SHORT).show()
        control(item, OfflineDownloadService.ACTION_RESUME)
    }

    private fun control(item: OfflineItem, action: String) {
        OfflineDownloadService.control(activity, action, item.id)
    }

    private fun confirmCancel(item: OfflineItem) {
        DownloadSheets.confirm(
            activity,
            activity.getString(R.string.download_confirm_cancel_title),
            activity.getString(R.string.download_confirm_cancel_message),
            activity.getString(R.string.download_menu_cancel),
            activity.getString(R.string.download_confirm_keep)
        ) { control(item, OfflineDownloadService.ACTION_CANCEL) }
    }

    private fun confirmDelete(item: OfflineItem) {
        DownloadSheets.confirm(
            activity,
            activity.getString(R.string.download_confirm_delete_title),
            activity.getString(R.string.download_confirm_delete_message),
            activity.getString(R.string.download_confirm_delete_yes),
            activity.getString(R.string.download_confirm_keep)
        ) { activity.lifecycleScope.launch(Dispatchers.IO) { repository.delete(item) } }
    }

    /** Edit mode: one question for all the ticked rows. [onConfirmed] runs first, then the files go, off the main thread. */
    fun confirmDeleteMany(items: List<OfflineItem>, onConfirmed: () -> Unit) {
        val title = activity.resources.getQuantityString(R.plurals.downloads_delete_confirm_title, items.size, items.size)
        DownloadSheets.confirm(
            activity,
            title,
            activity.getString(R.string.downloads_delete_confirm_message),
            activity.getString(R.string.download_confirm_delete_yes),
            activity.getString(R.string.download_confirm_keep),
            onKeep = { Diag.i("ui", "edit delete n=${items.size} dismissed") }
        ) {
            Diag.i("ui", "edit delete n=${items.size} confirmed")
            onConfirmed()
            deleteMany(items)
        }
    }

    /** A download that is running or queued is cancelled through the service; everything else is deleted from the library. */
    private fun deleteMany(items: List<OfflineItem>) {
        activity.lifecycleScope.launch(Dispatchers.IO) {
            for (item in items) {
                if (item.status == "DOWNLOADING" || item.status == "QUEUED") {
                    control(item, OfflineDownloadService.ACTION_CANCEL)
                } else {
                    repository.delete(item)
                }
            }
        }
    }
}
