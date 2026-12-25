package dev.apksim.composeapp

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.telephony.CellInfo
import android.telephony.CellInfoLte
import android.telephony.CellInfoNr
import android.telephony.ServiceState
import android.telephony.SignalStrength
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import android.util.Log

/**
 * What an app can read of the simulated phone, logged as one `key=value;...` line under PhoneProbe for
 * scripts/phone-identity-check.py. Every getter catches its own SecurityException, so the same probe runs with and
 * without READ_PHONE_STATE / READ_PHONE_NUMBERS.
 */
@SuppressLint("HardwareIds", "MissingPermission", "Deprecation")
object PhoneProbe {
  private fun value(block: () -> Any?): String = try {
    when (val v = block()) {
      null -> "null"
      is Boolean, is Number -> v.toString()
      else -> v.toString().replace(';', ',').replace('\n', ' ')
    }
  } catch (e: SecurityException) {
    "EX:SecurityException"
  } catch (e: Throwable) {
    "EX:" + e.javaClass.simpleName
  }

  @SuppressLint("PrivateApi")
  private fun property(name: String): String = try {
    val get = Class.forName("android.os.SystemProperties").getMethod("get", String::class.java)
    (get.invoke(null, name) as? String) ?: ""
  } catch (e: Throwable) {
    "EX:" + e.javaClass.simpleName
  }

