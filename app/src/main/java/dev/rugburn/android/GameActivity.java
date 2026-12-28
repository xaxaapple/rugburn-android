package dev.rugburn.android;

import android.content.SharedPreferences;
import android.os.*;
import android.system.ErrnoException;
import android.system.Os;
import android.view.*;
import java.io.*;
import java.util.ArrayList;
import java.util.List;

public final class GameActivity extends com.google.androidgamesdk.GameActivity {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private TouchControls touch;
    private Gamepads pads;
    private java.lang.Process logcat;
    private boolean haptics;

    @Override
    protected void onCreate(Bundle state) {
        SharedPreferences prefs = getSharedPreferences("launcher", MODE_PRIVATE);
        haptics = prefs.getBoolean("haptics", true);
        try {
            File game = new File(getFilesDir(), "game");
            unpack(new File(game, "assets"));
            setenv("BEVY_ASSET_ROOT", game);
            setenv("HOME", getFilesDir());
            setenv("XDG_CONFIG_HOME", new File(getFilesDir(), "config"));
            setenv("GAME_DATA_DIR", new File(getFilesDir(), "data"));
            setenv("GAME_CACHE_DIR", new File(getCacheDir(), "textures"));
            setenv("RUGBURN_CRASH", new File(getFilesDir(), "crash.txt"));
            Os.setenv("RUGBURN_ARGS", arguments(prefs), true);
            // The game only logs trouble by itself; which chip and which rays it found matter here.
            Os.setenv("RUST_LOG", "info,wgpu_hal=warn,wgpu_core=warn,naga=warn", true);
            // Turnip reads this itself. Unstable Adreno 8xx drivers lose the device without it.
            String[] turnip = {"sysmem,flushall", "sysmem", "", "sysmem,syncdraw", "sysmem,nolrz"};
            String debug = prefs.getString("tudebug", "");
            if (debug.isEmpty()) debug = turnip[prefs.getInt("turnip", 0)];
            if (prefs.getBoolean("dualsense", false))
                Os.setenv("RUGBURN_DUALSENSE", getApplicationInfo().nativeLibraryDir + "/libdshelper.so\n"
                    + prefs.getInt("dsgain", 100) + "\n" + prefs.getInt("dstrigger", 100), true);
            if (!debug.isEmpty()) Os.setenv("TU_DEBUG", debug, true);
            if (prefs.getInt("quality", 0) == 3) Os.setenv("RUGBURN_NO_RT", "1", true);
            android.util.Log.i("rugburn", "start: quality=" + prefs.getInt("quality", 0) + " scale="
                + prefs.getInt("scale", 0) + " driver=" + prefs.getString("driver", "system") + " TU_DEBUG=" + debug);
        } catch (IOException | ErrnoException e) {
            throw new RuntimeException(e);
        }
        startLog();
        try {
            // The game reads this once: Russian on a Russian phone, English on any other.
            Os.setenv("RUGBURN_LANG", java.util.Locale.getDefault().getLanguage(), true);
        } catch (ErrnoException e) {
            throw new RuntimeException(e);
        }
        System.loadLibrary("launcher");
        loadDriver(prefs.getString("driver", ""));
        System.loadLibrary("rugburn");
        super.onCreate(state);

        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().getAttributes().layoutInDisplayCutoutMode =
            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        touch = new TouchControls(this, prefs);
        addContentView(touch, new ViewGroup.LayoutParams(-1, -1));
        pads = new Gamepads(touch);
        immersive();
    }

    private static void setenv(String name, File value) throws ErrnoException {
        Os.setenv(name, value.getAbsolutePath(), true);
    }

    private static String arguments(SharedPreferences prefs) {
        List<String> args = new ArrayList<>();
        int quality = prefs.getInt("quality", 0);
        String[][] tiers = {{"recommended", "hybrid"}, {"extreme", "hybrid"}, {"recommended", "full"}, {"recommended", "off"}};
        if (quality < tiers.length) {
            args.add("--tier");
            args.add(tiers[quality][0]);
            args.add("--rt");
            args.add(tiers[quality][1]);
        }
        String[] scale = {"", "0.75", "0.5"};
        int s = prefs.getInt("scale", 0);
        if (s > 0) {
            args.add("--scale");
            args.add(scale[s]);
        }
        return String.join("\n", args);
    }

    private void loadDriver(String name) {
        if (name.isEmpty()) return;
        Drivers.Driver d = Drivers.read(new File(Drivers.root(this), name));
        long handle = d == null ? 0 : Bridge.openDriver(getApplicationInfo().nativeLibraryDir + "/",
            d.dir.getAbsolutePath() + "/", d.library);
        if (handle == 0) {
            android.widget.Toast.makeText(this, L.t("Драйвер не загрузился, используется системный", "The driver did not load, using the system one"), android.widget.Toast.LENGTH_LONG).show();
            return;
        }
        try {
            Os.setenv("RUGBURN_VK_HANDLE", Long.toString(handle), true);
        } catch (ErrnoException e) {
            throw new RuntimeException(e);
        }
    }

