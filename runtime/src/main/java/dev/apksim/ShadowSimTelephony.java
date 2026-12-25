package dev.apksim;

import android.Manifest;
import android.net.Uri;
import android.os.Bundle;
import android.telecom.PhoneAccount;
import android.telecom.PhoneAccountHandle;
import android.telecom.TelecomManager;
import android.telephony.CarrierConfigManager;
import android.telephony.CellInfo;
import android.telephony.CellLocation;
import android.telephony.PhoneStateListener;
import android.telephony.ServiceState;
import android.telephony.SignalStrength;
import android.telephony.SubscriptionInfo;
import android.telephony.SubscriptionManager;
import android.telephony.TelephonyCallback;
import android.telephony.TelephonyDisplayInfo;
import android.telephony.TelephonyManager;
import android.telephony.UiccCardInfo;
import android.telephony.emergency.EmergencyNumber;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.shadows.ShadowCarrierConfigManager;
import org.robolectric.shadows.ShadowSubscriptionManager;
import org.robolectric.shadows.ShadowTelecomManager;
import org.robolectric.shadows.ShadowTelephonyManager;
import org.robolectric.util.ReflectionHelpers;

/**
 * Keeps TelephonyManager and SubscriptionManager consistent with the simulated {@link PhoneProfile}: one READY SIM
 * unless launched without one (then ABSENT, out of service and empty), matching identifiers, carrier, service state,
 * cell, signal and subscription, with a device's READ_PHONE_STATE / READ_PHONE_NUMBERS / READ_BASIC_PHONE_STATE
 * checks (per getter, never through Robolectric's shared flag). TelecomManager keeps its no-SIM behaviour.
 */
public final class ShadowSimTelephony {
  private ShadowSimTelephony() {}

  private record ListenerEntry(WeakReference<PhoneStateListener> listener, int events, Executor executor) {}

  private record CallbackEntry(WeakReference<Object> callback, Executor executor) {}

  private static final Object REGISTRY_LOCK = new Object();
  private static final List<ListenerEntry> LISTENERS = new ArrayList<>();
  private static final List<CallbackEntry> CALLBACKS = new ArrayList<>();
  private static final ThreadLocal<Executor> REGISTERING_EXECUTOR = new ThreadLocal<>();

  private static boolean hasSub(int subId, PhoneProfile p) {
    return p.sim && (subId == 1 || subId == SubscriptionManager.DEFAULT_SUBSCRIPTION_ID);
  }

  static void rememberListener(PhoneStateListener listener, int events) {
    Executor executor = listenerExecutor(listener);
    synchronized (REGISTRY_LOCK) {
      forgetListenerLocked(listener);
      LISTENERS.add(new ListenerEntry(new WeakReference<>(listener), events, executor));
    }
  }

  private static Executor listenerExecutor(PhoneStateListener listener) {
    try {
      Object callback = ReflectionHelpers.getField(listener, "callback");
      if (callback != null) {
        Object executor = ReflectionHelpers.getField(callback, "mExecutor");
        if (executor instanceof Executor e) return e;
      }
    } catch (RuntimeException e) {
      // A listener without a readable dispatcher falls back to direct delivery.
    }
    return null;
  }

  private static void forgetListenerLocked(PhoneStateListener listener) {
    LISTENERS.removeIf(e -> {
      PhoneStateListener l = e.listener().get();
      return l == null || l == listener;
    });
  }

  static void forgetListener(PhoneStateListener listener) {
    synchronized (REGISTRY_LOCK) {
      forgetListenerLocked(listener);
    }
  }

  static void rememberCallback(Object callback, Executor executor) {
    synchronized (REGISTRY_LOCK) {
      forgetCallbackLocked(callback);
      CALLBACKS.add(new CallbackEntry(new WeakReference<>(callback), executor));
    }
  }

  private static void forgetCallbackLocked(Object callback) {
    CALLBACKS.removeIf(e -> {
      Object c = e.callback().get();
      return c == null || c == callback;
    });
  }

  static void forgetCallback(Object callback) {
    synchronized (REGISTRY_LOCK) {
      forgetCallbackLocked(callback);
    }
  }

  /** Between tests (SimRunner.resetState, when this class was loaded). */
  static void reset() {
    synchronized (REGISTRY_LOCK) {
      LISTENERS.clear();
      CALLBACKS.clear();
    }
  }

