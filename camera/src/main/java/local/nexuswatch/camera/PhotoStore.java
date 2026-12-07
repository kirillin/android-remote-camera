package local.nexuswatch.camera;

import android.content.Context;
import android.os.Environment;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FilenameFilter;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public final class PhotoStore {
    private final File directory;

    public PhotoStore(Context context) {
        File base = context.getExternalFilesDir(Environment.DIRECTORY_PICTURES);
        if (base == null) {
            base = context.getFilesDir();
        }
        directory = new File(base, "photos");
        if (!directory.exists()) {
            directory.mkdirs();
        }
    }

    public synchronized File save(byte[] jpeg, int limitMb) throws IOException {
        if (!directory.exists() && !directory.mkdirs()) {
            throw new IOException("Cannot create photo directory");
        }
        String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(new Date());
        File target = new File(directory, stamp + ".jpg");
        File temporary = new File(directory, stamp + ".tmp");
        FileOutputStream output = new FileOutputStream(temporary);
        try {
            output.write(jpeg);
        } finally {
            output.close();
        }
        if (!temporary.renameTo(target)) {
            temporary.delete();
            throw new IOException("Cannot save photo");
        }
        enforceLimit(limitMb);
        return target;
    }

    public synchronized byte[] read(String name) throws IOException {
        File file = fileFor(name);
        byte[] data = new byte[(int) file.length()];
        FileInputStream input = new FileInputStream(file);
        try {
            int offset = 0;
            while (offset < data.length) {
                int read = input.read(data, offset, data.length - offset);
                if (read < 0) {
                    throw new IOException("Photo is truncated");
                }
                offset += read;
            }
        } finally {
            input.close();
        }
        return data;
    }

    public synchronized List<PhotoInfo> list(int maximum) {
        File[] files = photoFiles();
        if (files.length == 0) {
            return new ArrayList<>();
        }
        Arrays.sort(files, new Comparator<File>() {
            @Override
            public int compare(File left, File right) {
                long difference = right.lastModified() - left.lastModified();
                return difference < 0 ? -1 : difference > 0 ? 1 : 0;
            }
        });
        List<PhotoInfo> result = new ArrayList<>();
        int count = Math.min(maximum, files.length);
        for (int i = 0; i < count; i++) {
            File file = files[i];
            result.add(new PhotoInfo(file.getName(), file.length(), file.lastModified()));
        }
        return result;
    }

    public synchronized long totalBytes() {
        File[] files = directory.listFiles();
        long total = 0;
        if (files != null) {
            for (File file : files) {
                if (file.isFile()) {
                    total += file.length();
                }
            }
        }
        return total;
    }

    public synchronized int count() {
        return photoFiles().length;
    }

    public File fileFor(String name) throws IOException {
        if (name == null || !name.matches("[A-Za-z0-9_.-]+\\.jpg") || name.contains("..")) {
            throw new IOException("Invalid photo name");
        }
        File file = new File(directory, name);
        if (!file.isFile() || !file.getCanonicalPath().startsWith(directory.getCanonicalPath())) {
            throw new IOException("Photo not found");
        }
        return file;
    }

    private void enforceLimit(int limitMb) {
        long limitBytes = limitMb * 1024L * 1024L;
        File[] files = photoFiles();
        Arrays.sort(files, new Comparator<File>() {
            @Override
            public int compare(File left, File right) {
                long difference = left.lastModified() - right.lastModified();
                return difference < 0 ? -1 : difference > 0 ? 1 : 0;
            }
        });
        long total = 0;
        for (File file : files) {
            total += file.length();
        }
        int index = 0;
        while (total > limitBytes && index < files.length) {
            total -= files[index].length();
            files[index].delete();
            index++;
        }
    }

    private File[] photoFiles() {
        File[] files = directory.listFiles(new FilenameFilter() {
            @Override
            public boolean accept(File ignored, String name) {
                return name.endsWith(".jpg");
            }
        });
        return files == null ? new File[0] : files;
    }

    public static final class PhotoInfo {
        public final String name;
        public final long size;
        public final long time;

        PhotoInfo(String name, long size, long time) {
            this.name = name;
            this.size = size;
            this.time = time;
        }
    }
}
