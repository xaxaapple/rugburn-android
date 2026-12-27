package dev.rugburn.android;

/** Native methods of the game library (port/android.rs) and of the small C++ launcher library. */
final class Bridge {
    static native void pad(int pad, int buttons, float lx, float ly, float rx, float ry, float lt, float rt);
    static native void look(float x, float y);
    static native void pointer(float x, float y);
    static native void click(boolean down);
    static native void scroll(float pixels);
    static native void key(int code);
    static native int scene();
    static native int fps();
    static native int rumble();

    /** Opens the Android Vulkan loader with a custom driver behind it. Returns 0 if that fails. */
    static native long openDriver(String hookDir, String driverDir, String driverName);
    /** What the driver (0: the system one) says about the graphics chip. */
    static native String probe(long handle);
}
