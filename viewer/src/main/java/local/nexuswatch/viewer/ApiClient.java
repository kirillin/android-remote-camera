package local.nexuswatch.viewer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

public final class ApiClient {
    public static Response request(String host, int port, String token, String method, String path) throws IOException {
        HttpURLConnection connection = null;
        try {
            URL url = new URL("http://" + host + ":" + port + path);
            connection = (HttpURLConnection) url.openConnection();
            connection.setConnectTimeout(6000);
            connection.setReadTimeout(15000);
            connection.setRequestMethod(method);
            connection.setRequestProperty("Authorization", "Bearer " + token);
            connection.setRequestProperty("Connection", "close");
            if ("POST".equals(method)) {
                connection.setDoOutput(true);
                connection.setFixedLengthStreamingMode(0);
            }
            connection.connect();
            int code = connection.getResponseCode();
            InputStream input = code >= 400 ? connection.getErrorStream() : connection.getInputStream();
            byte[] body = input == null ? new byte[0] : readFully(input);
            return new Response(code, body);
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    private static byte[] readFully(InputStream input) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int read;
        while ((read = input.read(buffer)) >= 0) {
            output.write(buffer, 0, read);
        }
        input.close();
        return output.toByteArray();
    }

    public static final class Response {
        public final int code;
        public final byte[] body;

        Response(int code, byte[] body) {
            this.code = code;
            this.body = body;
        }

        public String text() {
            return new String(body);
        }
    }
}
