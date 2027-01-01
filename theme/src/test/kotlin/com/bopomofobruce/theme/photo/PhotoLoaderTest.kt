package com.bopomofobruce.theme.photo

import android.util.Log
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.unit.IntSize
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.verify
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode

/** 真正的解碼（`decodePhoto`）要 Android runtime，不在這裡測。`mockkStatic` 是全域狀態，所以標 `SAME_THREAD`。 */
@Execution(ExecutionMode.SAME_THREAD)
class PhotoLoaderTest {

    @Test
    fun `decodes just enough pixels to cover the panel`() {
        val panel = IntSize(1080, 800)
        // 直幅相片：寬剛好，高有餘。
        assertEquals(IntSize(1080, 1440), decodeSize(IntSize(3000, 4000), panel))
        // 橫幅相片：高剛好，寬有餘。
        assertEquals(IntSize(1600, 800), decodeSize(IntSize(8000, 4000), panel))
    }

    @Test
    fun `never enlarges a small photo`() {
        assertEquals(IntSize(320, 200), decodeSize(IntSize(320, 200), IntSize(1080, 800)))
    }

    @Test
    fun `extreme aspect ratios stay within the side limit`() {
        val panorama = decodeSize(IntSize(35_000, 1000), IntSize(1080, 800))
        assertEquals(MAX_DECODED_SIDE_PX, panorama.width)
        assertEquals(100, panorama.height)
        val screenshot = decodeSize(IntSize(1000, 35_000), IntSize(1080, 800))
        assertEquals(MAX_DECODED_SIDE_PX, screenshot.height)
        // 縮到不足 1px 也不能是 0，`setTargetSize` 不收。
        assertEquals(
            IntSize(MAX_DECODED_SIDE_PX, 1),
            decodeSize(IntSize(60_000, 1), IntSize(1080, 800)),
        )
    }

    /** 上限的目的是別超過 Android 單張 bitmap 約 100 MB 的繪製限制；以最壞的每像素 8 bytes（RGBA_F16）計算。 */
    @Test
    fun `the largest decoded photo stays under the draw limit`() {
        assertTrue(8L * MAX_DECODED_SIDE_PX * MAX_DECODED_SIDE_PX < 100L * 1024 * 1024)
    }

    @Test
    fun `returns the decoded photo`() {
        val photo = mockk<ImageBitmap>()
        assertSame(photo, loadPhotoOrNull("content://x/1") { photo })
    }

    @Test
    fun `any decode failure yields no photo and never logs the uri`() {
        val uri = "content://media/secret/42"
        for (error in
            listOf(
                java.io.IOException("Unable to open $uri"),
                SecurityException(uri),
                IllegalStateException(uri),
                OutOfMemoryError(uri),
            )) {
            mockkStatic(Log::class) {
                val messages = mutableListOf<String>()
                every { Log.w(any<String>(), capture(messages)) } returns 0

                assertNull(loadPhotoOrNull(uri) { throw error })

                // 只准用不帶 throwable 的那個 overload，而且要看得出是哪一種失敗。
                verify(exactly = 1) { Log.w(any<String>(), any<String>()) }
                assertFalse(messages.single().contains("secret"), messages.single())
                assertTrue(messages.single().contains(error.javaClass.name), messages.single())
            }
        }
    }

    @Test
    fun `photos are decoded one at a time and cancelled ones not at all`() = runBlocking {
        val hasStarted = CountDownLatch(1)
        val mayFinish = CountDownLatch(1)
        val running = AtomicInteger()
        val mostAtOnce = AtomicInteger()
        val decoded = java.util.Collections.synchronizedList(mutableListOf<String>())
        fun decode(name: String) {
            mostAtOnce.accumulateAndGet(running.incrementAndGet(), ::maxOf)
            if (name == "first") {
                hasStarted.countDown()
                mayFinish.await(10, TimeUnit.SECONDS)
            }
            decoded += name
            running.decrementAndGet()
        }
        // UNDISPATCHED：launch 返回時，後兩個已經在排隊（或沒排隊就直接解完了）。
        val first = launch(Dispatchers.IO) { decodeInTurn { decode("first") } }
        assertTrue(hasStarted.await(10, TimeUnit.SECONDS))
        val stale =
            launch(Dispatchers.IO, CoroutineStart.UNDISPATCHED) { decodeInTurn { decode("stale") } }
        val latest =
            launch(Dispatchers.IO, CoroutineStart.UNDISPATCHED) {
                decodeInTurn { decode("latest") }
            }
        stale.cancel()
        mayFinish.countDown()
        listOf(first, stale, latest).forEach { it.join() }
        assertEquals(listOf("first", "latest"), decoded)
        assertEquals(1, mostAtOnce.get())
    }

    @Test
    fun `cancellation is not swallowed`() {
        assertThrows(CancellationException::class.java) {
            loadPhotoOrNull("content://x/1") { throw CancellationException("cancelled") }
        }
    }
}
