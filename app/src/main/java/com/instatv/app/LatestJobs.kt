package com.instatv.app

import java.util.WeakHashMap
import java.util.concurrent.Future

/**
 * One running job per key: a new job for a key cancels the one before it. Keys are held weakly.
 * Main-thread use only (not synchronized).
 */
class LatestJobs<K> {
    private val jobs = WeakHashMap<K, Future<*>>()

    /** Cancels (cancel(true)) and forgets the job for [key]; stores [job] if it is not null. */
    fun replace(key: K, job: Future<*>?) {
        jobs.remove(key)?.cancel(true)
        if (job != null) jobs[key] = job
    }

    fun cancel(key: K) = replace(key, null)
}
