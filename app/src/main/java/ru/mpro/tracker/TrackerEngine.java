package ru.mpro.tracker;

import android.Manifest;
import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.BluetoothStatusCodes;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

@SuppressLint("StaticFieldLeak") // Only the application context is retained.
public final class TrackerEngine implements LocationListener {
    public interface Listener { void onState(Snapshot snapshot); }

    public static final class DeviceInfo {
        public final String name, address;
        public final int rssi;
        public final long seenAt;
        DeviceInfo(String name, String address, int rssi, long seenAt) {
            this.name = name; this.address = address; this.rssi = rssi; this.seenAt = seenAt;
        }
        public String title() { return (name == null || name.trim().isEmpty()) ? "BLE-устройство" : name; }
    }

    public static final class Snapshot {
        public final boolean scanning, connected;
        public final String selectedAddress, selectedName, message;
        public final int rssi;
        public final long lastSeen;
        public final List<DeviceInfo> devices;
        public final List<String> gattLines;
        Snapshot(boolean scanning, boolean connected, String selectedAddress, String selectedName,
                 String message, int rssi, long lastSeen, List<DeviceInfo> devices, List<String> gattLines) {
            this.scanning = scanning; this.connected = connected; this.selectedAddress = selectedAddress;
            this.selectedName = selectedName; this.message = message; this.rssi = rssi;
            this.lastSeen = lastSeen; this.devices = devices; this.gattLines = gattLines;
        }
    }

    private static final UUID IMMEDIATE_ALERT_SERVICE = UUID.fromString("00001802-0000-1000-8000-00805f9b34fb");
    private static final UUID ALERT_LEVEL = UUID.fromString("00002a06-0000-1000-8000-00805f9b34fb");
    private static final UUID FFE0_SERVICE = UUID.fromString("0000ffe0-0000-1000-8000-00805f9b34fb");
    private static final UUID FFE1_CHARACTERISTIC = UUID.fromString("0000ffe1-0000-1000-8000-00805f9b34fb");
    private static final UUID M_PRO_SERVICE = UUID.fromString("1236fccd-d966-1222-8333-bef9c223df6a");
    private static final UUID M_PRO_WRITE = UUID.fromString("1236fccf-d966-1222-8333-bef9c223df6a");
    private static final UUID M_PRO_NOTIFY = UUID.fromString("1236fcce-d966-1222-8333-bef9c223df6a");
    private static final UUID CLIENT_CONFIG = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");
    // Command used by FindTag 1.2.27 for "find device" on this hardware revision.
    private static final byte[] M_PRO_RING = new byte[]{0x55, 0x02, 0x00, 0x00, 0x59};
    private static volatile TrackerEngine instance;

    public static TrackerEngine get(Context context) {
        if (instance == null) synchronized (TrackerEngine.class) {
            if (instance == null) instance = new TrackerEngine(context.getApplicationContext());
        }
        return instance;
    }

    private final Context context;
    private final SharedPreferences prefs;
    private final TrackerStore store;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();
    private final Map<String, DeviceInfo> devices = new LinkedHashMap<>();
    private final List<String> gattLines = new ArrayList<>();
    private BluetoothLeScanner scanner;
    private BluetoothGatt gatt;
    private boolean scanning, connected, ringPending, locationRequested;
    private String selectedAddress, selectedName, message = "Готов к поиску";
    private int selectedRssi = -127;
    private long lastSeen, lastSaved;
    private Location lastLocation;

    private TrackerEngine(Context context) {
        this.context = context;
        prefs = context.getSharedPreferences("tracker", Context.MODE_PRIVATE);
        store = new TrackerStore(context);
        selectedAddress = prefs.getString("address", null);
        selectedName = prefs.getString("name", null);
    }

    public TrackerStore store() { return store; }
    public String selectedAddress() { return selectedAddress; }
    public void addListener(Listener listener) { listeners.add(listener); listener.onState(snapshot()); }
    public void removeListener(Listener listener) { listeners.remove(listener); }

