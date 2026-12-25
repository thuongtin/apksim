package dev.apksim;

import android.telephony.CellInfo;
import android.telephony.CellInfoLte;
import android.telephony.CellInfoNr;
import android.telephony.ServiceState;
import android.telephony.SignalStrength;
import android.telephony.SubscriptionInfo;
import android.telephony.SubscriptionManager;
import android.telephony.TelephonyManager;
import java.util.Collections;
import java.util.List;
import org.robolectric.shadows.CellIdentityLteBuilder;
import org.robolectric.shadows.CellIdentityNrBuilder;
import org.robolectric.shadows.CellInfoLteBuilder;
import org.robolectric.shadows.CellInfoNrBuilder;
import org.robolectric.shadows.CellSignalStrengthLteBuilder;
import org.robolectric.shadows.CellSignalStrengthNrBuilder;
import org.robolectric.shadows.SignalStrengthBuilder;

/**
 * Android telephony objects for a {@link PhoneProfile}: its subscription, cell and signal strength, and its service
 * state. Built lazily, when an app asks for one, so a launch that never asks the telephony service loads none of
 * these classes. The lazily built objects are guarded by one lock so invalidating them for a new profile cannot race
 * with another thread building them.
 */
final class PhoneTelephony {
  private PhoneTelephony() {}

  private static final Object LOCK = new Object();
  private static PhoneProfile cached;
  private static SubscriptionInfo fullSubscription;
  private static List<CellInfo> fullCells;
  private static SignalStrength fullSignal;

  /** Whether the device's network is offline (airplane mode or both radios off). */
  static boolean offline() {
    return dev.apksim.net.Net.offline();
  }

  private static void syncLocked(PhoneProfile p) {
    if (cached != p) {
      cached = p;
      fullSubscription = null;
      fullCells = null;
      fullSignal = null;
    }
  }

  /** The full subscription for internal use, or one with identifiers removed for an app without their permissions. */
  private static SubscriptionInfo subscription(PhoneProfile p, boolean identifiers, boolean number) {
    SubscriptionInfo full;
    synchronized (LOCK) {
      syncLocked(p);
      if (fullSubscription == null) fullSubscription = buildSubscription(p);
      full = fullSubscription;
    }
    if (identifiers && number) return full;
    SubscriptionInfo.Builder filtered = new SubscriptionInfo.Builder(full);
    if (!identifiers) filtered.setIccId("");
    if (!number) filtered.setNumber("");
    return filtered.build();
  }

  /** One subscription for a caller that already holds READ_PHONE_STATE, filtered by its other permissions. */
  static SubscriptionInfo subscriptionForCaller(PhoneProfile p, boolean identifiers, boolean number) {
    return subscription(p, identifiers, number);
  }

  /** The list a caller may see: empty without READ_PHONE_STATE, the one profile subscription with it. */
  static List<SubscriptionInfo> subscriptionsForCaller(PhoneProfile p, boolean identifiers, boolean number) {
    if (p == null || !p.sim || !PermissionGuards.granted(android.Manifest.permission.READ_PHONE_STATE)) {
      return Collections.emptyList();
    }
    return List.of(subscription(p, identifiers, number));
  }

  private static SubscriptionInfo buildSubscription(PhoneProfile p) {
    return new SubscriptionInfo.Builder()
        .setId(1)
        .setIccId(p.iccid)
        .setSimSlotIndex(0)
        .setDisplayName(p.simOperatorName)
        .setCarrierName(p.simOperatorName)
        .setCarrierId(p.carrierId)
        .setNumber(p.phoneNumber)
        .setDataRoaming(0)
        .setMcc(p.mccString())
        .setMnc(p.mncString())
        .setCountryIso(p.simCountryIso)
        .setDisplayNameSource(SubscriptionManager.NAME_SOURCE_SIM_SPN)
        .build();
  }

  static List<CellInfo> cells(PhoneProfile p) {
    if (p == null || !p.sim || offline()) return Collections.emptyList();
    synchronized (LOCK) {
      syncLocked(p);
      if (fullCells == null) fullCells = List.of(cell(p));
      return fullCells;
    }
  }

