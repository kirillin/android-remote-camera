package local.nexuswatch.viewer;

import android.app.Activity;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.text.InputType;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.net.URLEncoder;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class MainActivity extends Activity {
    private static final Pattern PHOTO_PATTERN = Pattern.compile("\\{\"name\":\"([^\"]+)\",\"size\":(\\d+),\"time\":(\\d+)\\}");

    private SharedPreferences preferences;
    private Handler handler;
    private EditText hostInput;
    private EditText portInput;
    private EditText tokenInput;
    private EditText intervalInput;
    private EditText limitInput;
    private EditText qualityInput;
    private TextView statusText;
    private ImageView videoView;
    private ListView photoList;
    private ArrayAdapter<String> photoAdapter;
    private final List<String> photoNames = new ArrayList<>();
    private MjpegClient videoClient;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        preferences = getSharedPreferences("viewer_settings", MODE_PRIVATE);
        handler = new Handler();

        ScrollView scrollView = new ScrollView(this);
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(32, 32, 32, 32);
        scrollView.addView(layout);

        TextView title = new TextView(this);
        title.setText("Nexus Viewer");
        title.setTextSize(22);
        layout.addView(title);

        hostInput = textInput("Адрес Nexus", preferences.getString("host", "192.168.88.30"));
        portInput = numberInput("Порт", preferences.getInt("port", 8080));
        tokenInput = textInput("Токен камеры", preferences.getString("token", ""));
        tokenInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        layout.addView(hostInput);
        layout.addView(portInput);
        layout.addView(tokenInput);

        Button connectButton = new Button(this);
        connectButton.setText("Подключить");
        connectButton.setOnClickListener(view -> connectAndRefresh());
        layout.addView(connectButton);

        statusText = new TextView(this);
        statusText.setText("Не подключено");
        layout.addView(statusText);

        videoView = new ImageView(this);
        videoView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        videoView.setLayoutParams(new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(260)));
        layout.addView(videoView);

        LinearLayout videoButtons = new LinearLayout(this);
        videoButtons.setOrientation(LinearLayout.HORIZONTAL);
        layout.addView(videoButtons);

        Button startButton = new Button(this);
        startButton.setText("Смотреть видео");
        startButton.setOnClickListener(view -> startVideo());
        videoButtons.addView(startButton);

        Button stopButton = new Button(this);
        stopButton.setText("Остановить видео");
        stopButton.setOnClickListener(view -> stopVideo());
        videoButtons.addView(stopButton);

        Button snapshotButton = new Button(this);
        snapshotButton.setText("Сделать фото");
        snapshotButton.setOnClickListener(view -> takePhoto());
        layout.addView(snapshotButton);

        intervalInput = numberInput("Интервал, мин", String.valueOf(preferences.getInt("interval", 0)));
        limitInput = numberInput("Лимит хранения, МБ", String.valueOf(preferences.getInt("limitMb", 1024)));
        qualityInput = numberInput("Качество JPEG", String.valueOf(preferences.getInt("quality", 70)));
        layout.addView(intervalInput);
        layout.addView(limitInput);
        layout.addView(qualityInput);

        Button settingsButton = new Button(this);
        settingsButton.setText("Применить настройки камеры");
        settingsButton.setOnClickListener(view -> applyCameraSettings());
        layout.addView(settingsButton);

        Button photosButton = new Button(this);
        photosButton.setText("Обновить список фото");
        photosButton.setOnClickListener(view -> refreshPhotos());
        layout.addView(photosButton);

        photoAdapter = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, new ArrayList<String>());
        photoList = new ListView(this);
        photoList.setAdapter(photoAdapter);
        photoList.setLayoutParams(new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(220)));
        photoList.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                downloadPhoto(photoNames.get(position));
            }
        });
        layout.addView(photoList);

        setContentView(scrollView);
    }

    @Override
    protected void onPause() {
        stopVideo();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        stopVideo();
        super.onDestroy();
    }

    private EditText textInput(String hint, String value) {
        EditText input = new EditText(this);
        input.setHint(hint);
        input.setText(value);
        input.setSingleLine(true);
        return input;
    }

    private EditText numberInput(String hint, int value) {
        return numberInput(hint, String.valueOf(value));
    }

    private EditText numberInput(String hint, String value) {
        EditText input = textInput(hint, value);
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        return input;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private void connectAndRefresh() {
        saveConnectionSettings();
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    ApiClient.Response response = request("GET", "/status");
                    if (response.code != 200) {
                        showError(response);
                        return;
                    }
                    String body = response.text();
                    int interval = intField(body, "intervalMinutes");
                    int limit = intField(body, "limitMb");
                    int quality = intField(body, "quality");
                    int photos = intField(body, "photoCount");
                    long storage = longField(body, "storageBytes");
                    boolean streaming = booleanField(body, "streaming");
                    handler.post(new Runnable() {
                        @Override
                        public void run() {
                            intervalInput.setText(String.valueOf(interval));
                            limitInput.setText(String.valueOf(limit));
                            qualityInput.setText(String.valueOf(quality));
                            statusText.setText("Подключено. Фото: " + photos + ", " + storage / 1024 / 1024 + " МБ"
                                    + (streaming ? ". Видео активно." : ""));
                        }
                    });
                    refreshPhotos();
                } catch (IOException error) {
                    showError(error.getMessage());
                }
            }
        }).start();
    }

    private void startVideo() {
        if (videoClient != null && videoClient.isRunning()) {
            return;
        }
        saveConnectionSettings();
        statusText.setText("Запуск видео...");
        int selectedPort;
        try {
            selectedPort = port();
        } catch (IOException error) {
            showError(error.getMessage());
            return;
        }
        videoClient = new MjpegClient(host(), selectedPort, token(), new MjpegClient.Callback() {
            @Override
            public void onFrame(Bitmap bitmap) {
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        videoView.setImageBitmap(bitmap);
                        statusText.setText("Видео активно");
                    }
                });
            }

            @Override
            public void onError(String message) {
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        statusText.setText("Видео остановлено: " + message);
                    }
                });
            }
        });
        videoClient.start();
    }

    private void stopVideo() {
        if (videoClient != null) {
            videoClient.stop();
            videoClient = null;
        }
    }

    private void takePhoto() {
        saveConnectionSettings();
        statusText.setText("Создаю фото...");
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    ApiClient.Response response = request("GET", "/snapshot.jpg");
                    if (response.code != 200) {
                        showError(response);
                        return;
                    }
                    Bitmap bitmap = BitmapFactory.decodeByteArray(response.body, 0, response.body.length);
                    File file = saveJpeg(response.body, "snapshot");
                    handler.post(new Runnable() {
                        @Override
                        public void run() {
                            if (bitmap != null) {
                                videoView.setImageBitmap(bitmap);
                            }
                            statusText.setText("Фото сохранено: " + file.getAbsolutePath());
                            Toast.makeText(MainActivity.this, "Фото сохранено", Toast.LENGTH_SHORT).show();
                        }
                    });
                    refreshPhotos();
                } catch (IOException error) {
                    showError(error.getMessage());
                }
            }
        }).start();
    }

    private void applyCameraSettings() {
        saveConnectionSettings();
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    int interval = Integer.parseInt(intervalInput.getText().toString());
                    int limit = Integer.parseInt(limitInput.getText().toString());
                    int quality = Integer.parseInt(qualityInput.getText().toString());
                    preferences.edit().putInt("interval", interval).putInt("limitMb", limit).putInt("quality", quality).apply();
                    String path = "/settings?interval=" + interval + "&limitMb=" + limit + "&quality=" + quality;
                    ApiClient.Response response = request("POST", path);
                    if (response.code != 200) {
                        showError(response);
                        return;
                    }
                    handler.post(new Runnable() {
                        @Override
                        public void run() {
                            statusText.setText("Настройки камеры применены");
                        }
                    });
                } catch (IOException | NumberFormatException error) {
                    showError(error.getMessage());
                }
            }
        }).start();
    }

    private void refreshPhotos() {
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    ApiClient.Response response = request("GET", "/photos");
                    if (response.code != 200) {
                        showError(response);
                        return;
                    }
                    Matcher matcher = PHOTO_PATTERN.matcher(response.text());
                    List<String> labels = new ArrayList<>();
                    List<String> names = new ArrayList<>();
                    while (matcher.find()) {
                        names.add(matcher.group(1));
                        labels.add(matcher.group(1) + " (" + Long.parseLong(matcher.group(2)) / 1024 + " KB)");
                    }
                    handler.post(new Runnable() {
                        @Override
                        public void run() {
                            photoNames.clear();
                            photoNames.addAll(names);
                            photoAdapter.clear();
                            photoAdapter.addAll(labels);
                            photoAdapter.notifyDataSetChanged();
                        }
                    });
                } catch (IOException error) {
                    showError(error.getMessage());
                }
            }
        }).start();
    }

    private void downloadPhoto(String name) {
        saveConnectionSettings();
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    String encoded = URLEncoder.encode(name, "UTF-8");
                    ApiClient.Response response = request("GET", "/photo?name=" + encoded);
                    if (response.code != 200) {
                        showError(response);
                        return;
                    }
                    Bitmap bitmap = BitmapFactory.decodeByteArray(response.body, 0, response.body.length);
                    File file = saveJpeg(response.body, name.substring(0, name.length() - 4));
                    handler.post(new Runnable() {
                        @Override
                        public void run() {
                            if (bitmap != null) {
                                videoView.setImageBitmap(bitmap);
                            }
                            statusText.setText("Фото сохранено: " + file.getAbsolutePath());
                        }
                    });
                } catch (IOException error) {
                    showError(error.getMessage());
                }
            }
        }).start();
    }

    private ApiClient.Response request(String method, String path) throws IOException {
        return ApiClient.request(host(), port(), token(), method, path);
    }

    private String host() {
        String host = hostInput.getText().toString().trim();
        if (host.startsWith("http://")) {
            host = host.substring(7);
        }
        if (host.startsWith("https://")) {
            host = host.substring(8);
        }
        while (host.endsWith("/")) {
            host = host.substring(0, host.length() - 1);
        }
        return host;
    }

    private int port() throws IOException {
        try {
            return Integer.parseInt(portInput.getText().toString().trim());
        } catch (NumberFormatException error) {
            throw new IOException("Некорректный порт", error);
        }
    }

    private String token() {
        return tokenInput.getText().toString().trim();
    }

    private void saveConnectionSettings() {
        preferences.edit()
                .putString("host", host())
                .putInt("port", parsePortFallback())
                .putString("token", token())
                .apply();
    }

    private int parsePortFallback() {
        try {
            return Integer.parseInt(portInput.getText().toString().trim());
        } catch (NumberFormatException ignored) {
            return 8080;
        }
    }

    private File saveJpeg(byte[] data, String prefix) throws IOException {
        File directory = getExternalFilesDir(Environment.DIRECTORY_PICTURES);
        if (directory == null) {
            directory = getFilesDir();
        }
        if (!directory.exists() && !directory.mkdirs()) {
            throw new IOException("Cannot create save directory");
        }
        String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
        String safePrefix = prefix.replaceAll("[^A-Za-z0-9_-]", "_");
        File file = new File(directory, safePrefix + "_" + stamp + ".jpg");
        FileOutputStream output = new FileOutputStream(file);
        try {
            output.write(data);
        } finally {
            output.close();
        }
        return file;
    }

    private void showError(ApiClient.Response response) {
        showError("HTTP " + response.code + ": " + response.text());
    }

    private void showError(String message) {
        handler.post(new Runnable() {
            @Override
            public void run() {
                statusText.setText(message == null ? "Запрос не выполнен" : message);
            }
        });
    }

    private static int intField(String json, String name) {
        return (int) longField(json, name);
    }

    private static long longField(String json, String name) {
        Matcher matcher = Pattern.compile("\\\"" + name + "\\\":(-?\\d+)").matcher(json);
        return matcher.find() ? Long.parseLong(matcher.group(1)) : 0;
    }

    private static boolean booleanField(String json, String name) {
        Matcher matcher = Pattern.compile("\\\"" + name + "\\\":(true|false)").matcher(json);
        return matcher.find() && Boolean.parseBoolean(matcher.group(1));
    }
}
