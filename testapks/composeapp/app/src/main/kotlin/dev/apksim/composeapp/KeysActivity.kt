package dev.apksim.composeapp

import android.app.Activity
import android.app.Dialog
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

/**
 * apksim://keys: what a key or a pasted text did, for scripts/key-focus-check.py. Two lines tell it:
 * - "last key: BACK 0x48 0x48": the last key the window got, with the flags of its press and its release. Back only
 *   shows here, it does not close the screen.
 * - "state: focus=First First=[a<TAB>b] Password=[] Digits=[] Pin=[] Last=[]": the focused field and what each holds.
 * Digits takes digits only, and Pin is a view that is no editor of its own: its InputConnection turns text into keys
 * (BaseInputConnection's fallback mode).
 * `?dialog=1` has them in a dialog.
 */
class KeysActivity : Activity() {
  private lateinit var lastKey: TextView
  private lateinit var state: TextView
  private var pressed = 0

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    val page = page()
    if (intent.data?.getQueryParameter("dialog") != "1") {
      setContentView(page)
    } else {
      setContentView(TextView(this).apply { text = "Behind the dialog" })
      val dialog = object : Dialog(this) {
        override fun dispatchKeyEvent(event: KeyEvent) = heard(event) || super.dispatchKeyEvent(event)
      }
      dialog.setContentView(page)
      dialog.window!!.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
      window.decorView.post { dialog.show() }  // over the activity's window, which is there after its first layout
    }
  }

  override fun dispatchKeyEvent(event: KeyEvent) = heard(event) || super.dispatchKeyEvent(event)

  @Suppress("DEPRECATION")  // ACTION_MULTIPLE: text no key types
  private fun heard(e: KeyEvent): Boolean {
    if (e.action == KeyEvent.ACTION_DOWN) pressed = e.flags
    if (e.action != KeyEvent.ACTION_MULTIPLE) {
      lastKey.text = "last key: ${KeyEvent.keyCodeToString(e.keyCode).removePrefix("KEYCODE_")} 0x%x".format(pressed) +
          if (e.action == KeyEvent.ACTION_UP) " 0x%x".format(e.flags) else ""
    }
    return e.keyCode == KeyEvent.KEYCODE_BACK
  }

  private fun page(): View {
    lastKey = TextView(this).apply { text = "last key: none" }
    state = TextView(this)
    val fields = listOf(
      field("First", InputType.TYPE_CLASS_TEXT),
      field("Password", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD),
      field("Digits", InputType.TYPE_CLASS_NUMBER),
      PinView(),
      field("Last", InputType.TYPE_CLASS_TEXT),
    )
    val page = LinearLayout(this).apply {
      orientation = LinearLayout.VERTICAL
      setPadding(48, 120, 48, 48)
      addView(lastKey)
      addView(state)
      fields.forEach { addView(it) }
    }
    val tell = {
      state.text = "state: focus=${fields.firstOrNull { it.isFocused }?.hint} " +
          fields.joinToString(" ") { "${it.hint}=[${it.text.toString().replace("\t", "<TAB>")}]" }
    }
    fields.forEach {
      it.setOnFocusChangeListener { _, _ -> tell() }
      it.addTextChangedListener(object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {}
        override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {}
        override fun afterTextChanged(s: Editable) = tell()
      })
    }
    tell()
    return page
  }

  private fun field(name: String, type: Int): TextView = EditText(this).apply { hint = name; inputType = type }

  private inner class PinView : TextView(this@KeysActivity) {
    init {
      hint = "Pin"
      textSize = 24f
      isFocusable = true
      isFocusableInTouchMode = true
      isClickable = true
    }

    override fun onCheckIsTextEditor() = true

    override fun onCreateInputConnection(info: EditorInfo): InputConnection = BaseInputConnection(this, false)

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
      val typed = event.unicodeChar.toChar()
      if (!typed.isLetterOrDigit()) return super.onKeyDown(keyCode, event)
      append(typed.toString())
      return true
    }
  }
}
