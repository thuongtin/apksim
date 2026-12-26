package dev.apksim.composeapp

import android.Manifest
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.telephony.CellIdentityNr
import android.telephony.CellInfo
import android.telephony.CellInfoLte
import android.telephony.CellInfoNr
import android.telephony.PhoneStateListener
import android.telephony.ServiceState
import android.telephony.SignalStrength
import android.telephony.SubscriptionManager
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

/**
 * The simulated phone identity (PhoneProfile.java): one consistent fictional SIM and device, permission behavior with
 * and without READ_PHONE_STATE / READ_PHONE_NUMBERS / READ_BASIC_PHONE_STATE, and matching getprop values. Runs on the
 * default launch (one READY SIM); scripts/phone-identity-check.py also runs it with --no-sim and explicit --phone.
 */
@RunWith(AndroidJUnit4::class)
class PhoneIdentityTest {
  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val context = instrumentation.targetContext
  private val ui = instrumentation.uiAutomation
  private val args = InstrumentationRegistry.getArguments()

  private fun granted(permission: String) = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

  private fun ensureGranted(permission: String) {
    if (!granted(permission)) ui.grantRuntimePermission(context.packageName, permission)
    assertTrue(permission, granted(permission))
  }

  private fun ensureRevoked(permission: String) {
    if (granted(permission)) ui.revokeRuntimePermission(context.packageName, permission)
    assertFalse(permission, granted(permission))
  }

  private fun shell(command: String): String {
    val pfd = ui.executeShellCommand(command)
    return android.os.ParcelFileDescriptor.AutoCloseInputStream(pfd).use { it.readBytes().decodeToString().trim() }
  }

  private fun waitFor(what: String, done: () -> Boolean) {
    val deadline = System.currentTimeMillis() + 5_000
    while (!done()) {
      assertTrue("timed out waiting for $what", System.currentTimeMillis() < deadline)
      instrumentation.waitForIdleSync()
      Thread.sleep(20)
    }
  }

  private fun luhnValid(digits: String): Boolean {
    var sum = 0
    var dbl = false
    for (ch in digits.reversed()) {
      var d = ch - '0'
      if (dbl) {
        d *= 2
        if (d > 9) d -= 9
      }
      sum += d
      dbl = !dbl
    }
    return sum % 10 == 0
  }

  // Only for the Robolectric profile-content tests. Ordinary app behavior is checked without
  // this synthetic test grant below and by the signed APKs in slot-fidelity-check.py.
  private val privileged = "android.permission.READ_PRIVILEGED_PHONE_STATE"
  private val tm get() = context.getSystemService(TelephonyManager::class.java)

