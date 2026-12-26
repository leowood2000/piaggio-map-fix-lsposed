package com.leowood.gmsfastpairdiagnostics;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanFilter;
import android.bluetooth.le.ScanSettings;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.WeakHashMap;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/** Medley 150 Euro 5, Piaggio 1.12.7. Hooks run only in the Piaggio main process. */
final class Pmp3Recovery {
    private static final String TAG = "[PiaggioFix] ";
    private static final String BLE = "com.hella.pmp3lib.BLE";
    private static final String DATA = "com.piaggio.bike.data.DataManager";
    private static final long CLOSE_GRACE_MS = 1200;
    private static final long SCAN_COOLDOWN_MS = 60000;

    private final Class<?> ble;
    private final Handler main = new Handler(Looper.getMainLooper());
    // Weak keys let a closed client be collected as soon as Android releases it.
    private final Set<BluetoothGatt> ended = Collections.newSetFromMap(new WeakHashMap<>());
    private volatile ScanFilter nextFilter;
    private long nextScanAllowed;

    static void install(ClassLoader loader) {
        try {
            Pmp3Recovery recovery = new Pmp3Recovery(loader);
            recovery.installTimeoutCleanup(loader);
            XposedBridge.log(TAG + "1.8 timeout cleanup ready");
            recovery.installWakeScan(loader);
            XposedBridge.log(TAG + "1.8 bonded vehicle event hook ready");
        } catch (Throwable failure) {
            XposedBridge.log(TAG + "Recovery hook unavailable: " + failure);
        }
    }

    private Pmp3Recovery(ClassLoader loader) {
        ble = XposedHelpers.findClass(BLE, loader);
    }

