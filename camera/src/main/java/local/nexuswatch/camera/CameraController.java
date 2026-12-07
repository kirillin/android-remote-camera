package local.nexuswatch.camera;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ImageFormat;
import android.graphics.Matrix;
import android.graphics.Rect;
import android.graphics.YuvImage;
import android.hardware.Camera;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

public final class CameraController implements Camera.PreviewCallback {
    private final Object frameLock = new Object();
    private final Object streamLock = new Object();
    private final ReentrantLock cameraLock = new ReentrantLock();
    private Camera camera;
    private android.graphics.SurfaceTexture previewTexture;
    private volatile boolean streaming;
    private volatile boolean previewRunning;
    private int streamClients = 0;
    private byte[] latestJpeg;
    private long latestSequence;
    private int previewWidth;
    private int previewHeight;
    private int previewFormat;
    private int displayOrientation = 90;
    private int quality = 70;
    private volatile String lastError;

    public void setQuality(int quality) {
        this.quality = quality;
    }

    public void setStreaming(boolean enabled) throws IOException {
        streaming = enabled;
        if (enabled) {
            ensurePreview();
        } else {
            close();
        }
    }

    public void addStreamClient() throws IOException {
        synchronized (streamLock) {
            streamClients++;
            if (streamClients == 1) {
                setStreaming(true);
            }
        }
    }

    public void removeStreamClient() {
        synchronized (streamLock) {
            streamClients--;
            if (streamClients <= 0) {
                streamClients = 0;
                try {
                    setStreaming(false);
                } catch (IOException error) {
                    lastError = error.getMessage();
                }
            }
        }
    }

    public int streamClientCount() {
        synchronized (streamLock) {
            return streamClients;
        }
    }

    public Frame awaitFrame(long afterSequence, long timeoutMillis) throws InterruptedException {
        synchronized (frameLock) {
            long deadline = System.currentTimeMillis() + timeoutMillis;
            while (latestJpeg == null || latestSequence <= afterSequence) {
                long remaining = deadline - System.currentTimeMillis();
                if (remaining <= 0) {
                    return null;
                }
                frameLock.wait(remaining);
            }
            return new Frame(latestJpeg, latestSequence);
        }
    }

    public byte[] latestFrame() {
        synchronized (frameLock) {
            if (latestJpeg == null) {
                return null;
            }
            return Arrays.copyOf(latestJpeg, latestJpeg.length);
        }
    }

    public byte[] captureStill() throws IOException {
        cameraLock.lock();
        boolean wasStreaming = streaming;
        try {
            ensurePreviewLocked();
            final byte[][] result = new byte[1][];
            final IOException[] failure = new IOException[1];
            CountDownLatch latch = new CountDownLatch(1);
            Camera.PictureCallback callback = (data, ignoredCamera) -> {
                result[0] = data;
                latch.countDown();
            };
            try {
                camera.takePicture(null, null, callback);
            } catch (RuntimeException error) {
                throw new IOException("Camera capture failed", error);
            }
            try {
                if (!latch.await(15, TimeUnit.SECONDS)) {
                    throw new IOException("Camera capture timed out");
                }
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                throw new IOException("Camera capture interrupted", error);
            }
            if (failure[0] != null) {
                throw failure[0];
            }
            if (result[0] == null || result[0].length == 0) {
                throw new IOException("Camera returned an empty photo");
            }
            byte[] rotated = rotateJpeg(result[0], displayOrientation, 92);
            if (wasStreaming) {
                try {
                    camera.startPreview();
                    previewRunning = true;
                } catch (RuntimeException error) {
                    previewRunning = false;
                    lastError = error.getMessage();
                    throw new IOException("Cannot restart preview", error);
                }
            } else {
                closeLocked();
            }
            lastError = null;
            return rotated;
        } finally {
            cameraLock.unlock();
        }
    }

    public boolean isStreaming() {
        return streaming && previewRunning;
    }

    public String lastError() {
        return lastError;
    }

    public void close() {
        cameraLock.lock();
        try {
            closeLocked();
        } finally {
            cameraLock.unlock();
        }
    }

    private void ensurePreview() throws IOException {
        cameraLock.lock();
        try {
            ensurePreviewLocked();
        } finally {
            cameraLock.unlock();
        }
    }

