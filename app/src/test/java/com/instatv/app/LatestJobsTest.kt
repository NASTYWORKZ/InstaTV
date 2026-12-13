package com.instatv.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.FutureTask

class LatestJobsTest {
    private fun job() = FutureTask<Any?> { null }

    @Test fun newJobForTheSameKeyCancelsThePreviousOne() {
        val jobs = LatestJobs<Any>()
        val view = Any()
        val first = job()
        val second = job()
        jobs.replace(view, first)
        jobs.replace(view, second)
        assertTrue(first.isCancelled)
        assertFalse(second.isCancelled)
    }

    @Test fun jobsForDifferentKeysDoNotCancelEachOther() {
        val jobs = LatestJobs<Any>()
        val a = job()
        val b = job()
        jobs.replace(Any(), a)
        jobs.replace(Any(), b)
        assertFalse(a.isCancelled)
        assertFalse(b.isCancelled)
    }

    @Test fun cancelCancelsTheJobOfThatKey() {
        val jobs = LatestJobs<String>()
        val a = job()
        jobs.replace("a", a)
        jobs.cancel("a")
        assertTrue(a.isCancelled)
    }

    @Test fun cancelOfAnUnknownKeyDoesNothing() {
        val jobs = LatestJobs<String>()
        val a = job()
        jobs.replace("a", a)
        jobs.cancel("unknown")
        assertFalse(a.isCancelled)
    }
}