    private void installTimeoutCleanup(ClassLoader loader) {
        Class<?> callback = XposedHelpers.findClass(BLE + "$17", loader);
        XC_MethodHook guard = new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                BluetoothGatt client = (BluetoothGatt) p.args[0];
                synchronized (ended) {
                    if (ended.contains(client)) {
                        // A delayed callback on an old handle can tear down its successor.
                        p.setResult(null);
                    } else if (p.args.length == 3 &&
                            (int) p.args[2] == BluetoothProfile.STATE_DISCONNECTED) {
                        // The original callback closes this client synchronously.
                        ended.add(client);
                    }
                }
            }
        };
        XposedHelpers.findAndHookMethod(callback, "onConnectionStateChange",
                BluetoothGatt.class, int.class, int.class, guard);
        XposedHelpers.findAndHookMethod(callback, "onServicesDiscovered",
                BluetoothGatt.class, int.class, guard);
        XposedHelpers.findAndHookMethod(ble, "onConnectionTimeout", new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                if (!XposedHelpers.getStaticBooleanField(ble, "isConnected")
                        && XposedHelpers.getBooleanField(p.thisObject, "isLastStateConnecting")) {
                    p.setObjectExtra("expired", XposedHelpers.getObjectField(p.thisObject, "mBluetoothGatt"));
                }
            }

            @Override protected void afterHookedMethod(MethodHookParam p) {
                BluetoothGatt expired = (BluetoothGatt) p.getObjectExtra("expired");
                Object owner = p.thisObject;
                if (expired != null && !p.hasThrowable()) {
                    main.postDelayed(() -> releaseExpired(owner, expired), CLOSE_GRACE_MS);
                }
            }
        });
    }

    private void releaseExpired(Object owner, BluetoothGatt expired) {
        try {
            synchronized (ended) {
                if (ended.contains(expired)) return;
                if (XposedHelpers.getObjectField(owner, "mBluetoothGatt") == expired
                        && (XposedHelpers.getStaticBooleanField(ble, "isConnected")
                        || !XposedHelpers.getBooleanField(owner, "isLastStateConnecting"))) return;
                ended.add(expired);
            }
            // Only the exact client captured before the SDK called disconnect().
            expired.close();
            XposedBridge.log(TAG + "Released timed-out PMP3 GATT client");
        } catch (Throwable failure) {
            XposedBridge.log(TAG + "Timeout cleanup skipped: " + failure.getClass().getSimpleName());
        }
    }

    private void installWakeScan(ClassLoader loader) {
        Class<?> connectorType = XposedHelpers.findClass(
                "com.piaggio.bike.data.vehicle.PMP3DashboardConnector", loader);
        Class<?> managerType = XposedHelpers.findClass(DATA, loader);
        Class<?> receiver = XposedHelpers.findClass(DATA + "$bluetoothConnectionReceiver$1", loader);

        // The SDK posts its scanner call to AsyncTask. Scope the filter to that callback
        // and clear it on scan stop or entry into the manual pairing flow.
        XC_MethodHook clearFilter = new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                nextFilter = null;
            }
        };
        XposedHelpers.findAndHookMethod(connectorType, "onScanStop", clearFilter);
        XposedHelpers.findAndHookMethod(connectorType, "startDiscovery", int.class,
                String.class, clearFilter);
        XposedHelpers.findAndHookMethod(BluetoothLeScanner.class, "startScan", List.class,
                ScanSettings.class, ScanCallback.class, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                ScanFilter filter = nextFilter;
                if (filter == null || p.args[0] != null ||
                        p.args[2] != XposedHelpers.getStaticObjectField(ble, "scanCallback")) return;
                nextFilter = null;
                p.args[0] = Collections.singletonList(filter);
                XposedBridge.log(TAG + "Filtered vehicle scan started");
            }
        });

        // This receiver exists only while the app's VehicleService is listening.
        XposedHelpers.findAndHookMethod(receiver, "onReceive", Context.class, Intent.class,
                new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (p.hasThrowable() || SystemClock.elapsedRealtime() < nextScanAllowed) return;
                Intent intent = (Intent) p.args[1];
                if (!isVehicleLink(intent)) return;
                Object manager = XposedHelpers.getStaticObjectField(managerType, "INSTANCE");
                Object connector = XposedHelpers.callMethod(manager, "getDashboardConnector");
                if (connectorType.isInstance(connector)) resumeDiscovery(manager, connector);
            }
        });
    }

    private static boolean isVehicleLink(Intent intent) {
        if (!BluetoothDevice.ACTION_ACL_CONNECTED.equals(intent.getAction())) return false;
        if (intent.getIntExtra(BluetoothDevice.EXTRA_TRANSPORT,
                BluetoothDevice.TRANSPORT_AUTO) == BluetoothDevice.TRANSPORT_LE) return false;
        BluetoothDevice device = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
        if (device == null || device.getBondState() != BluetoothDevice.BOND_BONDED) return false;
        String name = device.getName();
        return name != null && name.regionMatches(true, 0, "PMP3", 0, 4);
    }

    private void resumeDiscovery(Object manager, Object connector) {
        // The stock reconnect() returns early when its first scan saw no vehicle.
        if (XposedHelpers.getObjectField(connector, "mSelectedVehicle") != null
                || XposedHelpers.getBooleanField(connector, "disconnectByUser")
                || XposedHelpers.getBooleanField(connector, "isAlreadyConnecting")
                || XposedHelpers.getStaticBooleanField(ble, "isConnected")
                || XposedHelpers.getStaticBooleanField(ble, "isAlreadyScanning")
                || XposedHelpers.getStaticObjectField(ble, "mScanCallback") != connector
                || !"IDLE".equals(String.valueOf(XposedHelpers.callMethod(connector, "getStatus")))) return;

        String serial = (String) XposedHelpers.getObjectField(connector, "mVehicleSerial");
        String dbc = (String) XposedHelpers.getObjectField(connector, "mDbcFilename");
        if (serial == null || serial.isEmpty() || dbc == null || dbc.isEmpty()
                || !serial.equals(XposedHelpers.callMethod(manager, "getAssociatedVehicleSerial"))) return;
        Class<?> prefs = XposedHelpers.findClass("com.piaggio.bike.data.preferences.PersistentPreferences",
                connector.getClass().getClassLoader());
        String address = (String) XposedHelpers.callMethod(
                XposedHelpers.getStaticObjectField(prefs, "INSTANCE"), "getPmp3PairedDeviceId");
        if (!BluetoothAdapter.checkBluetoothAddress(address)) return;

        // Classic and BLE addresses can differ. Use the BLE identity saved by Piaggio.
        nextFilter = new ScanFilter.Builder().setDeviceAddress(address).build();
        nextScanAllowed = SystemClock.elapsedRealtime() + SCAN_COOLDOWN_MS;
        try {
            // Same path as the SDK's reconnect(); the stock ten-second timer stops it.
            XposedHelpers.callMethod(connector, "connect", 0, dbc, serial, 250L);
        } catch (Throwable failure) {
            nextFilter = null;
            XposedBridge.log(TAG + "Vehicle scan skipped: " + failure.getClass().getSimpleName());
        }
    }
}
