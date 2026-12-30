package com.veilframe.app.markdown

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Recipients may open a granted URI much later. Never reuse it for a later edition. */
internal suspend fun deliverMarkdownAttachment(
    cache: File,
    name: String,
    write: (File, checkpoint: () -> Unit) -> Unit,
    deliver: (File) -> Boolean,
) {
    var directory: File? = null
    var dispatched = false
    try {
        val file = withContext(Dispatchers.IO) {
            val cc = currentCoroutineContext()
            val parent = Files.createTempDirectory(cache.toPath(), "markdown_").toFile()
            directory = parent
            val target = File(parent, name)
            require(target.canonicalFile.parentFile == parent.canonicalFile && target.name == name)
            write(target) { cc.ensureActive() }
            check(target.isFile)
            target
        }
        currentCoroutineContext().ensureActive()
        dispatched = deliver(file)
    } finally {
        if (!dispatched) withContext(NonCancellable + Dispatchers.IO) {
            directory?.deleteRecursively()
        }
    }
}
