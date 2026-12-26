package com.veilframe.app.launchers

import android.net.Uri
import android.util.Log
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import com.veilframe.app.MainActivity
import com.veilframe.app.storage.ActiveCacheDirectory
import com.veilframe.app.storage.ExportFileSnapshot
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One activity-owned file export slot. Methods are called on Main.
 * Boolean admission transfers caller-owned input cleanup to this slot,
 * not a claim that staging, picker launch or destination write succeeded. */
internal class FileExportPicker(
    private val activity: MainActivity, private val label: String,
    private val reportCancellation: Boolean=false,
    private val report: (Boolean)->Unit = {}
) {
    private val workspace = ActiveCacheDirectory()
    private var disposed=false
    private var pending: ExportFileSnapshot?=null
    private var job: Job?=null

    private fun message(text: String) {
        if(!disposed && !activity.isDestroyed && !activity.isFinishing)
            Toast.makeText(activity,text,Toast.LENGTH_LONG).show()
    }

    private fun busy(): Boolean = disposed || activity.isFinishing || activity.isDestroyed ||
        pending!=null || job?.isCompleted==false

    fun request(source: File?, name: String, mime: String,
        releaseSource: ()->Unit = {}, launchPicker: (Pair<String,String>)->Unit): Boolean {
        val length=source?.length() ?: 0L
        if(busy() || source==null || !source.isFile || length<=0L) {
            message("$label unavailable or a save is already pending")
            return false
        }
        val modified=source.lastModified()
        return prepare(name,mime,releaseSource,launchPicker) { file,checkpoint ->
            ExportFileSnapshot.prepare(source,file,length,modified,checkpoint)
        }
    }

    fun requestBytes(bytes: ByteArray,name: String,mime: String,
        launchPicker: (Pair<String,String>)->Unit): Boolean {
        if(busy() || bytes.isEmpty()) {
            message("$label unavailable or a save is already pending")
            return false
        }
        // Freeze caller-owned bytes synchronously at admission. Staging and
        // destination IO run off Main and use the same verified contract.
        val admitted=bytes.copyOf()
        return prepare(name,mime,{},launchPicker) { file,checkpoint ->
            ExportFileSnapshot.prepareBytes(admitted,file,checkpoint)
        }
    }

    private fun prepare(name: String,mime: String,releaseSource: ()->Unit,
        launchPicker: (Pair<String,String>)->Unit,
        stage: (File,()->Unit)->ExportFileSnapshot): Boolean {
        val target=AtomicReference<File?>()
        val handedOff=AtomicBoolean(false)
        val prepare=activity.lifecycleScope.launch(start=CoroutineStart.LAZY) {
            try {
                val snapshot=withContext(Dispatchers.IO) {
                    val cc=currentCoroutineContext()
                    cc.ensureActive()
                    val file=File.createTempFile("vf_picker_",".stage",workspace.open(activity.cacheDir))
                    target.set(file)
                    stage(file) { cc.ensureActive() }
                }
                if(disposed || activity.isFinishing || activity.isDestroyed) return@launch
                pending=snapshot
                try {
                    launchPicker(name to mime)
                    handedOff.set(true)
                } catch (failure: Exception) {
                    pending=null
                    throw failure
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Log.w("VeilFrame","Export preparation failed",failure)
                report(false)
                message("Could not prepare $label for export")
            }
        }
        job=prepare
        // Cleanup even if lifecycle cancellation prevents the body from starting,
        // or a completed IO result is discarded during dispatcher handoff.
        prepare.invokeOnCompletion {
            if(!handedOff.get()) target.get()?.delete()
            runCatching { releaseSource() }.onFailure { Log.w("VeilFrame","Export input cleanup failed",it) }
        }
        prepare.start()
        return true
    }

    fun result(destination: Uri?) {
        val snapshot=pending
        pending=null
        if(destination==null || disposed || activity.isDestroyed) {
            snapshot?.release()
            if(snapshot!=null && reportCancellation && !disposed && !activity.isDestroyed && !activity.isFinishing)
                report(false)
            return
        }
        if(snapshot==null) {
            message("$label export expired; generate it again")
            return
        }
        val transfer=activity.lifecycleScope.launch(start=CoroutineStart.LAZY) {
            val ok=activity.safStorageManager.copyExportSnapshotToUri(snapshot,destination)
            if(!disposed && !activity.isDestroyed && !activity.isFinishing) {
                report(ok)
                message(if(ok) "$label saved and verified" else "$label export could not be verified")
            }
        }
        job=transfer
        transfer.invokeOnCompletion { snapshot.release() }
        transfer.start()
    }

    fun dispose() {
        disposed=true
        pending?.release()
        pending=null
        job?.cancel()
        workspace.close()
    }
}