  /** Delivers airplane-mode entry or recovery to listeners and callbacks registered before the transition. */
  static void publishPhoneState() {
    List<ListenerEntry> listeners;
    List<CallbackEntry> callbacks;
    synchronized (REGISTRY_LOCK) {
      LISTENERS.removeIf(e -> e.listener().get() == null);
      CALLBACKS.removeIf(e -> e.callback().get() == null);
      listeners = new ArrayList<>(LISTENERS);
      callbacks = new ArrayList<>(CALLBACKS);
    }
    PhoneProfile p = PhoneProfile.current();
    boolean read = PermissionGuards.granted(Manifest.permission.READ_PHONE_STATE);
    boolean cell = read && PermissionGuards.granted(Manifest.permission.ACCESS_FINE_LOCATION);
    ServiceState state = read ? PhoneTelephony.serviceState(p) : null;
    List<CellInfo> cells = cell ? PhoneTelephony.cells(p) : Collections.emptyList();
    SignalStrength strength = PhoneTelephony.signal(p);
    for (ListenerEntry entry : listeners) {
      PhoneStateListener listener = entry.listener().get();
      if (listener == null) continue;
      int events = entry.events();
      ServiceState deliveredState = state;
      List<CellInfo> deliveredCells = cells;
      SignalStrength deliveredStrength = strength;
      dispatch(entry.executor(), () -> {
        if (deliveredState != null && (events & PhoneStateListener.LISTEN_SERVICE_STATE) != 0) {
          listener.onServiceStateChanged(deliveredState);
        }
        if (cell && (events & PhoneStateListener.LISTEN_CELL_INFO) != 0) {
          listener.onCellInfoChanged(deliveredCells);
        }
        if (read && (events & PhoneStateListener.LISTEN_CELL_LOCATION) != 0) {
          listener.onCellLocationChanged(null);
        }
        if (deliveredStrength != null && (events & PhoneStateListener.LISTEN_SIGNAL_STRENGTHS) != 0) {
          listener.onSignalStrengthsChanged(deliveredStrength);
        }
      });
    }
    for (CallbackEntry entry : callbacks) {
      Object callback = entry.callback().get();
      if (callback == null) continue;
      ServiceState deliveredState = state;
      List<CellInfo> deliveredCells = cells;
      SignalStrength deliveredStrength = strength;
      dispatch(entry.executor(), () -> {
        if (deliveredState != null && callback instanceof TelephonyCallback.ServiceStateListener c) {
          c.onServiceStateChanged(deliveredState);
        }
        if (cell && callback instanceof TelephonyCallback.CellInfoListener c) c.onCellInfoChanged(deliveredCells);
        if (read && callback instanceof TelephonyCallback.CellLocationListener c) c.onCellLocationChanged(null);
        if (deliveredStrength != null && callback instanceof TelephonyCallback.SignalStrengthsListener c) {
          c.onSignalStrengthsChanged(deliveredStrength);
        }
      });
    }
  }

  private static void dispatch(Executor executor, Runnable delivery) {
    if (executor == null) {
      delivery.run();
      return;
    }
    try {
      executor.execute(delivery);
    } catch (RuntimeException e) {
      // The registration's executor is gone; there is nobody to deliver to.
    }
  }

  @Implements(TelephonyManager.class)
  public static class ShadowSimTelephonyManager extends ShadowTelephonyManager {
    static {
      PermissionGuards.telephonyShadowsReady();
    }

    private static PhoneProfile phone() {
      return PhoneProfile.current();
    }

    private int managerSubId() {
      int subId = -1;
      if (realTelephonyManager != null) {
        Object value = ReflectionHelpers.getField(realTelephonyManager, "mSubId");
        if (value instanceof Integer id) subId = id;
      }
      if (SubscriptionManager.isUsableSubIdValue(subId)) return subId;
      return phone().sim ? 1 : SubscriptionManager.INVALID_SUBSCRIPTION_ID;
    }

    private static boolean validSub(int subId) {
      return subId == 1 || subId == SubscriptionManager.DEFAULT_SUBSCRIPTION_ID;
    }

    private static boolean validSlot(int slot) {
      return slot == 0;
    }

    private static void needCellInfoAccess() {
      PermissionGuards.need(Manifest.permission.READ_PHONE_STATE);
      PermissionGuards.need(Manifest.permission.ACCESS_FINE_LOCATION);
    }

    @Implementation
    @Override
    protected TelephonyManager createForSubscriptionId(int subId) {
      android.content.Context context = PermissionGuards.context();
      if (context == null) {
        Object real = ReflectionHelpers.getField(this, "realTelephonyManager");
        if (real instanceof TelephonyManager manager) context = ReflectionHelpers.getField(manager, "mContext");
      }
      if (context == null) context = RuntimeEnvironment.systemContext;
      return new TelephonyManager(context, subId);
    }

    @Implementation
    @Override
    protected void initListener(PhoneStateListener listener, int events) {
      PhoneProfile p = phone();
      boolean call = (events & PhoneStateListener.LISTEN_CALL_STATE) != 0;
      boolean cellInfo = (events & PhoneStateListener.LISTEN_CELL_INFO) != 0;
      boolean cellLocation = (events & PhoneStateListener.LISTEN_CELL_LOCATION) != 0;
      boolean signal = (events & PhoneStateListener.LISTEN_SIGNAL_STRENGTHS) != 0;
      boolean displayEvent = (events & PhoneStateListener.LISTEN_DISPLAY_INFO_CHANGED) != 0;
      boolean service = (events & PhoneStateListener.LISTEN_SERVICE_STATE) != 0;
      if (call) PermissionGuards.needCallState();
      if (cellInfo) needCellInfoAccess();
      if (cellLocation || service) PermissionGuards.need(Manifest.permission.READ_PHONE_STATE);
      Object displayInfo = ReflectionHelpers.getField(this, "telephonyDisplayInfo");
      int callState = call ? ReflectionHelpers.getField(this, "callState") : 0;
      String incoming = call ? ReflectionHelpers.getField(this, "incomingPhoneNumber") : null;
      List<CellInfo> cells = cellInfo ? PhoneTelephony.cells(p) : Collections.emptyList();
      SignalStrength strength = signal ? PhoneTelephony.signal(p) : null;
      ServiceState state = service ? PhoneTelephony.serviceState(p) : null;
      dispatch(listenerExecutor(listener), () -> {
        if (call) listener.onCallStateChanged(callState, incoming);
        if (cellInfo) listener.onCellInfoChanged(cells);
        if (cellLocation) listener.onCellLocationChanged(null);
        if (signal && strength != null) listener.onSignalStrengthsChanged(strength);
        if (displayEvent && displayInfo instanceof TelephonyDisplayInfo info) listener.onDisplayInfoChanged(info);
        if (service) listener.onServiceStateChanged(state);
      });
      rememberListener(listener, events);
    }

