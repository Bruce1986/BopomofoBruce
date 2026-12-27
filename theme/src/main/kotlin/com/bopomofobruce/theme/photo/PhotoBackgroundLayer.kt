package com.bopomofobruce.theme.photo

import android.os.Build
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.bopomofobruce.theme.color.toComposeColor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 用系統的 `ImageDecoder` 載入 [PhotoBackground.uri]（[decodePhoto]），套上模糊、透明度、色調，鋪成鍵盤面板最底層背景。
 * - 模糊走 `Modifier.blur()`：這個 API 在 Android 12（API 31）以前（`< 31`）是 **no-op**——Compose 沒有軟體
 *   fallback，`RenderEffect` 是硬體合成才有的機制。本模組 `minSdk = 28`，所以只在 `Build.VERSION.SDK_INT >=
 *   Build.VERSION_CODES.S`（API 31）、而且半徑大於 0 時才套用 `.blur()`；`< 31` 一律跳過模糊， 只疊 `.alpha()` 與
 *   [PhotoBackground.tint]（見下）當降級效果——不假裝有模糊。
 * - [PhotoBackground.tint] 用 `ColorFilter.tint(..., BlendMode.SrcAtop)` 疊加：`SrcAtop` 的合成結果是 「用 tint
 *   的 alpha 混合 tint 顏色與底圖」，**不是**「保留底圖亮度層次再上色」。tint 的 alpha 就是疊色強度本身—— 使用者從一般調色盤挑色時 alpha 常是
 *   `0xFF`（完全不透明），此時每個像素的合成結果都等於 tint 顏色本身， 整張相片會被蓋成一塊純色矩形，看不到任何底圖。要「疊色但仍看得到底圖」，呼叫端必須自己把
 *   [PhotoBackground.tint] 的 alpha 控制在較低值（例如 UI 上限制在 `0x80` 以下）；本層不會替呼叫端做這個限制。
 * - 圖片載入失敗（例如使用者曾選過的 `content://` URI 因來源 App 移除授權而失效）時，只記一行
 *   `Log.w`（[loadPhotoOrNull]）；不擋住底層主題色，讓鍵盤仍可用。
 * - 圖照這一層的實際大小解碼，所以**呼叫端要給有界的大小**：高度無界時這一層是 0，不會載入。換圖或大小改變時，舊圖連同它自己的模糊、透明度、色調，留到新圖解完才換掉。
 * - 前提是畫在硬體加速的視窗：解出來的圖可能是 hardware bitmap，畫到軟體 Canvas（例如某些截圖測試）會丟例外。
 *
 * 沒有在實機量測「開圖庫選圖 → 渲染」延遲（見 devlog）；DEVPLAN 訂的 `< 200 ms` 驗收項目尚未驗證。
 */
@Composable
fun PhotoBackgroundLayer(background: PhotoBackground, modifier: Modifier = Modifier) {
    val resolver = LocalContext.current.contentResolver
    var size by remember { mutableStateOf(IntSize.Zero) }
    var photo by remember { mutableStateOf<LoadedPhoto?>(null) }
    // 在組合當下就取值：effect 裡才讀 state 會讀到之後的新值，第一次量到大小時就會解碼兩次。
    val target = size
    LaunchedEffect(resolver, background.uri, target) {
        if (target.width > 0 && target.height > 0) {
            photo =
                withContext(Dispatchers.IO) {
                        decodeInTurn {
                            loadPhotoOrNull(background.uri) {
                                decodePhoto(resolver, background.uri, target)
                            }
                        }
                    }
                    ?.let { LoadedPhoto(it, background) }
        }
    }
    val shown = photo?.withSettingsOf(background)
    // 記住這張圖最後的設定：之後換圖時，等新圖的期間要用。
    SideEffect { photo = photo?.withSettingsOf(background) }
    Box(modifier.fillMaxSize().onSizeChanged { size = it }) {
        shown?.let { (bitmap, settings) ->
            Image(
                bitmap = bitmap,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                colorFilter =
                    settings.tint?.let { ColorFilter.tint(it.toComposeColor(), BlendMode.SrcAtop) },
                // alpha 不必另外判斷 1f：Compose 1.7.5 的 `Modifier.alpha(1f)` 直接回傳原本的 Modifier（反組譯所見）。
                modifier =
                    Modifier.matchParentSize()
                        .alpha(settings.opacity)
                        .then(photoBlurModifier(settings.blurRadiusDp, Build.VERSION.SDK_INT)),
            )
        }
    }
}

/** 解好的圖，和畫它時要用的設定。 */
internal data class LoadedPhoto(val bitmap: ImageBitmap, val settings: PhotoBackground) {
    /** 同一張圖就換成 [latest] 的模糊、透明度、色調；[latest] 是別張圖時不變，免得新設定先套在舊圖上。 */
    fun withSettingsOf(latest: PhotoBackground): LoadedPhoto =
        if (latest.uri == settings.uri) copy(settings = latest) else this
}

/**
 * 真的要模糊時才回傳 `Modifier.blur`。半徑 0 不能交給它自己略過：預設的 edge treatment 會裁切，`Modifier.blur(0.dp)` 仍會建一個
 * graphicsLayer（Compose 1.7.5 反組譯所見）。
 */
internal fun photoBlurModifier(radiusDp: Float, sdkInt: Int): Modifier =
    if (sdkInt >= Build.VERSION_CODES.S && radiusDp > 0f) Modifier.blur(radiusDp.dp) else Modifier
