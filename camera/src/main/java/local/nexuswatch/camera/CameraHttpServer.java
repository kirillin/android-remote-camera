package local.nexuswatch.camera;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

public final class CameraHttpServer {
    private static final String BOUNDARY = "nexusframe";
    private final CameraService service;
    private final AtomicBoolean streamActive = new AtomicBoolean(false);
    private volatile boolean running;
    private ServerSocket serverSocket;
    private Thread acceptThread;

    public CameraHttpServer(CameraService service) {
        this.service = service;
    }

    public synchronized void start() throws IOException {
        if (running) {
            return;
        }
        serverSocket = new ServerSocket(service.settings().port());
        running = true;
        acceptThread = new Thread(this::acceptLoop, "CameraHttpServer");
        acceptThread.start();
    }

    public synchronized void stop() {
        running = false;
        if (serverSocket != null) {
            try {
                serverSocket.close();
            } catch (IOException ignored) {
            }
        }
        if (acceptThread != null) {
            try {
                acceptThread.join(1000);
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
            }
        }
        serverSocket = null;
        acceptThread = null;
    }

    public boolean isRunning() {
        return running;
    }

    private void acceptLoop() {
        while (running) {
            try {
                Socket socket = serverSocket.accept();
                Thread thread = new Thread(() -> handle(socket), "CameraHttpClient");
                thread.setDaemon(true);
                thread.start();
            } catch (SocketException error) {
                if (running) {
                    service.setServerError(error.getMessage());
                }
            } catch (IOException error) {
                service.setServerError(error.getMessage());
            }
        }
    }

    private void handle(Socket socket) {
        try {
            socket.setTcpNoDelay(true);
            socket.setSoTimeout(15000);
            InputStream input = socket.getInputStream();
            String requestLine = readHttpLine(input);
            if (requestLine == null || requestLine.length() > 4096) {
                send(socket, 400, "text/plain; charset=utf-8", bytes("Bad request"));
                return;
            }
            String[] requestParts = requestLine.split(" ");
            if (requestParts.length != 3) {
                send(socket, 400, "text/plain; charset=utf-8", bytes("Bad request"));
                return;
            }
            Map<String, String> headers = new HashMap<>();
            String line;
            while ((line = readHttpLine(input)) != null && !line.isEmpty()) {
                int separator = line.indexOf(':');
                if (separator > 0) {
                    headers.put(line.substring(0, separator).trim().toLowerCase(Locale.US), line.substring(separator + 1).trim());
                }
            }
            int contentLength = parseInt(headers.get("content-length"), 0);
            discardBody(input, contentLength);
            if (!authorized(headers.get("authorization"))) {
                send(socket, 401, "application/json", bytes("{\"error\":\"unauthorized\"}"));
                return;
            }
            route(socket, requestParts[0].toUpperCase(Locale.US), requestParts[1]);
        } catch (IOException | RuntimeException error) {
            try {
                String message = error.getMessage();
                if (message == null) {
                    message = error.getClass().getSimpleName();
                }
                service.setServerError(message);
                send(socket, 500, "application/json", bytes("{\"error\":" + jsonString(message) + "}"));
            } catch (IOException ignored) {
            }
        } finally {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
        }
    }

