package ru.mpro.tracker;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public final class MainActivity extends Activity implements TrackerEngine.Listener {
    private static final int REQUEST_PERMISSIONS = 41;
    private TrackerEngine engine;
    private TextView deviceTitle, stateText, signalText, locationText;
    private Button ringButton, forgetButton, scanButton;
    private LinearLayout devicesBox;
    private TrackerMapView mapView;

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        engine = TrackerEngine.get(this);
        setContentView(buildUi());
        requestRequiredPermissions();
    }

    @Override protected void onStart() { super.onStart(); engine.addListener(this); refreshHistory(); }
    @Override protected void onStop() { engine.removeListener(this); super.onStop(); }

    private View buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        LinearLayout root = column(); root.setPadding(dp(18), dp(20), dp(18), dp(32)); root.setBackgroundColor(Color.rgb(246, 249, 246));
        scroll.addView(root, matchWrap());

        TextView title = text("M Pro Tracker", 28, Color.rgb(28, 48, 39)); title.setTypeface(Typeface.DEFAULT_BOLD); root.addView(title);
        TextView subtitle = text("Локальный поиск Bluetooth-метки", 14, Color.rgb(79, 94, 86)); root.addView(subtitle, margins(0, 3, 0, 18));

        LinearLayout card = card(); root.addView(card, margins(0, 0, 0, 14));
        deviceTitle = text("Метка не выбрана", 21, Color.rgb(29, 48, 40)); deviceTitle.setTypeface(Typeface.DEFAULT_BOLD); card.addView(deviceTitle);
        stateText = text("Подготовка…", 14, Color.rgb(70, 86, 77)); card.addView(stateText, margins(0, 5, 0, 10));
        signalText = text("Сигнал: —", 17, Color.rgb(44, 70, 59)); card.addView(signalText);

        LinearLayout actions = row(); card.addView(actions, margins(0, 14, 0, 0));
        ringButton = button("Подать сигнал"); ringButton.setOnClickListener(v -> engine.ring()); actions.addView(ringButton, weight());
        Button stop = button("Стоп"); stop.setOnClickListener(v -> engine.stopRing()); actions.addView(stop, weightMargins(8));
        forgetButton = button("Удалить метку"); forgetButton.setOnClickListener(v -> confirmForget()); card.addView(forgetButton, margins(0, 8, 0, 0));

        TextView mapTitle = section("Последнее местоположение"); root.addView(mapTitle);
        locationText = text("Координаты появятся, когда телефон увидит метку.", 14, Color.rgb(64, 78, 71)); root.addView(locationText, margins(0, 0, 0, 8));
        mapView = new TrackerMapView(this); root.addView(mapView, new LinearLayout.LayoutParams(-1, dp(300)));
        LinearLayout mapActions = row(); root.addView(mapActions, margins(0, 6, 0, 18));
        Button updateLocation = button("Обновить точку"); updateLocation.setOnClickListener(v -> engine.captureCurrentLocation()); mapActions.addView(updateLocation, weight());
        Button externalMap = button("Открыть в картах"); externalMap.setOnClickListener(v -> openMap()); mapActions.addView(externalMap, weightMargins(8));

        TextView searchTitle = section("Устройства рядом"); root.addView(searchTitle);
        scanButton = button("Начать поиск"); scanButton.setOnClickListener(v -> {
            if (engine.snapshot().scanning) { engine.stop(); stopService(new Intent(this, TrackerService.class)); }
            else startMonitoring();
        }); root.addView(scanButton);
        devicesBox = column(); root.addView(devicesBox, margins(0, 8, 0, 18));

        Button diagnostics = button("Диагностика BLE и ручная команда"); diagnostics.setOnClickListener(v -> showDiagnostics()); root.addView(diagnostics);
        TextView note = text("Важно: метка не содержит GPS. Приложение показывает координаты телефона в момент последнего Bluetooth-контакта.", 13, Color.rgb(89, 81, 50));
        note.setBackgroundColor(Color.rgb(255, 246, 211)); note.setPadding(dp(12), dp(10), dp(12), dp(10)); root.addView(note, margins(0, 14, 0, 0));
        return scroll;
    }

    @Override public void onState(TrackerEngine.Snapshot snapshot) {
        runOnUiThread(() -> render(snapshot));
    }

    private void render(TrackerEngine.Snapshot state) {
        deviceTitle.setText(state.selectedName == null ? "Метка не выбрана" : state.selectedName);
        String status = state.message;
        if (state.selectedAddress != null) status += "\n" + state.selectedAddress;
        stateText.setText(status);
        double distance = TrackerEngine.approximateDistance(state.rssi);
        signalText.setText(Double.isNaN(distance) ? "Сигнал: —" : String.format(Locale.getDefault(), "Сигнал: %d dBm · примерно %.1f м", state.rssi, distance));
        ringButton.setEnabled(state.selectedAddress != null);
        forgetButton.setVisibility(state.selectedAddress == null ? View.GONE : View.VISIBLE);
        scanButton.setText(state.scanning ? "Остановить поиск" : "Начать поиск");
        devicesBox.removeAllViews();
        if (state.devices.isEmpty()) devicesBox.addView(text("Пока ничего не найдено", 14, Color.DKGRAY));
        int shown = 0;
        for (TrackerEngine.DeviceInfo device : state.devices) {
            if (shown++ >= 20) break;
            Button item = button(device.title() + "\n" + device.address + "   " + device.rssi + " dBm");
            item.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            item.setAllCaps(false); item.setOnClickListener(v -> engine.select(device));
            devicesBox.addView(item, margins(0, 4, 0, 0));
        }
        refreshHistory();
    }

    private void refreshHistory() {
        if (mapView == null) return;
        List<TrackerPoint> points = engine.store().list(100);
        mapView.setPoints(points);
        TrackerPoint latest = points.isEmpty() ? null : points.get(0);
        if (latest == null) locationText.setText("Координаты появятся, когда телефон увидит метку.");
        else locationText.setText(String.format(Locale.US, "%.6f, %.6f\n%s · сигнал %d dBm", latest.latitude, latest.longitude,
                DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM).format(new Date(latest.timestamp)), latest.rssi));
    }

    @SuppressLint("MissingPermission")
    private void startMonitoring() {
        if (!hasRequiredPermissions()) { requestRequiredPermissions(); return; }
        BluetoothManager manager = getSystemService(BluetoothManager.class);
        BluetoothAdapter adapter = manager == null ? null : manager.getAdapter();
        if (adapter != null && !adapter.isEnabled()) {
            try { startActivity(new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)); } catch (Exception ignored) { }
        }
        Intent service = new Intent(this, TrackerService.class);
        try { startForegroundService(service); } catch (SecurityException e) { toast("Не удалось запустить фоновый поиск: " + e.getMessage()); }
        engine.start();
    }

    private void requestRequiredPermissions() {
        List<String> missing = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 31) {
            addIfMissing(missing, Manifest.permission.BLUETOOTH_SCAN);
            addIfMissing(missing, Manifest.permission.BLUETOOTH_CONNECT);
        }
        addIfMissing(missing, Manifest.permission.ACCESS_COARSE_LOCATION);
        addIfMissing(missing, Manifest.permission.ACCESS_FINE_LOCATION);
        if (Build.VERSION.SDK_INT >= 33) addIfMissing(missing, Manifest.permission.POST_NOTIFICATIONS);
        if (!missing.isEmpty()) requestPermissions(missing.toArray(new String[0]), REQUEST_PERMISSIONS);
        else startMonitoring();
    }

    private boolean hasRequiredPermissions() {
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return false;
        return Build.VERSION.SDK_INT < 31 || (checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED
                && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED);
    }

    private void addIfMissing(List<String> list, String permission) {
        if (checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) list.add(permission);
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_PERMISSIONS) {
            if (hasRequiredPermissions()) startMonitoring();
            else new AlertDialog.Builder(this).setTitle("Нужны разрешения")
                    .setMessage("Bluetooth нужен для связи с меткой, а геопозиция — чтобы сохранить место последнего контакта.")
                    .setPositiveButton("Настройки", (d, w) -> startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName()))))
                    .setNegativeButton("Позже", null).show();
        }
    }

    private void openMap() {
        TrackerPoint point = engine.store().latest();
        if (point == null) { toast("Местоположение пока неизвестно"); return; }
        Uri geo = Uri.parse(String.format(Locale.US, "geo:%.6f,%.6f?q=%.6f,%.6f(M Pro)", point.latitude, point.longitude, point.latitude, point.longitude));
        Intent intent = new Intent(Intent.ACTION_VIEW, geo);
        try { startActivity(intent); }
        catch (Exception e) { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(String.format(Locale.US, "https://www.openstreetmap.org/?mlat=%.6f&mlon=%.6f#map=17/%.6f/%.6f", point.latitude, point.longitude, point.latitude, point.longitude)))); }
    }

    private void confirmForget() {
        new AlertDialog.Builder(this).setTitle("Удалить метку?").setMessage("Привязка будет удалена. Историю координат можно оставить или очистить отдельно.")
                .setPositiveButton("Удалить", (d, w) -> engine.forget()).setNegativeButton("Отмена", null).show();
    }

    private void showDiagnostics() {
        TrackerEngine.Snapshot state = engine.snapshot();
        LinearLayout body = column(); body.setPadding(dp(18), 0, dp(18), 0);
        TextView services = text(state.gattLines.isEmpty() ? "GATT-сервисы появятся после подключения/попытки звонка." : String.join("\n", state.gattLines), 11, Color.DKGRAY);
        services.setTextIsSelectable(true); body.addView(services, margins(0, 0, 0, 12));
        EditText service = input("UUID сервиса", "1236fccd-d966-1222-8333-bef9c223df6a"); body.addView(service);
        EditText characteristic = input("UUID характеристики", "1236fccf-d966-1222-8333-bef9c223df6a"); body.addView(characteristic);
        EditText command = input("Команда HEX", "55 02 00 00 59"); command.setInputType(InputType.TYPE_CLASS_TEXT); body.addView(command);
        new AlertDialog.Builder(this).setTitle("Диагностика BLE").setView(body)
                .setPositiveButton("Отправить", (d, w) -> engine.writeCustom(service.getText().toString(), characteristic.getText().toString(), command.getText().toString()))
                .setNegativeButton("Закрыть", null).show();
    }

    private LinearLayout column() { LinearLayout v = new LinearLayout(this); v.setOrientation(LinearLayout.VERTICAL); return v; }
    private LinearLayout row() { LinearLayout v = new LinearLayout(this); v.setOrientation(LinearLayout.HORIZONTAL); return v; }
    private LinearLayout card() { LinearLayout v = column(); v.setPadding(dp(16), dp(15), dp(16), dp(15)); v.setBackgroundColor(Color.WHITE); v.setElevation(dp(2)); return v; }
    private TextView section(String value) { TextView v = text(value, 19, Color.rgb(31, 53, 43)); v.setTypeface(Typeface.DEFAULT_BOLD); v.setPadding(0, 0, 0, dp(8)); return v; }
    private TextView text(String value, int sp, int color) { TextView v = new TextView(this); v.setText(value); v.setTextSize(sp); v.setTextColor(color); return v; }
    private Button button(String value) { Button v = new Button(this); v.setText(value); v.setMinHeight(dp(48)); return v; }
    private EditText input(String hint, String value) { EditText v = new EditText(this); v.setHint(hint); v.setText(value); v.setSingleLine(true); return v; }
    private LinearLayout.LayoutParams matchWrap() { return new LinearLayout.LayoutParams(-1, -2); }
    private LinearLayout.LayoutParams margins(int l, int t, int r, int b) { LinearLayout.LayoutParams p = matchWrap(); p.setMargins(dp(l), dp(t), dp(r), dp(b)); return p; }
    private LinearLayout.LayoutParams weight() { return new LinearLayout.LayoutParams(0, -2, 1); }
    private LinearLayout.LayoutParams weightMargins(int left) { LinearLayout.LayoutParams p = weight(); p.leftMargin = dp(left); return p; }
    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private void toast(String value) { Toast.makeText(this, value, Toast.LENGTH_LONG).show(); }
}
