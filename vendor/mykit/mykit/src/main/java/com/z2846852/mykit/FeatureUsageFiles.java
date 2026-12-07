package com.z2846852.mykit;

import android.content.Context;
import android.util.AtomicFile;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** Android storage for one app's counters. noBackupFilesDir keeps it out of Android cloud backup. */
public final class FeatureUsageFiles implements FeatureUsage.Store {
    private static final int MAX_BYTES = 16 * 1024;
    private final File root;

    public FeatureUsageFiles(Context context) {
        root = new File(context.getNoBackupFilesDir(), "feature-usage-v1");
    }

    private File enabledFile() { return new File(root, "enabled"); }
    private File dayFile(LocalDate day) { return new File(root, day + ".counts"); }

    @Override public boolean isEnabled() { return enabledFile().isFile(); }

    @Override public void setEnabled(boolean value) throws IOException {
        if (value) {
            ensureRoot();
            if (!enabledFile().isFile() && !enabledFile().createNewFile()) throw new IOException("Cannot enable counting");
        } else if (enabledFile().exists() && !enabledFile().delete()) {
            throw new IOException("Cannot disable counting");
        }
    }

    private void ensureRoot() throws IOException {
        if (!root.isDirectory() && !root.mkdirs()) throw new IOException("Cannot create counter directory");
    }

    @Override public Set<LocalDate> days() throws IOException {
        Set<LocalDate> dates = new HashSet<>();
        if (!root.exists()) return dates;
        File[] files = root.listFiles();
        if (files == null) throw new IOException("Cannot list counter directory");
        for (File file : files) {
            String name = file.getName();
            if (name.endsWith(".counts.bak")) name = name.substring(0, name.length() - 4);
            if (!name.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}\\.counts")) continue;
            try { dates.add(LocalDate.parse(name.substring(0, 10))); }
            catch (DateTimeParseException ignored) { /* not a counter day */ }
        }
        return dates;
    }

    @Override public Map<String, Integer> read(LocalDate day) throws IOException {
        Map<String, Integer> result = new TreeMap<>();
        AtomicFile file = new AtomicFile(dayFile(day));
        try (FileInputStream input = file.openRead()) {
            byte[] data = new byte[MAX_BYTES + 1];
            int size = 0;
            for (int n; size < data.length && (n = input.read(data, size, data.length - size)) != -1; ) size += n;
            if (size > MAX_BYTES) throw new IOException("Counter file exceeds limit");
            for (String line : new String(data, 0, size, StandardCharsets.UTF_8).split("\n")) {
                if (line.isEmpty()) continue;
                int split = line.indexOf(' ');
                if (split < 1) throw new IOException("Malformed counter");
                String key = line.substring(0, split);
                if (!FeatureUsage.isKey(key) || result.containsKey(key)) throw new IOException("Malformed counter key");
                try {
                    int count = Integer.parseInt(line.substring(split + 1));
                    if (count < 0 || count > 1_000_000) throw new NumberFormatException();
                    result.put(key, count);
                } catch (NumberFormatException e) { throw new IOException("Malformed counter number", e); }
            }
            return result;
        } catch (FileNotFoundException e) {
            if (dayFile(day).exists() || new File(dayFile(day) + ".bak").exists()) throw e;
            return result;
        }
    }

    @Override public void write(LocalDate day, Map<String, Integer> counts) throws IOException {
        ensureRoot();
        StringBuilder output = new StringBuilder();
        for (Map.Entry<String, Integer> entry : counts.entrySet()) {
            Integer value = entry.getValue();
            if (!FeatureUsage.isKey(entry.getKey()) || value == null || value < 0 || value > 1_000_000)
                throw new IOException("Invalid counter");
            output.append(entry.getKey()).append(' ').append(value).append('\n');
        }
        byte[] bytes = output.toString().getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_BYTES) throw new IOException("Counter file exceeds limit");
        AtomicFile file = new AtomicFile(dayFile(day));
        FileOutputStream stream = file.startWrite();
        try {
            stream.write(bytes);
            file.finishWrite(stream);
        } catch (IOException | RuntimeException e) {
            file.failWrite(stream);
            throw e;
        }
    }

    @Override public void remove(LocalDate day) throws IOException {
        File raw = dayFile(day);
        new AtomicFile(raw).delete();
        if (raw.exists() || new File(raw + ".bak").exists() || new File(raw + ".new").exists())
            throw new IOException("Cannot remove counter file");
    }
}