    @Implementation
    @Override
    protected void listen(PhoneStateListener listener, int events) {
      forgetListener(listener);
      super.listen(listener, events);
    }

    @Implementation
    @Override
    protected void initTelephonyCallback(Object callback) {
      PhoneProfile p = phone();
      boolean call = callback instanceof TelephonyCallback.CallStateListener;
      boolean cellInfo = callback instanceof TelephonyCallback.CellInfoListener;
      boolean cellLocation = callback instanceof TelephonyCallback.CellLocationListener;
      boolean signal = callback instanceof TelephonyCallback.SignalStrengthsListener;
      boolean service = callback instanceof TelephonyCallback.ServiceStateListener;
      if (call) PermissionGuards.needCallState();
      if (cellInfo) needCellInfoAccess();
      if (cellLocation || service) PermissionGuards.need(Manifest.permission.READ_PHONE_STATE);
      Object displayInfo = ReflectionHelpers.getField(this, "telephonyDisplayInfo");
      int callState = call ? ReflectionHelpers.getField(this, "callState") : 0;
      List<CellInfo> cells = cellInfo ? PhoneTelephony.cells(p) : Collections.emptyList();
      SignalStrength strength = signal ? PhoneTelephony.signal(p) : null;
      ServiceState state = service ? PhoneTelephony.serviceState(p) : null;
      dispatch(REGISTERING_EXECUTOR.get(), () -> {
        if (call && callback instanceof TelephonyCallback.CallStateListener c) c.onCallStateChanged(callState);
        if (cellInfo && callback instanceof TelephonyCallback.CellInfoListener c) c.onCellInfoChanged(cells);
        if (cellLocation && callback instanceof TelephonyCallback.CellLocationListener c) c.onCellLocationChanged(null);
        if (signal && strength != null && callback instanceof TelephonyCallback.SignalStrengthsListener c) {
          c.onSignalStrengthsChanged(strength);
        }
        if (displayInfo instanceof TelephonyDisplayInfo info
            && callback instanceof TelephonyCallback.DisplayInfoListener c) {
          c.onDisplayInfoChanged(info);
        }
        if (service && callback instanceof TelephonyCallback.ServiceStateListener c) c.onServiceStateChanged(state);
      });
    }

    @Implementation
    @Override
    public void registerTelephonyCallback(Executor executor, Object callback) {
      Executor previous = REGISTERING_EXECUTOR.get();
      REGISTERING_EXECUTOR.set(executor);
      try {
        super.registerTelephonyCallback(executor, callback);
      } finally {
        if (previous != null) REGISTERING_EXECUTOR.set(previous);
        else REGISTERING_EXECUTOR.remove();
      }
      rememberCallback(callback, executor);
    }

    @Implementation
    @Override
    public void unregisterTelephonyCallback(Object callback) {
      forgetCallback(callback);
      super.unregisterTelephonyCallback(callback);
    }

    @Implementation
    @Override
    protected String getSimOperator() {
      return getSimOperator(managerSubId());
    }

    @Implementation
    protected String getSimOperator(int subId) {
      PhoneProfile p = phone();
      return p.sim && validSub(subId) ? p.simOperator : "";
    }

    @Implementation
    protected String getSimOperatorNumeric() {
      return getSimOperator();
    }

    @Implementation
    protected String getSimOperatorNumeric(int subId) {
      return getSimOperator(subId);
    }

    @Implementation
    protected String getSimOperatorNumericForPhone(int phoneId) {
      PhoneProfile p = phone();
      return p.sim && phoneId == 0 ? p.simOperator : "";
    }

    @Implementation
    @Override
    protected String getSimOperatorName() {
      return getSimOperatorName(managerSubId());
    }

    @Implementation
    protected String getSimOperatorName(int subId) {
      PhoneProfile p = phone();
      return p.sim && validSub(subId) ? p.simOperatorName : "";
    }

    @Implementation
    protected String getSimOperatorNameForPhone(int phoneId) {
      PhoneProfile p = phone();
      return p.sim && phoneId == 0 ? p.simOperatorName : "";
    }

    @Implementation
    @Override
    protected String getSimCountryIso() {
      PhoneProfile p = phone();
      return p.sim && hasSub(managerSubId(), p) ? p.simCountryIso : "";
    }

    @Implementation
    @Override
    protected String getSimCountryIso(int slotIndex) {
      PhoneProfile p = phone();
      return p.sim && validSlot(slotIndex) ? p.simCountryIso : "";
    }

    @Implementation
    @Override
    protected String getSimSerialNumber() {
      return getSimSerialNumber(managerSubId());
    }

