package dev.rugburn.android;

import android.app.Activity;
import android.os.Bundle;
import android.widget.ScrollView;
import android.widget.TextView;

/** Runs in the game's process: a broken driver takes this screen down and not the launcher. */
public final class ProbeActivity extends Activity {
    static {
        System.loadLibrary("launcher");
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        TextView text = new TextView(this);
        text.setTextIsSelectable(true);
        text.setPadding(40, 40, 40, 40);
        ScrollView scroll = new ScrollView(this);
        scroll.setFitsSystemWindows(true);
        scroll.addView(text);
        setContentView(scroll);
        String name = getSharedPreferences("launcher", MODE_PRIVATE).getString("driver", "");
        long handle = 0;
        if (!name.isEmpty()) {
            Drivers.Driver d = Drivers.read(new java.io.File(Drivers.root(this), name));
            if (d != null)
                handle = Bridge.openDriver(getApplicationInfo().nativeLibraryDir + "/",
                    d.dir.getAbsolutePath() + "/", d.library);
            if (handle == 0) {
                text.setText(L.t("Не удалось загрузить выбранный драйвер.", "Could not load the selected driver."));
                return;
            }
        }
        try {
            android.system.Os.setenv("RUGBURN_LANG", java.util.Locale.getDefault().getLanguage(), true);
        } catch (android.system.ErrnoException ignored) {
        }
        text.setText(Bridge.probe(handle));
    }
}
