package com.example.runner;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanResult;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.location.Location;
import android.location.LocationManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Queue;
import java.util.UUID;

/**
 * Independent RUNNER controller.
 * FE22 command framing mirrors the PLEVO RUNNER protocol: 17-byte padded
 * payload + Antilost XOR/check byte. No PLEVO account or web API is used.
 */
public class MainActivity extends Activity {

    private static final int BG = Color.rgb(7, 12, 20);
    private static final int PANEL = Color.rgb(17, 28, 42);
    private static final int PANEL_2 = Color.rgb(24, 39, 56);
    private static final int CYAN = Color.rgb(40, 218, 211);
    private static final int BLUE = Color.rgb(20, 150, 235);
    private static final int WHITE = Color.rgb(242, 248, 252);
    private static final int MUTED = Color.rgb(160, 180, 197);

    private static final String RUNNER_MAC = "D8:A9:8B:CF:0D:0A";
    private static final String PREFS = "runner_local_settings";
    private static final String NOTIFICATION_CHANNEL = "runner_safety";

    private static final UUID SERVICE_UUID = UUID.fromString("0000fe20-0000-1000-8000-00805f9b34fb");
    private static final UUID FE21_UUID = UUID.fromString("0000fe21-0000-1000-8000-00805f9b34fb");
    private static final UUID FE22_UUID = UUID.fromString("0000fe22-0000-1000-8000-00805f9b34fb");
    private static final UUID FE23_UUID = UUID.fromString("0000fe23-0000-1000-8000-00805f9b34fb");
    private static final UUID FE25_UUID = UUID.fromString("0000fe25-0000-1000-8000-00805f9b34fb");
    private static final UUID FE27_UUID = UUID.fromString("0000fe27-0000-1000-8000-00805f9b34fb");
    private static final UUID CCCD_UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");

    private BluetoothAdapter adapter;
    private BluetoothGatt gatt;
    private BluetoothGattCharacteristic commandChar;
    private BluetoothGattCharacteristic fe21Char;
    private final Queue<byte[]> writeQueue = new ArrayDeque<>();
    private final List<BluetoothGattDescriptor> descriptorQueue = new ArrayList<>();
    private boolean writing = false;
    private boolean writingDescriptors = false;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean weighing = false;
    private boolean safeZoneEnabled = false;
    private boolean safeZoneAlerted = false;
    private int farSamples = 0;
    private int lastRssi = -100;
    private float estimatedDistance = -1f;
    private boolean backLocked = false;
    private boolean sideLocked = false;
    private boolean lockStateKnown = false;
    private String morseCode = "0000";
    private String weightTextValue = "--.--- kg";

    private TextView connectionLabel;
    private TextView backStateLabel;
    private TextView sideStateLabel;
    private TextView weightLabel;
    private TextView morseLabel;
    private TextView safeZoneLabel;
    private TextView distanceLabel;
    private Button backLockButton;
    private Button sideLockButton;
    private Button weightStartButton;
    private Button safeZoneButton;
    private Button safeZoneToggleButton;
    private EditText[] morseInputs;

    private final Runnable weightRunnable = new Runnable() {
        @Override public void run() {
            if (!weighing || commandChar == null || gatt == null) return;
            sendFe22(new byte[]{2, 1});
            handler.postDelayed(this, 1000);
        }
    };

