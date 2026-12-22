package dev.apksim;

import android.content.ComponentName;
import android.credentials.ClearCredentialStateRequest;
import android.credentials.CreateCredentialException;
import android.credentials.CreateCredentialRequest;
import android.credentials.Credential;
import android.credentials.CredentialProviderInfo;
import android.credentials.GetCredentialException;
import android.credentials.GetCredentialRequest;
import android.credentials.GetCredentialResponse;
import android.credentials.IClearCredentialStateCallback;
import android.credentials.ICreateCredentialCallback;
import android.credentials.ICredentialManager;
import android.credentials.IGetCandidateCredentialsCallback;
import android.credentials.IGetCredentialCallback;
import android.credentials.IPrepareGetCredentialCallback;
import android.credentials.ISetEnabledProvidersCallback;
import android.credentials.PrepareGetCredentialResponseInternal;
import android.credentials.RegisterCredentialDescriptionRequest;
import android.credentials.UnregisterCredentialDescriptionRequest;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.IBinder;
import android.os.ICancellationSignal;
import android.os.RemoteException;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The "credential" service behind android.credentials.CredentialManager and, from API 34, androidx's: a phone with no
 * credential provider, whose answers are AOSP's CredentialManagerService's (docs/google-sign-in.md). Robolectric's proxy
 * for it never called back, so an app's `getCredential` waited forever and its other ways to sign in stayed behind a
 * spinner. With a {@link SignInProvider} the requests it can serve go to it.
 *
 * <p>Answers come from a thread of their own, as from a binder thread: a caller may pass an executor that runs the
 * callback in place, which must not happen inside the call.
 */
final class CredentialService extends ICredentialManager.Default {
  private static final String NO_CREDENTIALS = "No credentials available on this device.";

  private interface Answer {
    void send() throws RemoteException;
  }

  private static final class Answers {
    static final ExecutorService THREAD = Executors.newSingleThreadExecutor(r -> {
      Thread t = new Thread(r, "apksim-credential-binder");
      t.setDaemon(true);
      return t;
    });
  }

  private static void answer(Answer a) {
    Answers.THREAD.execute(() -> {
      try {
        a.send();
      } catch (Throwable t) {
        // The framework's callback, or the app's own code when its executor runs in place: a binder thread too only
        // logs what a one-way call throws.
        System.err.println("[apksim] credentials: answering a call failed: " + t);
        t.printStackTrace();
      }
    });
  }

  @Override
  public ICancellationSignal executeGetCredential(GetCredentialRequest request, IGetCredentialCallback callback,
      String callingPackage) {
    checkGet(request);
    ICancellationSignal transport = CancellationSignal.createTransport();
    CancellationSignal cancel = CancellationSignal.fromTransport(transport);
    SignInProvider provider = SignInProvider.current;
    if (provider == null || !provider.getCredential(request, cancel, new Once(callback, cancel))) {
      answer(() -> callback.onError(GetCredentialException.TYPE_NO_CREDENTIAL, NO_CREDENTIALS));
    }
    return transport;
  }

  /**
   * Nothing prepared, which is also the answer while a provider is set: the handle's `show` then gives
   * NO_CREDENTIAL, and an app falls back to `getCredential`, as where the first query finds nothing.
   */
  @Override
  public ICancellationSignal executePrepareGetCredential(GetCredentialRequest request,
      IPrepareGetCredentialCallback prepared, IGetCredentialCallback callback, String callingPackage) {
    checkGet(request);
    boolean mayQuery = SimServices.holds("android.permission.CREDENTIAL_MANAGER_QUERY_CANDIDATE_CREDENTIALS");
    answer(() -> prepared.onResponse(new PrepareGetCredentialResponseInternal(mayQuery, null, false, false, null)));
    return CancellationSignal.createTransport();
  }

  /** The query of the device's Credential Autofill service, which this device does not have. */
  @Override
  public ICancellationSignal getCandidateCredentials(GetCredentialRequest request,
      IGetCandidateCredentialsCallback callback, IBinder clientBinder, String callingPackage) {
    throw new SecurityException("Credential Autofill service does not exist on this device.");
  }

