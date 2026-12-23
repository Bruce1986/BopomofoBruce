package com.bopomofobruce.theme.photo

import android.os.Build
import androidx.compose.ui.Modifier
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

/** `Modifier.blur` 只在「API 31 以上而且半徑大於 0」時套用；composable 本身不在這裡測。 */
class PhotoBackgroundLayerTest {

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