  private static CellInfo cell(PhoneProfile p) {
    long now = android.os.SystemClock.elapsedRealtimeNanos();
    if (p.networkType.equals("nr")) {
      var id = CellIdentityNrBuilder.newBuilder()
          .setMcc(p.mccString()).setMnc(p.mncString())
          .setNci(((long) (p.signalDbm & 0xffff) << 16) | (p.carrierId & 0xffff))
          .setPci(p.carrierId % 1008)
          .setTac(p.carrierId % 65536)
          .setNrarfcn(627264)
          .setBands(new int[] {78})
          .setLongOperatorName(p.networkOperatorName)
          .setShortOperatorName(p.networkOperatorName)
          .build();
      var sig = CellSignalStrengthNrBuilder.newBuilder()
          .setSsRsrp(p.signalDbm)
          .setSsRsrq(-10)
          .setSsSinr(15)
          .setCsiRsrp(p.signalDbm)
          .setCsiRsrq(-10)
          .setCsiSinr(15)
          .build();
      return CellInfoNrBuilder.newBuilder()
          .setRegistered(true)
          .setCellConnectionStatus(CellInfo.CONNECTION_PRIMARY_SERVING)
          .setTimeStampNanos(now)
          .setCellIdentity(id)
          .setCellSignalStrength(sig)
          .build();
    }
    var id = CellIdentityLteBuilder.newBuilder()
        .setMcc(p.mccString()).setMnc(p.mncString())
        .setCi(((p.carrierId & 0xffff) << 8) | (p.signalDbm & 0xff))
        .setPci(p.carrierId % 504)
        .setTac(p.carrierId % 65536)
        .setEarfcn(6300)
        .setBands(new int[] {3, 7, 20})
        .setBandwidth(10000)
        .setLongOperatorName(p.networkOperatorName)
        .setShortOperatorName(p.networkOperatorName)
        .build();
    var sig = CellSignalStrengthLteBuilder.newBuilder()
        .setRssi(Math.max(-113, p.signalDbm + 20))
        .setRsrp(p.signalDbm)
        .setRsrq(-10)
        .setRssnr(12)
        .setCqiTableIndex(1)
        .setCqi(12)
        .setTimingAdvance(0)
        .build();
    return CellInfoLteBuilder.newBuilder()
        .setRegistered(true)
        .setCellConnectionStatus(CellInfo.CONNECTION_PRIMARY_SERVING)
        .setTimeStampNanos(now)
        .setCellIdentity(id)
        .setCellSignalStrength(sig)
        .build();
  }

  static SignalStrength signal(PhoneProfile p) {
    if (p == null || !p.sim) return null;
    if (offline()) return new SignalStrength();
    synchronized (LOCK) {
      syncLocked(p);
      if (fullSignal == null) {
        if (fullCells == null) fullCells = List.of(cell(p));
        fullSignal = SignalStrengthBuilder.newBuilder().setCellSignalStrengths(List.of(fullCells.get(0).getCellSignalStrength())).build();
      }
      return fullSignal;
    }
  }

  static ServiceState serviceState(PhoneProfile p) {
    if (!p.sim) {
      ServiceState out = new ServiceState();
      out.setStateOutOfService();
      return out;
    }
    if (offline()) {
      ServiceState out = new ServiceState();
      out.setState(ServiceState.STATE_POWER_OFF);
      out.setVoiceRegState(ServiceState.STATE_POWER_OFF);
      out.setDataRegState(ServiceState.STATE_POWER_OFF);
      out.setRoaming(false);
      out.setVoiceRoaming(false);
      out.setDataRoaming(false);
      out.setRilVoiceRadioTechnology(ServiceState.RIL_RADIO_TECHNOLOGY_UNKNOWN);
      out.setRilDataRadioTechnology(ServiceState.RIL_RADIO_TECHNOLOGY_UNKNOWN);
      return out;
    }
    ServiceState s = new ServiceState();
    s.setState(ServiceState.STATE_IN_SERVICE);
    s.setVoiceRegState(ServiceState.STATE_IN_SERVICE);
    s.setDataRegState(ServiceState.STATE_IN_SERVICE);
    s.setOperatorName(p.networkOperatorName, p.networkOperatorName, p.networkOperator);
    s.setRoaming(false);
    s.setVoiceRoaming(false);
    s.setDataRoaming(false);
    s.setIsManualSelection(false);
    int tech = p.networkType.equals("nr")
        ? ServiceState.RIL_RADIO_TECHNOLOGY_NR : ServiceState.RIL_RADIO_TECHNOLOGY_LTE;
    s.setRilVoiceRadioTechnology(tech);
    s.setRilDataRadioTechnology(tech);
    s.setChannelNumber(p.networkType.equals("nr") ? 627264 : 6300);
    return s;
  }
}