    public Snapshot snapshot() {
        List<DeviceInfo> list;
        synchronized (devices) { list = new ArrayList<>(devices.values()); }
        list.sort(Comparator.comparingInt((DeviceInfo d) -> d.rssi).reversed());
        return new Snapshot(scanning, connected, selectedAddress, selectedName, message, selectedRssi,
                lastSeen, Collections.unmodifiableList(list), Collections.unmodifiableList(new ArrayList<>(gattLines)));
    }

    private void publish() {
        Snapshot snapshot = snapshot();
        main.post(() -> { for (Listener listener : listeners) listener.onState(snapshot); });
    }

    @SuppressLint("MissingPermission")
    public void start() {
        if (!hasBluetoothPermissions()) { message = "Нужны разрешения Bluetooth"; publish(); return; }
        BluetoothManager manager = context.getSystemService(BluetoothManager.class);
        BluetoothAdapter adapter = manager == null ? null : manager.getAdapter();
        if (adapter == null) { message = "Bluetooth LE не поддерживается"; publish(); return; }
        if (!adapter.isEnabled()) { message = "Включите Bluetooth"; publish(); return; }
        requestLocation();
        if (scanning) return;
        scanner = adapter.getBluetoothLeScanner();
        if (scanner == null) { message = "Не удалось запустить BLE-сканер"; publish(); return; }
        try {
            ScanSettings settings = new ScanSettings.Builder()
                    .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build();
            scanner.startScan(null, settings, scanCallback);
            scanning = true; message = selectedAddress == null ? "Ищу метку…" : "Наблюдение активно";
        } catch (SecurityException | IllegalStateException e) {
            message = "Ошибка сканирования: " + e.getMessage();
        }
        publish();
    }

    @SuppressLint("MissingPermission")
    public void stop() {
        if (scanner != null && scanning) try { scanner.stopScan(scanCallback); } catch (SecurityException ignored) { }
        scanning = false; message = "Сканирование остановлено"; publish();
    }

    @SuppressLint("MissingPermission")
    public void select(DeviceInfo device) {
        selectedAddress = device.address; selectedName = device.title();
        prefs.edit().putString("address", selectedAddress).putString("name", selectedName).apply();
        selectedRssi = device.rssi; lastSeen = device.seenAt;
        message = "Метка выбрана";
        requestLocation();
        recordLocation(System.currentTimeMillis(), selectedRssi, true);
        connect(false); publish();
    }

    public void forget() {
        closeGatt(); selectedAddress = null; selectedName = null; selectedRssi = -127; lastSeen = 0;
        prefs.edit().clear().apply(); message = "Метка удалена"; publish();
    }

    public void ring() { ringPending = true; connect(true); }

    public void stopRing() {
        ringPending = false;
        if (gatt != null && connected && gatt.getService(M_PRO_SERVICE) != null) {
            // M Pro plays a finite melody and has no stop command in the vendor protocol.
            message = "M Pro остановит мелодию автоматически";
            publish();
        } else if (gatt != null && connected) writeKnownAlert((byte) 0);
    }

    public void captureCurrentLocation() {
        requestLocation();
        if (selectedAddress == null) {
            message = "Сначала выберите метку";
        } else if (lastLocation != null && System.currentTimeMillis() - lastLocation.getTime() < 120_000) {
            recordLocation(System.currentTimeMillis(), selectedRssi, true);
            message = "Текущая точка сохранена";
        } else {
            message = "Получаю свежие координаты GPS…";
        }
        publish();
    }