    private void route(Socket socket, String method, String target) throws IOException {
        String path = target;
        String query = null;
        int queryStart = target.indexOf('?');
        if (queryStart >= 0) {
            path = target.substring(0, queryStart);
            query = target.substring(queryStart + 1);
        }
        switch (path) {
            case "/":
                send(socket, 200, "text/plain; charset=utf-8", bytes("Nexus Camera API"));
                break;
            case "/status":
                if (!methodAllowed(socket, method, "GET")) return;
                send(socket, 200, "application/json", bytes(statusJson()));
                break;
            case "/settings":
                if (!methodAllowed(socket, method, "POST")) return;
                applySettings(query);
                send(socket, 200, "application/json", bytes(statusJson()));
                break;
            case "/snapshot.jpg":
                if (!methodAllowed(socket, method, "GET")) return;
                byte[] snapshot = service.captureAndSave();
                send(socket, 200, "image/jpeg", snapshot);
                break;
            case "/photos":
                if (!methodAllowed(socket, method, "GET")) return;
                send(socket, 200, "application/json", bytes(photosJson()));
                break;
            case "/photo":
                if (!methodAllowed(socket, method, "GET")) return;
                Map<String, String> values = parseQuery(query);
                String name = values.get("name");
                try {
                    send(socket, 200, "image/jpeg", service.photoStore().read(name));
                } catch (IOException error) {
                    send(socket, 404, "application/json", bytes("{\"error\":\"photo not found\"}"));
                }
                break;
            case "/video.mjpeg":
                if (!methodAllowed(socket, method, "GET")) return;
                stream(socket);
                break;
            default:
                send(socket, 404, "application/json", bytes("{\"error\":\"not found\"}"));
                break;
        }
    }

    private boolean methodAllowed(Socket socket, String actual, String expected) throws IOException {
        if (!expected.equals(actual)) {
            send(socket, 405, "application/json", bytes("{\"error\":\"method not allowed\"}"));
            return false;
        }
        return true;
    }

    private void stream(Socket socket) throws IOException {
        if (!streamActive.compareAndSet(false, true)) {
            send(socket, 409, "application/json", bytes("{\"error\":\"stream already active\"}"));
            return;
        }
        try {
            service.controller().setQuality(service.settings().quality());
            service.controller().setStreaming(true);
            socket.setSoTimeout(0);
            OutputStream output = socket.getOutputStream();
            writeRaw(output, "HTTP/1.1 200 OK\r\n");
            writeRaw(output, "Content-Type: multipart/x-mixed-replace; boundary=" + BOUNDARY + "\r\n");
            writeRaw(output, "Cache-Control: no-store\r\n");
            writeRaw(output, "Connection: close\r\n\r\n");
            output.flush();
            long sequence = 0;
            while (running) {
                CameraController.Frame frame;
                try {
                    frame = service.controller().awaitFrame(sequence, 5000);
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                    break;
                }
                if (frame == null) {
                    continue;
                }
                sequence = frame.sequence;
                writeRaw(output, "--" + BOUNDARY + "\r\n");
                writeRaw(output, "Content-Type: image/jpeg\r\n");
                writeRaw(output, "Content-Length: " + frame.jpeg.length + "\r\n\r\n");
                output.write(frame.jpeg);
                writeRaw(output, "\r\n");
                output.flush();
            }
        } catch (IOException error) {
            throw error;
        } finally {
            streamActive.set(false);
            try {
                service.controller().setStreaming(false);
            } catch (IOException ignored) {
            }
        }
    }

    private void applySettings(String query) throws IOException {
        Map<String, String> values = parseQuery(query);
        Integer interval = parseInteger(values.get("interval"));
        Integer limit = parseInteger(values.get("limitMb"));
        Integer quality = parseInteger(values.get("quality"));
        service.settings().update(interval, limit, quality);
        service.reloadSettings();
    }

    private String statusJson() {
        String lastError = service.controller().lastError();
        if (lastError == null) {
            lastError = service.serverError();
        }
        return "{"
                + "\"service\":" + service.isActive()
                + ",\"server\":" + isRunning()
                + ",\"streaming\":" + service.controller().isStreaming()
                + ",\"intervalMinutes\":" + service.settings().intervalMinutes()
                + ",\"limitMb\":" + service.settings().limitMb()
                + ",\"quality\":" + service.settings().quality()
                + ",\"port\":" + service.settings().port()
                + ",\"photoCount\":" + service.photoStore().count()
                + ",\"storageBytes\":" + service.photoStore().totalBytes()
                + ",\"lastError\":" + jsonString(lastError)
                + "}";
    }

