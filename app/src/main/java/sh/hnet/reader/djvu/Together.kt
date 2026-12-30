package sh.hnet.reader.djvu

import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import java.util.concurrent.FutureTask
import java.util.concurrent.RejectedExecutionException

/** Runs independent parts of the work at the same time, as far as there are threads to help; without [helpers] one after another. */
internal class Together(private val helpers: Executor?) {
    /** The results in the order of [parts]. The calling thread does whatever no helper has begun, so nothing ever waits for a free one. */
    fun <T> run(parts: List<() -> T>): List<T> {
        if (helpers == null || parts.size < 2) return parts.map { it() }
        val tasks = parts.map { FutureTask(it) }
        try {
            for (i in 1 until tasks.size) helpers.execute(tasks[i])
        } catch (_: RejectedExecutionException) {
            // The helpers were sent home, as when a document is closed: then alone
        }
        tasks.forEach { it.run() }
        return tasks.map {
            try {
                it.get()
            } catch (e: ExecutionException) {
                throw e.cause ?: e
            }
        }
    }
}