    @Implementation
    protected String getSimSerialNumber(int subId) {
      PermissionGuards.need(Manifest.permission.READ_PHONE_STATE);
      PhoneProfile p = phone();
      return p.sim && validSub(subId) ? p.iccid : null;
    }

    @Implementation
    @Override
    protected String getSubscriberId() {
      return getSubscriberId(managerSubId());
    }

    @Implementation
    protected String getSubscriberId(int subId) {
      PermissionGuards.need(Manifest.permission.READ_PHONE_STATE);
      PhoneProfile p = phone();
      return p.sim && validSub(subId) ? p.imsi : null;
    }

    @Implementation
    @Override
    protected String getDeviceId() {
      PermissionGuards.need(Manifest.permission.READ_PHONE_STATE);
      PhoneProfile p = phone();
      return p.phoneType.equals("cdma") ? p.meid : p.imei;
    }

    @Implementation
    @Override
    protected String getDeviceId(int slotIndex) {
      PermissionGuards.need(Manifest.permission.READ_PHONE_STATE);
      if (!validSlot(slotIndex)) return null;
      PhoneProfile p = phone();
      return p.phoneType.equals("cdma") ? p.meid : p.imei;
    }

    @Implementation
    @Override
    protected String getImei() {
      PermissionGuards.need(Manifest.permission.READ_PHONE_STATE);
      return phone().imei;
    }

    @Implementation
    @Override
    protected String getImei(int slotIndex) {
      PermissionGuards.need(Manifest.permission.READ_PHONE_STATE);
      return validSlot(slotIndex) ? phone().imei : null;
    }

    @Implementation
    @Override
    protected String getPrimaryImei() {
      PermissionGuards.need(Manifest.permission.READ_PHONE_STATE);
      return phone().imei;
    }

    /** Robolectric checks READ_PHONE_STATE here; the API 37 emulator does not (device-difference probe). */
    @Implementation
    @Override
    protected String getMeid() {
      PhoneProfile p = phone();
      return p.phoneType.equals("cdma") ? p.meid : null;
    }

    @Implementation
    @Override
    protected String getMeid(int slotIndex) {
      PhoneProfile p = phone();
      return validSlot(slotIndex) && p.phoneType.equals("cdma") ? p.meid : null;
    }

    @Implementation
    @Override
    protected String getDeviceSoftwareVersion() {
      PermissionGuards.need(Manifest.permission.READ_PHONE_STATE);
      PhoneProfile p = phone();
      return p.sim && !hasSub(managerSubId(), p) ? null : p.imeiSv;
    }

    @Implementation
    protected String getDeviceSoftwareVersion(int slotIndex) {
      PermissionGuards.need(Manifest.permission.READ_PHONE_STATE);
      return validSlot(slotIndex) ? phone().imeiSv : null;
    }

    @Implementation
    @Override
    protected String getLine1Number() {
      return getLine1Number(managerSubId());
    }

    @Implementation
    protected String getLine1Number(int subId) {
      PermissionGuards.needLine1Number();
      PhoneProfile p = phone();
      return p.sim && validSub(subId) ? p.phoneNumber : null;
    }

    @Implementation
    @Override
    protected ServiceState getServiceState() {
      PermissionGuards.need(Manifest.permission.READ_PHONE_STATE);
      return managerServiceState();
    }

    @Implementation
    @Override
    protected ServiceState getServiceState(int includeLocationData) {
      PermissionGuards.need(Manifest.permission.READ_PHONE_STATE);
      return managerServiceState();
    }

    private ServiceState managerServiceState() {
      PhoneProfile p = phone();
      if (!p.sim) return PhoneTelephony.serviceState(p);
      return hasSub(managerSubId(), p) ? PhoneTelephony.serviceState(p) : null;
    }

    @Implementation
    protected ServiceState getServiceStateForSlot(int slotIndex) {
      PermissionGuards.need(Manifest.permission.READ_PHONE_STATE);
      return validSlot(slotIndex) ? PhoneTelephony.serviceState(phone()) : null;
    }

    @Implementation
    protected ServiceState getServiceStateForSubscriber(int subId) {
      PermissionGuards.need(Manifest.permission.READ_PHONE_STATE);
      return validSub(subId) ? PhoneTelephony.serviceState(phone()) : null;
    }

    @Implementation
    @Override
    protected SignalStrength getSignalStrength() {
      PhoneProfile p = phone();
      if (p.sim && !hasSub(managerSubId(), p)) return new SignalStrength();
      SignalStrength strength = PhoneTelephony.signal(p);
      if (strength != null) return strength;
      SignalStrength was = super.getSignalStrength();
      return was != null ? was : new SignalStrength();
    }

    @Implementation
    @Override
    protected int getPhoneType() {
      return phone().phoneTypeInt();
    }

    @Implementation
    @Override
    protected int getPhoneCount() {
      return 1;
    }

    @Implementation
    @Override
    protected int getActiveModemCount() {
      return 1;
    }

    @Implementation
    protected int getSupportedModemCount() {
      return 1;
    }

    @Implementation
    @Override
    protected int getSimState() {
      PhoneProfile p = phone();
      return p.sim ? TelephonyManager.SIM_STATE_READY : TelephonyManager.SIM_STATE_ABSENT;
    }

    @Implementation
    @Override
    protected int getSimState(int slotIndex) {
      if (!validSlot(slotIndex)) return TelephonyManager.SIM_STATE_UNKNOWN;
      return getSimState();
    }

