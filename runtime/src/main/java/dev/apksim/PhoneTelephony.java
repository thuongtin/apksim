package dev.apksim;

import android.telephony.CellInfo;
import android.telephony.CellInfoLte;
import android.telephony.CellInfoNr;
import android.telephony.CellSignalStrengthLte;
import android.telephony.CellSignalStrengthNr;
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
 * these classes.
 */
final class PhoneTelephony {
  private PhoneTelephony() {}

  private static volatile PhoneProfile cached;
  private static volatile SubscriptionInfo subscription;
  private static volatile List<CellInfo> cells;
  private static volatile SignalStrength signal;

  private static void sync(PhoneProfile p) {
    if (cached != p) {
      cached = p;
      subscription = null;
      cells = null;
      signal = null;
    }
  }

  static List<SubscriptionInfo> subscriptions(PhoneProfile p) {
    if (p == null || !p.sim) return Collections.emptyList();
    return List.of(subscription(p));
  }

  static SubscriptionInfo subscription(PhoneProfile p) {
    sync(p);
    if (subscription == null) {
      subscription = new SubscriptionInfo.Builder()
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
    return subscription;
  }

  static List<CellInfo> cells(PhoneProfile p) {
    sync(p);
    if (!p.sim) return Collections.emptyList();
    if (cells == null) cells = List.of(cell(p));
    return cells;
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
    sync(p);
    if (!p.sim) return null;
    if (signal == null) {
      CellInfo c = cells(p).get(0);
      signal = SignalStrengthBuilder.newBuilder().setCellSignalStrengths(List.of(c.getCellSignalStrength())).build();
    }
    return signal;
  }

  static ServiceState serviceState(PhoneProfile p) {
    if (!p.sim) {
      ServiceState out = new ServiceState();
      out.setStateOutOfService();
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
    return s;
  }
}
