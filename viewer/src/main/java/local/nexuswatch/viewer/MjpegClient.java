package local.nexuswatch.viewer;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.Locale;

public final class MjpegClient {
    public interface Callback {
        void onFrame(Bitmap bitmap);
        void onError(String message);
    }

    private final String host;
    private final int port;
    private final String token;
    private final Callback callback;
    private volatile boolean running;
    private Thread thread;
    private Socket socket;

    public MjpegClient(String host, int port, String token, Callback callback) {
        this.host = host;
        this.port = port;
        this.token = token;
        this.callback = callback;
    }

    public synchronized void start() {
        if (running) {
            return;
        }
        running = true;
        thread = new Thread(new Runnable() {
            @Override
            public void run() {
                readStream();
            }
        }, "MjpegClient");
        thread.start();
    }

    public synchronized void stop() {
        running = false;
        if (socket != null) {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
        }
        if (thread != null) {
            try {
                thread.join(2000);
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
            }
        }
        thread = null;
        socket = null;
    }

    public boolean isRunning() {
        return running;
    }

    private void readStream() {
        try {
            socket = new Socket();
            socket.connect(new InetSocketAddress(host, port), 6000);
            socket.setTcpNoDelay(true);
            socket.setSoTimeout(20000);
            OutputStream output = socket.getOutputStream();
            String request = "GET /video.mjpeg HTTP/1.1\r\n"
                    + "Host: " + host + ":" + port + "\r\n"
                    + "Authorization: Bearer " + token + "\r\n"
                    + "Connection: close\r\n\r\n";
            output.write(request.getBytes("UTF-8"));
            output.flush();
            InputStream input = socket.getInputStream();
            String status = readLine(input);
            if (status == null || !status.contains(" 200 ")) {
                throw new IOException("Video request failed: " + status);
            }
            String line;
            while ((line = readLine(input)) != null && !line.isEmpty()) {
            }
            while (running) {
                line = readLine(input);
                if (line == null) {
                    break;
                }
                if (!line.startsWith("--")) {
                    continue;
                }
                int length = -1;
                while ((line = readLine(input)) != null && !line.isEmpty()) {
                    String lower = line.toLowerCase(Locale.US);
                    if (lower.startsWith("content-length:")) {
                        length = Integer.parseInt(line.substring(line.indexOf(':') + 1).trim());
                    }
                }
                if (line == null || length <= 0 || length > 4 * 1024 * 1024) {
                    break;
                }
                byte[] jpeg = readBytes(input, length);
                readBytes(input, 2);
                Bitmap bitmap = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length);
                if (bitmap != null && running) {
                    callback.onFrame(bitmap);
                }
            }
        } catch (IOException | RuntimeException error) {
            if (running) {
                callback.onError(error.getMessage() == null ? "Ошибка подключения видео" : error.getMessage());
            }
        } finally {
            running = false;
            if (socket != null) {
                try {
                    socket.close();
                } catch (IOException ignored) {
                }
            }
        }
    }

    private static String readLine(InputStream input) throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        int value;
        while ((value = input.read()) >= 0) {
            if (value == '\n') {
                break;
            }
            if (value != '\r') {
                line.write(value);
            }
            if (line.size() > 8192) {
                throw new IOException("Video stream header is too long");
            }
        }
        if (value < 0 && line.size() == 0) {
            return null;
        }
        return line.toString("UTF-8");
    }

    private static byte[] readBytes(InputStream input, int length) throws IOException {
        byte[] result = new byte[length];
        int offset = 0;
        while (offset < length) {
            int read = input.read(result, offset, length - offset);
            if (read < 0) {
                throw new IOException("Video stream ended");
            }
            offset += read;
        }
        return result;
    }
}
