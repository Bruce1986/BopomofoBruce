package com.bopomofobruce.ime

import android.inputmethodservice.InputMethodService
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.view.inputmethod.EditorInfo
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.bopomofobruce.common.BpmfDependencyProvider
import com.bopomofobruce.ime.ui.KeyboardScreen
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/**
 * 系統看到的輸入法。只負責把 Android 的回呼轉給 [InputController]、把它的狀態畫出來；怎麼反應都在 controller 與處理鏈裡。
 *
 * `application` 必須實作 [BpmfDependencyProvider]（ADR-0004）。
 */
class BpmfInputMethodService : InputMethodService(), LifecycleOwner, SavedStateRegistryOwner {
    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedState = SavedStateRegistryController.create(this)
    private lateinit var provider: BpmfDependencyProvider
    private lateinit var controller: InputController

    override val lifecycle: Lifecycle
        get() = lifecycleRegistry

    override val savedStateRegistry: SavedStateRegistry
        get() = savedState.savedStateRegistry

    override fun onCreate() {
        super.onCreate()
        savedState.performRestore(null)
        lifecycleRegistry.currentState = Lifecycle.State.CREATED
        provider = application as BpmfDependencyProvider
        controller =
            InputController(
                WORKER,
                provider::zhuyinDecoder,
                provider.learningGate,
                onError = ::report,
                onUnknownKey = { Log.w(TAG, "沒有人處理這個鍵：$it") },
                clock = SystemClock::uptimeMillis,
            )
    }

    override fun onCreateInputView(): View {
        // Compose 從視窗最上層的 view 找 lifecycle；service 不像 Activity 會自己設。
        window.window?.decorView?.let {
            it.setViewTreeLifecycleOwner(this)
            it.setViewTreeSavedStateRegistryOwner(this)
        }
        return ComposeView(this).apply {
            setContent {
                val state by controller.state.collectAsState()
                val theme by provider.keyboardTheme.collectAsState()
                KeyboardScreen(
                    state,
                    theme,
                    controller::press,
                    controller::repeat,
                    controller::select,
                )
            }
        }
    }

    override fun onStartInput(attribute: EditorInfo?, restarting: Boolean) {
        super.onStartInput(attribute, restarting)
        val info = attribute ?: EditorInfo()
        val field =
            fieldInfo(
                info.inputType,
                info.imeOptions,
                // 接上 EditorInfo.allowsPersonalizedLearning()（#28）之前一律不學。
                mayLearn = false,
                id = listOf(info.packageName, info.fieldId, info.hintText?.toString()),
            )
        controller.startInput(field, InputConnectionAdapter(currentInputConnection), restarting)
    }

    override fun onFinishInput() {
        super.onFinishInput()
        controller.finishInput()
    }

    override fun onWindowShown() {
        super.onWindowShown()
        lifecycleRegistry.currentState = Lifecycle.State.RESUMED
    }

    override fun onWindowHidden() {
        lifecycleRegistry.currentState = Lifecycle.State.CREATED
        super.onWindowHidden()
    }

    override fun onDestroy() {
        lifecycleRegistry.currentState = Lifecycle.State.DESTROYED
        super.onDestroy()
    }

    /** 橫向時系統預設會用全螢幕的輸入框蓋住 App；這裡沒有做那個畫面。 */
    override fun onEvaluateFullscreenMode(): Boolean = false

    /** 不印例外的訊息：其他來源的訊息可能帶著使用者打的字。 */
    private fun report(error: Throwable) {
        val place = error.stackTrace.firstOrNull()
        Log.e(TAG, "處理輸入失敗：${error.javaClass.name} at $place")
    }

    private companion object {
        const val TAG = "BpmfIme"

        /** decoder 由整個 process 共用、不是 thread-safe，所以執行緒也只能有一條；service 重建時沿用。 */
        val WORKER: Executor = Executors.newSingleThreadExecutor { Thread(it, "bpmf-input") }
    }
}