    @Implementation
    protected static int getSimStateForSlotIndex(int slotIndex) {
      if (slotIndex != 0) return TelephonyManager.SIM_STATE_UNKNOWN;
      return phone().sim ? TelephonyManager.SIM_STATE_READY : TelephonyManager.SIM_STATE_ABSENT;
    }

    @Implementation
    @Override
    protected boolean isNetworkRoaming() {
      return false;
    }

    @Implementation
    protected boolean isNetworkRoaming(int subId) {
      return false;
    }

    @Implementation
    protected boolean hasIccCard() {
      return phone().sim;
    }

    @Implementation
    protected boolean hasIccCard(int slotIndex) {
      return validSlot(slotIndex) && phone().sim;
    }

    @Implementation
    protected int getSubscriptionId() {
      return managerSubId();
    }

    @Implementation
    protected int getSlotIndex() {
      return phone().sim ? 0 : SubscriptionManager.INVALID_SIM_SLOT_INDEX;
    }

    @Implementation
    protected int getCurrentPhoneType() {
      return phone().phoneTypeInt();
    }

    @Implementation
    @Override
    protected int getCurrentPhoneType(int slotIndex) {
      return validSlot(slotIndex) ? phone().phoneTypeInt() : 0;
    }

    @Implementation
    protected CharSequence getSimSpecificCarrierIdName() {
      PhoneProfile p = phone();
      return p.sim && hasSub(managerSubId(), p) ? p.simOperatorName : null;
    }

    @Implementation
    @Override
    protected int getCarrierIdFromSimMccMnc() {
      PhoneProfile p = phone();
      return p.sim && hasSub(managerSubId(), p) ? p.carrierId : -1;
    }

    @Implementation
    @Override
    protected int getSimCarrierId() {
      PhoneProfile p = phone();
      return p.sim && hasSub(managerSubId(), p) ? p.carrierId : -1;
    }

    @Implementation
    @Override
    protected int getSimSpecificCarrierId() {
      PhoneProfile p = phone();
      return p.sim && hasSub(managerSubId(), p) ? p.carrierId : -1;
    }

    @Implementation
    @Override
    protected CharSequence getSimCarrierIdName() {
      PhoneProfile p = phone();
      return p.sim && hasSub(managerSubId(), p) ? p.simOperatorName : null;
    }

    @Implementation
    @Override
    protected String getNetworkOperator() {
      return getNetworkOperator(managerSubId());
    }

    @Implementation
    protected String getNetworkOperator(int subId) {
      PhoneProfile p = phone();
      return p.sim && validSub(subId) ? p.networkOperator : "";
    }

    @Implementation
    protected String getNetworkOperatorForPhone(int phoneId) {
      PhoneProfile p = phone();
      return p.sim && phoneId == 0 ? p.networkOperator : "";
    }

    @Implementation
    @Override
    protected String getNetworkOperatorName() {
      return getNetworkOperatorName(managerSubId());
    }

    @Implementation
    protected String getNetworkOperatorName(int subId) {
      PhoneProfile p = phone();
      return p.sim && validSub(subId) ? p.networkOperatorName : "";
    }

    @Implementation
    protected String getNetworkOperatorNameForPhone(int phoneId) {
      PhoneProfile p = phone();
      return p.sim && phoneId == 0 ? p.networkOperatorName : "";
    }

    @Implementation
    @Override
    protected String getNetworkCountryIso() {
      PhoneProfile p = phone();
      return p.sim && hasSub(managerSubId(), p) ? p.networkCountryIso : "";
    }

    @Implementation
    protected String getNetworkCountryIso(int slotIndex) {
      PhoneProfile p = phone();
      return p.sim && validSlot(slotIndex) ? p.networkCountryIso : "";
    }

    @Implementation
    @Override
    protected boolean isDataEnabled() {
      return Radios.cellular;
    }

    @Implementation
    @Override
    protected int getDataState() {
      return Radios.cellular && !PhoneTelephony.offline()
          ? TelephonyManager.DATA_CONNECTED : TelephonyManager.DATA_DISCONNECTED;
    }

    @Implementation
    @Override
    protected boolean isDataConnectionAllowed() {
      return ReflectionHelpers.getField(this, "isDataConnectionAllowed");
    }

    @Implementation
    @Override
    protected boolean isDataRoamingEnabled() {
      return ReflectionHelpers.getStaticField(ShadowTelephonyManager.class, "isDataRoamingEnabled");
    }

    @Implementation
    @Override
    protected boolean isTtyModeSupported() {
      return ReflectionHelpers.getStaticField(ShadowTelephonyManager.class, "isTtyModeSupported");
    }

    /** READ_PHONE_STATE or the normal READ_BASIC_PHONE_STATE. */
    @Implementation
    @Override
    protected int getDataNetworkType() {
      PermissionGuards.needBasicPhoneState();
      PhoneProfile p = phone();
      return validSub(managerSubId()) ? profileNetworkType(p) : TelephonyManager.NETWORK_TYPE_UNKNOWN;
    }

    @Implementation
    protected int getDataNetworkType(int subId) {
      PermissionGuards.needBasicPhoneState();
      PhoneProfile p = phone();
      return validSub(subId) ? profileNetworkType(p) : TelephonyManager.NETWORK_TYPE_UNKNOWN;
    }

