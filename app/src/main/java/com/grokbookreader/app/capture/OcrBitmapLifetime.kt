package com.grokbookreader.app.capture

import android.graphics.Bitmap
import java.util.IdentityHashMap

/** Keeps bitmaps alive until ML Kit finishes using them, even if the page coroutine was cancelled. */
internal object OcrBitmapLifetime {
    internal class Lease {
        var active = 0
        val members = ArrayList<Bitmap>()
        val deferred = ArrayList<Bitmap>()
    }

    private val lock = Any()
    private val leases = IdentityHashMap<Bitmap, Lease>()

    private fun lease(bitmap: Bitmap): Lease = leases[bitmap] ?: Lease().also {
        leases[bitmap] = it
        it.members.add(bitmap)
    }

    fun derive(parent: Bitmap, child: Bitmap): Bitmap {
        if (parent !== child) synchronized(lock) {
            val l = lease(parent)
            leases[child] = l
            l.members.add(child)
        }
        return child
    }

    fun begin(bitmap: Bitmap): Lease = synchronized(lock) {
        lease(bitmap).also { it.active++ }
    }

    fun end(l: Lease) {
        synchronized(lock) {
            l.active--
            if (l.active == 0) {
                val pending = l.deferred.toList()
                l.deferred.clear()
                pending.forEach { recycleNow(it, l) }
            }
        }
    }

    fun recycle(bitmap: Bitmap) {
        synchronized(lock) {
            val l = leases[bitmap]
            if (l == null) {
                if (!bitmap.isRecycled) bitmap.recycle()
            } else if (l.active > 0) {
                if (l.deferred.none { it === bitmap }) l.deferred.add(bitmap)
            } else {
                recycleNow(bitmap, l)
            }
        }
    }

    private fun recycleNow(bitmap: Bitmap, l: Lease) {
        if (!bitmap.isRecycled) bitmap.recycle()
        leases.remove(bitmap)
        l.members.removeAll { it === bitmap }
    }
}
