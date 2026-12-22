package dev.apksim;

import android.content.ComponentName;
import android.credentials.ClearCredentialStateRequest;
import android.credentials.CreateCredentialException;
import android.credentials.CreateCredentialRequest;
import android.credentials.CredentialProviderInfo;
import android.credentials.GetCandidateCredentialsException;
import android.credentials.GetCredentialException;
import android.credentials.GetCredentialRequest;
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
import android.os.CancellationSignal;
import android.os.IBinder;
import android.os.ICancellationSignal;
import android.os.RemoteException;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The "credential" service behind android.credentials.CredentialManager and, from API 34, androidx's: a phone with no
 * credential provider, whose answers are AOSP's CredentialManagerService's. Robolectric's proxy
 * for it never called back, so an app's `getCredential` waited forever and its other ways to sign in stayed behind a
 * spinner.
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
        // The callback's own failure, in the framework's code: what the app runs is behind its executor.
        System.err.println("[apksim] credentials: answering a call failed: " + t);
      }
    });
  }

  @Override
  public ICancellationSignal executeGetCredential(GetCredentialRequest request, IGetCredentialCallback callback,
      String callingPackage) {
    checkGet(request);
    answer(() -> callback.onError(GetCredentialException.TYPE_NO_CREDENTIAL, NO_CREDENTIALS));
    return CancellationSignal.createTransport();
  }

  /** Nothing prepared: the handle's `show` then gives NO_CREDENTIAL. */
  @Override
  public ICancellationSignal executePrepareGetCredential(GetCredentialRequest request,
      IPrepareGetCredentialCallback prepared, IGetCredentialCallback callback, String callingPackage) {
    checkGet(request);
    boolean mayQuery = SimServices.holds("android.permission.CREDENTIAL_MANAGER_QUERY_CANDIDATE_CREDENTIALS");
    answer(() -> prepared.onResponse(new PrepareGetCredentialResponseInternal(mayQuery, null, false, false, null)));
    return CancellationSignal.createTransport();
  }

  /** The autofill service's query (an EditText with a credential request); there is no Credential Autofill service. */
  @Override
  public ICancellationSignal getCandidateCredentials(GetCredentialRequest request,
      IGetCandidateCredentialsCallback callback, IBinder clientBinder, String callingPackage) {
    answer(() -> callback.onError(GetCandidateCredentialsException.TYPE_NO_CREDENTIAL, NO_CREDENTIALS));
    return CancellationSignal.createTransport();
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
    answer(() -> callback.onError("UNKNOWN", "No credentials available on this device"));  // AOSP's own words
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
    return List.of();
  }

  @Override
  public List<CredentialProviderInfo> getCredentialProviderServicesForTesting(int filter) {
    return List.of();
  }

  @Override
  public boolean isServiceEnabled() {
    return true;
  }

  private static void checkGet(GetCredentialRequest request) {
    if (request.getOrigin() != null) requireOrigin();
  }

  private static void requireOrigin() {
    SimServices.require("android.permission.CREDENTIAL_MANAGER_SET_ORIGIN",
        "Permission Denial: requires android.permission.CREDENTIAL_MANAGER_SET_ORIGIN");
  }
}
