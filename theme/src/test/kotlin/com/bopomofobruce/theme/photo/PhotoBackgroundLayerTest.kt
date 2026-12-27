package com.bopomofobruce.theme.photo

import android.os.Build
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

/** composable 本身不在這裡測。 */
class PhotoBackgroundLayerTest {

    @Test
    fun `the old photo keeps its own settings until the new one is loaded`() {
        val old = PhotoBackground("content://x/1", blurRadiusDp = 20f, opacity = 0.5f)
        val photo = LoadedPhoto(mockk<ImageBitmap>(), old)
        assertEquals(old, photo.withSettingsOf(PhotoBackground("content://x/2")).settings)
        // 同一張圖只改設定時要立刻生效。
        val changed = old.copy(blurRadiusDp = 0f, opacity = 1f)
        assertEquals(changed, photo.withSettingsOf(changed).settings)
    }

    @Test
    fun `zero radius adds no modifier even where blur is supported`() {
        assertSame(Modifier, photoBlurModifier(radiusDp = 0f, sdkInt = Build.VERSION_CODES.S))
    }

    @Test
    fun `positive radius is applied from API 31 up only`() {
        assertSame(Modifier, photoBlurModifier(radiusDp = 12f, sdkInt = Build.VERSION_CODES.S - 1))
        assertNotSame(Modifier, photoBlurModifier(radiusDp = 12f, sdkInt = Build.VERSION_CODES.S))
    }
}
