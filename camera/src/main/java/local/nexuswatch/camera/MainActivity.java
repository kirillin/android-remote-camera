package local.nexuswatch.camera;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.text.InputType;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class MainActivity extends Activity {
    private Settings settings;
    private TextView statusText;
    private TextView tokenText;
    private EditText intervalInput;
    private EditText limitInput;
    private EditText qualityInput;
    private Handler handler;
    private final Runnable refresh = new Runnable() {
        @Override
        public void run() {
            refreshStatus();
            handler.postDelayed(this, 2000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        settings = new Settings(this);
        handler = new Handler();

        ScrollView scrollView = new ScrollView(this);
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(32, 32, 32, 32);
        scrollView.addView(layout);

        TextView title = new TextView(this);
        title.setText("Nexus Camera");
        title.setTextSize(22);
        layout.addView(title);

        statusText = new TextView(this);
        statusText.setTextSize(16);
        layout.addView(statusText);

        tokenText = new TextView(this);
        tokenText.setTextIsSelectable(true);
        layout.addView(tokenText);

        Button startButton = new Button(this);
        startButton.setText("Запустить камеру");
        startButton.setOnClickListener(view -> startWithPermission());
        layout.addView(startButton);

        Button stopButton = new Button(this);
        stopButton.setText("Остановить камеру");
        stopButton.setOnClickListener(view -> CameraService.stopCamera(this));
        layout.addView(stopButton);

        Button rotateButton = new Button(this);
        rotateButton.setText("Сгенерировать новый токен");
        rotateButton.setOnClickListener(view -> {
            settings.regenerateToken();
            refreshStatus();
            Toast.makeText(this, "Новый токен создан", Toast.LENGTH_SHORT).show();
        });
        layout.addView(rotateButton);

        intervalInput = numberInput("Интервал в минутах (0 — выкл.)", String.valueOf(settings.intervalMinutes()));
        limitInput = numberInput("Лимит хранения, МБ", String.valueOf(settings.limitMb()));
        qualityInput = numberInput("Качество JPEG (40–95)", String.valueOf(settings.quality()));
        layout.addView(intervalInput);
        layout.addView(limitInput);
        layout.addView(qualityInput);

        Button saveButton = new Button(this);
        saveButton.setText("Сохранить настройки");
        saveButton.setOnClickListener(view -> saveSettings());
        layout.addView(saveButton);

        Button batteryButton = new Button(this);
        batteryButton.setText("Настройки оптимизации батареи");
        batteryButton.setOnClickListener(view -> startActivity(new Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)));
        layout.addView(batteryButton);

        setContentView(scrollView);
        startWithPermission();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh.run();
    }

    @Override
    protected void onPause() {
        handler.removeCallbacks(refresh);
        super.onPause();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        if (requestCode == 1 && Build.VERSION.SDK_INT >= 23
                && checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            CameraService.start(this);
        } else {
            Toast.makeText(this, "Требуется разрешение на камеру", Toast.LENGTH_LONG).show();
        }
    }

    private EditText numberInput(String hint, String value) {
        EditText input = new EditText(this);
        input.setHint(hint);
        input.setText(value);
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        return input;
    }

    private void startWithPermission() {
        if (Build.VERSION.SDK_INT >= 23) {
            List<String> permissions = new ArrayList<>();
            if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                permissions.add(Manifest.permission.CAMERA);
            }
            if (Build.VERSION.SDK_INT >= 33
                    && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                permissions.add(Manifest.permission.POST_NOTIFICATIONS);
            }
            if (!permissions.isEmpty()) {
                requestPermissions(permissions.toArray(new String[0]), 1);
                return;
            }
        }
        CameraService.start(this);
    }

    private void saveSettings() {
        try {
            Integer interval = Integer.parseInt(intervalInput.getText().toString());
            Integer limit = Integer.parseInt(limitInput.getText().toString());
            Integer quality = Integer.parseInt(qualityInput.getText().toString());
            settings.update(interval, limit, quality);
            CameraService.notifySettingsChanged(this);
            refreshStatus();
            Toast.makeText(this, "Настройки сохранены", Toast.LENGTH_SHORT).show();
        } catch (NumberFormatException error) {
            Toast.makeText(this, "Введите корректные числа", Toast.LENGTH_LONG).show();
        }
    }

    private void refreshStatus() {
        PhotoStore photoStore = new PhotoStore(this);
        String ip = localIpAddress();
        tokenText.setText("Токен: " + settings.token());
        statusText.setText("Адрес: http://" + ip + ":" + settings.port()
                + "\nСлужба: " + (CameraService.isActive() ? "работает" : "остановлена")
                + "\nИнтервал: " + settings.intervalMinutes() + " мин"
                + "\nФото: " + photoStore.count() + ", " + photoStore.totalBytes() / 1024 / 1024 + " МБ");
    }

    private String localIpAddress() {
        try {
            for (NetworkInterface networkInterface : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                for (InetAddress address : Collections.list(networkInterface.getInetAddresses())) {
                    if (!address.isLoopbackAddress() && address instanceof Inet4Address) {
                        return address.getHostAddress();
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return "unknown";
    }
}
