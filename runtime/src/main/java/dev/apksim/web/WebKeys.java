package dev.apksim.web;

import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import java.util.HashMap;
import java.util.Map;

/** Android's key codes as the web's: KeyboardEvent.key and code, and the Windows key code that the engine edits by. */
final class WebKeys {
  private WebKeys() {}

  record Key(String key, String code, int virtual, String text) {}

  // Maps, not switches: the framework's constants are no compile-time constants in the instrumented jar.
  /** Keys with a name. */
  private static final Map<Integer, Key> NAMED = new HashMap<>();
  /** Keys that type what the keyboard says: their code and virtual key. */
  private static final Map<Integer, Key> TYPED = new HashMap<>();

  static {
    NAMED.put(KeyEvent.KEYCODE_ENTER, new Key("Enter", "Enter", 13, "\r"));
    NAMED.put(KeyEvent.KEYCODE_NUMPAD_ENTER, new Key("Enter", "NumpadEnter", 13, "\r"));
    NAMED.put(KeyEvent.KEYCODE_DEL, new Key("Backspace", "Backspace", 8, ""));
    NAMED.put(KeyEvent.KEYCODE_FORWARD_DEL, new Key("Delete", "Delete", 46, ""));
    NAMED.put(KeyEvent.KEYCODE_TAB, new Key("Tab", "Tab", 9, ""));
    NAMED.put(KeyEvent.KEYCODE_ESCAPE, new Key("Escape", "Escape", 27, ""));
    NAMED.put(KeyEvent.KEYCODE_DPAD_LEFT, new Key("ArrowLeft", "ArrowLeft", 37, ""));
    NAMED.put(KeyEvent.KEYCODE_DPAD_UP, new Key("ArrowUp", "ArrowUp", 38, ""));
    NAMED.put(KeyEvent.KEYCODE_DPAD_RIGHT, new Key("ArrowRight", "ArrowRight", 39, ""));
    NAMED.put(KeyEvent.KEYCODE_DPAD_DOWN, new Key("ArrowDown", "ArrowDown", 40, ""));
    NAMED.put(KeyEvent.KEYCODE_DPAD_CENTER, new Key("Enter", "Enter", 13, "\r"));
    NAMED.put(KeyEvent.KEYCODE_PAGE_UP, new Key("PageUp", "PageUp", 33, ""));
    NAMED.put(KeyEvent.KEYCODE_PAGE_DOWN, new Key("PageDown", "PageDown", 34, ""));
    NAMED.put(KeyEvent.KEYCODE_MOVE_END, new Key("End", "End", 35, ""));
    NAMED.put(KeyEvent.KEYCODE_MOVE_HOME, new Key("Home", "Home", 36, ""));
    NAMED.put(KeyEvent.KEYCODE_SHIFT_LEFT, new Key("Shift", "ShiftLeft", 16, ""));
    NAMED.put(KeyEvent.KEYCODE_SHIFT_RIGHT, new Key("Shift", "ShiftRight", 16, ""));
    NAMED.put(KeyEvent.KEYCODE_CTRL_LEFT, new Key("Control", "ControlLeft", 17, ""));
    NAMED.put(KeyEvent.KEYCODE_CTRL_RIGHT, new Key("Control", "ControlRight", 17, ""));
    NAMED.put(KeyEvent.KEYCODE_ALT_LEFT, new Key("Alt", "AltLeft", 18, ""));
    NAMED.put(KeyEvent.KEYCODE_ALT_RIGHT, new Key("Alt", "AltRight", 18, ""));
    for (int i = 0; i < 26; i++) TYPED.put(KeyEvent.KEYCODE_A + i, new Key("", "Key" + (char) ('A' + i), 'A' + i, ""));
    for (int i = 0; i < 10; i++) TYPED.put(KeyEvent.KEYCODE_0 + i, new Key("", "Digit" + i, '0' + i, ""));
    TYPED.put(KeyEvent.KEYCODE_SPACE, new Key("", "Space", 32, ""));
    TYPED.put(KeyEvent.KEYCODE_SEMICOLON, new Key("", "Semicolon", 186, ""));
    TYPED.put(KeyEvent.KEYCODE_EQUALS, new Key("", "Equal", 187, ""));
    TYPED.put(KeyEvent.KEYCODE_COMMA, new Key("", "Comma", 188, ""));
    TYPED.put(KeyEvent.KEYCODE_MINUS, new Key("", "Minus", 189, ""));
    TYPED.put(KeyEvent.KEYCODE_PERIOD, new Key("", "Period", 190, ""));
    TYPED.put(KeyEvent.KEYCODE_SLASH, new Key("", "Slash", 191, ""));
    TYPED.put(KeyEvent.KEYCODE_GRAVE, new Key("", "Backquote", 192, ""));
    TYPED.put(KeyEvent.KEYCODE_LEFT_BRACKET, new Key("", "BracketLeft", 219, ""));
    TYPED.put(KeyEvent.KEYCODE_BACKSLASH, new Key("", "Backslash", 220, ""));
    TYPED.put(KeyEvent.KEYCODE_RIGHT_BRACKET, new Key("", "BracketRight", 221, ""));
    TYPED.put(KeyEvent.KEYCODE_APOSTROPHE, new Key("", "Quote", 222, ""));
  }

  /** Null for a key that the web has no use for. */
  static Key of(KeyEvent e) {
    Key named = NAMED.get(e.getKeyCode());
    if (named != null) return named;
    int typed = e.getUnicodeChar(e.getMetaState() & ~(KeyEvent.META_CTRL_MASK | KeyEvent.META_META_MASK));
    if (typed == 0 || (typed & KeyCharacterMap.COMBINING_ACCENT) != 0) return null;
    String text = new String(Character.toChars(typed));
    Key k = TYPED.get(e.getKeyCode());
    return new Key(text, k == null ? "" : k.code(), k == null ? 0 : k.virtual(), text);
  }
}