  @Test
  @Suppress("DEPRECATION")
  fun defaultProfileIsCompleteAndConsistent() {
    val noSim = args.getString("noSim") == "true"
    assumeTrue("the default SIM profile", !noSim)
    try {
      ensureGranted(Manifest.permission.READ_PHONE_STATE)
      ensureGranted(privileged)
      ensureGranted(Manifest.permission.READ_PHONE_NUMBERS)
      ensureGranted(Manifest.permission.ACCESS_FINE_LOCATION)
      val tm = tm
      val imei = tm.imei
      assertTrue("IMEI 15 digits: $imei", imei.matches(Regex("[0-9]{15}")) && luhnValid(imei))
      assertEquals(imei, tm.getImei(0))
      assertEquals(imei, tm.primaryImei)
      assertTrue("IMEI SV 2 digits: ${tm.deviceSoftwareVersion}", tm.deviceSoftwareVersion!!.matches(Regex("[0-9]{2}")))
      assertNull(tm.meid)
      assertNull(tm.getMeid(0))
      if (tm.phoneType == TelephonyManager.PHONE_TYPE_CDMA) {
        assertTrue("CDMA device id", tm.deviceId!!.matches(Regex("[0-9A-Fa-f]{14}")))
      } else {
        assertEquals(TelephonyManager.PHONE_TYPE_GSM, tm.phoneType)
        assertEquals(imei, tm.deviceId)
      }

      val operator = tm.simOperator
      assertTrue("SIM operator 5 or 6 digits: $operator", operator.matches(Regex("[0-9]{5,6}")))
      val imsi = tm.subscriberId
      assertTrue("IMSI 15 digits: $imsi", imsi.matches(Regex("[0-9]{15}")))
      assertTrue("IMSI starts with SIM operator: $imsi / $operator", imsi.startsWith(operator))
      val iccid = tm.simSerialNumber
      assertTrue("ICCID 19 or 20 digits: $iccid", iccid.matches(Regex("[0-9]{19,20}")))
      assertTrue("ICCID has a valid Luhn check digit: $iccid", luhnValid(iccid))
      val number = tm.line1Number
      assertTrue("phone number: $number", number != null && number.matches(Regex("[0-9+() -]{5,24}")) && number.count(Char::isDigit) >= 5)

      val simName = tm.simOperatorName
      val simIso = tm.simCountryIso
      assertTrue("carrier name: $simName", simName.isNotEmpty())
      assertTrue("country ISO: $simIso", simIso.matches(Regex("[a-z]{2}")))
      val calling = mapOf("us" to "1", "ca" to "1", "gb" to "44", "fr" to "33", "au" to "61")
      assertTrue(
        "ICCID starts with the carrier country's calling code: $iccid / $simIso",
        iccid.startsWith("89" + requireNotNull(calling[simIso])),
      )
      assertEquals(operator, tm.networkOperator)
      assertEquals(simName, tm.networkOperatorName)
      assertEquals(simIso, tm.networkCountryIso)
      assertEquals(TelephonyManager.SIM_STATE_READY, tm.simState)
      assertEquals(TelephonyManager.SIM_STATE_READY, tm.getSimState(0))
      assertEquals(1, tm.phoneCount)
      assertTrue(tm.hasIccCard())
      assertFalse(tm.isNetworkRoaming)

      val networkType = tm.networkType
      assertTrue("LTE or NR: $networkType", networkType == TelephonyManager.NETWORK_TYPE_LTE || networkType == TelephonyManager.NETWORK_TYPE_NR)
      assertEquals(networkType, tm.dataNetworkType)
      assertEquals(networkType, tm.voiceNetworkType)

      val service = requireNotNull(tm.serviceState)
      assertEquals(ServiceState.STATE_IN_SERVICE, service.state)
      fun serviceCall(name: String): Any? = ServiceState::class.java.getMethod(name).invoke(service)
      assertEquals(ServiceState.STATE_IN_SERVICE, serviceCall("getVoiceRegState"))
      assertEquals(ServiceState.STATE_IN_SERVICE, serviceCall("getDataRegState"))
      assertFalse(service.roaming)
      assertEquals(simName, service.operatorAlphaLong)
      assertEquals(simName, service.operatorAlphaShort)
      assertEquals(operator, service.operatorNumeric)
      assertEquals(networkType, serviceCall("getDataNetworkType"))
      assertEquals(networkType, serviceCall("getVoiceNetworkType"))

      val cells = requireNotNull(tm.allCellInfo)
      assertEquals(1, cells.size)
      val cell = cells[0]
      assertTrue(cell.isRegistered)
      val mcc = operator.substring(0, 3)
      val mnc = operator.substring(3)
      val cellDbm = cell.cellSignalStrength.dbm
      val cellLevel = cell.cellSignalStrength.level
      when (cell) {
        is CellInfoLte -> {
          assertEquals(TelephonyManager.NETWORK_TYPE_LTE, networkType)
          val id = cell.cellIdentity as android.telephony.CellIdentityLte
          assertEquals(mcc, id.mccString)
          assertEquals(mnc, id.mncString)
          assertEquals(simName, id.operatorAlphaLong.toString())
        }
        is CellInfoNr -> {
          assertEquals(TelephonyManager.NETWORK_TYPE_NR, networkType)
          val id = cell.cellIdentity as CellIdentityNr
          assertEquals(mcc, id.mccString)
          assertEquals(mnc, id.mncString)
          assertEquals(simName, id.operatorAlphaLong.toString())
        }
        else -> throw AssertionError("unexpected cell type ${cell.javaClass.name}")
      }
      val signal = requireNotNull(tm.signalStrength)
      assertTrue(signal.cellSignalStrengths.isNotEmpty())
      assertEquals(cellDbm, signal.cellSignalStrengths[0].dbm)
      assertEquals(cellLevel, signal.cellSignalStrengths[0].level)
      assertEquals(cellLevel, signal.level)

      val sm = context.getSystemService(SubscriptionManager::class.java)
      val subs = requireNotNull(sm.activeSubscriptionInfoList)
      assertEquals(1, subs.size)
      assertEquals(1, sm.activeSubscriptionInfoCount)
      val sub = subs[0]
      assertEquals(1, sub.subscriptionId)
      assertEquals(0, sub.simSlotIndex)
      assertEquals(iccid, sub.iccId)
      assertEquals(simName, sub.carrierName.toString())
      assertEquals(simName, sub.displayName.toString())
      assertEquals(number, sub.number)
      assertEquals(mcc, sub.mccString)
      assertEquals(mnc, sub.mncString)
      assertEquals(simIso, sub.countryIso)
      assertEquals(0, sub.dataRoaming)
      assertEquals(1, SubscriptionManager.getDefaultSubscriptionId())
      assertEquals(1, SubscriptionManager.getDefaultDataSubscriptionId())
      assertEquals(1, SubscriptionManager.getDefaultSmsSubscriptionId())
      assertEquals(1, SubscriptionManager.getDefaultVoiceSubscriptionId())
      assertEquals(1, SubscriptionManager.getActiveDataSubscriptionId())
      assertEquals(0, SubscriptionManager.getSlotIndex(1))
      assertEquals(1, SubscriptionManager.getSubscriptionId(0))

      val sticky = context.registerReceiver(null, IntentFilter("android.intent.action.SIM_STATE_CHANGED"))
      assertNotNull(sticky)
      assertEquals("READY", sticky!!.getStringExtra("ss"))
      assertEquals(0, sticky.getIntExtra("android.telephony.extra.SLOT_INDEX", -1))
      assertEquals(1, sticky.getIntExtra("android.telephony.extra.SUBSCRIPTION_INDEX", -1))
      assertEquals("READY", sticky.getStringExtra("android.telephony.extra.SIM_STATE"))
      assertNull("SIM_STATE_CHANGED carries no ICCID", sticky.getStringExtra("iccId"))

      val expectedProps = mapOf(
        "gsm.sim.state" to "READY",
        "gsm.sim.operator.numeric" to operator,
        "gsm.sim.operator.alpha" to simName,
        "gsm.sim.operator.iso-country" to simIso,
        "gsm.operator.numeric" to operator,
        "gsm.operator.alpha" to simName,
        "gsm.operator.iso-country" to simIso,
        "gsm.operator.isroaming" to "false",
        "gsm.network.type" to if (networkType == TelephonyManager.NETWORK_TYPE_NR) "NR" else "LTE",
        "gsm.current.phone-type" to if (tm.phoneType == TelephonyManager.PHONE_TYPE_CDMA) "2" else "1",
        "persist.radio.multisim.config" to "none",
      )
      for ((key, want) in expectedProps) assertEquals("getprop $key", want, shell("getprop $key"))
    } finally {
      ensureRevoked(Manifest.permission.ACCESS_FINE_LOCATION)
      ensureRevoked(Manifest.permission.READ_PHONE_NUMBERS)
      ensureRevoked(privileged)
      ensureRevoked(Manifest.permission.READ_PHONE_STATE)
    }
  }

