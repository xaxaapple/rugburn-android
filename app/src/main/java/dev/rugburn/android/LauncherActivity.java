package dev.rugburn.android;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.widget.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;

/** What happens before the game: graphics, driver, touch settings, reports. */
public final class LauncherActivity extends Activity {
    private static final int PICK_DRIVER = 1, SAVE_LOG = 2;
    private static final String[] QUALITY = {
        L.t("Максимум моделей + гибридные лучи (по умолчанию)", "Full models + hybrid rays (default)"), L.t("Extreme-модели + гибридные лучи", "Extreme models + hybrid rays"),
        L.t("Полная трассировка лучей (очень тяжело)", "Full ray tracing (very heavy)"), L.t("Без лучей (трассировка выключена совсем)", "No rays (ray tracing off entirely)"), L.t("Как настроено в самой игре", "As set in the game itself")};
    private static final String[] SCALE = {L.t("100% пикселей", "100% of pixels"), L.t("75% + апскейлер игры", "75% + the game's upscaler"), L.t("50% + апскейлер игры", "50% + the game's upscaler")};

    private static final String[] TURNIP = {
        L.t("Стабильный: sysmem + flushall", "Stable: sysmem + flushall"), L.t("Только sysmem", "sysmem only"), L.t("Без обходов (быстрее всего)", "No workarounds (fastest)")};

    private SharedPreferences prefs;
    private Spinner drivers;
    private List<Drivers.Driver> found;
    private TextView info;

    static {
        System.loadLibrary("launcher");
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences("launcher", MODE_PRIVATE);
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (20 * getResources().getDisplayMetrics().density);
        column.setPadding(pad, pad, pad, pad);

        title(column, "RUG BURN");
        button(column, L.t("▶  ИГРАТЬ", "▶  PLAY"), this::play);

        title(column, L.t("Графика", "Graphics"));
        spinner(column, QUALITY, "quality");
        spinner(column, SCALE, "scale");

        title(column, L.t("Vulkan-драйвер", "Vulkan driver"));
        drivers = new Spinner(this);
        column.addView(drivers);
        button(column, L.t("Импортировать Turnip (.zip)", "Import Turnip (.zip)"), () -> {
            Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
            startActivityForResult(pick, PICK_DRIVER);
        });
        spinner(column, TURNIP, "turnip");
        button(column, L.t("Удалить выбранный драйвер", "Remove the selected driver"), this::remove);
        button(column, L.t("Проверить драйвер", "Check the driver"), this::probe);
        info = new TextView(this);
        info.setTextIsSelectable(true);
        column.addView(info);

        title(column, L.t("Сенсорное управление", "Touch controls"));
        slider(column, L.t("Размер кнопок", "Button size"), "size", 60, 140, 100);
        slider(column, L.t("Прозрачность", "Opacity"), "alpha", 15, 100, 55);
        slider(column, L.t("Чувствительность прицела", "Aim sensitivity"), "look", 30, 250, 100);
        check(column, L.t("Автогаз (кнопка тормоза остаётся)", "Auto throttle (the brake button stays)"), "autogas");
        check(column, L.t("Вибрация", "Vibration"), "haptics");
        check(column, L.t("Счётчик FPS", "FPS counter"), "fps");

        title(column, L.t("Отчёты", "Reports"));
        button(column, L.t("Сохранить лог игры", "Save the game log"), () -> {
            Intent save = new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("text/plain")
                .putExtra(Intent.EXTRA_TITLE, "rugburn-log.txt");
            startActivityForResult(save, SAVE_LOG);
        });

        ScrollView scroll = new ScrollView(this);
        scroll.addView(column);
        scroll.setFitsSystemWindows(true);
        setContentView(scroll);
        refresh();
    }

    @Override
    protected void onResume() {
        super.onResume();
        File crash = new File(getFilesDir(), "crash.txt");
        if (crash.isFile()) {
            try {
                String text = new String(Files.readAllBytes(crash.toPath()), StandardCharsets.UTF_8);
                info.setText(L.t("Прошлый запуск упал:\n", "The last run crashed:\n") + text);
            } catch (IOException ignored) {
            }
            crash.delete();
        }
    }