    /** The models and fonts have to be real files; they are copied out once per installed version. */
    private void unpack(File to) throws IOException {
        File stamp = new File(to, ".version");
        String version;
        try {
            version = Long.toString(getPackageManager().getPackageInfo(getPackageName(), 0).lastUpdateTime);
        } catch (android.content.pm.PackageManager.NameNotFoundException e) {
            throw new IOException(e);
        }
        if (stamp.isFile() && new String(java.nio.file.Files.readAllBytes(stamp.toPath())).equals(version)) return;
        Drivers.delete(to);
        try (BufferedReader list = new BufferedReader(new InputStreamReader(getAssets().open("files.txt"), "UTF-8"))) {
            for (String name; (name = list.readLine()) != null; ) {
                if (name.isEmpty()) continue;
                File file = new File(to, name);
                file.getParentFile().mkdirs();
                try (InputStream in = getAssets().open(name)) {
                    java.nio.file.Files.copy(in, file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
        java.nio.file.Files.write(stamp.toPath(), version.getBytes());
    }

    private void startLog() {
        try {
            logcat = new ProcessBuilder("logcat", "--pid=" + android.os.Process.myPid(), "-f",
                new File(getFilesDir(), "log.txt").getAbsolutePath(), "-r", "16384", "-n", "1").start();
        } catch (IOException ignored) {
        }
    }

    private final Runnable poll = new Runnable() {
        public void run() {
            touch.setDriving(Bridge.scene() == 1);
            touch.setFps(Bridge.fps());
            int rumble = Bridge.rumble();
            if (rumble != 0 && haptics) vibrate(rumble >>> 16, rumble & 0xffff);
            handler.postDelayed(this, 32);
        }
    };

    private Thread stats;

    /** Every ten seconds a line in the log: how hot, and with root how busy and fast the GPU is. */
    private void watch(boolean root) {
        stats = new Thread(() -> {
            PowerManager power = getSystemService(PowerManager.class);
            try {
                while (true) {
                    Thread.sleep(10000);
                    String gpu = root ? Root.run("cd /sys/class/kgsl/kgsl-3d0 && cat gpu_busy_percentage gpuclk max_gpuclk", 5) : null;
                    android.util.Log.i("rugburn", "heat: status " + power.getCurrentThermalStatus()
                        + " headroom " + power.getThermalHeadroom(0)
                        + (gpu == null ? "" : " gpu busy/clock/max " + gpu.trim().replace('\n', ' ')));
                }
            } catch (InterruptedException stop) {
                // The game went to the background.
            }
        });
        stats.start();
    }

    private void vibrate(int strength, int millis) {
        if (strength <= 0 || millis <= 0) return;
        Vibrator v = pads.padVibrator();
        if (v == null) v = getSystemService(VibratorManager.class).getDefaultVibrator();
        if (v.hasVibrator()) v.vibrate(VibrationEffect.createOneShot(millis, Math.min(255, strength)));
    }

    private void immersive() {
        WindowInsetsController c = getWindow().getInsetsController();
        if (c == null) return;
        c.hide(WindowInsets.Type.systemBars());
        c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
    }

    @Override
    public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        if (focus) immersive();
    }

    @Override
    protected void onResume() {
        super.onResume();
        handler.post(poll);
        watch(getSharedPreferences("launcher", MODE_PRIVATE).getBoolean("rootstats", false));
    }

    @Override
    protected void onPause() {
        handler.removeCallbacks(poll);
        if (stats != null) stats.interrupt();
        touch.release();
        pads.release();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (logcat != null) logcat.destroy();
        android.os.Process.killProcess(android.os.Process.myPid());
    }

    // Fingers and pads are read here and never reach the native glue, which cannot take more than
    // eight fingers and has no gamepad support in Bevy.

    @Override
    public boolean dispatchTouchEvent(MotionEvent e) {
        if (e.isFromSource(InputDevice.SOURCE_MOUSE)) return super.dispatchTouchEvent(e);
        return touch.onTouchEvent(e);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        if (e.getKeyCode() == KeyEvent.KEYCODE_BACK && !Gamepads.isPad(e.getDevice())) {
            if (e.getAction() == KeyEvent.ACTION_UP) Bridge.key(27);
            return true;
        }
        return pads.key(e) || super.dispatchKeyEvent(e);
    }

    @Override
    public boolean dispatchGenericMotionEvent(MotionEvent e) {
        return pads.motion(e) || super.dispatchGenericMotionEvent(e);
    }
}