    /** READ_PHONE_STATE or the normal READ_BASIC_PHONE_STATE. */
    @Implementation
    @Override
    protected int getVoiceNetworkType() {
      PermissionGuards.needBasicPhoneState();
      PhoneProfile p = phone();
      return validSub(managerSubId()) ? profileNetworkType(p) : TelephonyManager.NETWORK_TYPE_UNKNOWN;
    }

    @Implementation
    protected int getVoiceNetworkType(int subId) {
      PermissionGuards.needBasicPhoneState();
      PhoneProfile p = phone();
      return validSub(subId) ? profileNetworkType(p) : TelephonyManager.NETWORK_TYPE_UNKNOWN;
    }

    /**
     * Target 30+ accepts READ_PHONE_STATE or READ_BASIC_PHONE_STATE; target 29 returns NETWORK_TYPE_UNKNOWN without
     * throwing; target <= 28 needs no permission. Read the field so this never depends on the shared flag.
     */
    @Implementation
    @Override
    protected int getNetworkType() {
      int target = PermissionGuards.targetSdk();
      if (target >= 30) {
        PermissionGuards.needBasicPhoneState();
      } else if (target == 29
          && !PermissionGuards.grantedAny(Manifest.permission.READ_PHONE_STATE, Manifest.permission.READ_BASIC_PHONE_STATE)) {
        return TelephonyManager.NETWORK_TYPE_UNKNOWN;
      }
      PhoneProfile p = phone();
      return validSub(managerSubId()) ? profileNetworkType(p) : TelephonyManager.NETWORK_TYPE_UNKNOWN;
    }

    private static int profileNetworkType(PhoneProfile p) {
      return p.sim && !PhoneTelephony.offline() ? p.networkTypeInt() : TelephonyManager.NETWORK_TYPE_UNKNOWN;
    }

    /** No permission below target 31. Read the field so this never depends on the shared READ_PHONE_STATE flag. */
    @Implementation
    @Override
    protected int getCallState() {
      PermissionGuards.needCallState();
      return ReflectionHelpers.getField(this, "callState");
    }

    /** No permission below target 31. Read the field so this never depends on the shared READ_PHONE_STATE flag. */
    @Implementation
    @Override
    protected int getCallStateForSubscription() {
      PermissionGuards.needCallState();
      return ReflectionHelpers.getField(this, "callState");
    }

    @Implementation
    @Override
    protected void requestCellInfoUpdate(java.util.concurrent.Executor executor, Object callback) {
      needCellInfoAccess();
      if (!(callback instanceof TelephonyManager.CellInfoCallback c)) return;
      List<CellInfo> cells = PhoneTelephony.cells(phone());
      executor.execute(() -> c.onCellInfo(cells));
    }

    @Implementation
    @Override
    protected List<CellInfo> getAllCellInfo() {
      needCellInfoAccess();
      List<CellInfo> list = PhoneTelephony.cells(phone());
      return list != null ? list : Collections.emptyList();
    }

    @Implementation
    @Override
    protected CellLocation getCellLocation() {
      PermissionGuards.need(Manifest.permission.READ_PHONE_STATE);
      return PhoneTelephony.cells(phone()).isEmpty() ? super.getCellLocation() : null;
    }

    @Implementation
    @Override
    protected Map<Integer, List<EmergencyNumber>> getEmergencyNumberList() {
      PermissionGuards.need(Manifest.permission.READ_PHONE_STATE);
      return super.getEmergencyNumberList();
    }

    @Implementation
    @Override
    @SuppressWarnings("unchecked")
    protected List<UiccCardInfo> getUiccCardsInfo() {
      PermissionGuards.need(Manifest.permission.READ_PHONE_STATE);
      return (List<UiccCardInfo>) (List<?>) super.getUiccCardsInfo();
    }

    @Implementation
    @Override
    protected int getPreferredOpportunisticDataSubscription() {
      PermissionGuards.need(Manifest.permission.READ_PHONE_STATE);
      return super.getPreferredOpportunisticDataSubscription();
    }

    @Implementation
    protected String[] getForbiddenPlmns() {
      PermissionGuards.need(Manifest.permission.READ_PHONE_STATE);
      return null;
    }

    @Implementation
    protected int getCurrentTtyMode() {
      PermissionGuards.need(Manifest.permission.READ_PHONE_STATE);
      return 0;
    }

    @Implementation
    protected int isMultiSimSupported() {
      PermissionGuards.need(Manifest.permission.READ_PHONE_STATE);
      return TelephonyManager.MULTISIM_NOT_SUPPORTED_BY_HARDWARE;
    }

    @Implementation
    protected String getManualNetworkSelectionPlmn() {
      PermissionGuards.need(Manifest.permission.READ_PHONE_STATE);
      return "";
    }

    @Implementation
    protected int getNetworkSelectionMode() {
      PermissionGuards.need(Manifest.permission.READ_PHONE_STATE);
      return 0;
    }

    @Implementation
    protected PhoneAccountHandle getPhoneAccountHandle() {
      PermissionGuards.need(Manifest.permission.READ_PHONE_STATE);
      return null;
    }

    @Implementation
    protected long getSupportedRadioAccessFamily() {
      PermissionGuards.need(Manifest.permission.READ_PHONE_STATE);
      return 0;
    }