    @SuppressLint("MissingPermission")
    private void connect(boolean forRing) {
        if (selectedAddress == null) { message = "Сначала выберите метку"; publish(); return; }
        if (!hasBluetoothPermissions()) { message = "Нет разрешения Bluetooth"; publish(); return; }
        BluetoothManager manager = context.getSystemService(BluetoothManager.class);
        BluetoothAdapter adapter = manager == null ? null : manager.getAdapter();
        if (adapter == null) return;
        if (connected && gatt != null) {
            if (forRing && !gatt.getServices().isEmpty()) {
                ringPending = false;
                writeKnownAlert((byte) 2);
            }
            return;
        }
        try {
            BluetoothDevice device = adapter.getRemoteDevice(selectedAddress);
            closeGatt();
            message = forRing ? "Подключаюсь для звонка…" : "Подключаюсь…";
            gatt = device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE);
        } catch (IllegalArgumentException | SecurityException e) {
            message = "Не удалось подключиться: " + e.getMessage(); ringPending = false;
        }
        publish();
    }

    @SuppressLint("MissingPermission")
    public boolean writeCustom(String serviceText, String characteristicText, String hex) {
        if (gatt == null || !connected) { message = "Сначала подключитесь к метке"; publish(); return false; }
        try {
            UUID serviceUuid = expandUuid(serviceText);
            UUID charUuid = expandUuid(characteristicText);
            byte[] bytes = parseHex(hex);
            BluetoothGattService service = gatt.getService(serviceUuid);
            BluetoothGattCharacteristic characteristic = service == null ? null : service.getCharacteristic(charUuid);
            if (characteristic == null) { message = "Указанный UUID не найден"; publish(); return false; }
            boolean accepted = write(characteristic, bytes);
            message = accepted ? "Команда отправлена: " + toHex(bytes) : "Android отклонил запись";
            publish(); return accepted;
        } catch (RuntimeException e) {
            message = "Некорректный UUID или HEX"; publish(); return false;
        }
    }

    private final ScanCallback scanCallback = new ScanCallback() {
        @SuppressLint("MissingPermission")
        @Override public void onScanResult(int callbackType, ScanResult result) {
            BluetoothDevice device = result.getDevice();
            String address;
            String name = result.getScanRecord() == null ? null : result.getScanRecord().getDeviceName();
            try { address = device.getAddress(); if (name == null) name = device.getName(); }
            catch (SecurityException e) { return; }
            long now = System.currentTimeMillis();
            DeviceInfo info = new DeviceInfo(name, address, result.getRssi(), now);
            synchronized (devices) {
                devices.put(address, info);
                if (devices.size() > 100) devices.entrySet().removeIf(e -> now - e.getValue().seenAt > 120_000);
            }
            if (address.equalsIgnoreCase(selectedAddress)) {
                selectedRssi = result.getRssi(); lastSeen = now;
                if (name != null && !name.isEmpty()) selectedName = name;
                recordLocation(now, selectedRssi);
            }
            publish();
        }

        @Override public void onScanFailed(int errorCode) {
            scanning = false; message = "Ошибка BLE-сканера: " + errorCode; publish();
        }
    };

    private final BluetoothGattCallback gattCallback = new BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        @Override public void onConnectionStateChange(BluetoothGatt current, int status, int newState) {
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                connected = true; message = "Метка подключена";
                recordLocation(System.currentTimeMillis(), selectedRssi, true);
                try { current.discoverServices(); } catch (SecurityException ignored) { }
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                connected = false; message = status == BluetoothGatt.GATT_SUCCESS ? "Метка рядом, соединение закрыто" : "Связь потеряна (код " + status + ")";
                if (gatt == current) { try { current.close(); } catch (Exception ignored) { } gatt = null; }
            }
            publish();
        }

        @Override public void onServicesDiscovered(BluetoothGatt current, int status) {
            synchronized (gattLines) {
                gattLines.clear();
                for (BluetoothGattService service : current.getServices()) {
                    gattLines.add("S  " + service.getUuid());
                    for (BluetoothGattCharacteristic c : service.getCharacteristics())
                        gattLines.add("  C  " + c.getUuid() + "  [" + properties(c.getProperties()) + "]");
                }
            }
            BluetoothGattService mPro = current.getService(M_PRO_SERVICE);
            BluetoothGattCharacteristic notify = mPro == null ? null : mPro.getCharacteristic(M_PRO_NOTIFY);
            if (notify != null && enableNotifications(current, notify)) {
                // Ring is sent after CCCD has been written, keeping GATT operations serialized.
                publish();
                return;
            }
            if (ringPending) {
                ringPending = false;
                if (!writeKnownAlert((byte) 2)) message = "Команда звонка не поддерживается. Откройте «Диагностика BLE»";
            }
            publish();
        }

        @Override public void onDescriptorWrite(BluetoothGatt current, BluetoothGattDescriptor descriptor, int status) {
            if (ringPending) {
                ringPending = false;
                if (!writeKnownAlert((byte) 2)) message = "Не удалось отправить команду звонка";
            }
            publish();
        }

        @Override public void onCharacteristicChanged(BluetoothGatt current, BluetoothGattCharacteristic characteristic, byte[] value) {
            handleNotification(characteristic, value);
        }

        @SuppressWarnings("deprecation")
        @Override public void onCharacteristicChanged(BluetoothGatt current, BluetoothGattCharacteristic characteristic) {
            handleNotification(characteristic, characteristic.getValue());
        }

        @Override public void onCharacteristicWrite(BluetoothGatt current, BluetoothGattCharacteristic characteristic, int status) {
            message = status == BluetoothGatt.GATT_SUCCESS ? "Команда звонка отправлена" : "Ошибка записи GATT: " + status;
            publish();
        }
    };

    @SuppressLint("MissingPermission")
    private boolean writeKnownAlert(byte level) {
        if (gatt == null) return false;
        BluetoothGattCharacteristic characteristic = null;
        BluetoothGattService mPro = gatt.getService(M_PRO_SERVICE);
        if (mPro != null && level != 0) {
            characteristic = mPro.getCharacteristic(M_PRO_WRITE);
            if (characteristic != null) {
                boolean accepted = write(characteristic, M_PRO_RING);
                message = accepted ? "Команда звонка отправляется на M Pro…" : "M Pro отклонил команду";
                publish();
                return accepted;
            }
        }
        BluetoothGattService immediate = gatt.getService(IMMEDIATE_ALERT_SERVICE);
        if (immediate != null) characteristic = immediate.getCharacteristic(ALERT_LEVEL);
        if (characteristic == null) {
            BluetoothGattService ffe0 = gatt.getService(FFE0_SERVICE);
            if (ffe0 != null) characteristic = ffe0.getCharacteristic(FFE1_CHARACTERISTIC);
        }
        if (characteristic == null) {
            for (BluetoothGattService service : gatt.getServices()) {
                BluetoothGattCharacteristic candidate = service.getCharacteristic(ALERT_LEVEL);
                if (candidate != null) { characteristic = candidate; break; }
            }
        }
        if (characteristic == null) return false;
        byte value = characteristic.getUuid().equals(FFE1_CHARACTERISTIC) ? (level == 0 ? (byte)0 : (byte)1) : level;
        boolean accepted = write(characteristic, new byte[]{value});
        message = accepted ? "Команда звонка отправляется…" : "Метка отклонила команду звонка";
        publish(); return accepted;
    }

    @SuppressLint("MissingPermission")
    private boolean write(BluetoothGattCharacteristic characteristic, byte[] bytes) {
        int props = characteristic.getProperties();
        int writeType = (props & BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
                ? BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE : BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT;
        if (Build.VERSION.SDK_INT >= 33) return gatt.writeCharacteristic(characteristic, bytes, writeType) == BluetoothStatusCodes.SUCCESS;
        characteristic.setWriteType(writeType); characteristic.setValue(bytes);
        return gatt.writeCharacteristic(characteristic);
    }

    private void recordLocation(long now, int rssi) {
        recordLocation(now, rssi, false);
    }

    private void recordLocation(long now, int rssi, boolean force) {
        if (lastLocation == null || now - lastLocation.getTime() > 120_000 || (!force && now - lastSaved < 20_000)) return;
        lastSaved = now; store.add(now, lastLocation.getLatitude(), lastLocation.getLongitude(), rssi);
    }

    @SuppressLint("MissingPermission")
    private void requestLocation() {
        if (context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return;
        LocationManager manager = context.getSystemService(LocationManager.class);
        if (manager == null) return;
        try {
            Location gps = manager.getLastKnownLocation(LocationManager.GPS_PROVIDER);
            Location network = manager.getLastKnownLocation(LocationManager.NETWORK_PROVIDER);
            lastLocation = newer(gps, network);
            if (!locationRequested) {
                locationRequested = true;
                manager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 10_000, 5, this, Looper.getMainLooper());
                manager.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 15_000, 10, this, Looper.getMainLooper());
            }
        } catch (IllegalArgumentException ignored) { }
    }

    private static Location newer(Location first, Location second) {
        if (first == null) return second; if (second == null) return first;
        return first.getTime() >= second.getTime() ? first : second;
    }

    @Override public void onLocationChanged(Location location) {
        lastLocation = location;
        long now = System.currentTimeMillis();
        if (selectedAddress != null && (connected || (lastSeen > 0 && now - lastSeen < 120_000))) {
            recordLocation(now, selectedRssi, true);
            message = "Местоположение метки обновлено";
            publish();
        }
    }

    @SuppressLint("MissingPermission")
    private boolean enableNotifications(BluetoothGatt current, BluetoothGattCharacteristic characteristic) {
        try {
            if (!current.setCharacteristicNotification(characteristic, true)) return false;
            BluetoothGattDescriptor descriptor = characteristic.getDescriptor(CLIENT_CONFIG);
            if (descriptor == null) return false;
            if (Build.VERSION.SDK_INT >= 33) {
                return current.writeDescriptor(descriptor, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == BluetoothStatusCodes.SUCCESS;
            }
            descriptor.setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
            return current.writeDescriptor(descriptor);
        } catch (SecurityException e) {
            return false;
        }
    }

    private void handleNotification(BluetoothGattCharacteristic characteristic, byte[] value) {
        if (!M_PRO_NOTIFY.equals(characteristic.getUuid()) || value == null || value.length < 5) return;
        int response = value[1] & 0xff;
        if (response == 0x82) {
            message = (value[4] & 1) == 1 ? "M Pro подтвердил звуковой сигнал" : "M Pro отклонил звуковой сигнал";
            publish();
        }
    }

    private boolean hasBluetoothPermissions() {
        return Build.VERSION.SDK_INT < 31 || (context.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED
                && context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED);
    }

    @SuppressLint("MissingPermission")
    private void closeGatt() {
        BluetoothGatt old = gatt; gatt = null; connected = false;
        if (old != null) try { old.disconnect(); old.close(); } catch (Exception ignored) { }
    }

    public static double approximateDistance(int rssi) {
        if (rssi <= -127) return Double.NaN;
        return Math.pow(10.0, (-59.0 - rssi) / 20.0);
    }

    public static byte[] parseHex(String text) {
        String clean = text.replace("0x", "").replaceAll("[^0-9A-Fa-f]", "");
        if (clean.isEmpty() || (clean.length() & 1) != 0) throw new IllegalArgumentException("hex");
        byte[] out = new byte[clean.length() / 2];
        for (int i = 0; i < out.length; i++) out[i] = (byte)Integer.parseInt(clean.substring(i * 2, i * 2 + 2), 16);
        return out;
    }

    private static String toHex(byte[] data) {
        StringBuilder out = new StringBuilder(); for (byte b : data) out.append(String.format(Locale.US, "%02X", b)); return out.toString();
    }

    private static UUID expandUuid(String text) {
        String clean = text.trim();
        if (clean.matches("(?i)[0-9a-f]{4}")) clean = "0000" + clean + "-0000-1000-8000-00805f9b34fb";
        return UUID.fromString(clean);
    }

    private static String properties(int p) {
        List<String> out = new ArrayList<>();
        if ((p & BluetoothGattCharacteristic.PROPERTY_READ) != 0) out.add("R");
        if ((p & BluetoothGattCharacteristic.PROPERTY_WRITE) != 0) out.add("W");
        if ((p & BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0) out.add("WNR");
        if ((p & BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0) out.add("N");
        return String.join(",", out);
    }
}
