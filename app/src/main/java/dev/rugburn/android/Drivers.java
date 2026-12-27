package dev.rugburn.android;

import android.content.Context;
import android.net.Uri;
import org.json.JSONObject;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Turnip (and other AdrenoTools) driver packages: a ZIP with meta.json and the .so files. */
final class Drivers {
    static final class Driver {
        final File dir;
        final String title, library;
        Driver(File dir, String title, String library) { this.dir = dir; this.title = title; this.library = library; }
    }

    static File root(Context c) { return new File(c.getFilesDir(), "drivers"); }

    static List<Driver> list(Context c) {
        List<Driver> out = new ArrayList<>();
        File[] dirs = root(c).listFiles();
        if (dirs == null) return out;
        Arrays.sort(dirs);
        for (File d : dirs) {
            Driver driver = read(d);
            if (driver != null) out.add(driver);
        }
        return out;
    }

    static Driver read(File dir) {
        try {
            File meta = new File(dir, "meta.json");
            JSONObject json = new JSONObject(new String(Files.readAllBytes(meta.toPath()), StandardCharsets.UTF_8));
            String library = json.getString("libraryName");
            if (library.contains("/") || !new File(dir, library).isFile()) return null;
            String title = json.optString("name", dir.getName()) + " " + json.optString("driverVersion", "");
            return new Driver(dir, title.trim(), library);
        } catch (Exception e) {
            return null;
        }
    }

    static Driver importZip(Context c, Uri uri) throws IOException {
        File dir = new File(root(c), "d" + System.currentTimeMillis());
        if (!dir.mkdirs()) throw new IOException(L.t("не удалось создать папку", "could not create the folder"));
        long total = 0;
        try (InputStream raw = c.getContentResolver().openInputStream(uri);
             ZipInputStream zip = new ZipInputStream(raw)) {
            byte[] buffer = new byte[1 << 16];
            for (ZipEntry e = zip.getNextEntry(); e != null; e = zip.getNextEntry()) {
                if (e.isDirectory()) continue;
                // Flat on purpose: no entry can leave the folder.
                String name = new File(e.getName()).getName();
                if (name.isEmpty() || name.equals("..") || name.equals(".")) continue;
                try (OutputStream out = new FileOutputStream(new File(dir, name))) {
                    for (int n; (n = zip.read(buffer)) > 0; ) {
                        total += n;
                        if (total > 256L << 20) throw new IOException(L.t("архив слишком большой", "the archive is too large"));
                        out.write(buffer, 0, n);
                    }
                }
            }
        } catch (IOException e) {
            delete(dir);
            throw e;
        }
        Driver driver = read(dir);
        if (driver == null) {
            delete(dir);
            throw new IOException(L.t("это не пакет AdrenoTools: нет meta.json с libraryName", "not an AdrenoTools package: no meta.json with libraryName"));
        }
        return driver;
    }

    static void delete(File f) {
        File[] inside = f.listFiles();
        if (inside != null) for (File child : inside) delete(child);
        f.delete();
    }
}