  @Test
  @Suppress("DEPRECATION")
  fun permissionGatesFollowEachGettersRules() {
    val noSim = args.getString("noSim") == "true"
    assumeTrue("the default SIM profile", !noSim)
    try {
      ensureRevoked(Manifest.permission.READ_PHONE_STATE)
      ensureRevoked(Manifest.permission.READ_PHONE_NUMBERS)
      ensureRevoked(Manifest.permission.READ_BASIC_PHONE_STATE)
      ensureRevoked(Manifest.permission.ACCESS_FINE_LOCATION)
      val tm = tm
      val sm = context.getSystemService(SubscriptionManager::class.java)
      assertTrue("the subscription list is empty without READ_PHONE_STATE", sm.activeSubscriptionInfoList.isNullOrEmpty())

      val calls = listOf<() -> Unit>(
        { tm.imei },
        { tm.getImei(0) },
        { tm.primaryImei },
        { tm.deviceId },
        { tm.deviceSoftwareVersion },
        { tm.subscriberId },
        { tm.simSerialNumber },
        { tm.line1Number },
        { tm.serviceState },
        { tm.allCellInfo },
        { tm.dataNetworkType },
        { tm.voiceNetworkType },
        { tm.networkType },
        { context.getSystemService(SubscriptionManager::class.java).activeSubscriptionInfoCount },
        { context.getSystemService(SubscriptionManager::class.java).isActiveSubscriptionId(1) },
      )
      for (call in calls) assertThrows(SecurityException::class.java, call)
      val deniedListener = object : PhoneStateListener(context.mainExecutor) {}
      assertThrows(SecurityException::class.java) {
        tm.listen(deniedListener, PhoneStateListener.LISTEN_CELL_INFO)
      }
      val deniedCallback = object : TelephonyCallback(), TelephonyCallback.CellInfoListener {
        override fun onCellInfoChanged(cellInfo: MutableList<CellInfo>) {}
      }
      assertThrows(SecurityException::class.java) {
        tm.registerTelephonyCallback(Executor { it.run() }, deniedCallback)
      }
      val deniedUpdate = object : TelephonyManager.CellInfoCallback() {
        override fun onCellInfo(cellInfo: MutableList<CellInfo>) {}
      }
      assertThrows(SecurityException::class.java) { tm.requestCellInfoUpdate(Executor { it.run() }, deniedUpdate) }

      // Those a device answers without a permission still do, including getMeid (API 37 emulator behavior).
      assertNull(tm.meid)
      assertTrue(tm.simOperator.isNotEmpty())
      assertTrue(tm.simOperatorName.isNotEmpty())
      assertTrue(tm.simCountryIso.isNotEmpty())
      assertTrue(tm.networkOperator.isNotEmpty())
      assertTrue(tm.networkOperatorName.isNotEmpty())
      assertTrue(tm.networkCountryIso.isNotEmpty())
      assertEquals(TelephonyManager.SIM_STATE_READY, tm.simState)
      assertTrue(tm.phoneType == TelephonyManager.PHONE_TYPE_GSM || tm.phoneType == TelephonyManager.PHONE_TYPE_CDMA)
      assertEquals(1, tm.phoneCount)
      assertNotNull(tm.signalStrength)
      assertFalse(tm.isNetworkRoaming)
      assertTrue(tm.hasIccCard())

      // READ_PHONE_STATE opens service and the subscription, whose number still waits for
      // READ_PHONE_NUMBERS (READ_SMS or target < 30 READ_PHONE_STATE), as getLine1Number does. Cell callbacks and
      // requestCellInfoUpdate still wait for ACCESS_FINE_LOCATION (Android's cell callback contract).
      ensureGranted(Manifest.permission.READ_PHONE_STATE)
      for (read in listOf<() -> Unit>(
        { tm.imei }, { tm.getImei(0) }, { tm.primaryImei }, { tm.deviceId }, { tm.getDeviceId(0) },
        { tm.subscriberId }, { tm.simSerialNumber }, { Build.getSerial() },
      )) assertThrows(SecurityException::class.java, read)
      assertNull(tm.meid)
      assertNull(tm.getMeid(0))
      assertNotNull(tm.deviceSoftwareVersion)
      assertNotNull(tm.serviceState)
      assertThrows(SecurityException::class.java) { tm.allCellInfo }
      assertTrue(tm.dataNetworkType != TelephonyManager.NETWORK_TYPE_UNKNOWN)
      assertTrue(tm.voiceNetworkType != TelephonyManager.NETWORK_TYPE_UNKNOWN)
      assertTrue(tm.networkType != TelephonyManager.NETWORK_TYPE_UNKNOWN)
      assertEquals(1, sm.activeSubscriptionInfoCount)
      val subs = requireNotNull(sm.activeSubscriptionInfoList)
      assertEquals(1, subs.size)
      assertEquals("", subs[0].iccId)
      assertEquals(tm.simOperatorName, subs[0].carrierName.toString())
      assertTrue("number is redacted without READ_PHONE_NUMBERS", subs[0].number.isNullOrEmpty())
      val one = requireNotNull(sm.getActiveSubscriptionInfoForSimSlotIndex(0))
      assertEquals("", one.iccId)
      assertTrue("number is redacted without READ_PHONE_NUMBERS", one.number.isNullOrEmpty())
      assertThrows(SecurityException::class.java) { tm.line1Number }
      assertThrows(SecurityException::class.java) { sm.getPhoneNumber(1) }
      assertTrue(sm.isActiveSubscriptionId(1))
      assertFalse(sm.isActiveSubscriptionId(99))
      assertThrows(SecurityException::class.java) {
        tm.listen(deniedListener, PhoneStateListener.LISTEN_CELL_INFO)
      }
      ensureGranted(Manifest.permission.ACCESS_FINE_LOCATION)
      assertNotNull(tm.allCellInfo)
      tm.listen(deniedListener, PhoneStateListener.LISTEN_CELL_INFO)
      val grantedCallback = object : TelephonyCallback(), TelephonyCallback.CellInfoListener {
        override fun onCellInfoChanged(cellInfo: MutableList<CellInfo>) {}
      }
      tm.registerTelephonyCallback(Executor { it.run() }, grantedCallback)
      ensureRevoked(Manifest.permission.ACCESS_FINE_LOCATION)

      ensureGranted(Manifest.permission.READ_PHONE_NUMBERS)
      assertNotNull(tm.line1Number)
      assertEquals(tm.line1Number, requireNotNull(sm.activeSubscriptionInfoList)[0].number)
      assertEquals(tm.line1Number, sm.getPhoneNumber(1))
      ensureRevoked(Manifest.permission.READ_PHONE_NUMBERS)
      ensureRevoked(Manifest.permission.READ_PHONE_STATE)

      // READ_BASIC_PHONE_STATE is enough for network types alone, never for identity or service state.
      ensureGranted(Manifest.permission.READ_BASIC_PHONE_STATE)
      assertTrue(tm.dataNetworkType != TelephonyManager.NETWORK_TYPE_UNKNOWN)
      assertTrue(tm.voiceNetworkType != TelephonyManager.NETWORK_TYPE_UNKNOWN)
      assertTrue(tm.networkType != TelephonyManager.NETWORK_TYPE_UNKNOWN)
      assertThrows(SecurityException::class.java) { tm.imei }
      assertThrows(SecurityException::class.java) { tm.serviceState }
      assertThrows(SecurityException::class.java) { tm.line1Number }
    } finally {
      ensureRevoked(Manifest.permission.ACCESS_FINE_LOCATION)
      ensureRevoked(Manifest.permission.READ_PHONE_NUMBERS)
      ensureRevoked(Manifest.permission.READ_PHONE_STATE)
      ensureRevoked(Manifest.permission.READ_BASIC_PHONE_STATE)
    }
  }

