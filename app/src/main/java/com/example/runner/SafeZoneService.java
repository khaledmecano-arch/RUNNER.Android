package com.example.runner;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanFilter;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;

import java.util.Collections;

/** Foreground BLE scan used to keep the local Safe Zone alert active in background. */
public class SafeZoneService extends Service {
    public static final String ACTION_START = "com.example.runner.SAFE_ZONE_START";
    public static final String ACTION_STOP = "com.example.runner.SAFE_ZONE_STOP";
    private static final String CHANNEL = "runner_safety";
    private static final int FOREGROUND_ID = 2025;
    private static final int ALERT_ID = 2026;
    private static final String MAC = "D8:A9:8B:CF:0D:0A";

    private BluetoothLeScanner scanner;
    private boolean scanning = false;
    private boolean alerted = false;
    private int farCount = 0;
    private long lastSeen = 0L;
    private float distance = -1f;
    private int rssi = -100;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private final Runnable missingDeviceCheck = new Runnable() {
        @Override public void run() {
            if (!scanning) return;
            if (lastSeen != 0 && System.currentTimeMillis() - lastSeen > 15000 && !alerted) {
                alerted = true;
                notifyAway("RUNNER n'est plus détectée à proximité.");
            }
            handler.postDelayed(this, 5000);
        }
    };

    @Override public void onCreate() {
        super.onCreate();
        createChannel();
        startForeground(FOREGROUND_ID, foregroundNotification("Surveillance de proximité prête"));
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? ACTION_START : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            stopScanning();
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }
        startScanning();
        return START_STICKY;
    }

    @SuppressLint("MissingPermission")
    private void startScanning() {
        if (scanning) stopScanning();
        if (Build.VERSION.SDK_INT >= 31 &&
                checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) != PackageManager.PERMISSION_GRANTED) {
            updateForeground("Autorisation Bluetooth Scan manquante");
            return;
        }
        if (Build.VERSION.SDK_INT < 31 &&
                checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            updateForeground("Autorisation de localisation manquante pour le scan BLE");
            return;
        }
        BluetoothManager manager = (BluetoothManager) getSystemService(Context.BLUETOOTH_SERVICE);
        BluetoothAdapter adapter = manager == null ? null : manager.getAdapter();
        scanner = adapter == null ? null : adapter.getBluetoothLeScanner();
        if (scanner == null) {
            updateForeground("Bluetooth indisponible");
            return;
        }
        try {
            ScanFilter filter = new ScanFilter.Builder().setDeviceAddress(MAC).build();
            ScanSettings settings = new ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_BALANCED).build();
            scanner.startScan(Collections.singletonList(filter), settings, callback);
            scanning = true;
            lastSeen = System.currentTimeMillis();
            handler.removeCallbacks(missingDeviceCheck);
            handler.postDelayed(missingDeviceCheck, 15000);
            updateForeground("SAFE ZONE active — recherche de RUNNER");
        } catch (SecurityException e) {
            updateForeground("Permission Bluetooth refusée");
        } catch (Exception e) {
            updateForeground("Impossible de démarrer le scan BLE");
        }
    }

    private final ScanCallback callback = new ScanCallback() {
        @Override public void onScanResult(int callbackType, ScanResult result) {
            rssi = result.getRssi();
            lastSeen = System.currentTimeMillis();
            distance = (float) Math.pow(10.0, (-59.0 - rssi) / 20.0);
            if (distance > 20.0f) farCount++; else if (distance < 18.0f) { farCount = 0; alerted = false; }
            if (farCount >= 3 && !alerted) {
                alerted = true;
                notifyAway("RUNNER semble être à plus de 20 mètres.");
            }
            updateForeground(String.format(java.util.Locale.US, "SAFE ZONE — %.1f m (RSSI %d)", distance, rssi));
        }

        @Override public void onScanFailed(int errorCode) {
            updateForeground("Erreur scan Bluetooth : " + errorCode);
        }
    };

    @SuppressLint("MissingPermission")
    private void stopScanning() {
        handler.removeCallbacksAndMessages(null);
        if (scanner != null && scanning) {
            try { scanner.stopScan(callback); } catch (Exception ignored) { }
        }
        scanning = false;
        scanner = null;
    }

    private Notification foregroundNotification(String text) {
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL)
                : new Notification.Builder(this);
        return b.setSmallIcon(android.R.drawable.ic_lock_idle_lock)
                .setContentTitle("RUNNER — SAFE ZONE")
                .setContentText(text)
                .setOngoing(true)
                .setPriority(Notification.PRIORITY_LOW)
                .build();
    }

    private void updateForeground(String text) {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null) nm.notify(FOREGROUND_ID, foregroundNotification(text));
    }

    private void notifyAway(String message) {
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL)
                : new Notification.Builder(this);
        Notification n = b.setSmallIcon(android.R.drawable.stat_sys_warning)
                .setContentTitle("ALERTE SAFE ZONE")
                .setContentText(message)
                .setAutoCancel(true)
                .setPriority(Notification.PRIORITY_HIGH)
                .build();
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null) nm.notify(ALERT_ID, n);
        try {
            Vibrator v = (Vibrator) getSystemService(VIBRATOR_SERVICE);
            if (v != null && v.hasVibrator()) {
                if (Build.VERSION.SDK_INT >= 26) v.vibrate(VibrationEffect.createOneShot(800, VibrationEffect.DEFAULT_AMPLITUDE));
                else v.vibrate(800);
            }
        } catch (Exception ignored) { }
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel channel = new NotificationChannel(CHANNEL, "RUNNER Safe Zone", NotificationManager.IMPORTANCE_HIGH);
            channel.setDescription("Surveillance de proximité Bluetooth");
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) nm.createNotificationChannel(channel);
        }
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public void onDestroy() {
        stopScanning();
        super.onDestroy();
    }
}
