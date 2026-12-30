package com.veilframe.app.media

import java.lang.ref.ReferenceQueue
import java.lang.ref.WeakReference
import java.util.IdentityHashMap
import java.util.concurrent.atomic.AtomicBoolean

/** Owners may retire resources while asynchronous readers still hold leases. */
internal class ResourceLeases<T : Any>(
    private val identity: Boolean = true,
    private val dispose: (T) -> Unit
) {
    private data class Entry(var count: Int = 0, var retired: Boolean = false)
    private val entries: MutableMap<T, Entry> = if (identity) IdentityHashMap() else HashMap()
    private val retirementQueue = ReferenceQueue<T>()
    private val retired = HashSet<RetiredKey<T>>()
    // Equality mode is for immutable, lightweight value keys (e.g. File
    // paths), not native objects. A weak reference to one wrapper cannot
    // guard against a newly constructed equal wrapper after garbage collection.
    private val retiredValues = HashSet<T>()

    // Weak tombstones make a retirement terminal/idempotent without retaining
    // the resource strongly after its final reader releases.
    private class RetiredKey<T : Any>(
        item: T, private val identity: Boolean, queue: ReferenceQueue<T>?
    ) : WeakReference<T>(item, queue) {
        private val stableHash = if (identity) System.identityHashCode(item) else item.hashCode()

        override fun hashCode(): Int = stableHash

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is RetiredKey<*> || identity != other.identity) return false
            val a = get() ?: return false
            val b = other.get() ?: return false
            return if (identity) a === b else a == b
        }
    }

    private fun purgeCollectedRetirements() {
        while (true) {
            val cleared = retirementQueue.poll() ?: return
            retired.remove(cleared)
        }
    }

    @Synchronized
    fun isRetired(resource: T): Boolean {
        purgeCollectedRetirements()
        return if(identity) retired.contains(RetiredKey(resource,true,null)) else resource in retiredValues
    }

    @Synchronized
    fun acquire(resource: T): () -> Unit {
        check(!isRetired(resource)) {
            "Cannot acquire a retired resource"
        }
        val entry = entries.getOrPut(resource) { Entry() }
        check(!entry.retired) { "Cannot acquire a retired resource" }
        entry.count++
        val released = AtomicBoolean()
        return { if (released.compareAndSet(false, true)) release(resource) }
    }

    private fun release(resource: T) {
        val disposeNow=synchronized(this) {
            val entry = checkNotNull(entries[resource]) { "Released an unknown resource" }
            check(entry.count > 0) { "Resource lease counter underflow" }
            entry.count--
            if (entry.count == 0) {
                entries.remove(resource)
                entry.retired
            } else false
        }
        // A slow file deletion or native cleanup must not serialize unrelated
        // acquisitions. The tombstone and entry transition already committed.
        if(disposeNow) dispose(resource)
    }

    fun retire(resource: T) {
        val disposeNow=synchronized(this) {
            purgeCollectedRetirements()
            val added=if(identity) retired.add(RetiredKey(resource,true,retirementQueue)) else retiredValues.add(resource)
            if(!added) return
            val entry=entries[resource]
            if(entry==null) true else {
                entry.retired=true
                false
            }
        }
        if(disposeNow) dispose(resource)
    }
}