  @Test
  @Suppress("DEPRECATION")
  fun scopedManagerAndCallbacksUseTheProfile() {
    assumeTrue("the default SIM profile", args.getString("noSim") != "true")
    try {
      ensureGranted(Manifest.permission.READ_PHONE_STATE)
      ensureGranted(privileged)
      ensureGranted(Manifest.permission.READ_PHONE_NUMBERS)
      ensureGranted(Manifest.permission.ACCESS_FINE_LOCATION)
      val tm = tm
      val sm = context.getSystemService(SubscriptionManager::class.java)
      assertTrue(sm.isActiveSubscriptionId(1))
      assertFalse(sm.isActiveSubscriptionId(99))
      val scoped = requireNotNull(tm.createForSubscriptionId(1))
      assertEquals(1, scoped.subscriptionId)
      assertEquals(tm.imei, scoped.imei)
      assertEquals(tm.simSerialNumber, scoped.simSerialNumber)
      assertEquals(tm.line1Number, scoped.line1Number)
      val unknownSub = requireNotNull(tm.createForSubscriptionId(99))
      assertEquals(99, unknownSub.subscriptionId)
      assertNull("unknown subscription has no subscriber id", unknownSub.subscriberId)
      assertNull("unknown subscription has no SIM serial", unknownSub.simSerialNumber)
      assertNull("unknown subscription has no phone number", unknownSub.line1Number)
      assertNull("unknown subscription has no service state", unknownSub.serviceState)
      assertTrue("unknown subscription has no SIM operator", unknownSub.simOperator.isEmpty())
      assertTrue("unknown subscription has no SIM operator name", unknownSub.simOperatorName.isEmpty())
      assertTrue("unknown subscription has no network operator", unknownSub.networkOperator.isEmpty())
      assertTrue("unknown subscription has no network operator name", unknownSub.networkOperatorName.isEmpty())
      assertEquals(TelephonyManager.NETWORK_TYPE_UNKNOWN, unknownSub.networkType)
      assertEquals(TelephonyManager.NETWORK_TYPE_UNKNOWN, unknownSub.dataNetworkType)
      assertEquals(TelephonyManager.NETWORK_TYPE_UNKNOWN, unknownSub.voiceNetworkType)
      assertTrue("unknown subscription has no signal", requireNotNull(unknownSub.signalStrength).cellSignalStrengths.isEmpty())
      assertNull(sm.getActiveSubscriptionInfo(0))
      assertNull(sm.getPhoneNumber(0))
      assertFalse(sm.isActiveSubscriptionId(0))
      assertEquals(SubscriptionManager.INVALID_SIM_SLOT_INDEX, SubscriptionManager.getSlotIndex(0))
      if (Build.FINGERPRINT == "robolectric") {
        shell("apksim network cellular on")
        try {
          assertTrue("default manager sees mobile data on", tm.isDataEnabled)
          assertEquals(TelephonyManager.DATA_CONNECTED, tm.dataState)
          assertEquals("scoped manager shares mobile data enabled", tm.isDataEnabled, scoped.isDataEnabled)
          assertEquals("scoped manager shares mobile data state", tm.dataState, scoped.dataState)
        } finally {
          shell("apksim network cellular off")
        }
      }

      var listenerService: ServiceState? = null
      var listenerCells: MutableList<CellInfo>? = null
      val listener = object : PhoneStateListener(context.mainExecutor) {
        override fun onServiceStateChanged(serviceState: ServiceState?) { listenerService = serviceState }
        override fun onCellInfoChanged(cellInfo: MutableList<CellInfo>?) { listenerCells = cellInfo }
      }
      tm.listen(listener, PhoneStateListener.LISTEN_SERVICE_STATE or PhoneStateListener.LISTEN_CELL_INFO)
      waitFor("listener initial service") { listenerService != null }
      waitFor("listener initial cells") { listenerCells != null }
      assertEquals(requireNotNull(tm.serviceState).state, requireNotNull(listenerService).state)
      assertEquals(tm.allCellInfo!!.size, requireNotNull(listenerCells).size)

      var callbackService: ServiceState? = null
      var callbackCells: MutableList<CellInfo>? = null
      val callback = object : TelephonyCallback(), TelephonyCallback.ServiceStateListener, TelephonyCallback.CellInfoListener {
        override fun onServiceStateChanged(serviceState: ServiceState) { callbackService = serviceState }
        override fun onCellInfoChanged(cellInfo: MutableList<CellInfo>) { callbackCells = cellInfo }
      }
      tm.registerTelephonyCallback(context.mainExecutor, callback)
      waitFor("callback initial service") { callbackService != null }
      waitFor("callback initial cells") { callbackCells != null }
      assertEquals(requireNotNull(tm.serviceState).state, requireNotNull(callbackService).state)
      assertEquals(tm.allCellInfo!!.size, requireNotNull(callbackCells).size)
      tm.unregisterTelephonyCallback(callback)

      var updatedCells: MutableList<CellInfo>? = null
      var updateError: Throwable? = null
      val direct = Executor { it.run() }
      tm.requestCellInfoUpdate(direct, object : TelephonyManager.CellInfoCallback() {
        override fun onCellInfo(cellInfo: MutableList<CellInfo>) { updatedCells = cellInfo }
        override fun onError(errorCode: Int, detail: Throwable?) { updateError = detail ?: RuntimeException("error $errorCode") }
      })
      assertNull(updateError)
      assertEquals(tm.allCellInfo!!.size, requireNotNull(updatedCells).size)

      var unknownServiceCalls = 0
      val unknownListener = object : PhoneStateListener(Executor { it.run() }) {
        override fun onServiceStateChanged(serviceState: ServiceState?) { unknownServiceCalls++ }
      }
      unknownSub.listen(unknownListener, PhoneStateListener.LISTEN_SERVICE_STATE)
      var unknownCallbackCalls = 0
      val unknownCallback = object : TelephonyCallback(), TelephonyCallback.ServiceStateListener {
        override fun onServiceStateChanged(serviceState: ServiceState) { unknownCallbackCalls++ }
      }
      unknownSub.registerTelephonyCallback(Executor { it.run() }, unknownCallback)
      assertEquals("unknown subscription listener gets no subscription 1 state", 0, unknownServiceCalls)
      assertEquals("unknown subscription callback gets no subscription 1 state", 0, unknownCallbackCalls)
      unknownSub.listen(unknownListener, PhoneStateListener.LISTEN_NONE)
      unknownSub.unregisterTelephonyCallback(unknownCallback)

      if (Build.FINGERPRINT == "robolectric") {
        var directListenerCalls = 0
        var directListener: PhoneStateListener? = null
        val unregisteringListener = object : PhoneStateListener(Executor { it.run() }) {
          override fun onServiceStateChanged(serviceState: ServiceState?) {
            directListenerCalls++
            directListener?.let { tm.listen(it, PhoneStateListener.LISTEN_NONE) }
          }
        }
        directListener = unregisteringListener
        tm.listen(unregisteringListener, PhoneStateListener.LISTEN_SERVICE_STATE)
        assertEquals("listener initial callback runs once", 1, directListenerCalls)
        var directCallbackCalls = 0
        var directCallback: TelephonyCallback? = null
        val unregisteringCallback = object : TelephonyCallback(), TelephonyCallback.ServiceStateListener {
          override fun onServiceStateChanged(serviceState: ServiceState) {
            directCallbackCalls++
            directCallback?.let { tm.unregisterTelephonyCallback(it) }
          }
        }
        directCallback = unregisteringCallback
        tm.registerTelephonyCallback(Executor { it.run() }, unregisteringCallback)
        assertEquals("callback initial callback runs once", 1, directCallbackCalls)
        val failingCallback = object : TelephonyCallback(), TelephonyCallback.ServiceStateListener {
          override fun onServiceStateChanged(serviceState: ServiceState) { throw IllegalStateException("boom") }
        }
        val thrown = assertThrows(IllegalStateException::class.java) {
          tm.registerTelephonyCallback(Executor { it.run() }, failingCallback)
        }
        assertEquals("boom", thrown.message)
        tm.unregisterTelephonyCallback(failingCallback)
        try {
          shell("apksim network offline")
          assertEquals("unregistered listener stays unregistered", 1, directListenerCalls)
          assertEquals("unregistered callback stays unregistered", 1, directCallbackCalls)
        } finally {
          shell("apksim network online")
        }
      }
    } finally {
      ensureRevoked(Manifest.permission.ACCESS_FINE_LOCATION)
      ensureRevoked(Manifest.permission.READ_PHONE_NUMBERS)
      ensureRevoked(privileged)
      ensureRevoked(Manifest.permission.READ_PHONE_STATE)
    }
  }

