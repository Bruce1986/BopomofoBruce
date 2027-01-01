package com.bopomofobruce.theme.photo

import android.content.ContentResolver
import android.graphics.ImageDecoder
import android.net.Uri
import android.util.Log
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.IntSize
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private const val TAG = "PhotoBackgroundLayer"

/**
 * 解碼後長邊的上限（px）。相片要蓋滿面板，所以長寬比懸殊的圖（全景、長截圖）只照面板縮小時，長邊仍可能極大；畫超過約 100 MB 的 bitmap 時 Android
 * 會丟例外，整個輸入法就跟著停掉。上限以每像素 8 bytes（高位元深度的圖可能解成 RGBA_F16）計算：3500×3500 約 93 MB。
 */
internal const val MAX_DECODED_SIDE_PX = 3500

/**
 * 用系統的 [ImageDecoder]（API 28 起，等於本專案的 `minSdk`）解碼。不用圖片載入套件：Coil 2 會帶進 OkHttp，ADR-0005 不准。
 *
 * 只解點陣圖；`android.resource` 指到向量圖或其他 XML drawable 時會失敗，走 [loadPhotoOrNull] 的失敗路徑。
 */
internal fun decodePhoto(resolver: ContentResolver, uri: String, target: IntSize): ImageBitmap =
    ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, Uri.parse(uri))) {
            decoder,
            info,
            _ ->
            val size = decodeSize(IntSize(info.size.width, info.size.height), target)
            decoder.setTargetSize(size.width, size.height)
        }
        .asImageBitmap()

private val decodeTurn = Mutex()

/** 一次只跑一個 [decode]，輪到時已經取消的就不跑。解碼中途停不下來，而大小一改變就會重解；不排隊的話，過期的和新的會同時佔著記憶體，一張可到近 100 MB。 */
internal suspend fun <T> decodeInTurn(decode: () -> T): T = decodeTurn.withLock { decode() }

/** 剛好蓋滿 [target] 的等比尺寸：不放大，而且長邊不超過 [MAX_DECODED_SIDE_PX]。 */
internal fun decodeSize(source: IntSize, target: IntSize): IntSize {
    val cover = max(target.width / source.width.toFloat(), target.height / source.height.toFloat())
    val limit = MAX_DECODED_SIDE_PX / max(source.width, source.height).toFloat()
    val scale = min(1f, min(cover, limit))
    return IntSize(
        (source.width * scale).roundToInt().coerceAtLeast(1),
        (source.height * scale).roundToInt().coerceAtLeast(1),
    )
}

/**
 * 執行 [decode]，失敗時記一行 log 並回 `null`：背景載不出來時，鍵盤要照常能用。
 *
 * 來源是別的 App 的 ContentProvider，丟什麼例外由對方決定，所以接 [Exception]；另外接 [OutOfMemoryError]，因為圖的大小也由對方決定。
 */
internal fun loadPhotoOrNull(uri: String, decode: () -> ImageBitmap): ImageBitmap? =
    try {
        decode()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        logFailure(uri, e)
        null
    } catch (e: OutOfMemoryError) {
        logFailure(uri, e)
        null
    }

/**
 * 不記完整 uri：它指向使用者相簿裡的特定圖片，logcat 會進 bug report。也**不把 throwable 傳給 `Log.w`**：它會印出例外訊息， 而訊息裡可能就有
 * uri。只記 scheme 與例外型別名稱。
 */
private fun logFailure(uri: String, error: Throwable) {
    val scheme = uri.substringBefore(':', missingDelimiterValue = "")
    Log.w(TAG, "Failed to load photo background (scheme=$scheme, error=${error.javaClass.name})")
}
