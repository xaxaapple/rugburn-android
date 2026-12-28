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
        L.t("Гибридные лучи", "Hybrid rays"), L.t("Extreme + гибридные лучи", "Extreme + hybrid rays"),
        L.t("Полные лучи (тяжело)", "Full rays (heavy)"), L.t("Без лучей", "No rays"), L.t("Из настроек игры", "From the game settings")};
    private static final String[] SCALE = {L.t("100% пикселей", "100% of pixels"), L.t("75% + апскейлер", "75% + upscaler"), L.t("50% + апскейлер", "50% + upscaler")};

    private static final String[] TURNIP = {
        L.t("sysmem + flushall (стабильно)", "sysmem + flushall (stable)"), L.t("Только sysmem", "sysmem only"),
        L.t("Без обходов (быстрее всего)", "No workarounds (fastest)"), "sysmem + syncdraw", "sysmem + nolrz"};

    private SharedPreferences prefs;
    private Ui ui;
    private List<Drivers.Driver> found = new ArrayList<>();
    private LinearLayout page;
    private final TextView[] tabs = new TextView[4];
    private int tab;
    private String message = "";
    private TextView info;

    static {
        System.loadLibrary("launcher");
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences("launcher", MODE_PRIVATE);
        ui = new Ui(this);
        if (state != null) tab = state.getInt("tab");

        LinearLayout screen = new LinearLayout(this);
        screen.setBackground(new android.graphics.drawable.GradientDrawable(
            android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM, new int[] {Ui.NIGHT, Ui.DUSK}));
        screen.setPadding(ui.dp(18), ui.dp(12), ui.dp(18), ui.dp(12));
        screen.setFitsSystemWindows(true);

        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        left.addView(new Ui.Logo(ui), new LinearLayout.LayoutParams(-1, 0, 1));
        left.addView(ui.button(L.t("🏁  ИГРАТЬ", "🏁  PLAY"), 28, Ui.ORANGE, this::play),
            new LinearLayout.LayoutParams(-1, ui.dp(72)));
        screen.addView(left, new LinearLayout.LayoutParams(0, -1, 0.36f));

        LinearLayout right = new LinearLayout(this);
        right.setOrientation(LinearLayout.VERTICAL);
        LinearLayout bar = new LinearLayout(this);
        String[] names = {L.t("ГРАФИКА", "GRAPHICS"), L.t("КНОПКИ", "TOUCH"), "DUALSENSE", L.t("ОТЧЁТЫ", "REPORTS")};
        for (int i = 0; i < names.length; i++) {
            int which = i;
            tabs[i] = ui.button(names[i], 13, Ui.PAPER, () -> show(which));
            tabs[i].setPadding(ui.dp(2), 0, ui.dp(2), ui.dp(3));
            tabs[i].setSingleLine(true);
            LinearLayout.LayoutParams at = new LinearLayout.LayoutParams(0, ui.dp(44), 1);
            at.setMargins(ui.dp(3), 0, ui.dp(3), 0);
            bar.addView(tabs[i], at);
        }
        right.addView(bar);
        ScrollView scroll = new ScrollView(this);
        scroll.setBackground(ui.card(Ui.PAPER, 16, 5));
        scroll.setPadding(ui.dp(3), ui.dp(3), ui.dp(3), ui.dp(8));
        page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(ui.dp(16), ui.dp(6), ui.dp(16), ui.dp(12));
        scroll.addView(page);
        LinearLayout.LayoutParams rest = new LinearLayout.LayoutParams(-1, 0, 1);
        rest.topMargin = ui.dp(8);
        right.addView(scroll, rest);
        LinearLayout.LayoutParams side = new LinearLayout.LayoutParams(0, -1, 0.64f);
        side.leftMargin = ui.dp(16);
        screen.addView(right, side);

        setContentView(screen);
        getWindow().getAttributes().layoutInDisplayCutoutMode =
            android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        show(tab);
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putInt("tab", tab);
    }

    @Override
    protected void onResume() {
        super.onResume();
        File crash = new File(getFilesDir(), "crash.txt");
        if (crash.isFile()) {
            try {
                String text = new String(Files.readAllBytes(crash.toPath()), StandardCharsets.UTF_8);
                message = L.t("Прошлый запуск упал:\n", "The last run crashed:\n") + text;
                show(3);
            } catch (IOException ignored) {
            }
            crash.delete();
        }
    }

    private void keep(String key, int value) {
        prefs.edit().putInt(key, value).apply();
    }

    private void keep(String key, boolean value) {
        prefs.edit().putBoolean(key, value).apply();
    }

    private void slider(String label, String key, int min, int max, int usual) {
        ui.slider(page, label, min, max, prefs.getInt(key, usual), v -> keep(key, v));
    }

    private void toggle(String label, String key, boolean usual) {
        ui.toggle(page, label, prefs.getBoolean(key, usual), v -> keep(key, v));
    }

    private void action(String label, int colour, Runnable run) {
        LinearLayout.LayoutParams at = new LinearLayout.LayoutParams(-1, ui.dp(48));
        at.topMargin = ui.dp(8);
        page.addView(ui.button(label, 15, colour, run), at);
    }

    private void show(int which) {
        tab = which;
        for (int i = 0; i < tabs.length; i++) tabs[i].setBackground(ui.card(i == which ? Ui.YELLOW : Ui.PAPER, 10, 3));
        page.removeAllViews();
        info = null;
        if (which == 0) graphics();
        else if (which == 1) touch();
        else if (which == 2) dualsense();
        else reports();
    }

    private void graphics() {
        ui.stepper(page, L.t("Качество", "Quality"), QUALITY, prefs.getInt("quality", 0), v -> keep("quality", v));
        ui.stepper(page, L.t("Разрешение", "Resolution"), SCALE, prefs.getInt("scale", 0), v -> keep("scale", v));
        ui.heading(page, L.t("Vulkan-драйвер", "Vulkan driver"));
        found = Drivers.list(this);
        String[] names = new String[found.size() + 1];
        names[0] = L.t("Системный Qualcomm", "Qualcomm system");
        int chosen = 0;
        for (int i = 0; i < found.size(); i++) {
            names[i + 1] = found.get(i).title;
            if (found.get(i).dir.getName().equals(prefs.getString("driver", ""))) chosen = i + 1;
        }
        ui.stepper(page, L.t("Драйвер", "Driver"), names, chosen, v -> prefs.edit()
            .putString("driver", v == 0 ? "" : found.get(v - 1).dir.getName()).apply());
        ui.stepper(page, L.t("Режим Turnip", "Turnip mode"), TURNIP, prefs.getInt("turnip", 0), v -> keep("turnip", v));
        ui.note(page, L.t("Свой TU_DEBUG (если заполнен, заменяет режим выше):", "Your own TU_DEBUG (replaces the mode above):"));
        EditText own = ui.field(page, "sysmem,flushall", prefs.getString("tudebug", ""));
        own.addTextChangedListener(new android.text.TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            public void onTextChanged(CharSequence s, int a, int b, int c) {
                prefs.edit().putString("tudebug", s.toString().trim()).apply();
            }
            public void afterTextChanged(android.text.Editable s) {}
        });
        action(L.t("ИМПОРТИРОВАТЬ TURNIP (.ZIP)", "IMPORT TURNIP (.ZIP)"), Ui.BLUE, () -> {
            Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
            startActivityForResult(pick, PICK_DRIVER);
        });
        action(L.t("ПРОВЕРИТЬ ДРАЙВЕР", "CHECK THE DRIVER"), Ui.PAPER, this::probe);
        if (!prefs.getString("driver", "").isEmpty()) action(L.t("УДАЛИТЬ ДРАЙВЕР", "REMOVE THE DRIVER"), Ui.SAND, this::remove);
        info = ui.note(page, message);
    }

    private void touch() {
        slider(L.t("Размер кнопок", "Button size"), "size", 60, 140, 100);
        slider(L.t("Прозрачность", "Opacity"), "alpha", 15, 100, 55);
        slider(L.t("Чувствительность прицела", "Aim sensitivity"), "look", 30, 250, 100);
        toggle(L.t("Автогаз", "Auto throttle"), "autogas", false);
        toggle(L.t("Вибрация", "Vibration"), "haptics", true);
        toggle(L.t("Счётчик FPS", "FPS counter"), "fps", true);
    }

    private void dualsense() {
        ui.note(page, L.t("Нужен временный root (DFRoot + KernelSU). Подключите DualSense по Bluetooth и разрешите Rug Burn root в KernelSU. "
                + "Без этого геймпад работает как обычный.",
            "Needs temporary root (DFRoot + KernelSU). Connect the DualSense over Bluetooth and grant Rug Burn root in KernelSU. "
                + "Without it the pad works as usual."));
        toggle(L.t("Адаптивные триггеры и HD-вибрация", "Adaptive triggers and HD haptics"), "dualsense", false);
        slider(L.t("Сила HD-вибрации", "HD haptics strength"), "dsgain", 0, 150, 100);
        slider(L.t("Сила триггеров", "Trigger strength"), "dstrigger", 0, 100, 100);
        action(L.t("ПРОВЕРИТЬ ГЕЙМПАД (13 СЕК)", "TEST THE PAD (13 S)"), Ui.BLUE, this::testPad);
        info = ui.note(page, message);
    }

    private void reports() {
        toggle(L.t("Писать в лог загрузку GPU (root)", "Log the GPU load (root)"), "rootstats", false);
        ui.note(page, L.t("Поиграйте пару минут и сохраните лог: по нему видно, что именно тормозит.",
            "Play for a couple of minutes and save the log: it shows what is slow."));
        action(L.t("СОХРАНИТЬ ЛОГ ИГРЫ", "SAVE THE GAME LOG"), Ui.BLUE, () -> {
            Intent save = new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("text/plain")
                .putExtra(Intent.EXTRA_TITLE, "rugburn-log.txt");
            startActivityForResult(save, SAVE_LOG);
        });
        info = ui.note(page, message);
        info.setTextIsSelectable(true);
    }

    private void say(String text) {
        message = text;
        if (info != null) info.setText(text);
    }

    private void testPad() {
        say(L.t("Держите оба триггера: паркет, ковёр, трасса, прыжок, тормоз, рельсотрон, взрыв.",
            "Hold both triggers: wood, carpet, track, jump, brakes, rail gun, explosion."));
        String program = getApplicationInfo().nativeLibraryDir + "/libdshelper.so";
        String command = "'" + program + "' " + prefs.getInt("dsgain", 100) + " " + prefs.getInt("dstrigger", 100) + " --test";
        new Thread(() -> {
            String answer = Root.run(command, 25);
            String verdict;
            if (answer == null) verdict = L.t("Root не получен: нет su или в KernelSU не разрешён доступ.",
                "No root: there is no su, or KernelSU has not granted it.");
            else if (answer.contains("ready ") && !answer.contains("lost ")) verdict = L.t("Команды отправлены. Триггеры и вибрация должны были сработать.",
                "Commands sent. The triggers and haptics should have answered.");
            else if (answer.contains("nopad")) verdict = L.t("Root есть, но DualSense по Bluetooth не найден.", "Root works, but no DualSense on Bluetooth was found.");
            else verdict = L.t("Что-то пошло не так.", "Something went wrong.");
            String full = verdict + (answer == null ? "" : "\n\n" + answer);
            runOnUiThread(() -> say(full));
        }).start();
    }

    private void play() {
        killGame();
        prefs.edit().commit();
        startActivity(new Intent(this, GameActivity.class));
    }

    /** A driver cannot be swapped inside a running process: the game has its own, and it starts fresh. */
    private void killGame() {
        ActivityManager am = (ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
        for (ActivityManager.RunningAppProcessInfo p : am.getRunningAppProcesses())
            if (p.processName.equals(getPackageName() + ":game")) android.os.Process.killProcess(p.pid);
    }

    private void probe() {
        prefs.edit().commit();
        killGame();
        startActivity(new Intent(this, ProbeActivity.class));
    }

    private void remove() {
        String name = prefs.getString("driver", "");
        if (name.isEmpty()) return;
        new AlertDialog.Builder(this).setMessage(L.t("Удалить этот драйвер?", "Remove this driver?"))
            .setPositiveButton(L.t("Удалить", "Remove"), (d, w) -> {
                Drivers.delete(new File(Drivers.root(this), name));
                prefs.edit().putString("driver", "").apply();
                show(0);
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
                message = L.t("Импортирован: ", "Imported: ") + d.title + L.t(". Нажмите «Проверить драйвер».", ". Press “Check the driver”.");
                show(0);
            } else if (request == SAVE_LOG) {
                File log = new File(getFilesDir(), "log.txt");
                try (OutputStream out = getContentResolver().openOutputStream(uri)) {
                    if (log.isFile()) Files.copy(log.toPath(), out);
                }
            }
        } catch (IOException e) {
            say(L.t("Ошибка: ", "Error: ") + e.getMessage());
        }
    }
}
