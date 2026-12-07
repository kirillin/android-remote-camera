package local.nexuswatch.camera;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class CameraService extends Service {
    public static final String ACTION_CAPTURE = "local.nexuswatch.camera.action.CAPTURE";
    public static final String ACTION_SETTINGS_CHANGED = "local.nexuswatch.camera.action.SETTINGS_CHANGED";

    private static final int NOTIFICATION_ID = 1;
    private static volatile boolean active;

    private Settings settings;
    private PhotoStore photoStore;
    private CameraController controller;
    private CameraHttpServer server;
    private AlarmManager alarmManager;
    private ExecutorService captureExecutor;
    private WifiManager.WifiLock wifiLock;
    private String serverError;

    public static void start(Context context) {
        startWithAction(context, null);
    }

    public static void stopCamera(Context context) {
        context.stopService(new Intent(context, CameraService.class));
    }

    public static void notifySettingsChanged(Context context) {
        startWithAction(context, ACTION_SETTINGS_CHANGED);
    }

    public static void captureNow(Context context) {
        startWithAction(context, ACTION_CAPTURE);
    }

    private static void startWithAction(Context context, String action) {
        Intent intent = new Intent(context, CameraService.class);
        intent.setAction(action);
        if (Build.VERSION.SDK_INT >= 26) {
            context.startForegroundService(intent);
        } else {
            context.startService(intent);
        }
    }

    public static boolean isActive() {
        return active;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        settings = new Settings(this);
        photoStore = new PhotoStore(this);
        controller = new CameraController();
        controller.setQuality(settings.quality());
        alarmManager = (AlarmManager) getSystemService(ALARM_SERVICE);
        captureExecutor = Executors.newSingleThreadExecutor();
        startForeground(NOTIFICATION_ID, buildNotification());
        WifiManager wifiManager = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
        wifiLock = wifiManager.createWifiLock(WifiManager.WIFI_MODE_FULL, "NexusWatch:camera");
        wifiLock.setReferenceCounted(false);
        wifiLock.acquire();
        server = new CameraHttpServer(this);
        try {
            server.start();
            serverError = null;
        } catch (IOException error) {
            serverError = error.getMessage();
        }
        active = true;
        rescheduleCapture();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_SETTINGS_CHANGED.equals(intent.getAction())) {
            reloadSettings();
        } else if (intent != null && ACTION_CAPTURE.equals(intent.getAction())) {
            scheduleBackgroundCapture();
        }
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        active = false;
        cancelAlarm();
        if (server != null) {
            server.stop();
        }
        if (controller != null) {
            controller.close();
        }
        if (captureExecutor != null) {
            captureExecutor.shutdownNow();
        }
        if (wifiLock != null && wifiLock.isHeld()) {
            wifiLock.release();
        }
        super.onDestroy();
    }

    public Settings settings() {
        return settings;
    }

    public PhotoStore photoStore() {
        return photoStore;
    }

    public CameraController controller() {
        return controller;
    }

    public boolean isActiveInstance() {
        return active;
    }

    public String serverError() {
        return serverError;
    }

    public void setServerError(String error) {
        serverError = error;
    }

    public void addStreamClient() throws IOException {
        controller.setQuality(settings.quality());
        controller.addStreamClient();
    }

    public void removeStreamClient() {
        controller.removeStreamClient();
    }

    public byte[] captureAndSave() throws IOException {
        controller.setQuality(settings.quality());
        byte[] jpeg = controller.latestFrame();
        if (jpeg == null) {
            jpeg = controller.captureStill();
        }
        photoStore.save(jpeg, settings.limitMb());
        return jpeg;
    }

    public void reloadSettings() {
        controller.setQuality(settings.quality());
        rescheduleCapture();
    }

    private void scheduleBackgroundCapture() {
        captureExecutor.execute(() -> {
            PowerManager powerManager = (PowerManager) getSystemService(POWER_SERVICE);
            PowerManager.WakeLock wakeLock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "NexusWatch:capture");
            wakeLock.acquire(20000);
            try {
                captureAndSave();
            } catch (IOException error) {
                setServerError(error.getMessage());
            } finally {
                if (wakeLock.isHeld()) {
                    wakeLock.release();
                }
                rescheduleCapture();
            }
        });
    }

    private void rescheduleCapture() {
        cancelAlarm();
        int intervalMinutes = settings.intervalMinutes();
        if (intervalMinutes <= 0) {
            return;
        }
        long triggerAt = System.currentTimeMillis() + intervalMinutes * 60_000L;
        PendingIntent pendingIntent = capturePendingIntent();
        if (Build.VERSION.SDK_INT >= 23) {
            alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pendingIntent);
        } else {
            alarmManager.setExact(AlarmManager.RTC_WAKEUP, triggerAt, pendingIntent);
        }
    }

    private void cancelAlarm() {
        if (alarmManager != null) {
            alarmManager.cancel(capturePendingIntent());
        }
    }

    private PendingIntent capturePendingIntent() {
        Intent intent = new Intent(this, CaptureReceiver.class);
        intent.setAction(ACTION_CAPTURE);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        return PendingIntent.getBroadcast(this, 0, intent, flags);
    }

    private Notification buildNotification() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel channel = new NotificationChannel("camera", "Camera service", NotificationManager.IMPORTANCE_LOW);
            NotificationManager manager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            manager.createNotificationChannel(channel);
        }
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, "camera")
                : new Notification.Builder(this);
        builder.setContentTitle("Nexus Camera")
                .setContentText("Сервер камеры активен")
                .setSmallIcon(android.R.drawable.stat_notify_more);
        Intent intent = new Intent(this, MainActivity.class);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        builder.setContentIntent(PendingIntent.getActivity(this, 0, intent, flags));
        return builder.build();
    }
}
