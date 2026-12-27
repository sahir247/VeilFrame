package com.veilframe.app.media

import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/** UI-confined result selection; lease release may occur on any thread.
 * A completed Library export is retained when selection changes. Explicit
 * discard retires the normalized path and waits for outstanding readers. */
internal class MotionResultOwner(private val leases: ResourceLeases<File>) {
    constructor(dispose: (File)->Unit): this(ResourceLeases<File>(identity=false,dispose=dispose))
    private companion object {
        // An activity can be recreated while the provider is still copying the file.
        val publishing = ConcurrentHashMap.newKeySet<File>()
    }

    private class Selection(val file: File)
    class Lease internal constructor(val file: File,internal val token: Any,val release: ()->Unit)
    private var selected: Selection?=null
    val currentFile: File? get()=selected?.file?.takeIf(::admissible)

    private fun normalize(file: File)=file.absoluteFile.normalize()

    fun admissible(file: File): Boolean {
        val path=normalize(file)
        return path.isFile && path.length()>0L && !leases.isRetired(path)
    }

    fun adopt(file: File): Boolean {
        val path=normalize(file)
        if(!admissible(path)) return false
        if(selected?.file!=path) selected=Selection(path)
        return true
    }

    fun clearSelection() { selected=null }

    fun discard() {
        val old=selected ?: return
        selected=null
        leases.retire(old.file)
    }

    fun acquireCurrent(): Lease? {
        val current=selected ?: return null
        if(!admissible(current.file)) return null
        return Lease(current.file,current,leases.acquire(current.file))
    }

    /** Playback can borrow the file during publication, but a second save must wait. */
    fun acquirePublication(): Lease? {
        val reader = acquireCurrent() ?: return null
        if (!publishing.add(reader.file)) {
            reader.release()
            return null
        }
        val released = AtomicBoolean()
        return Lease(reader.file, reader.token) {
            if (released.compareAndSet(false, true)) {
                try { reader.release() } finally { publishing.remove(reader.file) }
            }
        }
    }

    fun isCurrent(lease: Lease): Boolean = selected===lease.token && admissible(lease.file)
}
