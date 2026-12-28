package dev.rugburn.android;

import android.os.Vibrator;
import android.view.*;

/** Bluetooth and USB gamepads, as one pad: whichever is used counts. */
final class Gamepads {
    private final TouchControls touch;
    private int keys, hat, device = -1;
    private float lx, ly, rx, ry, lt, rt;

    Gamepads(TouchControls touch) { this.touch = touch; }

    static boolean isPad(InputDevice d) {
        if (d == null) return false;
        int s = d.getSources();
        return (s & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD
            || (s & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK;
    }

    private static int bit(int code) {
        switch (code) {
            case KeyEvent.KEYCODE_BUTTON_A: return 0;
            case KeyEvent.KEYCODE_BUTTON_B: return 1;
            case KeyEvent.KEYCODE_BUTTON_X: return 2;
            case KeyEvent.KEYCODE_BUTTON_Y: return 3;
            case KeyEvent.KEYCODE_BUTTON_L1: return 4;
            case KeyEvent.KEYCODE_BUTTON_R1: return 5;
            case KeyEvent.KEYCODE_BUTTON_L2: return 6;
            case KeyEvent.KEYCODE_BUTTON_R2: return 7;
            case KeyEvent.KEYCODE_BUTTON_SELECT:
            case KeyEvent.KEYCODE_BACK: return 8;
            case KeyEvent.KEYCODE_BUTTON_START: return 9;
            case KeyEvent.KEYCODE_BUTTON_MODE: return 10;
            case KeyEvent.KEYCODE_BUTTON_THUMBL: return 11;
            case KeyEvent.KEYCODE_BUTTON_THUMBR: return 12;
            case KeyEvent.KEYCODE_DPAD_UP: return 13;
            case KeyEvent.KEYCODE_DPAD_DOWN: return 14;
            case KeyEvent.KEYCODE_DPAD_LEFT: return 15;
            case KeyEvent.KEYCODE_DPAD_RIGHT: return 16;
            default: return -1;
        }
    }

    boolean key(KeyEvent e) {
        if (!isPad(e.getDevice())) return false;
        int bit = bit(e.getKeyCode());
        if (bit < 0) return false;
        // A trigger that has a travel also says "pressed" at its first millimetre. Taking that
        // would turn every touch into full throttle.
        if ((bit == 6 || bit == 7) && analog(e.getDevice(), bit == 6)) {
            send(e.getDeviceId());
            return true;
        }
        if (e.getAction() == KeyEvent.ACTION_DOWN) keys |= 1 << bit;
        else keys &= ~(1 << bit);
        send(e.getDeviceId());
        return true;
    }

    private static boolean analog(InputDevice d, boolean left) {
        return d.getMotionRange(left ? MotionEvent.AXIS_LTRIGGER : MotionEvent.AXIS_RTRIGGER) != null
            || d.getMotionRange(left ? MotionEvent.AXIS_BRAKE : MotionEvent.AXIS_GAS) != null;
    }

    private static float axis(MotionEvent e, int axis) {
        float v = e.getAxisValue(axis);
        return Math.abs(v) < 0.05f ? 0 : v;
    }

    /** A trigger's travel, 0 to 1, with a sliver of dead zone so that a resting finger is nothing. */
    private static float travel(MotionEvent e, int axis, int other) {
        float v = Math.max(e.getAxisValue(axis), e.getAxisValue(other));
        return v < 0.02f ? 0 : Math.min(1, (v - 0.02f) / 0.96f);
    }

    boolean motion(MotionEvent e) {
        if (!e.isFromSource(InputDevice.SOURCE_JOYSTICK) || e.getAction() != MotionEvent.ACTION_MOVE) return false;
        lx = axis(e, MotionEvent.AXIS_X);
        ly = -axis(e, MotionEvent.AXIS_Y);
        rx = axis(e, MotionEvent.AXIS_Z);
        ry = -axis(e, MotionEvent.AXIS_RZ);
        lt = travel(e, MotionEvent.AXIS_LTRIGGER, MotionEvent.AXIS_BRAKE);
        rt = travel(e, MotionEvent.AXIS_RTRIGGER, MotionEvent.AXIS_GAS);
        float hx = e.getAxisValue(MotionEvent.AXIS_HAT_X), hy = e.getAxisValue(MotionEvent.AXIS_HAT_Y);
        hat = (hy < -0.5f ? 1 << 13 : 0) | (hy > 0.5f ? 1 << 14 : 0)
            | (hx < -0.5f ? 1 << 15 : 0) | (hx > 0.5f ? 1 << 16 : 0);
        send(e.getDeviceId());
        return true;
    }

    private void send(int from) {
        device = from;
        touch.padUsed();
        Bridge.pad(1, keys | hat, lx, ly, rx, ry, lt, rt);
    }

    void release() {
        keys = hat = 0;
        lx = ly = rx = ry = lt = rt = 0;
        if (device >= 0) Bridge.pad(1, 0, 0, 0, 0, 0, 0, 0);
    }

    Vibrator padVibrator() {
        InputDevice d = device < 0 || !touch.hiddenByPad() ? null : InputDevice.getDevice(device);
        if (d == null) return null;
        Vibrator v = d.getVibratorManager().getDefaultVibrator();
        return v.hasVibrator() ? v : null;
    }
}
