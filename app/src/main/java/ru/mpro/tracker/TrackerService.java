package ru.mpro.tracker;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.IBinder;

public final class TrackerService extends Service implements TrackerEngine.Listener {
    private static final String CHANNEL = "tracker_monitor";
    private static final int NOTIFICATION_ID = 4107;
    private TrackerEngine engine;

    @Override public void onCreate() {
        super.onCreate();
        NotificationManager manager = getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(CHANNEL, "Поиск M Pro", NotificationManager.IMPORTANCE_LOW));
        engine = TrackerEngine.get(this);
        engine.addListener(this);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        try {
            startForeground(NOTIFICATION_ID, notification(engine.snapshot()));
            engine.start();
        } catch (SecurityException e) {
            stopSelf();
        }
        return START_STICKY;
    }

    @Override public void onDestroy() {
        if (engine != null) engine.removeListener(this);
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public void onState(TrackerEngine.Snapshot snapshot) {
        NotificationManager manager = getSystemService(NotificationManager.class);
        manager.notify(NOTIFICATION_ID, notification(snapshot));
    }

    private Notification notification(TrackerEngine.Snapshot snapshot) {
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent pending = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        String title = snapshot.selectedName == null ? "M Pro Tracker" : snapshot.selectedName;
        String text = snapshot.selectedAddress == null ? "Откройте приложение и выберите метку"
                : snapshot.lastSeen == 0 ? "Ищем метку по Bluetooth" : "Сигнал " + snapshot.rssi + " dBm · наблюдение активно";
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_launcher)
                .setContentTitle(title).setContentText(text).setContentIntent(pending)
                .setOnlyAlertOnce(true).setOngoing(true).build();
    }
}