  @Override
  public ICancellationSignal executeCreateCredential(CreateCredentialRequest request,
      ICreateCredentialCallback callback, String callingPackage) {
    if (request.getOrigin() != null) requireOrigin();
    answer(() -> callback.onError(CreateCredentialException.TYPE_NO_CREATE_OPTIONS, "No create options available."));
    return CancellationSignal.createTransport();
  }

  @Override
  public ICancellationSignal clearCredentialState(ClearCredentialStateRequest request,
      IClearCredentialStateCallback callback, String callingPackage) {
    SignInProvider provider = SignInProvider.current;
    if (provider == null) {
      answer(() -> callback.onError("UNKNOWN", "No credentials available on this device"));  // AOSP's own words
    } else {
      provider.clearCredentialState();
      answer(callback::onSuccess);
    }
    return CancellationSignal.createTransport();
  }

  @Override
  public void setEnabledProviders(List<String> primary, List<String> providers, int userId,
      ISetEnabledProvidersCallback callback) {
    answer(() -> callback.onError("permission_denied", "Caller is missing WRITE_SECURE_SETTINGS permission"));
  }

  @Override
  public void registerCredentialDescription(RegisterCredentialDescriptionRequest request, String callingPackage) {
    throw new UnsupportedOperationException("Feature not supported");
  }

  @Override
  public void unregisterCredentialDescription(UnregisterCredentialDescriptionRequest request, String callingPackage) {
    throw new UnsupportedOperationException("Feature not supported");
  }

  @Override
  public boolean isEnabledCredentialProviderService(ComponentName component, String callingPackage) {
    if (!component.getPackageName().equals(callingPackage)) {
      throw new IllegalArgumentException("provided component name does not match does not match requesting component");
    }
    return false;
  }

  @Override
  public List<CredentialProviderInfo> getCredentialProviderServices(int userId, int filter) {
    requireProviderList();
    return List.of();
  }

  @Override
  public List<CredentialProviderInfo> getCredentialProviderServicesForTesting(int filter) {
    requireProviderList();
    return List.of();
  }

  @Override
  public boolean isServiceEnabled() {
    return true;
  }

  private static void checkGet(GetCredentialRequest request) {
    if (request.getOrigin() != null) requireOrigin();
    if (request.getCredentialOptions().stream().anyMatch(o -> !o.getAllowedProviders().isEmpty())) {
      SimServices.require("android.permission.CREDENTIAL_MANAGER_SET_ALLOWED_PROVIDERS",
          "Permission Denial: requires android.permission.CREDENTIAL_MANAGER_SET_ALLOWED_PROVIDERS");
    }
  }

  private static void requireProviderList() {
    if (!SimServices.holds("android.permission.QUERY_ALL_PACKAGES")) {
      SimServices.require("android.permission.LIST_ENABLED_CREDENTIAL_PROVIDERS",
          "Caller is missing permission: QUERY_ALL_PACKAGES or LIST_ENABLED_CREDENTIAL_PROVIDERS");
    }
  }

  private static void requireOrigin() {
    SimServices.require("android.permission.CREDENTIAL_MANAGER_SET_ORIGIN",
        "Permission Denial: requires android.permission.CREDENTIAL_MANAGER_SET_ORIGIN");
  }

  /** A provider's answer to one request; nothing after the first, or after the app cancelled. */
  private static final class Once implements SignInProvider.CredentialAnswer {
    private final AtomicBoolean done = new AtomicBoolean();
    private final IGetCredentialCallback callback;
    private final CancellationSignal cancel;

    Once(IGetCredentialCallback callback, CancellationSignal cancel) {
      this.callback = callback;
      this.cancel = cancel;
    }

    @Override
    public void credential(String type, Bundle data) {
      if (done.compareAndSet(false, true) && !cancel.isCanceled()) {
        answer(() -> callback.onResponse(new GetCredentialResponse(new Credential(type, data))));
      }
    }

    @Override
    public void error(String type, String message) {
      if (done.compareAndSet(false, true) && !cancel.isCanceled()) answer(() -> callback.onError(type, message));
    }
  }
}
