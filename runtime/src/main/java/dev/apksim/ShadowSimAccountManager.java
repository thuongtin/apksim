package dev.apksim;

import android.accounts.Account;
import android.accounts.AccountManager;
import android.accounts.OnAccountsUpdateListener;
import android.app.ActivityThread;
import android.content.pm.PackageManager;
import android.os.Bundle;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadows.ShadowAccountManager;

/**
 * AccountManager over one store for the whole device ({@link AccountStore}), kept with the slot as Android keeps accounts
 * on disk. Robolectric's shadow holds them in each AccountManager object, and there is one of those per Context: an
 * activity did not see what the Application had added, and quitting the app signed it out.
 *
 * <p>The authenticator side (addAccount, getAuthToken's intent, confirmCredentials) stays Robolectric's: no
 * authenticator is ever bound.
 */
@Implements(AccountManager.class)
public class ShadowSimAccountManager extends ShadowAccountManager {

  /** Every AccountManager made, for its listeners: a change through one Context is heard through the others. */
  private static final Set<ShadowSimAccountManager> MANAGERS = Collections.newSetFromMap(new WeakHashMap<>());

  public ShadowSimAccountManager() {
    synchronized (MANAGERS) {
      MANAGERS.add(this);
    }
  }

  /** Between tests, and when a standby's warm-up ends: nothing of what was in memory stays. */
  static void resetSim() {
    AccountStore.clear();
    synchronized (MANAGERS) {
      MANAGERS.clear();
    }
  }

  @Implementation
  @Override
  protected Account[] getAccounts() {
    return AccountStore.read(accounts -> accounts.values().stream().map(e -> e.account).toArray(Account[]::new));
  }

  @Implementation
  @Override
  protected Account[] getAccountsByType(String type) {
    return Arrays.stream(getAccounts()).filter(a -> type == null || type.equals(a.type)).toArray(Account[]::new);
  }

  @Implementation
  @Override
  protected Account[] getAccountsByTypeForPackage(String type, String packageName) {
    List<Account> seen = new ArrayList<>();
    for (Account account : getAccountsByType(type)) {
      int visibility = getAccountVisibility(account, packageName);
      if (visibility == AccountManager.VISIBILITY_VISIBLE || visibility == AccountManager.VISIBILITY_USER_MANAGED_VISIBLE) {
        seen.add(account);
      }
    }
    return seen.toArray(new Account[0]);
  }

  @Implementation
  @Override
  protected boolean addAccountExplicitly(Account account, String password, Bundle userdata) {
    return add(account, password, userdata, null);
  }

  @Implementation
  protected boolean addAccountExplicitly(Account account, String password, Bundle extras, Map<String, Integer> visibility) {
    return add(account, password, extras, visibility);
  }

  private static boolean add(Account account, String password, Bundle extras, Map<String, Integer> visibility) {
    require(account, "account");
    boolean added = AccountStore.change(accounts -> {
      if (accounts.containsKey(account)) return false;
      AccountStore.Entry e = new AccountStore.Entry(account);
      e.password = password;
      e.lastAuthenticated = System.currentTimeMillis();
      // a null key or value, which Java lets a caller pass, is left out: the file cannot say it
      if (extras != null) {
        for (String key : extras.keySet()) {
          String value = extras.getString(key);  // only strings are kept, as AccountManagerService keeps them
          if (key != null && value != null) e.userData.put(key, value);
        }
      }
      if (visibility != null) {
        visibility.forEach((name, set) -> {
          if (name != null && set != null) e.visibility.put(name, set);
        });
      }
      accounts.put(account, e);
      return true;
    });
    if (added) changed(account);
    return added;
  }

  /** The account with its password, user data, tokens and visibility, as AccountsDb deletes them together. */
  @Implementation
  @Override
  protected boolean removeAccountExplicitly(Account account) {
    if (account == null) return false;
    boolean removed = AccountStore.change(accounts -> accounts.remove(account) != null);
    if (removed) changed(account);
    return removed;
  }

  @Implementation
  @Override
  protected void setAuthToken(Account account, String tokenType, String authToken) {
    require(account, "account");
    require(tokenType, "authTokenType");
    update(account, e -> put(e.tokens, tokenType, authToken));
  }

  @Implementation
  @Override
  protected String peekAuthToken(Account account, String tokenType) {
    require(account, "account");
    require(tokenType, "authTokenType");
    return field(account, e -> e.tokens.get(tokenType));
  }

  @Implementation
  @Override
  protected String blockingGetAuthToken(Account account, String tokenType, boolean notifyAuthFailure) {
    return peekAuthToken(account, tokenType);
  }

  @Implementation
  @Override
  protected void invalidateAuthToken(String accountType, String authToken) {
    require(accountType, "accountType");
    if (authToken == null) return;
    AccountStore.change(accounts -> {
      boolean any = false;
      for (AccountStore.Entry e : accounts.values()) {
        if (accountType.equals(e.account.type)) any |= e.tokens.values().removeIf(authToken::equals);
      }
      return any;
    });
  }

  @Implementation
  @Override
  protected String getUserData(Account account, String key) {
    require(account, "account");
    return field(account, e -> e.userData.get(key));
  }

  @Implementation
  @Override
  protected void setUserData(Account account, String key, String value) {
    require(account, "account");
    require(key, "key");
    update(account, e -> put(e.userData, key, value));
  }