  @Test
  @Suppress("DEPRECATION")
  fun airplaneModePowersTelephonyOffAndBack() {
    assumeTrue("the default SIM profile", args.getString("noSim") != "true")
    assumeTrue("apksim's network command", Build.FINGERPRINT == "robolectric")
    try {
      ensureGranted(Manifest.permission.READ_PHONE_STATE)
      ensureGranted(Manifest.permission.READ_PHONE_NUMBERS)
      ensureGranted(Manifest.permission.ACCESS_FINE_LOCATION)
      val tm = tm
      val onlineNetwork = tm.networkType
      assertTrue(onlineNetwork == TelephonyManager.NETWORK_TYPE_LTE || onlineNetwork == TelephonyManager.NETWORK_TYPE_NR)
      assertEquals(ServiceState.STATE_IN_SERVICE, requireNotNull(tm.serviceState).state)
      assertEquals(1, tm.allCellInfo!!.size)
      val callbackExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "phone-callback") }
      var listenerService: ServiceState? = null
      var listenerCells: MutableList<CellInfo>? = null
      var listenerSignal: SignalStrength? = null
      val listenerInitialThread = AtomicReference<String?>()
      val listenerOfflineThread = AtomicReference<String?>()
      val callbackInitialThread = AtomicReference<String?>()
      val callbackOfflineThread = AtomicReference<String?>()
      val listener = object : PhoneStateListener(callbackExecutor) {
        override fun onServiceStateChanged(serviceState: ServiceState?) {
          listenerService = serviceState
          when (serviceState?.state) {
            ServiceState.STATE_IN_SERVICE -> listenerInitialThread.set(Thread.currentThread().name)
            ServiceState.STATE_POWER_OFF -> listenerOfflineThread.set(Thread.currentThread().name)
          }
        }
        override fun onCellInfoChanged(cellInfo: MutableList<CellInfo>?) { listenerCells = cellInfo }
        override fun onSignalStrengthsChanged(signalStrength: SignalStrength?) { listenerSignal = signalStrength }
      }
      var callbackService: ServiceState? = null
      var callbackCells: MutableList<CellInfo>? = null
      var callbackSignal: SignalStrength? = null
      val callback = object : TelephonyCallback(), TelephonyCallback.ServiceStateListener,
          TelephonyCallback.CellInfoListener, TelephonyCallback.SignalStrengthsListener {
        override fun onServiceStateChanged(serviceState: ServiceState) {
          callbackService = serviceState
          when (serviceState.state) {
            ServiceState.STATE_IN_SERVICE -> callbackInitialThread.set(Thread.currentThread().name)
            ServiceState.STATE_POWER_OFF -> callbackOfflineThread.set(Thread.currentThread().name)
          }
        }
        override fun onCellInfoChanged(cellInfo: MutableList<CellInfo>) { callbackCells = cellInfo }
        override fun onSignalStrengthsChanged(signalStrength: SignalStrength) { callbackSignal = signalStrength }
      }
      tm.listen(listener, PhoneStateListener.LISTEN_SERVICE_STATE or PhoneStateListener.LISTEN_CELL_INFO or
          PhoneStateListener.LISTEN_SIGNAL_STRENGTHS)
      tm.registerTelephonyCallback(callbackExecutor, callback)
      try {
        waitFor("listener initial IN_SERVICE") { listenerService?.state == ServiceState.STATE_IN_SERVICE }
        waitFor("callback initial IN_SERVICE") { callbackService?.state == ServiceState.STATE_IN_SERVICE }
        waitFor("listener initial cells") { listenerCells?.size == 1 }
        waitFor("callback initial cells") { callbackCells?.size == 1 }
        waitFor("listener initial signal") { listenerSignal?.cellSignalStrengths?.size == 1 }
        waitFor("callback initial signal") { callbackSignal?.cellSignalStrengths?.size == 1 }
        assertEquals("initial listener dispatches on its executor", "phone-callback", listenerInitialThread.get())
        assertEquals("initial callback dispatches on its executor", "phone-callback", callbackInitialThread.get())
        shell("apksim network offline")
        try {
          val state = requireNotNull(tm.serviceState)
          fun stateCall(name: String): Any? = ServiceState::class.java.getMethod(name).invoke(state)
          assertEquals(ServiceState.STATE_POWER_OFF, state.state)
          assertEquals(ServiceState.STATE_POWER_OFF, stateCall("getVoiceRegState"))
          assertEquals(ServiceState.STATE_POWER_OFF, stateCall("getDataRegState"))
          assertEquals(TelephonyManager.NETWORK_TYPE_UNKNOWN, stateCall("getDataNetworkType"))
          assertEquals(TelephonyManager.NETWORK_TYPE_UNKNOWN, stateCall("getVoiceNetworkType"))
          assertEquals(TelephonyManager.NETWORK_TYPE_UNKNOWN, tm.networkType)
          assertEquals(TelephonyManager.NETWORK_TYPE_UNKNOWN, tm.dataNetworkType)
          assertEquals(TelephonyManager.NETWORK_TYPE_UNKNOWN, tm.voiceNetworkType)
          assertTrue("airplane mode has no cell", tm.allCellInfo!!.isEmpty())
          assertTrue("airplane mode has no signal", requireNotNull(tm.signalStrength).cellSignalStrengths.isEmpty())
          waitFor("listener POWER_OFF") { listenerService?.state == ServiceState.STATE_POWER_OFF }
          waitFor("callback POWER_OFF") { callbackService?.state == ServiceState.STATE_POWER_OFF }
          assertEquals("listener dispatches on its executor", "phone-callback", listenerOfflineThread.get())
          assertEquals("callback dispatches on its executor", "phone-callback", callbackOfflineThread.get())
          assertTrue("listener sees no cell", requireNotNull(listenerCells).isEmpty())
          assertTrue("callback sees no cell", requireNotNull(callbackCells).isEmpty())
          assertTrue("listener sees no signal", requireNotNull(listenerSignal).cellSignalStrengths.isEmpty())
          assertTrue("callback sees no signal", requireNotNull(callbackSignal).cellSignalStrengths.isEmpty())
          var updatedCells: MutableList<CellInfo>? = null
          tm.requestCellInfoUpdate(Executor { it.run() }, object : TelephonyManager.CellInfoCallback() {
            override fun onCellInfo(cellInfo: MutableList<CellInfo>) { updatedCells = cellInfo }
          })
          assertTrue("airplane mode returns no updated cells", requireNotNull(updatedCells).isEmpty())
          assertEquals(TelephonyManager.SIM_STATE_READY, tm.simState)
        } finally {
          shell("apksim network online")
        }
        waitFor("listener back IN_SERVICE") { listenerService?.state == ServiceState.STATE_IN_SERVICE }
        waitFor("callback back IN_SERVICE") { callbackService?.state == ServiceState.STATE_IN_SERVICE }
        assertEquals(1, requireNotNull(listenerCells).size)
        assertEquals(1, requireNotNull(callbackCells).size)
        assertEquals(1, requireNotNull(listenerSignal).cellSignalStrengths.size)
        assertEquals(1, requireNotNull(callbackSignal).cellSignalStrengths.size)
        assertEquals(ServiceState.STATE_IN_SERVICE, requireNotNull(tm.serviceState).state)
        assertEquals(onlineNetwork, tm.networkType)
        assertEquals(1, tm.allCellInfo!!.size)
      } finally {
        tm.listen(listener, PhoneStateListener.LISTEN_NONE)
        tm.unregisterTelephonyCallback(callback)
        callbackExecutor.shutdownNow()
      }
    } finally {
      ensureRevoked(Manifest.permission.ACCESS_FINE_LOCATION)
      ensureRevoked(Manifest.permission.READ_PHONE_NUMBERS)
      ensureRevoked(Manifest.permission.READ_PHONE_STATE)
    }
  }

  @Test
  fun explicitValuesGivenAtLaunchAreRead() {
    val expectedImei = args.getString("expectedImei")
    assumeTrue("run with -e expectedImei and --phone imei=...", expectedImei != null)
    try {
      ensureGranted(Manifest.permission.READ_PHONE_STATE)
      ensureGranted(privileged)
      ensureGranted(Manifest.permission.READ_PHONE_NUMBERS)
      ensureGranted(Manifest.permission.ACCESS_FINE_LOCATION)
      val tm = tm
      assertEquals(expectedImei, tm.imei)
      assertEquals(args.getString("expectedSubscriberId"), tm.subscriberId)
      assertEquals(args.getString("expectedSimOperator"), tm.simOperator)
      assertEquals(args.getString("expectedSimOperatorName"), tm.simOperatorName)
      assertEquals(args.getString("expectedSimCountryIso"), tm.simCountryIso)
      assertEquals(args.getString("expectedPhoneNumber"), tm.line1Number)
      if (args.getString("expectedNetworkType") == "nr") {
        assertEquals(TelephonyManager.NETWORK_TYPE_NR, tm.networkType)
        assertTrue(tm.allCellInfo!!.first() is CellInfoNr)
      }
    } finally {
      ensureRevoked(Manifest.permission.ACCESS_FINE_LOCATION)
      ensureRevoked(Manifest.permission.READ_PHONE_NUMBERS)
      ensureRevoked(privileged)
      ensureRevoked(Manifest.permission.READ_PHONE_STATE)
    }
  }

  @Test
  @Suppress("DEPRECATION")
  fun noSimLaunchAnswersAsAPhoneWithoutSim() {
    assumeTrue("run with -e noSim true and --no-sim", args.getString("noSim") == "true")
    try {
      ensureGranted(Manifest.permission.READ_PHONE_STATE)
      ensureGranted(privileged)
      ensureGranted(Manifest.permission.READ_PHONE_NUMBERS)
      ensureGranted(Manifest.permission.ACCESS_FINE_LOCATION)
      val tm = tm
      assertEquals(TelephonyManager.SIM_STATE_ABSENT, tm.simState)
      assertFalse(tm.hasIccCard())
      assertEquals("", tm.simOperator)
      assertEquals("", tm.simOperatorName)
      assertEquals("", tm.simCountryIso)
      assertEquals("", tm.networkOperator)
      assertEquals("", tm.networkOperatorName)
      assertEquals("", tm.networkCountryIso)
      assertNull(tm.subscriberId)
      assertNull(tm.simSerialNumber)
      assertNull(tm.line1Number)
      assertNull(tm.meid)
      assertTrue("no SIM still has a device IMEI: ${tm.imei}", tm.imei.matches(Regex("[0-9]{15}")) && luhnValid(tm.imei))
      assertEquals(ServiceState.STATE_OUT_OF_SERVICE, requireNotNull(tm.serviceState).state)
      val scoped = requireNotNull(tm.createForSubscriptionId(1))
      assertNull(scoped.subscriberId)
      assertNull(scoped.simSerialNumber)
      assertNull(scoped.line1Number)
      assertEquals(ServiceState.STATE_OUT_OF_SERVICE, requireNotNull(scoped.serviceState).state)
      assertTrue(scoped.allCellInfo!!.isEmpty())
      if (Build.FINGERPRINT == "robolectric") {
        shell("apksim network offline")
        try {
          val offline = requireNotNull(tm.serviceState)
          fun stateCall(name: String): Any? = ServiceState::class.java.getMethod(name).invoke(offline)
          assertEquals(ServiceState.STATE_POWER_OFF, offline.state)
          assertEquals(ServiceState.STATE_POWER_OFF, stateCall("getVoiceRegState"))
          assertEquals(ServiceState.STATE_POWER_OFF, stateCall("getDataRegState"))
          assertEquals(ServiceState.STATE_POWER_OFF, requireNotNull(scoped.serviceState).state)
        } finally {
          shell("apksim network online")
        }
        assertEquals(ServiceState.STATE_OUT_OF_SERVICE, requireNotNull(tm.serviceState).state)
      }
      requireNotNull(tm.createForSubscriptionId(99))
      assertEquals(TelephonyManager.NETWORK_TYPE_UNKNOWN, tm.networkType)
      assertEquals(TelephonyManager.NETWORK_TYPE_UNKNOWN, tm.dataNetworkType)
      assertNotNull(tm.signalStrength)
      assertTrue(tm.allCellInfo!!.isEmpty())
      val sm = context.getSystemService(SubscriptionManager::class.java)
      assertTrue(sm.activeSubscriptionInfoList.isNullOrEmpty())
      assertFalse(sm.isActiveSubscriptionId(1))
      assertEquals(SubscriptionManager.INVALID_SUBSCRIPTION_ID, SubscriptionManager.getDefaultSubscriptionId())
      val sticky = context.registerReceiver(null, IntentFilter("android.intent.action.SIM_STATE_CHANGED"))
      assertNotNull(sticky)
      assertEquals("ABSENT", sticky!!.getStringExtra("ss"))
      assertEquals(-1, sticky.getIntExtra("android.telephony.extra.SUBSCRIPTION_INDEX", 0))
      assertNull(sticky.getStringExtra("iccId"))
      assertEquals("ABSENT", shell("getprop gsm.sim.state"))
      assertTrue(shell("getprop gsm.sim.operator.numeric").isEmpty())
    } finally {
      ensureRevoked(Manifest.permission.ACCESS_FINE_LOCATION)
      ensureRevoked(Manifest.permission.READ_PHONE_NUMBERS)
      ensureRevoked(privileged)
      ensureRevoked(Manifest.permission.READ_PHONE_STATE)
    }
  }
}