    @Implementation
    protected boolean isManualNetworkSelectionAllowed() {
      PermissionGuards.need(Manifest.permission.READ_PHONE_STATE);
      return true;
    }
  }

  @Implements(SubscriptionManager.class)
  public static class ShadowSimSubscriptionManager extends ShadowSubscriptionManager {
    static {
      PermissionGuards.telephonyShadowsReady();
    }

    private static List<SubscriptionInfo> profileList() {
      PhoneProfile p = PhoneProfile.current();
      return new ArrayList<>(PhoneTelephony.subscriptionsForCaller(p, true, PermissionGuards.line1NumberAllowed()));
    }

    private static SubscriptionInfo profileOne() {
      PhoneProfile p = PhoneProfile.current();
      return PhoneTelephony.subscriptionForCaller(p, true, PermissionGuards.line1NumberAllowed());
    }

    /** Empty without READ_PHONE_STATE, as the framework filters it; Robolectric's shadow throws instead. */
    @Implementation
    @Override
    protected List<SubscriptionInfo> getActiveSubscriptionInfoList() {
      RuntimeException thrown = ReflectionHelpers.getField(this, "throwException");
      if (thrown != null) throw thrown;
      return profileList();
    }

    @Implementation
    @Override
    protected List<SubscriptionInfo> getAllSubscriptionInfoList() {
      PermissionGuards.need(Manifest.permission.READ_PHONE_STATE);
      return profileList();
    }

    @Implementation
    @Override
    protected List<SubscriptionInfo> getAccessibleSubscriptionInfoList() {
      // An ordinary app has no carrier privileges, so no subscription is accessible to it (device probe: empty).
      RuntimeException thrown = ReflectionHelpers.getField(this, "throwException");
      if (thrown != null) throw thrown;
      return Collections.emptyList();
    }

    @Implementation
    @Override
    protected List<SubscriptionInfo> getAvailableSubscriptionInfoList() {
      PermissionGuards.need(Manifest.permission.READ_PHONE_STATE);
      return profileList();
    }

    @Implementation
    @Override
    protected int getActiveSubscriptionInfoCount() {
      PermissionGuards.need(Manifest.permission.READ_PHONE_STATE);
      return PhoneProfile.current().sim ? 1 : 0;
    }

    @Implementation
    @Override
    protected SubscriptionInfo getActiveSubscriptionInfo(int subId) {
      PermissionGuards.need(Manifest.permission.READ_PHONE_STATE);
      PhoneProfile p = PhoneProfile.current();
      return hasSub(subId, p) ? profileOne() : null;
    }

    @Implementation
    @Override
    protected int getActiveSubscriptionInfoCountMax() {
      // Robolectric's implementation delegates to getActiveSubscriptionInfoList() and getActiveSubscriptionInfoCount()
      // (which checks READ_PHONE_STATE). Reading through our list override keeps setThrowException() working without
      // requiring READ_PHONE_STATE, matching the API 37 emulator.
      RuntimeException thrown = ReflectionHelpers.getField(this, "throwException");
      if (thrown != null) throw thrown;
      return PhoneProfile.current().sim ? 1 : 0;
    }

    @Implementation
    @Override
    protected SubscriptionInfo getActiveSubscriptionInfoForSimSlotIndex(int slotIndex) {
      PermissionGuards.need(Manifest.permission.READ_PHONE_STATE);
      PhoneProfile p = PhoneProfile.current();
      return p.sim && slotIndex == 0 ? profileOne() : null;
    }

    @Implementation
    @Override
    protected int[] getActiveSubscriptionIdList() {
      return PhoneProfile.current().sim ? new int[] {1} : new int[0];
    }

    @Implementation
    protected boolean isActiveSubId(int subId) {
      PermissionGuards.need(Manifest.permission.READ_PHONE_STATE);
      return PhoneProfile.current().sim && subId == 1;
    }

    @Implementation
    protected boolean isActiveSubscriptionId(int subId) {
      return isActiveSubId(subId);
    }

    @Implementation
    @Override
    protected boolean isNetworkRoaming(int subId) {
      return false;
    }

    @Implementation
    @Override
    protected String getPhoneNumber(int subId) {
      PermissionGuards.needLine1Number();
      PhoneProfile p = PhoneProfile.current();
      return hasSub(subId, p) ? p.phoneNumber : null;
    }

    @Implementation
    @Override
    protected String getPhoneNumber(int subId, int source) {
      return getPhoneNumber(subId);
    }

    @Implementation
    protected static int getActiveDataSubscriptionId() {
      return PhoneProfile.current().sim ? 1 : SubscriptionManager.INVALID_SUBSCRIPTION_ID;
    }

    @Implementation
    protected static int getDefaultSubscriptionId() {
      return PhoneProfile.current().sim ? 1 : SubscriptionManager.INVALID_SUBSCRIPTION_ID;
    }

    @Implementation
    protected static int getDefaultDataSubscriptionId() {
      return PhoneProfile.current().sim ? 1 : SubscriptionManager.INVALID_SUBSCRIPTION_ID;
    }

    @Implementation
    protected static int getDefaultSmsSubscriptionId() {
      return PhoneProfile.current().sim ? 1 : SubscriptionManager.INVALID_SUBSCRIPTION_ID;
    }