    private void title(LinearLayout to, String text) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(20);
        view.setPadding(0, 24, 0, 8);
        to.addView(view);
    }

    private void button(LinearLayout to, String text, Runnable action) {
        Button b = new Button(this);
        b.setText(text);
        b.setOnClickListener(v -> action.run());
        to.addView(b);
    }

    private void spinner(LinearLayout to, String[] items, String key) {
        Spinner s = new Spinner(this);
        s.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, items));
        s.setSelection(prefs.getInt(key, 0));
        s.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            public void onItemSelected(AdapterView<?> a, View v, int position, long id) {
                prefs.edit().putInt(key, position).apply();
            }
            public void onNothingSelected(AdapterView<?> a) {}
        });
        to.addView(s);
    }

    private void slider(LinearLayout to, String label, String key, int min, int max, int usual) {
        TextView text = new TextView(this);
        SeekBar bar = new SeekBar(this);
        bar.setMin(min);
        bar.setMax(max);
        bar.setProgress(prefs.getInt(key, usual));
        text.setText(label + ": " + bar.getProgress() + "%");
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int value, boolean user) {
                text.setText(label + ": " + value + "%");
                prefs.edit().putInt(key, value).apply();
            }
            public void onStartTrackingTouch(SeekBar s) {}
            public void onStopTrackingTouch(SeekBar s) {}
        });
        to.addView(text);
        to.addView(bar);
    }

    private void check(LinearLayout to, String label, String key) {
        CheckBox box = new CheckBox(this);
        box.setText(label);
        box.setChecked(prefs.getBoolean(key, key.equals("haptics") || key.equals("fps")));
        box.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean(key, on).apply());
        to.addView(box);
    }

    private void refresh() {
        found = Drivers.list(this);
        List<String> names = new ArrayList<>();
        names.add(L.t("Системный драйвер Qualcomm", "Qualcomm system driver"));
        for (Drivers.Driver d : found) names.add(d.title);
        drivers.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, names));
        String chosen = prefs.getString("driver", "");
        for (int i = 0; i < found.size(); i++)
            if (found.get(i).dir.getName().equals(chosen)) drivers.setSelection(i + 1);
    }

    private String chosenDriver() {
        int i = drivers.getSelectedItemPosition() - 1;
        return i < 0 || i >= found.size() ? "" : found.get(i).dir.getName();
    }

    private void play() {
        killGame();
        prefs.edit().putString("driver", chosenDriver()).commit();
        startActivity(new Intent(this, GameActivity.class));
    }

    /** A driver cannot be swapped inside a running process: the game has its own, and it starts fresh. */
    private void killGame() {
        ActivityManager am = (ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
        for (ActivityManager.RunningAppProcessInfo p : am.getRunningAppProcesses())
            if (p.processName.equals(getPackageName() + ":game")) android.os.Process.killProcess(p.pid);
    }

    private void probe() {
        prefs.edit().putString("driver", chosenDriver()).commit();
        killGame();
        startActivity(new Intent(this, ProbeActivity.class));
    }

    private void remove() {
        String name = chosenDriver();
        if (name.isEmpty()) return;
        new AlertDialog.Builder(this).setMessage(L.t("Удалить этот драйвер?", "Remove this driver?"))
            .setPositiveButton(L.t("Удалить", "Remove"), (d, w) -> {
                Drivers.delete(new File(Drivers.root(this), name));
                prefs.edit().putString("driver", "").apply();
                refresh();
            })
            .setNegativeButton(L.t("Отмена", "Cancel"), null).show();
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        if (result != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        try {
            if (request == PICK_DRIVER) {
                Drivers.Driver d = Drivers.importZip(this, uri);
                prefs.edit().putString("driver", d.dir.getName()).apply();
                refresh();
                info.setText(L.t("Импортирован: ", "Imported: ") + d.title + L.t(". Нажмите «Проверить драйвер».", ". Press “Check the driver”."));
            } else if (request == SAVE_LOG) {
                File log = new File(getFilesDir(), "log.txt");
                try (OutputStream out = getContentResolver().openOutputStream(uri)) {
                    if (log.isFile()) Files.copy(log.toPath(), out);
                }
            }
        } catch (IOException e) {
            info.setText(L.t("Ошибка: ", "Error: ") + e.getMessage());
        }
    }
}
