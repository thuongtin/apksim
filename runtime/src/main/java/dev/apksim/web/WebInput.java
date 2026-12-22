package dev.apksim.web;

import static dev.apksim.web.WebEngine.json;

import android.os.Bundle;
import android.text.InputType;
import android.view.KeyEvent;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.EditorInfo;
import android.webkit.WebView;
import org.json.JSONObject;

/** A keyboard's way into the page's focused field. What it reads is what our script last told of the field. */
final class WebInput extends BaseInputConnection {
  private final WebSurface surface;
  private final WebPage page;
  private String composing = "";

  WebInput(WebView view, WebSurface surface, WebPage page) {
    super(view, false);
    this.surface = surface;
    this.page = page;
  }

  static void describe(JSONObject field, EditorInfo info) {
    String kind = field.optString("k"), mode = field.optString("m");
    int type = switch (kind) {
      case "number" -> InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL | InputType.TYPE_NUMBER_FLAG_SIGNED;
      case "tel" -> InputType.TYPE_CLASS_PHONE;
      case "email" -> InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS;
      case "url" -> InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI;
      case "password" -> InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD;
      case "date", "month", "time", "week", "datetime-local" -> InputType.TYPE_CLASS_DATETIME;
      default -> InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT;
    };
    if (mode.equals("numeric") || mode.equals("decimal")) type = InputType.TYPE_CLASS_NUMBER;
    if (mode.equals("tel")) type = InputType.TYPE_CLASS_PHONE;
    boolean many = kind.equals("textarea");
    if (many) type |= InputType.TYPE_TEXT_FLAG_MULTI_LINE;
    info.inputType = type;
    info.imeOptions = EditorInfo.IME_FLAG_NO_FULLSCREEN | EditorInfo.IME_FLAG_NO_EXTRACT_UI
        | (many ? EditorInfo.IME_ACTION_NONE : kind.equals("search") ? EditorInfo.IME_ACTION_SEARCH : EditorInfo.IME_ACTION_GO);
    info.initialSelStart = field.optString("b").length();
    info.initialSelEnd = info.initialSelStart + field.optString("s").length();
  }

  private String told(String key) {
    JSONObject f = surface.field;
    return f == null ? "" : f.optString(key);
  }

  @Override
  public CharSequence getTextBeforeCursor(int n, int flags) {
    String b = told("b");
    return b.substring(Math.max(0, b.length() - n));
  }

  @Override
  public CharSequence getTextAfterCursor(int n, int flags) {
    String a = told("a");
    return a.substring(0, Math.min(n, a.length()));
  }

  @Override
  public CharSequence getSelectedText(int flags) {
    String s = told("s");
    return s.isEmpty() ? null : s;
  }

  @Override
  public boolean commitText(CharSequence text, int cursor) {
    composing = "";
    if (text.toString().equals("\n")) surface.press(KeyEvent.KEYCODE_ENTER, 1);
    else surface.insert(text.toString());
    return true;
  }

  @Override
  public boolean setComposingText(CharSequence text, int cursor) {
    composing = text.toString();
    page.input("Input.imeSetComposition", json("text", composing, "selectionStart", composing.length(), "selectionEnd", composing.length()), null);
    return true;
  }

  @Override
  public boolean finishComposingText() {
    if (!composing.isEmpty()) surface.insert(composing);
    composing = "";
    return true;
  }

  @Override
  public boolean setComposingRegion(int start, int end) {
    return false;
  }

  @Override
  public boolean deleteSurroundingText(int before, int after) {
    surface.press(KeyEvent.KEYCODE_DEL, before);
    surface.press(KeyEvent.KEYCODE_FORWARD_DEL, after);
    return true;
  }

  @Override
  public boolean deleteSurroundingTextInCodePoints(int before, int after) {
    return deleteSurroundingText(before, after);
  }

  @Override
  public boolean performEditorAction(int action) {
    surface.press(KeyEvent.KEYCODE_ENTER, 1);
    return true;
  }

  @Override
  public boolean performContextMenuAction(int id) {
    if (id == android.R.id.selectAll) page.input("Input.dispatchKeyEvent", json("type", "rawKeyDown", "commands", new org.json.JSONArray().put("selectAll")), null);
    else if (id == android.R.id.copy) surface.clipboard(KeyEvent.KEYCODE_C);
    else if (id == android.R.id.cut) surface.clipboard(KeyEvent.KEYCODE_X);
    else if (id == android.R.id.paste) surface.clipboard(KeyEvent.KEYCODE_V);
    else return false;
    return true;
  }

  @Override
  public boolean performPrivateCommand(String action, Bundle data) {
    return false;
  }
}