    @Implementation
    protected static int getDefaultVoiceSubscriptionId() {
      return PhoneProfile.current().sim ? 1 : SubscriptionManager.INVALID_SUBSCRIPTION_ID;
    }

    @Implementation
    protected static int getPhoneId(int subId) {
      PhoneProfile p = PhoneProfile.current();
      return hasSub(subId, p) ? 0 : SubscriptionManager.INVALID_PHONE_INDEX;
    }

    @Implementation
    protected static int[] getSubId(int slotIndex) {
      PhoneProfile p = PhoneProfile.current();
      return p.sim && slotIndex == 0 ? new int[] {1} : null;
    }

    @Implementation
    @Override
    protected int[] getSubscriptionIds(int slotIndex) {
      PhoneProfile p = PhoneProfile.current();
      return p.sim && slotIndex == 0 ? new int[] {1} : null;
    }

    @Implementation
    protected static int getSubscriptionId(int slotIndex) {
      PhoneProfile p = PhoneProfile.current();
      return p.sim && slotIndex == 0 ? 1 : SubscriptionManager.INVALID_SUBSCRIPTION_ID;
    }

    @Implementation
    protected static int getSlotIndex(int subId) {
      PhoneProfile p = PhoneProfile.current();
      return hasSub(subId, p) ? 0 : SubscriptionManager.INVALID_SIM_SLOT_INDEX;
    }
  }

  @Implements(TelecomManager.class)
  public static class ShadowSimTelecomManager extends ShadowTelecomManager {
    static {
      PermissionGuards.telephonyShadowsReady();
    }

    private List<PhoneAccountHandle> selfManaged() {
      List<PhoneAccountHandle> accounts = super.getSelfManagedPhoneAccounts();
      return accounts != null ? accounts : Collections.emptyList();
    }

    private static boolean isOwnSelfManagedCall(Bundle extras) {
      if (extras == null) return false;
      PhoneAccountHandle handle = extras.getParcelable(
          TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, PhoneAccountHandle.class);
      if (handle == null || handle.getComponentName() == null) return false;
      String pkg = PermissionGuards.packageName();
      if (pkg == null || !pkg.equals(handle.getComponentName().getPackageName())) return false;
      Map<?, ?> accounts = ReflectionHelpers.getStaticField(ShadowTelecomManager.class, "accounts");
      PhoneAccount account = (PhoneAccount) accounts.get(handle);
      return account != null && account.hasCapabilities(PhoneAccount.CAPABILITY_SELF_MANAGED);
    }

    @Implementation
    protected List<PhoneAccountHandle> getOwnSelfManagedPhoneAccounts() {
      PermissionGuards.need(Manifest.permission.MANAGE_OWN_CALLS);
      return selfManaged();
    }

    /** Robolectric's shadow answers these without the READ_PHONE_STATE check a device makes (issue 955). */
    @Implementation
    @Override
    public List<PhoneAccountHandle> getSelfManagedPhoneAccounts() {
      PermissionGuards.need(Manifest.permission.READ_PHONE_STATE);
      return selfManaged();
    }

    @Implementation
    @Override
    protected boolean isInCall() {
      PermissionGuards.need(Manifest.permission.READ_PHONE_STATE);
      return super.isInCall();
    }

    @Implementation
    protected boolean isInManagedCall() {
      PermissionGuards.need(Manifest.permission.READ_PHONE_STATE);
      return super.isInCall();
    }

    @Implementation
    protected boolean isInExternalCall() {
      PermissionGuards.need(Manifest.permission.READ_PHONE_STATE);
      return false;
    }

    @Implementation
    @Override
    public PhoneAccountHandle getUserSelectedOutgoingPhoneAccount() {
      PermissionGuards.need(Manifest.permission.READ_PHONE_STATE);
      return super.getUserSelectedOutgoingPhoneAccount();
    }

    /**
     * CALL_PHONE, or MANAGE_OWN_CALLS when EXTRA_PHONE_ACCOUNT_HANDLE names a self-managed PhoneAccount owned by the
     * caller. Robolectric's shadow checks only its CALL_PHONE flag.
     */
    @Implementation
    @Override
    protected void placeCall(Uri address, Bundle extras) {
      if (isOwnSelfManagedCall(extras)) {
        PermissionGuards.needAny(Manifest.permission.CALL_PHONE, Manifest.permission.MANAGE_OWN_CALLS);
      } else {
        PermissionGuards.need(Manifest.permission.CALL_PHONE);
      }
      PermissionGuards.syncTelephony();
      super.placeCall(address, extras);
    }

    /** READ_PHONE_NUMBERS from target 31; no permission below 31. Robolectric checks only READ_PHONE_STATE. */
    @Implementation
    @Override
    protected PhoneAccount getPhoneAccount(PhoneAccountHandle handle) {
      PermissionGuards.needPhoneAccount();
      Map<?, ?> accounts = ReflectionHelpers.getStaticField(ShadowTelecomManager.class, "accounts");
      return (PhoneAccount) accounts.get(handle);
    }
  }

  @Implements(CarrierConfigManager.class)
  public static class ShadowSimCarrierConfigManager extends ShadowCarrierConfigManager {
    static {
      PermissionGuards.telephonyShadowsReady();
    }
  }
}
