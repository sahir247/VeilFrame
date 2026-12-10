package com.veilframe.app.media

import com.veilframe.app.cv.motion.MotionLabDiskBudget
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.IOException
import java.io.InputStream

internal object VideoStudioIntake {
    fun safeStem(name: String): String=name.replace(Regex("[^a-zA-Z0-9._-]"),"_")
        .trim('.','_').take(96).ifBlank { "video" }

    fun persistDraft(previous: VideoEditState?,draft: VideoEditState,ownsDraft: Boolean) {
        if(ownsDraft) previous?.copyFrom(draft)
    }

    suspend fun stage(directory: File,displayName: String,open: ()->InputStream?): File {
        currentCoroutineContext().ensureActive()
        val ext=displayName.substringAfterLast('.', "").takeIf {
            it.matches(Regex("[a-zA-Z0-9]{1,8}"))
        } ?: "video"
        val file=File.createTempFile("studio_vid_",".$ext",directory)
        var complete=false
        try {
            val input=open() ?: throw IOException("Cannot open video source")
            input.use { MotionLabDiskBudget.stageInput(it,file,directory) }
            currentCoroutineContext().ensureActive()
            complete=true
            return file
        } finally { if(!complete) file.delete() }
    }
}