    private final Runnable rssiRunnable = new Runnable() {
        @Override public void run() {
            if (!safeZoneEnabled || gatt == null) return;
            if (hasConnectPermission()) {
                try { gatt.readRemoteRssi(); } catch (SecurityException ignored) { }
            }
            handler.postDelayed(this, 2200);
        }
    };

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        safeZoneEnabled = prefs.getBoolean("safe_zone", false);
        morseCode = prefs.getString("morse", "0000");
        BluetoothManager manager = (BluetoothManager) getSystemService(Context.BLUETOOTH_SERVICE);
        adapter = manager == null ? null : manager.getAdapter();
        createNotificationChannel();
        showConnectionScreen();
        requestPermissionsIfNeeded();
    }

    // ---------------------------- UI ----------------------------

    private int dp(float value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    private LinearLayout page() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20), dp(18), dp(20), dp(18));
        root.setBackgroundColor(BG);
        return root;
    }

    private TextView text(String value, int size, int color) {
        TextView t = new TextView(this);
        t.setText(value);
        t.setTextSize(size);
        t.setTextColor(color);
        t.setGravity(Gravity.CENTER);
        return t;
    }

    private TextView heading(String value) {
        TextView t = text(value, 23, CYAN);
        t.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        t.setPadding(0, dp(8), 0, dp(12));
        return t;
    }

    private GradientDrawable shape(int color, int stroke) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(18));
        d.setStroke(dp(1), stroke);
        return d;
    }

    private Button action(String value, boolean primary) {
        Button b = new Button(this);
        b.setText(value);
        b.setTextColor(WHITE);
        b.setTextSize(15);
        b.setAllCaps(false);
        b.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        b.setPadding(dp(12), dp(12), dp(12), dp(12));
        b.setBackground(shape(primary ? Color.rgb(0, 116, 151) : PANEL_2, primary ? CYAN : BLUE));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(54));
        p.setMargins(0, dp(6), 0, dp(6));
        b.setLayoutParams(p);
        return b;
    }

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(14), dp(12), dp(14), dp(12));
        c.setBackground(shape(PANEL, Color.rgb(35, 73, 93)));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.setMargins(0, dp(7), 0, dp(7));
        c.setLayoutParams(p);
        return c;
    }

    private void addHeader(LinearLayout root, String subtitle) {
        TextView title = heading("RUNNER");
        root.addView(title);
        TextView sub = text(subtitle, 12, MUTED);
        sub.setPadding(0, 0, 0, dp(10));
        root.addView(sub);
    }

    private void showConnectionScreen() {
        LinearLayout root = page();
        root.setGravity(Gravity.CENTER);
        ImageView hero = new ImageView(this);
        hero.setImageResource(R.drawable.bg_device_list_runner);
        hero.setScaleType(ImageView.ScaleType.FIT_CENTER);
        root.addView(hero, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        TextView title = heading("THE RUNNER");
        root.addView(title);
        TextView sub = text(isConnected() ? "Valise connectée" : "Commande Bluetooth indépendante", 13, MUTED);
        root.addView(sub);
        Button connect = action(isConnected() ? "CONNECTÉE" : "CONNECTER LA VALISE", true);
        connect.setOnClickListener(v -> startScan());
        root.addView(connect);
        if (isConnected()) {
            Button menu = action("OUVRIR LES COMMANDES", false);
            menu.setOnClickListener(v -> showMainMenu());
            root.addView(menu);
        }
        setContentView(root);
    }

    private void showMainMenu() {
        LinearLayout root = page();
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        ImageView hero = new ImageView(this);
        hero.setImageResource(R.drawable.bg_device_runner);
        hero.setScaleType(ImageView.ScaleType.FIT_CENTER);
        root.addView(hero, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(250)));
        TextView title = heading("RUNNER");
        root.addView(title);
        connectionLabel = text(isConnected() ? "● CONNECTÉE" : "○ DÉCONNECTÉE", 13, isConnected() ? CYAN : MUTED);
        root.addView(connectionLabel);
        Button lock = action("VERROUILLAGE AVANT / ARRIÈRE", true);
        lock.setOnClickListener(v -> showLockScreen()); root.addView(lock);
        Button weigh = action("PESÉE ET CALIBRAGE", false);
        weigh.setOnClickListener(v -> showWeightScreen()); root.addView(weigh);
        safeZoneButton = action(safeZoneEnabled ? "SAFE ZONE : ACTIVÉE" : "SAFE ZONE : DÉSACTIVÉE", false);
        safeZoneButton.setOnClickListener(v -> showSafeZoneScreen()); root.addView(safeZoneButton);
        Button morse = action("CODE MORSE", false);
        morse.setOnClickListener(v -> showMorseScreen()); root.addView(morse);
        Button map = action("LOCALISATION — GOOGLE MAPS", false);
        map.setOnClickListener(v -> openGoogleMaps()); root.addView(map);
        Button reconnect = action("RECHERCHER RUNNER", false);
        reconnect.setOnClickListener(v -> startScan()); root.addView(reconnect);
        setContentView(root);
    }

    private void showLockScreen() {
        LinearLayout root = page();
        addHeader(root, "ÉTAT DES DEUX VERROUS");
        LinearLayout c = card();
        backStateLabel = text("BACK : " + lockText(backLocked), 17, WHITE);
        c.addView(backStateLabel);
        root.addView(c);
        backLockButton = action(backLocked ? "DÉVERROUILLER BACK" : "VERROUILLER BACK", true);
        backLockButton.setOnClickListener(v -> setBackLock(!backLocked)); root.addView(backLockButton);
        LinearLayout s = card();
        sideStateLabel = text("SIDE : " + lockText(sideLocked), 17, WHITE);
        s.addView(sideStateLabel);
        root.addView(s);
        sideLockButton = action(sideLocked ? "DÉVERROUILLER SIDE" : "VERROUILLER SIDE", true);
        sideLockButton.setOnClickListener(v -> setSideLock(!sideLocked)); root.addView(sideLockButton);
        Button refresh = action("LIRE L'ÉTAT RÉEL DES VERROUS", false);
        refresh.setOnClickListener(v -> queryLockStatus()); root.addView(refresh);
        Button back = action("RETOUR", false);
        back.setOnClickListener(v -> showMainMenu()); root.addView(back);
        updateLockUi();
        setContentView(root);
        if (isConnected()) queryLockStatus();
    }

    private String lockText(boolean locked) { return locked ? "VERROUILLÉ" : "OUVERT"; }

    private void updateLockUi() {
        if (backStateLabel != null) backStateLabel.setText("BACK : " + (lockStateKnown ? lockText(backLocked) : "ÉTAT INCONNU"));
        if (sideStateLabel != null) sideStateLabel.setText("SIDE : " + (lockStateKnown ? lockText(sideLocked) : "ÉTAT INCONNU"));
        if (backLockButton != null) { backLockButton.setText(backLocked ? "DÉVERROUILLER BACK" : "VERROUILLER BACK"); backLockButton.setEnabled(isConnected() && lockStateKnown); }
        if (sideLockButton != null) { sideLockButton.setText(sideLocked ? "DÉVERROUILLER SIDE" : "VERROUILLER SIDE"); sideLockButton.setEnabled(isConnected() && lockStateKnown); }
    }

    private void showWeightScreen() {
        LinearLayout root = page();
        addHeader(root, "PESÉE RUNNER — FIRMWARE 30");
        LinearLayout c = card();
        weightLabel = text(weightTextValue, 34, WHITE);
        weightLabel.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        c.addView(weightLabel);
        root.addView(c);
        weightStartButton = action(weighing ? "ARRÊTER LA PESÉE" : "DÉMARRER LA PESÉE", true);
        weightStartButton.setOnClickListener(v -> startOrStopWeighing()); root.addView(weightStartButton);
        Button calibrate = action("CALIBRER LA PESÉE", false);
        calibrate.setOnClickListener(v -> calibrateWeight()); root.addView(calibrate);
        Button back = action("RETOUR", false);
        back.setOnClickListener(v -> showMainMenu()); root.addView(back);
        setContentView(root);
    }

    private void showMorseScreen() {
        LinearLayout root = page();
        addHeader(root, "CODE MORSE — 4 CHIFFRES");
        TextView info = text("Code actuel : " + morseCode, 17, WHITE);
        morseLabel = info;
        root.addView(info);
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER);
        morseInputs = new EditText[4];
        for (int i = 0; i < 4; i++) {
            EditText e = new EditText(this);
            e.setSingleLine(true);
            e.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
            e.setText(String.valueOf(morseCode.charAt(i)));
            e.setTextColor(WHITE);
            e.setTextSize(24);
            e.setGravity(Gravity.CENTER);
            e.setBackground(shape(PANEL_2, CYAN));
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, dp(58), 1);
            p.setMargins(dp(4), dp(20), dp(4), dp(20));
            row.addView(e, p);
            morseInputs[i] = e;
        }
        root.addView(row);
        Button read = action("LIRE LE CODE DE LA VALISE", false);
        read.setOnClickListener(v -> readMorse()); root.addView(read);
        Button save = action("ENREGISTRER LE NOUVEAU CODE", true);
        save.setOnClickListener(v -> writeMorse()); root.addView(save);
        Button back = action("RETOUR", false);
        back.setOnClickListener(v -> showMainMenu()); root.addView(back);
        setContentView(root);
    }

    private void showSafeZoneScreen() {
        LinearLayout root = page();
        addHeader(root, "ALERTE DE PROXIMITÉ BLUETOOTH");
        safeZoneLabel = text(safeZoneEnabled ? "SAFE ZONE ACTIVÉE" : "SAFE ZONE DÉSACTIVÉE", 20, CYAN);
        root.addView(safeZoneLabel);
        distanceLabel = text(distanceText(), 16, WHITE);
        distanceLabel.setPadding(0, dp(20), 0, dp(20));
        root.addView(distanceLabel);
        safeZoneToggleButton = action(safeZoneEnabled ? "DÉSACTIVER SAFE ZONE" : "ACTIVER SAFE ZONE", true);
        safeZoneToggleButton.setOnClickListener(v -> toggleSafeZone()); root.addView(safeZoneToggleButton);
        TextView note = text("Le seuil de 20 m est estimé à partir du signal Bluetooth (RSSI). Les murs, le corps et les interférences peuvent modifier l'estimation.", 12, MUTED);
        root.addView(note);
        Button back = action("RETOUR", false);
        back.setOnClickListener(v -> showMainMenu()); root.addView(back);
        setContentView(root);
    }

    private String distanceText() {
        if (!isConnected()) return "Valise non connectée";
        if (estimatedDistance < 0) return "Mesure de proximité en attente…";
        return String.format(Locale.FRANCE, "Distance estimée : %.1f m  (RSSI %d dBm)", estimatedDistance, lastRssi);
    }

    // ------------------------- Permissions -------------------------

    private void requestPermissionsIfNeeded() {
        List<String> needed = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 31) {
            if (checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) != PackageManager.PERMISSION_GRANTED) needed.add(Manifest.permission.BLUETOOTH_SCAN);
            if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) needed.add(Manifest.permission.BLUETOOTH_CONNECT);
        } else if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.ACCESS_FINE_LOCATION);
        }
        if (checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) needed.add(Manifest.permission.ACCESS_COARSE_LOCATION);
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) needed.add(Manifest.permission.POST_NOTIFICATIONS);
        if (!needed.isEmpty()) requestPermissions(needed.toArray(new String[0]), 41);
    }

    private boolean hasScanPermission() {
        if (Build.VERSION.SDK_INT >= 31) return checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
        return checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean hasConnectPermission() {
        return Build.VERSION.SDK_INT < 31 || checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
    }

    // --------------------------- BLE scan ---------------------------

    @SuppressLint("MissingPermission")
    private void startScan() {
        if (!hasScanPermission()) { requestPermissionsIfNeeded(); toast("Autorise Bluetooth et localisation pour continuer."); return; }
        if (adapter == null || !adapter.isEnabled()) { toast("Active le Bluetooth du téléphone."); return; }
        closeGatt();
        BluetoothLeScanner scanner = adapter.getBluetoothLeScanner();
        if (scanner == null) { toast("Scanner Bluetooth indisponible."); return; }
        toast("Recherche de RUNNER…");
        showConnectionScreen();
        scanner.startScan(scanCallback);
        handler.postDelayed(() -> {
            try { scanner.stopScan(scanCallback); } catch (Exception ignored) { }
            if (gatt == null) toast("RUNNER non trouvée. Réessaie près de la valise.");
        }, 12000);
    }

    private final ScanCallback scanCallback = new ScanCallback() {
        @SuppressLint("MissingPermission")
        @Override public void onScanResult(int callbackType, ScanResult result) {
            BluetoothDevice device = result.getDevice();
            String name = "";
            try { name = device.getName(); } catch (SecurityException ignored) { }
            if ((name != null && name.equalsIgnoreCase("RUNNER")) || RUNNER_MAC.equalsIgnoreCase(device.getAddress())) {
                BluetoothLeScanner scanner = adapter.getBluetoothLeScanner();
                if (scanner != null) try { scanner.stopScan(this); } catch (Exception ignored) { }
                runOnUiThread(() -> toast("RUNNER trouvée — connexion…"));
                gatt = device.connectGatt(MainActivity.this, false, gattCallback, BluetoothDevice.TRANSPORT_LE);
            }
        }
        @Override public void onScanFailed(int errorCode) { runOnUiThread(() -> toast("Erreur scan BLE : " + errorCode)); }
    };

    // ----------------------- BLE GATT + notifications -----------------------

    private final BluetoothGattCallback gattCallback = new BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        @Override public void onConnectionStateChange(BluetoothGatt bluetoothGatt, int status, int newState) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                runOnUiThread(() -> toast("Bluetooth connecté — lecture des services…"));
                bluetoothGatt.discoverServices();
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                stopWeighing();
                handler.removeCallbacks(rssiRunnable);
                if (safeZoneEnabled) sendAlert("SAFE ZONE", "La connexion Bluetooth avec RUNNER est perdue.");
                commandChar = null;
                fe21Char = null;
                writeQueue.clear();
                writing = false;
                if (gatt == bluetoothGatt) gatt = null;
                runOnUiThread(() -> { toast("RUNNER déconnectée."); showConnectionScreen(); });
            }
        }

        @SuppressLint("MissingPermission")
        @Override public void onServicesDiscovered(BluetoothGatt bluetoothGatt, int status) {
            if (status != BluetoothGatt.GATT_SUCCESS) { runOnUiThread(() -> toast("Échec de découverte des services.")); return; }
            BluetoothGattService service = bluetoothGatt.getService(SERVICE_UUID);
            if (service == null) { runOnUiThread(() -> toast("Service FE20 introuvable.")); return; }
            commandChar = service.getCharacteristic(FE22_UUID);
            fe21Char = service.getCharacteristic(FE21_UUID);
            if (commandChar == null) { runOnUiThread(() -> toast("Caractéristique FE22 introuvable.")); return; }
            descriptorQueue.clear();
            UUID[] notifyIds = new UUID[]{FE22_UUID, FE23_UUID, FE25_UUID, FE27_UUID, FE21_UUID};
            for (UUID id : notifyIds) {
                BluetoothGattCharacteristic ch = service.getCharacteristic(id);
                if (ch == null) continue;
                int props = ch.getProperties();
                if ((props & (BluetoothGattCharacteristic.PROPERTY_NOTIFY | BluetoothGattCharacteristic.PROPERTY_INDICATE)) == 0) continue;
                bluetoothGatt.setCharacteristicNotification(ch, true);
                BluetoothGattDescriptor d = ch.getDescriptor(CCCD_UUID);
                if (d != null) {
                    d.setValue((props & BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0
                            ? BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
                            : BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
                    descriptorQueue.add(d);
                }
            }
            runOnUiThread(() -> { toast("RUNNER connectée."); showMainMenu(); });
            if (safeZoneEnabled) { startSafeZoneService(); handler.post(rssiRunnable); }
            writeNextDescriptor(bluetoothGatt);
        }

        @SuppressLint("MissingPermission")
        @Override public void onDescriptorWrite(BluetoothGatt bluetoothGatt, BluetoothGattDescriptor descriptor, int status) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                runOnUiThread(() -> toast("Notification BLE non activée : " + status));
            }
            writeNextDescriptor(bluetoothGatt);
        }

        @Override public void onCharacteristicChanged(BluetoothGatt bluetoothGatt, BluetoothGattCharacteristic characteristic) {
            byte[] data = characteristic.getValue();
            processNotification(characteristic.getUuid(), data);
        }

        @Override public void onCharacteristicChanged(BluetoothGatt bluetoothGatt, BluetoothGattCharacteristic characteristic, byte[] value) {
            processNotification(characteristic.getUuid(), value);
        }

        @SuppressLint("MissingPermission")
        @Override public void onCharacteristicWrite(BluetoothGatt bluetoothGatt, BluetoothGattCharacteristic characteristic, int status) {
            writing = false;
            if (status != BluetoothGatt.GATT_SUCCESS) runOnUiThread(() -> toast("Écriture BLE refusée : " + status));
            pumpWriteQueue();
        }

        @Override public void onReadRemoteRssi(BluetoothGatt bluetoothGatt, int rssi, int status) {
            if (status != BluetoothGatt.GATT_SUCCESS) return;
            lastRssi = rssi;
            // Approximation initiale: txPower -59 dBm, path-loss exponent 2.
            estimatedDistance = (float) Math.pow(10.0, (-59.0 - rssi) / 20.0);
            runOnUiThread(() -> { if (distanceLabel != null) distanceLabel.setText(distanceText()); });
        }
    };

    @SuppressLint("MissingPermission")
    private void writeNextDescriptor(BluetoothGatt bluetoothGatt) {
        if (descriptorQueue.isEmpty()) {
            if (!writingDescriptors) {
                writingDescriptors = true;
                handler.postDelayed(() -> { queryLockStatus(); readMorse(); }, 350);
            }
            return;
        }
        BluetoothGattDescriptor next = descriptorQueue.remove(0);
        if (!bluetoothGatt.writeDescriptor(next)) writeNextDescriptor(bluetoothGatt);
    }

    private void processNotification(UUID uuid, byte[] packet) {
        if (packet == null || packet.length < 2) return;
        byte[] decoded = decodePlevoPacket(packet);
        if (decoded == null) return;
        runOnUiThread(() -> {
            if (decoded.length >= 2 && decoded[0] == 1) {
                int state = decoded[1] & 0xff;
                if (state <= 3) {
                    lockStateKnown = true;
                    backLocked = (state & 1) != 0;
                    sideLocked = (state & 2) != 0;
                    updateLockUi();
                } else {
                    lockStateKnown = false;
                    updateLockUi();
                    toast("État du verrou non confirmé par la valise.");
                }
            } else if (decoded.length >= 4 && decoded[0] == 2 && decoded[1] == 1) {
                int raw = ((decoded[2] & 0xff) << 8) | (decoded[3] & 0xff);
                weightTextValue = String.format(Locale.US, "%.3f kg", raw / 1000.0f);
                if (weightLabel != null) weightLabel.setText(weightTextValue);
            } else if (decoded.length >= 3 && decoded[0] == 2 && decoded[1] == 2) {
                toast(decoded[2] == 1 ? "Calibrage confirmé par RUNNER." : "Calibrage non confirmé.");
            } else if (decoded.length >= 6 && decoded[0] == 11) {
                if (decoded[1] == 0) {
                    morseCode = "" + (decoded[2] & 0xff) + (decoded[3] & 0xff) + (decoded[4] & 0xff) + (decoded[5] & 0xff);
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString("morse", morseCode).apply();
                    if (morseLabel != null) morseLabel.setText("Code actuel : " + morseCode);
                    if (morseInputs != null) for (int i = 0; i < 4; i++) morseInputs[i].setText(String.valueOf(morseCode.charAt(i)));
                } else if (decoded[1] == 1) {
                    toast("Nouveau code Morse accepté par RUNNER.");
                }
            }
        });
    }

    private boolean isConnected() { return gatt != null && commandChar != null; }

    // ----------------------- Exact FE22 command framing -----------------------

    private byte[] pad17(byte[] command) {
        byte[] padded = new byte[17];
        System.arraycopy(command, 0, padded, 0, Math.min(command.length, padded.length));
        return padded;
    }

    /** Antilost XOR check byte, matching the PLEVO packet transform. */
    private byte[] encodePlevoPacket(byte[] plain) {
        byte[] key = "Antilost".getBytes(StandardCharsets.US_ASCII);
        int check = 0;
        for (byte value : plain) {
            int v = value & 0xff;
            for (int bit = 0; bit < 8; bit++) {
                if ((v & 1) != 0) check ^= key[bit] & 0xff;
                v >>>= 1;
            }
        }
        byte[] out = new byte[plain.length + 1];
        out[0] = (byte) check;
        for (int i = 0; i < plain.length; i++) out[i + 1] = (byte) (check ^ (plain[i] & 0xff));
        return out;
    }

    private byte[] decodePlevoPacket(byte[] packet) {
        if (packet.length < 2) return null;
        int check = packet[0] & 0xff;
        byte[] plain = new byte[packet.length - 1];
        for (int i = 1; i < packet.length; i++) plain[i - 1] = (byte) ((packet[i] & 0xff) ^ check);
        byte[] expected = encodePlevoPacket(plain);
        if (expected.length != packet.length) return null;
        for (int i = 0; i < packet.length; i++) if (expected[i] != packet[i]) return null;
        return plain;
    }

    private void sendFe22(byte[] command) {
        if (!isConnected()) { toast("Connecte d'abord RUNNER."); return; }
        byte[] framed = encodePlevoPacket(pad17(command));
        writeQueue.add(framed);
        pumpWriteQueue();
    }

    @SuppressLint("MissingPermission")
    private void pumpWriteQueue() {
        if (writing || writeQueue.isEmpty() || gatt == null || commandChar == null) return;
        byte[] next = writeQueue.poll();
        commandChar.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
        commandChar.setValue(next);
        writing = true;
        if (!gatt.writeCharacteristic(commandChar)) {
            writing = false;
            runOnUiThread(() -> toast("Le téléphone a refusé l'écriture FE22."));
            handler.postDelayed(this::pumpWriteQueue, 120);
        }
    }

    // ----------------------- Lock control -----------------------

    private void queryLockStatus() {
        lockStateKnown = false;
        updateLockUi();
        sendFe22(new byte[]{1, 3});
    }

    private void setBackLock(boolean lock) {
        if (!isConnected()) { toast("Connecte d'abord RUNNER."); return; }
        if (!lockStateKnown) { queryLockStatus(); toast("Lecture de l'état des verrous… réessaie dans un instant."); return; }
        boolean side = sideLocked;
        sendFe22(new byte[]{1, (byte) (lock ? 1 : 0), (byte) (side ? 1 : 0)});
        lockStateKnown = false;
        updateLockUi();
        handler.postDelayed(this::queryLockStatus, 900);
    }

    private void setSideLock(boolean lock) {
        if (!isConnected()) { toast("Connecte d'abord RUNNER."); return; }
        if (!lockStateKnown) { queryLockStatus(); toast("Lecture de l'état des verrous… réessaie dans un instant."); return; }
        boolean back = backLocked;
        sendFe22(new byte[]{1, (byte) (back ? 1 : 0), (byte) (lock ? 1 : 0)});
        lockStateKnown = false;
        updateLockUi();
        handler.postDelayed(this::queryLockStatus, 900);
    }

    // ----------------------- Weight -----------------------

    private void startOrStopWeighing() {
        if (!isConnected()) { toast("Connecte d'abord RUNNER."); return; }
        if (weighing) { stopWeighing(); return; }
        weighing = true;
        if (weightStartButton != null) weightStartButton.setText("ARRÊTER LA PESÉE");
        sendFe22(new byte[]{2, 0});
        handler.postDelayed(weightRunnable, 1000);
    }

    private void stopWeighing() {
        weighing = false;
        handler.removeCallbacks(weightRunnable);
        if (weightStartButton != null) weightStartButton.setText("DÉMARRER LA PESÉE");
    }

    private void calibrateWeight() {
        if (!weighing) { toast("Démarre d'abord la pesée."); return; }
        new AlertDialog.Builder(this)
                .setTitle("Calibrage")
                .setMessage("Pose la valise vide sur une surface plane avant de continuer.")
                .setNegativeButton("Annuler", null)
                .setPositiveButton("Calibrer", (d, w) -> sendFe22(new byte[]{2, 2}))
                .show();
    }

    // ----------------------- Morse -----------------------

    private void readMorse() { sendFe22(new byte[]{11, 0}); }

    private void writeMorse() {
        if (morseInputs == null) return;
        int[] digits = new int[4];
        for (int i = 0; i < 4; i++) {
            String value = morseInputs[i].getText().toString().trim();
            if (value.length() != 1 || value.charAt(0) < '0' || value.charAt(0) > '9') {
                toast("Chaque case doit contenir un chiffre de 0 à 9."); return;
            }
            digits[i] = value.charAt(0) - '0';
        }
        sendFe22(new byte[]{11, 1, (byte) digits[0], (byte) digits[1], (byte) digits[2], (byte) digits[3]});
        morseCode = "" + digits[0] + digits[1] + digits[2] + digits[3];
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString("morse", morseCode).apply();
    }

    // ----------------------- SAFE ZONE / RSSI -----------------------

    private void toggleSafeZone() {
        safeZoneEnabled = !safeZoneEnabled;
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean("safe_zone", safeZoneEnabled).apply();
        farSamples = 0;
        safeZoneAlerted = false;
        handler.removeCallbacks(rssiRunnable);
        if (safeZoneEnabled) { startSafeZoneService(); if (isConnected()) handler.post(rssiRunnable); } else stopSafeZoneService();
        if (safeZoneEnabled && !isConnected()) toast("SAFE ZONE sera surveillée après connexion à RUNNER.");
        if (safeZoneButton != null) safeZoneButton.setText(safeZoneEnabled ? "SAFE ZONE : ACTIVÉE" : "SAFE ZONE : DÉSACTIVÉE");
        if (safeZoneToggleButton != null) safeZoneToggleButton.setText(safeZoneEnabled ? "DÉSACTIVER SAFE ZONE" : "ACTIVER SAFE ZONE");
        if (safeZoneLabel != null) safeZoneLabel.setText(safeZoneEnabled ? "SAFE ZONE ACTIVÉE" : "SAFE ZONE DÉSACTIVÉE");
    }

    private void startSafeZoneService() {
        Intent intent = new Intent(this, SafeZoneService.class).setAction(SafeZoneService.ACTION_START);
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent); else startService(intent);
    }

    private void stopSafeZoneService() {
        Intent intent = new Intent(this, SafeZoneService.class).setAction(SafeZoneService.ACTION_STOP);
        startService(intent);
    }

    private void sendAlert(String title, String message) {
        runOnUiThread(() -> toast(message));
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(this, NOTIFICATION_CHANNEL)
                    : new Notification.Builder(this);
            b.setSmallIcon(android.R.drawable.stat_sys_warning).setContentTitle(title).setContentText(message).setAutoCancel(true).setPriority(Notification.PRIORITY_HIGH);
            nm.notify(2026, b.build());
            Vibrator vibrator = (Vibrator) getSystemService(VIBRATOR_SERVICE);
            if (vibrator != null && vibrator.hasVibrator()) {
                if (Build.VERSION.SDK_INT >= 26) vibrator.vibrate(VibrationEffect.createOneShot(700, VibrationEffect.DEFAULT_AMPLITUDE));
                else vibrator.vibrate(700);
            }
        } catch (Exception ignored) { }
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel channel = new NotificationChannel(NOTIFICATION_CHANNEL, "RUNNER Safe Zone", NotificationManager.IMPORTANCE_HIGH);
            channel.setDescription("Alertes de proximité Bluetooth de la valise RUNNER");
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) nm.createNotificationChannel(channel);
        }
    }

    // ----------------------- Google Maps / phone location -----------------------

    @SuppressLint("MissingPermission")
    private void openGoogleMaps() {
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED &&
                checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            requestPermissionsIfNeeded();
            toast("Autorise la localisation du téléphone puis réessaie.");
            return;
        }
        Location best = null;
        try {
            LocationManager lm = (LocationManager) getSystemService(LOCATION_SERVICE);
            if (lm != null) {
                Location gps = lm.getLastKnownLocation(LocationManager.GPS_PROVIDER);
                Location net = lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER);
                if (gps != null) best = gps;
                if (net != null && (best == null || net.getTime() > best.getTime())) best = net;
            }
        } catch (Exception ignored) { }
        Uri uri;
        if (best != null) {
            String q = String.format(Locale.US, "%.6f,%.6f(RUNNER - dernière position du téléphone)", best.getLatitude(), best.getLongitude());
            uri = Uri.parse("geo:" + best.getLatitude() + "," + best.getLongitude() + "?q=" + Uri.encode(q));
        } else {
            uri = Uri.parse("geo:0,0?q=" + Uri.encode("RUNNER - position à enregistrer"));
        }
        try { startActivity(new Intent(Intent.ACTION_VIEW, uri).setPackage("com.google.android.apps.maps")); }
        catch (Exception noMaps) {
            try { startActivity(new Intent(Intent.ACTION_VIEW, uri)); }
            catch (Exception e) { toast("Google Maps n'est pas disponible sur ce téléphone."); }
        }
    }

    private void closeGatt() {
        if (gatt != null) {
            try { gatt.disconnect(); gatt.close(); } catch (Exception ignored) { }
            gatt = null;
        }
        commandChar = null;
        fe21Char = null;
        writing = false;
        writingDescriptors = false;
        writeQueue.clear();
    }

    private void toast(String message) { Toast.makeText(this, message, Toast.LENGTH_SHORT).show(); }

    @Override protected void onDestroy() {
        stopWeighing();
        handler.removeCallbacksAndMessages(null);
        closeGatt();
        super.onDestroy();
    }
}
