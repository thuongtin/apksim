package dev.apksim.composeapp

import android.accounts.Account
import android.accounts.AccountManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Bundle

/**
 * AccountManager from `am broadcast -n dev.apksim.composeapp/.AccountsReceiver --es op ...`, with made-up accounts, for
 * scripts/account-persist-check.py: the answer is the result data. It changes accounts through one Context and reads
 * them through another, which has its own AccountManager, as an activity's does.
 */
open class AccountsReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    val write = AccountManager.get(context.applicationContext)
    val read = AccountManager.get(context.createConfigurationContext(context.resources.configuration))
    val account = Account(intent.getStringExtra("name") ?: "alice", TYPE)
    val value = intent.getStringExtra("value")
    resultData = when (intent.getStringExtra("op")) {
      "add" -> {
        val extras = Bundle().apply {
          putString("color", "blue")
          putInt("number", 1)  // not a string, so a device keeps none
        }
        write.addAccountExplicitly(account, value, extras).toString()
      }
      "remove" -> write.removeAccountExplicitly(account).toString()
      "token" -> write.setAuthToken(account, "session", value).let { "ok" }
      "invalidate" -> write.invalidateAuthToken(TYPE, value).let { "ok" }
      "password" -> write.setPassword(account, value).let { "ok" }
      "data" -> write.setUserData(account, "color", value).let { "ok" }
      "hide" -> write.setAccountVisibility(account, "com.example.other", AccountManager.VISIBILITY_NOT_VISIBLE).toString()
      "authenticated" -> write.notifyAccountAuthenticated(account).toString()
      "clear-password" -> write.clearPassword(account).let { "ok" }
      // A listener on accounts, and how many times it has been told since.
      "listen" -> {
        heard = 0
        write.addOnAccountsUpdatedListener({ heard++ }, null, false)
        "ok"
      }
      "heard" -> heard.toString()
      // A token set by a thread that has been interrupted, and whether it still is afterwards.
      "interrupted" -> {
        Thread.currentThread().interrupt()
        write.setAuthToken(account, "session", value)
        "interrupted=${Thread.interrupted()}"
      }
      // A visibility map with a null value in it, and null keys, which Java lets a caller pass.
      "nulls" -> {
        val visibility = hashMapOf<String?, Int?>(
          "com.example.none" to null, "com.example.other" to AccountManager.VISIBILITY_NOT_VISIBLE)
        @Suppress("UNCHECKED_CAST")
        write.addAccountExplicitly(account, value, Bundle(), visibility as MutableMap<String, Int>).toString()
      }
      "null-keys" -> {
        val visibility = hashMapOf<String?, Int?>(null to 1)
        val extras = Bundle().apply { putString(null, "nameless") }
        @Suppress("UNCHECKED_CAST")
        write.addAccountExplicitly(account, value, extras, visibility as MutableMap<String, Int>).toString()
      }
      // Adds [count] accounts on a thread of its own: two processes doing it at once must lose none.
      "many" -> {
        val prefix = intent.getStringExtra("name")
        val count = intent.getIntExtra("count", 0)
        Thread({ repeat(count) { write.addAccountExplicitly(Account("$prefix-$it", TYPE), null, null) } }, "accounts").start()
        "ok"
      }
      "count" -> read.getAccountsByType(TYPE).count { it.name.startsWith(intent.getStringExtra("name")!!) }.toString()
      else -> read.getAccountsByType(TYPE).filter { !it.name.contains("-") }.joinToString(" | ") { a ->
        "${a.name} password=${read.getPassword(a)} color=${read.getUserData(a, "color")} number=${read.getUserData(a, "number")}" +
          " token=${read.peekAuthToken(a, "session")} visibility=${read.getPackagesAndVisibilityForAccount(a)}" +
          " own=${read.getAccountVisibility(a, context.packageName)}"
      }.ifEmpty { "none" }
    }
  }

  private companion object {
    var heard = 0

    const val TYPE = "dev.apksim.composeapp.account"
  }
}

/** The same in the app's :other process (`--processes declared`). */
class OtherAccountsReceiver : AccountsReceiver()
