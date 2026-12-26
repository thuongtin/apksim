package dev.apksim;

/** Health Connect's grants and revocations, remembered as any runtime permission's ({@link PermissionStore}). */
public final class HealthPermissions {
  private HealthPermissions() {}

  public static void remember(String permission, boolean granted) {
    if (granted) PermissionStore.granted(permission);
    else PermissionStore.revoked(permission);
  }
}