    private void ensurePreviewLocked() throws IOException {
        if (camera != null && previewRunning) {
            return;
        }
        closeLocked();
        try {
            camera = Camera.open(0);
            Camera.CameraInfo info = new Camera.CameraInfo();
            Camera.getCameraInfo(0, info);
            displayOrientation = info.orientation;
            Camera.Parameters parameters = camera.getParameters();
            Camera.Size previewSize = choosePreviewSize(parameters.getSupportedPreviewSizes());
            parameters.setPreviewSize(previewSize.width, previewSize.height);
            Camera.Size pictureSize = chooseLargest(parameters.getSupportedPictureSizes());
            parameters.setPictureSize(pictureSize.width, pictureSize.height);
            parameters.setJpegQuality(92);
            parameters.setRotation(displayOrientation);
            List<String> focusModes = parameters.getSupportedFocusModes();
            if (focusModes != null && focusModes.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE)) {
                parameters.setFocusMode(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE);
            }
            camera.setParameters(parameters);
            Camera.Parameters applied = camera.getParameters();
            previewWidth = applied.getPreviewSize().width;
            previewHeight = applied.getPreviewSize().height;
            previewFormat = applied.getPreviewFormat();
            previewTexture = new android.graphics.SurfaceTexture(11);
            camera.setPreviewTexture(previewTexture);
            camera.setPreviewCallback(this);
            camera.startPreview();
            previewRunning = true;
            lastError = null;
        } catch (RuntimeException | IOException error) {
            closeLocked();
            lastError = error.getMessage();
            throw new IOException("Cannot start camera", error);
        }
    }

    private void closeLocked() {
        if (camera != null) {
            try {
                camera.setPreviewCallback(null);
                if (previewRunning) {
                    camera.stopPreview();
                }
            } catch (RuntimeException ignored) {
            }
            try {
                camera.release();
            } catch (RuntimeException ignored) {
            }
        }
        camera = null;
        if (previewTexture != null) {
            previewTexture.release();
            previewTexture = null;
        }
        previewRunning = false;
    }

    @Override
    public void onPreviewFrame(byte[] data, Camera callbackCamera) {
        if (!streaming || data == null) {
            return;
        }
        try {
            YuvImage image = new YuvImage(data, previewFormat, previewWidth, previewHeight, null);
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            image.compressToJpeg(new Rect(0, 0, previewWidth, previewHeight), quality, output);
            byte[] rotated = rotateJpeg(output.toByteArray(), displayOrientation, quality);
            synchronized (frameLock) {
                latestJpeg = rotated;
                latestSequence++;
                frameLock.notifyAll();
            }
        } catch (RuntimeException | IOException error) {
            lastError = error.getMessage();
        }
    }

    private static Camera.Size choosePreviewSize(List<Camera.Size> sizes) {
        Camera.Size best = sizes.get(0);
        long bestDistance = Long.MAX_VALUE;
        long targetArea = 640L * 480L;
        for (Camera.Size size : sizes) {
            long area = (long) size.width * size.height;
            long distance = Math.abs(area - targetArea);
            if (distance < bestDistance || (distance == bestDistance && area < (long) best.width * best.height)) {
                best = size;
                bestDistance = distance;
            }
        }
        return best;
    }

    private static Camera.Size chooseLargest(List<Camera.Size> sizes) {
        Camera.Size best = sizes.get(0);
        for (Camera.Size size : sizes) {
            if ((long) size.width * size.height > (long) best.width * best.height) {
                best = size;
            }
        }
        return best;
    }

    private static byte[] rotateJpeg(byte[] input, int degrees, int jpegQuality) throws IOException {
        Bitmap source = BitmapFactory.decodeByteArray(input, 0, input.length);
        if (source == null) {
            throw new IOException("Cannot decode camera frame");
        }
        Bitmap rotated;
        if (degrees % 360 == 0) {
            rotated = source;
        } else {
            Matrix matrix = new Matrix();
            matrix.postRotate(degrees);
            rotated = Bitmap.createBitmap(source, 0, 0, source.getWidth(), source.getHeight(), matrix, true);
            source.recycle();
        }
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        if (!rotated.compress(Bitmap.CompressFormat.JPEG, jpegQuality, output)) {
            rotated.recycle();
            throw new IOException("Cannot encode camera frame");
        }
        rotated.recycle();
        return output.toByteArray();
    }

    public static final class Frame {
        public final byte[] jpeg;
        public final long sequence;

        Frame(byte[] jpeg, long sequence) {
            this.jpeg = jpeg;
            this.sequence = sequence;
        }
    }
}