  /** The account's tokens go with its old password, and listeners are told (AccountManagerService.setPasswordInternal). */
  @Implementation
  @Override
  protected void setPassword(Account account, String password) {
    require(account, "account");
    boolean set = AccountStore.change(accounts -> {
      AccountStore.Entry e = accounts.get(account);
      if (e == null) return false;
      e.password = password;
      e.tokens.clear();
      return true;
    });
    if (set) changed(account);
  }

  @Implementation
  @Override
  protected void clearPassword(Account account) {
    setPassword(account, null);
  }

  @Implementation
  @Override
  protected String getPassword(Account account) {
    require(account, "account");
    return field(account, e -> e.password);
  }

  @Implementation
  protected boolean setAccountVisibility(Account account, String packageName, int visibility) {
    require(account, "account");
    require(packageName, "packageName");
    return AccountStore.change(accounts -> {
      AccountStore.Entry e = accounts.get(account);
      if (e == null) return false;
      e.visibility.put(packageName, visibility);
      return true;
    });
  }

  /** AccountManagerService.resolveAccountVisibility, for the app that is the authenticator of all it added. */
  @Implementation
  protected int getAccountVisibility(Account account, String packageName) {
    require(account, "account");
    require(packageName, "packageName");
    // not through the Application: asking for it would make one where it is not there yet
    PackageManager packages = ActivityThread.currentActivityThread().getSystemContext().getPackageManager();
    String own = ActivityThread.currentPackageName();
    try {
      packages.getPackageInfo(packageName, 0);
    } catch (PackageManager.NameNotFoundException e) {
      return AccountManager.VISIBILITY_NOT_VISIBLE;
    }
    if (packageName.equals(own)) return AccountManager.VISIBILITY_VISIBLE;  // an authenticator cannot hide from itself
    Integer set = field(account, e -> e.visibility.get(packageName));
    if (set != null && set != AccountManager.VISIBILITY_UNDEFINED) return set;
    boolean signed = packages.checkSignatures(own, packageName) == PackageManager.SIGNATURE_MATCH;
    Integer legacy = field(account, e -> e.visibility.get(signed
        ? AccountManager.PACKAGE_NAME_KEY_LEGACY_VISIBLE : AccountManager.PACKAGE_NAME_KEY_LEGACY_NOT_VISIBLE));
    if (legacy != null && legacy != AccountManager.VISIBILITY_UNDEFINED) return legacy;
    return signed ? AccountManager.VISIBILITY_USER_MANAGED_VISIBLE : AccountManager.VISIBILITY_USER_MANAGED_NOT_VISIBLE;
  }

  @Implementation
  protected Map<Account, Integer> getAccountsAndVisibilityForPackage(String packageName, String accountType) {
    require(packageName, "packageName");
    Map<Account, Integer> result = new LinkedHashMap<>();
    for (Account account : getAccountsByType(accountType)) result.put(account, getAccountVisibility(account, packageName));
    return result;
  }

  @Implementation
  protected Map<String, Integer> getPackagesAndVisibilityForAccount(Account account) {
    require(account, "account");
    Map<String, Integer> result = field(account, e -> new LinkedHashMap<>(e.visibility));
    return result != null ? result : new LinkedHashMap<>();
  }

  @Implementation
  protected boolean notifyAccountAuthenticated(Account account) {
    require(account, "account");
    return AccountStore.change(accounts -> {
      AccountStore.Entry e = accounts.get(account);
      if (e == null) return false;
      e.lastAuthenticated = System.currentTimeMillis();
      return true;
    });
  }

  private interface Edit {
    boolean apply(AccountStore.Entry e);
  }

  /** Nothing for an account the device does not have. */
  private static void update(Account account, Edit edit) {
    AccountStore.change(accounts -> {
      AccountStore.Entry e = accounts.get(account);
      return e != null && edit.apply(e);
    });
  }

  private static <T> T field(Account account, java.util.function.Function<AccountStore.Entry, T> get) {
    return AccountStore.read(accounts -> {
      AccountStore.Entry e = accounts.get(account);
      return e == null ? null : get.apply(e);
    });
  }

  private static boolean put(Map<String, String> map, String key, String value) {
    if (value == null) return map.remove(key) != null;
    return !value.equals(map.put(key, value));
  }

  private static void require(Object value, String name) {
    if (value == null) throw new IllegalArgumentException(name + " is null");
  }

  /** Tells the listeners, outside the store's lock: they run app code. */
  private static void changed(Account account) {
    List<Map.Entry<OnAccountsUpdateListener, Set<String>>> listeners = new ArrayList<>();
    ShadowSimAccountManager any = null;
    synchronized (MANAGERS) {
      for (ShadowSimAccountManager manager : MANAGERS) {
        any = manager;
        Map<OnAccountsUpdateListener, Set<String>> own = manager.getListeners();
        synchronized (own) {
          listeners.addAll(own.entrySet());
        }
      }
    }
    for (Map.Entry<OnAccountsUpdateListener, Set<String>> l : listeners) {
      Set<String> types = l.getValue();
      if (types != null && !types.contains(account.type)) continue;
      l.getKey().onAccountsUpdated(Arrays.stream(any.getAccounts())
          .filter(a -> types == null || types.contains(a.type)).toArray(Account[]::new));
    }
  }
}
