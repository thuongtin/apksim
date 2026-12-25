package dev.apksim;

import android.Manifest;
import android.telephony.CellInfo;
import android.telephony.PhoneStateListener;
import android.telephony.ServiceState;
import android.telephony.SignalStrength;
import android.telephony.SubscriptionManager;
import android.telephony.TelephonyCallback;
import android.telephony.TelephonyDisplayInfo;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import org.robolectric.util.ReflectionHelpers;

/**
 * Registry and delivery for simulated telephony listeners and callbacks. Registrations keep their subscription,
 * executor/dispatcher and event flags; initial and offline/online deliveries run through the registered executor.
 */
final class PhoneTelephonyListeners {
  private PhoneTelephonyListeners() {}

  private record ListenerEntry(
      WeakReference<PhoneStateListener> listener, int events, Executor executor, int subId) {}

  private record CallbackEntry(WeakReference<Object> callback, Executor executor, int subId) {}

  private static final Object REGISTRY_LOCK = new Object();
  private static final List<ListenerEntry> LISTENERS = new ArrayList<>();
  private static final List<CallbackEntry> CALLBACKS = new ArrayList<>();
  private static final ThreadLocal<Executor> REGISTERING_EXECUTOR = new ThreadLocal<>();

  static Executor swapRegisteringExecutor(Executor executor) {
    Executor previous = REGISTERING_EXECUTOR.get();
    if (executor == null) REGISTERING_EXECUTOR.remove();
    else REGISTERING_EXECUTOR.set(executor);
    return previous;
  }

  private static ServiceState stateFor(PhoneProfile p, int subId) {
    if (!p.sim) return PhoneTelephony.serviceState(p);
    return ShadowSimTelephony.hasSub(subId, p) ? PhoneTelephony.serviceState(p) : null;
  }

  static void rememberListener(PhoneStateListener listener, int events, int subId) {
    rememberListener(listener, events, subId, listenerExecutor(listener));
  }

  private static void rememberListener(
      PhoneStateListener listener, int events, int subId, Executor executor) {
    synchronized (REGISTRY_LOCK) {
      forgetListenerLocked(listener);
      LISTENERS.add(new ListenerEntry(new WeakReference<>(listener), events, executor, subId));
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

  static void rememberCallback(Object callback, Executor executor, int subId) {
    synchronized (REGISTRY_LOCK) {
      forgetCallbackLocked(callback);
      CALLBACKS.add(new CallbackEntry(new WeakReference<>(callback), executor, subId));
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
    List<CellInfo> cells = cell ? PhoneTelephony.cells(p) : Collections.emptyList();
    SignalStrength strength = PhoneTelephony.signal(p);
    for (ListenerEntry entry : listeners) {
      PhoneStateListener listener = entry.listener().get();
      if (listener == null) continue;
      int events = entry.events();
      ServiceState deliveredState = read ? stateFor(p, entry.subId()) : null;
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
      ServiceState deliveredState = read ? stateFor(p, entry.subId()) : null;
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
    } catch (RejectedExecutionException e) {
      // The registration's executor is gone; there is nobody to deliver to.
    }
  }

  static void initListener(
      ShadowSimTelephony.ShadowSimTelephonyManager manager, PhoneStateListener listener, int events) {
    PhoneProfile p = PhoneProfile.current();
    boolean call = (events & PhoneStateListener.LISTEN_CALL_STATE) != 0;
    boolean cellInfo = (events & PhoneStateListener.LISTEN_CELL_INFO) != 0;
    boolean cellLocation = (events & PhoneStateListener.LISTEN_CELL_LOCATION) != 0;
    boolean signal = (events & PhoneStateListener.LISTEN_SIGNAL_STRENGTHS) != 0;
    boolean displayEvent = (events & PhoneStateListener.LISTEN_DISPLAY_INFO_CHANGED) != 0;
    boolean service = (events & PhoneStateListener.LISTEN_SERVICE_STATE) != 0;
    if (call) PermissionGuards.needCallState();
    if (cellInfo) {
      PermissionGuards.need(Manifest.permission.READ_PHONE_STATE);
      PermissionGuards.need(Manifest.permission.ACCESS_FINE_LOCATION);
    }
    if (cellLocation || service) PermissionGuards.need(Manifest.permission.READ_PHONE_STATE);
    Object displayInfo = ReflectionHelpers.getField(manager, "telephonyDisplayInfo");
    int callState = call ? ReflectionHelpers.getField(manager, "callState") : 0;
    String incoming = call ? ReflectionHelpers.getField(manager, "incomingPhoneNumber") : null;
    List<CellInfo> cells = cellInfo ? PhoneTelephony.cells(p) : Collections.emptyList();
    SignalStrength strength = signal ? PhoneTelephony.signal(p) : null;
    ServiceState state = service ? manager.managerServiceState() : null;
    Executor executor = listenerExecutor(listener);
    rememberListener(listener, events, manager.managerSubId(), executor);
    dispatch(executor, () -> {
      if (call) listener.onCallStateChanged(callState, incoming);
      if (cellInfo) listener.onCellInfoChanged(cells);
      if (cellLocation) listener.onCellLocationChanged(null);
      if (signal && strength != null) listener.onSignalStrengthsChanged(strength);
      if (displayEvent && displayInfo instanceof TelephonyDisplayInfo info) listener.onDisplayInfoChanged(info);
      if (service && state != null) listener.onServiceStateChanged(state);
    });
  }

  static void initTelephonyCallback(
      ShadowSimTelephony.ShadowSimTelephonyManager manager, Object callback) {
    PhoneProfile p = PhoneProfile.current();
    boolean call = callback instanceof TelephonyCallback.CallStateListener;
    boolean cellInfo = callback instanceof TelephonyCallback.CellInfoListener;
    boolean cellLocation = callback instanceof TelephonyCallback.CellLocationListener;
    boolean signal = callback instanceof TelephonyCallback.SignalStrengthsListener;
    boolean service = callback instanceof TelephonyCallback.ServiceStateListener;
    if (call) PermissionGuards.needCallState();
    if (cellInfo) {
      PermissionGuards.need(Manifest.permission.READ_PHONE_STATE);
      PermissionGuards.need(Manifest.permission.ACCESS_FINE_LOCATION);
    }
    if (cellLocation || service) PermissionGuards.need(Manifest.permission.READ_PHONE_STATE);
    Object displayInfo = ReflectionHelpers.getField(manager, "telephonyDisplayInfo");
    int callState = call ? ReflectionHelpers.getField(manager, "callState") : 0;
    List<CellInfo> cells = cellInfo ? PhoneTelephony.cells(p) : Collections.emptyList();
    SignalStrength strength = signal ? PhoneTelephony.signal(p) : null;
    ServiceState state = service ? manager.managerServiceState() : null;
    Executor executor = REGISTERING_EXECUTOR.get();
    rememberCallback(callback, executor, manager.managerSubId());
    dispatch(executor, () -> {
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
      if (service && state != null && callback instanceof TelephonyCallback.ServiceStateListener c) {
        c.onServiceStateChanged(state);
      }
    });
  }
}
