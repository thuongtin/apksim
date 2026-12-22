package dev.apksim.composeapp

import android.app.Activity
import android.content.ComponentName
import android.credentials.ClearCredentialStateException
import android.credentials.ClearCredentialStateRequest
import android.credentials.CreateCredentialException
import android.credentials.CreateCredentialRequest
import android.credentials.CreateCredentialResponse
import android.credentials.CredentialManager
import android.credentials.CredentialOption
import android.credentials.GetCredentialException
import android.credentials.GetCredentialRequest
import android.credentials.GetCredentialResponse
import android.credentials.PrepareGetCredentialResponse
import android.os.Build
import android.os.Bundle
import android.os.OutcomeReceiver
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Credential Manager on a phone with no credential provider: each call is answered, so an app shows its other ways to
 * sign in (CredentialService). The answers are AOSP's; a device with a provider, as one with Google Play Services has,
 * would show its sheet instead, so these run on apksim only.
 */
@RunWith(AndroidJUnit4::class)
class CredentialServiceTest {
  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  private val inline = Executor { it.run() }
  private val manager by lazy { context.getSystemService(CredentialManager::class.java)!! }

  @Before
  fun onApksim() = assumeTrue("a device's own providers", Build.FINGERPRINT == "robolectric")

  /** The first answer: the error, or what came instead. */
  private class Answer<T, E : Throwable> : OutcomeReceiver<T, E> {
    val queue = LinkedBlockingQueue<Any>()

    /** Held by the caller until its call has returned, to tell an answer from inside the call. */
    val returned = CountDownLatch(1)

    override fun onResult(result: T & Any) = add(result)

    override fun onError(error: E) = add(error)

    private fun add(answer: Any) {
      queue.add(if (returned.await(5, TimeUnit.SECONDS)) answer else "answered inside the call")
    }

    fun next(): Any? {
      returned.countDown()
      return queue.poll(10, TimeUnit.SECONDS)
    }
  }

  private val request = GetCredentialRequest.Builder(Bundle()).addCredentialOption(
    CredentialOption.Builder("com.example.TYPE_ANY", Bundle(), Bundle()).build()).build()

  private fun withActivity(block: (Activity) -> Unit) {
    ActivityScenario.launch(MainActivity::class.java).use { it.onActivity(block) }
  }

  @Test
  fun aGetIsAnsweredNoCredential() {
    val answer = Answer<GetCredentialResponse, GetCredentialException>()
    withActivity { manager.getCredential(it, request, null, inline, answer) }
    assertEquals(GetCredentialException.TYPE_NO_CREDENTIAL, (answer.next() as GetCredentialException).type)
  }

  @Test
  fun aPreparedGetHasNothingAndItsHandleSaysSo() {
    val prepared = Answer<PrepareGetCredentialResponse, GetCredentialException>()
    manager.prepareGetCredential(request, null, inline, prepared)
    val response = prepared.next() as PrepareGetCredentialResponse
    assertNotNull(response.pendingGetCredentialHandle)
    val shown = Answer<GetCredentialResponse, GetCredentialException>()
    // This one the framework itself answers, inside the call.
    shown.returned.countDown()
    withActivity { manager.getCredential(it, response.pendingGetCredentialHandle, null, inline, shown) }
    assertEquals(GetCredentialException.TYPE_NO_CREDENTIAL, (shown.next() as GetCredentialException).type)
  }

  @Test
  fun aCreateHasNowhereToSave() {
    val answer = Answer<CreateCredentialResponse, CreateCredentialException>()
    val create = CreateCredentialRequest.Builder("com.example.TYPE_ANY", Bundle(), Bundle()).build()
    withActivity { manager.createCredential(it, create, null, inline, answer) }
    assertEquals(CreateCredentialException.TYPE_NO_CREATE_OPTIONS, (answer.next() as CreateCredentialException).type)
  }

  @Test
  fun aClearIsAnswered() {
    val answer = Answer<Void?, ClearCredentialStateException>()
    manager.clearCredentialState(ClearCredentialStateRequest(Bundle()), null, inline, answer)
    assertTrue(answer.next() is ClearCredentialStateException)
  }

  @Test
  fun noServiceOfTheAppsIsAnEnabledProvider() {
    assertFalse(manager.isEnabledCredentialProviderService(ComponentName(context, "Any")))
    assertThrows(IllegalArgumentException::class.java) {
      manager.isEnabledCredentialProviderService(ComponentName("com.example.other", "Any"))
    }
  }

  @Test
  fun anotherAppsOriginNeedsThePermission() {
    val asked = GetCredentialRequest.Builder(Bundle()).setOrigin("https://example.com").addCredentialOption(
      CredentialOption.Builder("com.example.TYPE_ANY", Bundle(), Bundle()).build()).build()
    val created = CreateCredentialRequest.Builder("com.example.TYPE_ANY", Bundle(), Bundle())
      .setOrigin("https://example.com").build()
    refused { manager.getCredential(it, asked, null, inline, Answer<GetCredentialResponse, GetCredentialException>()) }
    refused {
      manager.prepareGetCredential(asked, null, inline, Answer<PrepareGetCredentialResponse, GetCredentialException>())
    }
    refused {
      manager.createCredential(it, created, null, inline, Answer<CreateCredentialResponse, CreateCredentialException>())
    }
  }

  @Test
  fun namingTheProvidersNeedsThePermission() {
    val asked = GetCredentialRequest.Builder(Bundle()).addCredentialOption(
      CredentialOption.Builder("com.example.TYPE_ANY", Bundle(), Bundle())
        .addAllowedProvider(ComponentName("com.example.other", "Any")).build()).build()
    refused { manager.getCredential(it, asked, null, inline, Answer<GetCredentialResponse, GetCredentialException>()) }
    refused {
      manager.prepareGetCredential(asked, null, inline, Answer<PrepareGetCredentialResponse, GetCredentialException>())
    }
  }

  private fun refused(call: (Activity) -> Unit) {
    withActivity { assertThrows(SecurityException::class.java) { call(it) } }
  }
}