  fun describe(ctx: Context): String {
    val tm = ctx.getSystemService(TelephonyManager::class.java)
    val sm = ctx.getSystemService(SubscriptionManager::class.java)
    val out = LinkedHashMap<String, String>()
    fun put(k: String, v: String) { out[k] = v }
    put("perm.readPhoneState", if (ctx.checkSelfPermission(android.Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED) "granted" else "denied")
    put("perm.readPhoneNumbers", if (ctx.checkSelfPermission(android.Manifest.permission.READ_PHONE_NUMBERS) == PackageManager.PERMISSION_GRANTED) "granted" else "denied")
    put("imei", value { tm.imei })
    put("imeiSlot0", value { tm.getImei(0) })
    put("deviceId", value { tm.deviceId })
    put("meid", value { tm.meid })
    put("deviceSoftwareVersion", value { tm.deviceSoftwareVersion })
    put("primaryImei", value { tm.primaryImei })
    put("subscriberId", value { tm.subscriberId })
    put("simSerialNumber", value { tm.simSerialNumber })
    put("line1Number", value { tm.line1Number })
    put("simOperator", value { tm.simOperator })
    put("simOperatorName", value { tm.simOperatorName })
    put("simCountryIso", value { tm.simCountryIso })
    put("networkOperator", value { tm.networkOperator })
    put("networkOperatorName", value { tm.networkOperatorName })
    put("networkCountryIso", value { tm.networkCountryIso })
    put("simState", value { tm.simState })
    put("phoneType", value { tm.phoneType })
    put("phoneCount", value { tm.phoneCount })
    put("networkType", value { tm.networkType })
    put("dataNetworkType", value { tm.dataNetworkType })
    put("voiceNetworkType", value { tm.voiceNetworkType })
    put("isNetworkRoaming", value { tm.isNetworkRoaming })
    put("hasIccCard", value { tm.hasIccCard() })
    put("signal", value {
      val ss: SignalStrength = tm.signalStrength ?: return@value "null"
      "level=${ss.level},strong=${ss.cellSignalStrengths.firstOrNull()?.dbm ?: "none"},count=${ss.cellSignalStrengths.size}"
    })
    put("cellInfo", value {
      val list: List<CellInfo> = tm.allCellInfo ?: return@value "null"
      val c = list.firstOrNull() ?: return@value "empty"
      val type = when (c) { is CellInfoLte -> "lte"; is CellInfoNr -> "nr"; else -> c.javaClass.simpleName }
      val id = when (c) {
        is CellInfoLte -> "${c.cellIdentity.mccString},${c.cellIdentity.mncString},${c.cellIdentity.operatorAlphaLong}"
        is CellInfoNr -> {
          val id = c.cellIdentity as android.telephony.CellIdentityNr
          "${id.mccString},${id.mncString},${id.operatorAlphaLong}"
        }
        else -> ",,"
      }
      val dbm = c.cellSignalStrength.dbm
      val level = c.cellSignalStrength.level
      "count=${list.size},type=$type,id=$id,registered=${c.isRegistered},dbm=$dbm,level=$level"
    })
    put("serviceState", value {
      val s: ServiceState = tm.serviceState ?: return@value "null"
      fun call(name: String) = try { ServiceState::class.java.getMethod(name).invoke(s) } catch (e: Throwable) { "?" }
      "state=${s.state},voice=${call("getVoiceRegState")},data=${call("getDataRegState")},roaming=${s.roaming}," +
          "operator=${s.operatorAlphaLong},${s.operatorAlphaShort},${s.operatorNumeric}," +
          "network=${call("getDataNetworkType")},${call("getVoiceNetworkType")}"
    })
    put("subscription", value {
      val list = sm.activeSubscriptionInfoList ?: return@value "null"
      val first = list.firstOrNull() ?: return@value "list=0"
      "list=${list.size},max=${sm.activeSubscriptionInfoCountMax},id=${first.subscriptionId},slot=${first.simSlotIndex}," +
          "iccid=${first.iccId},carrier=${first.carrierName},display=${first.displayName},number=${first.number}," +
          "operator=${first.mccString}-${first.mncString},iso=${first.countryIso},roaming=${first.dataRoaming}"
    })
    put("subscriptionCount", value { sm.activeSubscriptionInfoCount })
    put("defaultSub", value { SubscriptionManager.getDefaultSubscriptionId() })
    put("defaultData", value { SubscriptionManager.getDefaultDataSubscriptionId() })
    put("defaultSms", value { SubscriptionManager.getDefaultSmsSubscriptionId() })
    put("defaultVoice", value { SubscriptionManager.getDefaultVoiceSubscriptionId() })
    put("activeData", value { SubscriptionManager.getActiveDataSubscriptionId() })
    put("slotOf1", value { SubscriptionManager.getSlotIndex(1) })
    put("phoneOf1", value {
      try { SubscriptionManager::class.java.getMethod("getPhoneId", Int::class.javaPrimitiveType).invoke(null, 1) } catch (e: Throwable) { "EX:" + e.javaClass.simpleName }
    })
    put("subOfSlot0", value { SubscriptionManager.getSubscriptionId(0) })
    put("smsSub", value { ctx.getSystemService(android.telephony.SmsManager::class.java).subscriptionId })
    put("stickySim", value {
      val i = ctx.registerReceiver(null, IntentFilter("android.intent.action.SIM_STATE_CHANGED")) ?: return@value "null"
      "ss=${i.getStringExtra("ss")},slot=${i.getIntExtra("android.telephony.extra.SLOT_INDEX", -99)}," +
          "sub=${i.getIntExtra("android.telephony.extra.SUBSCRIPTION_INDEX", -99)}," +
          "state=${i.getStringExtra("android.telephony.extra.SIM_STATE")},icc=${i.getStringExtra("iccId")},phone=${i.getStringExtra("phoneName")}"
    })
    for (key in listOf("gsm.sim.state", "gsm.sim.operator.numeric", "gsm.sim.operator.alpha", "gsm.sim.operator.iso-country",
        "gsm.operator.numeric", "gsm.operator.alpha", "gsm.operator.iso-country", "gsm.operator.isroaming",
        "gsm.network.type", "gsm.current.phone-type", "persist.radio.multisim.config")) {
      put("prop.$key", property(key))
    }
    return out.entries.joinToString(";") { (k, v) -> "$k=$v" }
  }
}

class PhoneProbeActivity : Activity() {
  override fun onCreate(state: Bundle?) {
    super.onCreate(state)
    Log.i("PhoneProbe", PhoneProbe.describe(this))
    finish()
  }
}
