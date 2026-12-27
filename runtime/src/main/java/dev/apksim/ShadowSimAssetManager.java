package dev.apksim;

import android.content.res.AssetManager;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.res.android.Registries;
import org.robolectric.shadows.ShadowArscAssetManager14;

/**
 * A theme follows a configuration change. When resources get another ResourcesImpl (an activity that handles uiMode or
 * a resize itself) the framework rebases every theme made from them, and AppCompat calls Theme.rebase itself. Robolectric
 * has no nativeThemeRebase, so the theme kept what it had looked up: a DayNight one stayed light after a change to dark.
 */
@Implements(value = AssetManager.class, isInAndroidSdk = false)
public class ShadowSimAssetManager extends ShadowArscAssetManager14 {
  @Implementation
  protected static void nativeThemeRebase(long assetManager, long theme, int[] styleIds, boolean[] force, int styleCount) {
    Registries.NATIVE_THEME9_REGISTRY.getNativeObject(theme)
        .Rebase(Registries.NATIVE_ASSET_MANAGER_REGISTRY.getNativeObject(assetManager), styleIds, force, styleCount);
  }
}
