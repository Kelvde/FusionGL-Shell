package com.fusiongl.shell

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Rect
import android.os.Build
import android.util.AttributeSet
import android.view.KeyEvent
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowInsets
import android.view.inputmethod.InputMethodManager
import androidx.appcompat.widget.AppCompatEditText

/**
 * 游戏内字符输入框（照搬 FCL 的 TouchCharInput，代码来自 FCL，GPL 兼容）。
 *
 * 一个看不见的 EditText：TEXT_FILLER 填充技巧 + 文本变化对比，
 * 把系统输入法输入的字符逐个发给游戏，支持退格、回车、键盘显隐同步。
 */
class TouchCharInput @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : AppCompatEditText(context, attrs) {

    companion object {
        const val TEXT_FILLER = "                              "
        private var activeInput: TouchCharInput? = null

        /** 供外部（SDL 输入法等）统一关闭当前激活的输入框 */
        @JvmStatic
        fun disableActiveInput() {
            activeInput?.disable()
        }
    }

    /** 字符发送接口 */
    interface CharacterSender {
        fun sendBackspace()
        fun sendEnter()
        fun sendChar(character: Char)
    }

    private var sender: CharacterSender? = null
    private var doingInternal = false
    private var imeSeenVisible = false

    /** 输入法关闭回调（把焦点还给游戏视图） */
    var onKeyboardHidden: (() -> Unit)? = null

    private val imeLayoutListener = ViewTreeObserver.OnGlobalLayoutListener { syncImeVisibility() }

    init {
        // 隐藏但可聚焦：alpha=0 + 1dp，输入法能正常绑定
        alpha = 0f
        setTextColor(0x00000000)
        imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE or
            android.view.inputmethod.EditorInfo.IME_FLAG_NO_FULLSCREEN or
            android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI
        inputType = android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
            android.text.InputType.TYPE_TEXT_VARIATION_FILTER
        filters = arrayOf(android.text.InputFilter.LengthFilter(TEXT_FILLER.length + 200))
        setEms(10)
        clear()
        disable()
    }

    fun setCharacterSender(s: CharacterSender) {
        sender = s
    }

    /** 文本变化时把新增/删除的字符发给游戏（FCL 同款逻辑） */
    override fun onTextChanged(text: CharSequence, start: Int, lengthBefore: Int, lengthAfter: Int) {
        super.onTextChanged(text, start, lengthBefore, lengthAfter)
        if (doingInternal) return
        val s = sender ?: return
        for (i in 0 until lengthBefore) s.sendBackspace()
        var count = 0
        var i = start
        while (count < lengthAfter && i < text.length) {
            s.sendChar(text[i])
            count++
            i++
        }
        if (text.length < 1) clear()
    }

    /** 切换输入法显隐 */
    fun switchKeyboardState() {
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        if (hasFocus() && isImeVisible()) {
            imeSeenVisible = false
            imm.hideSoftInputFromWindow(windowToken, 0)
            onHidden()
        } else {
            enable()
            imeSeenVisible = false
            // SHOW_IMPLICIT 常被系统忽略（尤其输入框刚 requestFocus 时还没完成布局），
            // 用 post 延迟 + SHOW_FORCED 保证弹出
            post {
                runCatching {
                    requestFocus()
                    imm.showSoftInput(this, InputMethodManager.SHOW_FORCED)
                }
            }
        }
    }

    /** 强制隐藏（发回车 + 收键盘） */
    fun hideWithEnter() {
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(windowToken, 0)
        sender?.sendEnter()
        clear()
        disable()
        onHidden()
    }

    private fun onHidden() {
        clear()
        disable()
        onKeyboardHidden?.invoke()
    }

    /** 重置为 TEXT_FILLER（不触发字符发送） */
    @SuppressLint("SetTextI18n")
    fun clear() {
        doingInternal = true
        setText(TEXT_FILLER)
        setSelection(TEXT_FILLER.length)
        doingInternal = false
    }

    fun enable() {
        isEnabled = true
        isFocusable = true
        visibility = View.VISIBLE
        requestFocus()
        activeInput = this
    }

    fun disable() {
        clear()
        visibility = View.GONE
        clearFocus()
        isEnabled = false
        if (activeInput === this) activeInput = null
    }

    fun isImeVisible(): Boolean {
        if (Build.VERSION.SDK_INT >= 30) {
            val insets: WindowInsets? = rootWindowInsets
            return insets != null && insets.isVisible(WindowInsets.Type.ime())
        }
        val frame = Rect()
        rootView.getWindowVisibleDisplayFrame(frame)
        return frame.bottom < resources.displayMetrics.heightPixels * 2 / 3
    }

    /** 键盘自己收起（非返回键）时同步状态 */
    private fun syncImeVisibility() {
        if (isImeVisible()) {
            imeSeenVisible = true
        } else if (!hasFocus()) {
            imeSeenVisible = false
        } else if (imeSeenVisible) {
            imeSeenVisible = false
            onHidden()
        }
    }

    override fun onKeyPreIme(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
            disable()
            onKeyboardHidden?.invoke()
        }
        return super.onKeyPreIme(keyCode, event)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) {
            disable()
            onKeyboardHidden?.invoke()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        rootView.viewTreeObserver.addOnGlobalLayoutListener(imeLayoutListener)
    }

    override fun onDetachedFromWindow() {
        runCatching { rootView.viewTreeObserver.removeOnGlobalLayoutListener(imeLayoutListener) }
        super.onDetachedFromWindow()
    }

    init {
        setOnEditorActionListener { _, _, _ ->
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.hideSoftInputFromWindow(windowToken, 0)
            hideWithEnter()
            true
        }
    }
}
