package sh.hnet.reader.pages

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PageEngineTest {
    private val engine = PageEngine(1L shl 20)

    private class Pages(private var left: Int, private val drawn: AtomicInteger) : PageEngine.Client {
        override fun next(): Runnable? = if (left-- > 0) Runnable { drawn.incrementAndGet() } else null

        override fun needed() = emptySet<PictureKey>()
    }

    @Test
    fun longWorkTakesTurnsWithTheDrawing() = runBlocking {
        val drawn = AtomicInteger()
        var before = -1
        engine.add(Pages(5, drawn))
        val result = engine.runInSteps(sequence {
            repeat(5) {
                // Longer than its turn
                Thread.sleep(30)
                yield(null)
            }
            before = drawn.get()
            yield("done")
        })
        assertEquals("done", result)
        assertTrue("$before", before >= 4)
    }

    @Test
    fun canceledItEnds() = runBlocking {
        val began = CompletableDeferred<Unit>()
        val endless = async {
            engine.runInSteps(sequence<String?> {
                began.complete(Unit)
                while (true) yield(null)
            })
        }
        began.await()
        endless.cancelAndJoin()
        // The thread is free again
        assertEquals("next", engine.runInSteps(sequenceOf(null, "next")))
    }

    @Test(expected = IllegalStateException::class)
    fun whatGoesWrongReachesTheCaller(): Unit = runBlocking {
        engine.runInSteps(sequence<String?> { error("closed") })
    }
}
