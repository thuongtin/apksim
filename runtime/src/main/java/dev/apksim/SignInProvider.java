package dev.apksim;

import android.app.Activity;
import android.content.Intent;
import android.credentials.GetCredentialRequest;
import android.os.Bundle;
import android.os.CancellationSignal;

/**
 * Who signs the person in when an app asks the device to: null in {@link #current} by default, because apksim has no
 * Google Play Services, and then every request gets the answer of a phone without a credential provider
 * ({@link CredentialService}, {@link ActivityResults#outside}). {@code --google-sign-in} sets one
 * (experimental/google-sign-in, docs/google-sign-in.md). The class is the seam only: it has no Google code, and a launch
 * without the option never loads it from anywhere but a request.
 */
abstract class SignInProvider {
  static volatile SignInProvider current;

  /** The answer to a request, given once, from any thread. */
  interface CredentialAnswer {
    void credential(String type, Bundle data);

    /** {@code type}: a GetCredentialException TYPE_ constant. */
    void error(String type, String message);
  }

  /** The answer to an activity started for a result, given once, on the main thread. */
  interface ActivityAnswer {
    void result(int code, Intent data);
  }

  /** Whether this provider answers one of the request's options; if so it calls {@code answer} once, later. */
  abstract boolean getCredential(GetCredentialRequest request, CancellationSignal cancel, CredentialAnswer answer);

  /** CredentialManager.clearCredentialState: the person signed out of the app. */
  abstract void clearCredentialState();

  /** Whether this for-result intent is a sign-in screen of this provider's; if so it answers once, later. */
  abstract boolean startForResult(Activity requester, Intent intent, ActivityAnswer answer);

  /** Forgets every pending request without answering it: `restart` destroyed what asked. */
  abstract void forgetPending();

  /** The `google-account ...` control command, one line. */
  abstract String command(String[] args);
}