    private String photosJson() {
        List<PhotoStore.PhotoInfo> photos = service.photoStore().list(100);
        StringBuilder result = new StringBuilder("{\"photos\":[");
        for (int i = 0; i < photos.size(); i++) {
            PhotoStore.PhotoInfo photo = photos.get(i);
            if (i > 0) {
                result.append(',');
            }
            result.append("{\"name\":").append(jsonString(photo.name))
                    .append(",\"size\":").append(photo.size)
                    .append(",\"time\":").append(photo.time)
                    .append('}');
        }
        result.append("]}");
        return result.toString();
    }

    private boolean authorized(String header) {
        if (header == null || !header.startsWith("Bearer ")) {
            return false;
        }
        byte[] expected = service.settings().token().getBytes(StandardCharsets.UTF_8);
        byte[] actual = header.substring(7).trim().getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(expected, actual);
    }

    private static Map<String, String> parseQuery(String query) throws IOException {
        Map<String, String> result = new HashMap<>();
        if (query == null || query.isEmpty()) {
            return result;
        }
        String[] pairs = query.split("&");
        for (String pair : pairs) {
            int separator = pair.indexOf('=');
            if (separator <= 0) {
                continue;
            }
            String key = URLDecoder.decode(pair.substring(0, separator), "UTF-8");
            String value = URLDecoder.decode(pair.substring(separator + 1), "UTF-8");
            result.put(key, value);
        }
        return result;
    }

    private static Integer parseInteger(String value) throws IOException {
        if (value == null || value.isEmpty()) {
            return null;
        }
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException error) {
            throw new IOException("Invalid number", error);
        }
    }

    private static int parseInt(String value, int fallback) {
        if (value == null) {
            return fallback;
        }
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private static String jsonString(String value) {
        if (value == null) {
            return "null";
        }
        StringBuilder result = new StringBuilder("\"");
        for (int i = 0; i < value.length(); i++) {
            char character = value.charAt(i);
            switch (character) {
                case '"': result.append("\\\""); break;
                case '\\': result.append("\\\\"); break;
                case '\b': result.append("\\b"); break;
                case '\f': result.append("\\f"); break;
                case '\n': result.append("\\n"); break;
                case '\r': result.append("\\r"); break;
                case '\t': result.append("\\t"); break;
                default:
                    if (character < 32) {
                        result.append(String.format("\\u%04x", (int) character));
                    } else {
                        result.append(character);
                    }
                    break;
            }
        }
        result.append('"');
        return result.toString();
    }

    private static String readHttpLine(InputStream input) throws IOException {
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
                throw new IOException("HTTP line is too long");
            }
        }
        if (value < 0 && line.size() == 0) {
            return null;
        }
        return line.toString("UTF-8");
    }

    private static void discardBody(InputStream input, int length) throws IOException {
        long remaining = length;
        byte[] buffer = new byte[8192];
        while (remaining > 0) {
            int read = input.read(buffer, 0, (int) Math.min(buffer.length, remaining));
            if (read < 0) {
                throw new IOException("Unexpected end of request body");
            }
            remaining -= read;
        }
    }

    private static void send(Socket socket, int status, String contentType, byte[] body) throws IOException {
        OutputStream output = socket.getOutputStream();
        writeRaw(output, "HTTP/1.1 " + status + " " + reason(status) + "\r\n");
        writeRaw(output, "Content-Type: " + contentType + "\r\n");
        writeRaw(output, "Content-Length: " + body.length + "\r\n");
        writeRaw(output, "Cache-Control: no-store\r\n");
        writeRaw(output, "Connection: close\r\n\r\n");
        output.write(body);
        output.flush();
    }

    private static void writeRaw(OutputStream output, String value) throws IOException {
        output.write(value.getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    private static String reason(int status) {
        switch (status) {
            case 200: return "OK";
            case 400: return "Bad Request";
            case 401: return "Unauthorized";
            case 404: return "Not Found";
            case 405: return "Method Not Allowed";
            case 409: return "Conflict";
            default: return "Internal Server Error";
        }
    }
}
