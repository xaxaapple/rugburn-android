package dev.rugburn.android;

import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.*;
import android.util.SparseArray;
import android.view.*;
import android.widget.EditText;

/**
 * The controls on the glass. While driving: a steering stick under the left thumb, pedals and
 * weapons under the right, and any free spot on the right half turns the view. The fire button aims
 * too, so that one thumb can shoot and track. In menus a finger is the mouse.
 */
final class TouchControls extends View {
    // The bits are those of port/android.rs.
    private static final int BOOST = 0, HAND = 2, SPECIAL = 3, ITEM = 4, FIRE = 5, SCORE = 8, PAUSE = 9,
        BACK = 12, FLIP = 13, LIGHTS = 14;
    private static final int GAS = -2, BRAKE = -3, STICK = -4, LOOK = -5;

    private static final class Button {
        final int what;
        final String label;
        float x, y, r;
        Button(int what, String label) { this.what = what; this.label = label; }
    }

    private static final class Finger {
        int role;
        float startX, startY, x, y;
    }

    private final Button[] buttons = {
        new Button(GAS, "ГАЗ"), new Button(BRAKE, "СТОП"), new Button(FIRE, "ОГОНЬ"),
        new Button(ITEM, "ПРЕДМЕТ"), new Button(BOOST, "БУСТ"), new Button(HAND, "РУЧНИК"),
        new Button(SPECIAL, "УМЕНИЕ"), new Button(FLIP, "⟲"), new Button(BACK, "НАЗАД"),
        new Button(LIGHTS, "ФАРЫ"), new Button(SCORE, "СЧЁТ"), new Button(PAUSE, "II")};
    private final SparseArray<Finger> fingers = new SparseArray<>();
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float size, look, density;
    private final int alpha;
    private final boolean autogas;
    private boolean driving, byPad;
    private int menuFinger = -1;
    private float twoY;
    private Runnable down;
    private final RectF keyboard = new RectF();

    TouchControls(Context context, SharedPreferences prefs) {
        super(context);
        density = getResources().getDisplayMetrics().density;
        size = prefs.getInt("size", 100) / 100f;
        alpha = prefs.getInt("alpha", 55) * 255 / 100;
        look = prefs.getInt("look", 100) / 100f * 1.7f / density;
        autogas = prefs.getBoolean("autogas", false);
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        float u = h / 100f * size;
        // what, from the right edge, from the bottom edge, radius; in hundredths of the height
        float[][] place = {
            {15, 17, 11}, {39, 12, 8}, {14, 43, 10}, {34, 34, 7}, {35, 54, 7}, {57, 13, 7.5f},
            {54, 31, 6.5f}};
        for (int i = 0; i < place.length; i++) set(buttons[i], w - place[i][0] * u, h - place[i][1] * u, place[i][2] * u);
        set(buttons[7], w * 0.06f, h * 0.30f, 5 * u);
        set(buttons[8], w - 8 * u, h * 0.30f, 5 * u);
        set(buttons[9], w * 0.06f, h * 0.45f, 5 * u);
        set(buttons[10], w * 0.42f, 6 * u, 4.5f * u);
        set(buttons[11], w * 0.58f, 6 * u, 4.5f * u);
        keyboard.set(w - 14 * u, 2 * u, w - 2 * u, 11 * u);
    }

    private static void set(Button b, float x, float y, float r) {
        b.x = x;
        b.y = y;
        b.r = r;
    }

    void setDriving(boolean now) {
        if (now == driving) return;
        release();
        driving = now;
        if (!byPad) send();
        invalidate();
    }

    void padUsed() {
        if (!byPad) {
            release();
            byPad = true;
            invalidate();
        }
    }

    boolean hiddenByPad() { return byPad; }

    void release() {
        fingers.clear();
        if (menuFinger >= 0) Bridge.click(false);
        menuFinger = -1;
        if (!byPad) send();
        invalidate();
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (byPad) {
            byPad = false;
            invalidate();
        }
        int action = e.getActionMasked(), index = e.getActionIndex(), id = e.getPointerId(index);
        if (action == MotionEvent.ACTION_CANCEL) {
            release();
            return true;
        }
        if (driving) drive(e, action, index, id);
        else menu(e, action, index, id);
        return true;
    }

    private void menu(MotionEvent e, int action, int index, int id) {
        if (action == MotionEvent.ACTION_DOWN) {
            if (keyboard.contains(e.getX(), e.getY())) {
                type();
                return;
            }
            menuFinger = id;
            Bridge.pointer(e.getX(), e.getY());
            // The interface has to see the pointer arrive before it is pressed.
            down = () -> { if (menuFinger == id) Bridge.click(true); };
            postDelayed(down, 40);
        } else if (action == MotionEvent.ACTION_POINTER_DOWN) {
            twoY = e.getY(index);
        } else if (action == MotionEvent.ACTION_MOVE) {
            int i = e.findPointerIndex(menuFinger);
            if (e.getPointerCount() > 1) {
                Bridge.scroll(e.getY(1) - twoY);
                twoY = e.getY(1);
            } else if (i >= 0) {
                Bridge.pointer(e.getX(i), e.getY(i));
            }
        } else if ((action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP) && id == menuFinger) {
            Bridge.pointer(e.getX(index), e.getY(index));
            menuFinger = -1;
            removeCallbacks(down);
            long held = e.getEventTime() - e.getDownTime();
            // A tap shorter than the delay above has not pressed yet.
            if (held < 45) {
                postDelayed(() -> Bridge.click(true), 40 - Math.min(40, held));
                postDelayed(() -> Bridge.click(false), 100);
            } else {
                Bridge.click(false);
            }
        }
    }

    private void type() {
        EditText field = new EditText(getContext());
        field.setSingleLine();
        new AlertDialog.Builder(getContext()).setTitle("Ввод в выбранное поле").setView(field)
            .setPositiveButton("Вставить", (d, w) -> field.getText().toString().codePoints().forEach(Bridge::key))
            .setNeutralButton("Стереть поле", (d, w) -> { for (int i = 0; i < 40; i++) Bridge.key(8); })
            .setNegativeButton("Отмена", null).show();
    }

    private void drive(MotionEvent e, int action, int index, int id) {
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
            Finger f = new Finger();
            f.startX = f.x = e.getX(index);
            f.startY = f.y = e.getY(index);
            f.role = f.x < getWidth() * 0.4f ? STICK : LOOK;
            for (Button b : buttons)
                if (Math.hypot(f.x - b.x, f.y - b.y) <= b.r * 1.15f) f.role = b.what;
            fingers.put(id, f);
            if (f.role != STICK && f.role != LOOK) performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        } else if (action == MotionEvent.ACTION_MOVE) {
            float dx = 0, dy = 0;
            for (int i = 0; i < e.getPointerCount(); i++) {
                Finger f = fingers.get(e.getPointerId(i));
                if (f == null) continue;
                if (f.role == LOOK || f.role == FIRE) {
                    dx += e.getX(i) - f.x;
                    dy += e.getY(i) - f.y;
                }
                f.x = e.getX(i);
                f.y = e.getY(i);
            }
            if (dx != 0 || dy != 0) Bridge.look(dx * look, dy * look);
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP) {
            fingers.remove(id);
        }
        send();
        invalidate();
    }

    private float reach() { return getHeight() * 0.13f * size; }

    private void send() {
        int bits = 0;
        float steer = 0, gas = 0, brake = 0;
        for (int i = 0; i < fingers.size(); i++) {
            Finger f = fingers.valueAt(i);
            if (f.role == STICK) {
                steer = Math.max(-1, Math.min(1, (f.x - f.startX) / reach()));
            } else if (f.role == GAS) {
                gas = 1;
                // Sliding up from the gas pedal adds the boost without lifting the thumb.
                if (f.startY - f.y > getHeight() * 0.10f) bits |= 1 << BOOST;
            } else if (f.role == BRAKE) {
                brake = 1;
            } else if (f.role >= 0) {
                bits |= 1 << f.role;
            }
        }
        if (driving && autogas && brake == 0) gas = 1;
        Bridge.pad(0, bits, steer, 0, 0, 0, brake, gas);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (byPad) return;
        paint.setTextAlign(Paint.Align.CENTER);
        if (!driving) {
            circle(canvas, keyboard.centerX(), keyboard.centerY(), keyboard.height() / 2, false);
            text(canvas, "⌨", keyboard.centerX(), keyboard.centerY(), keyboard.height() * 0.5f);
            return;
        }
        boolean steering = false;
        for (int i = 0; i < fingers.size(); i++) {
            Finger f = fingers.valueAt(i);
            if (f.role != STICK) continue;
            steering = true;
            circle(canvas, f.startX, f.startY, reach(), false);
            float x = f.startX + Math.max(-reach(), Math.min(reach(), f.x - f.startX));
            circle(canvas, x, f.startY, reach() * 0.45f, true);
        }
        if (!steering) {
            circle(canvas, getWidth() * 0.15f, getHeight() * 0.72f, reach(), false);
            text(canvas, "◀  РУЛЬ  ▶", getWidth() * 0.15f, getHeight() * 0.72f, reach() * 0.28f);
        }
        for (Button b : buttons) {
            boolean down = false;
            for (int i = 0; i < fingers.size(); i++) down |= fingers.valueAt(i).role == b.what;
            circle(canvas, b.x, b.y, b.r, down);
            text(canvas, b.label, b.x, b.y, Math.min(b.r * 0.42f, b.r * 2.4f / b.label.length()));
        }
    }

    private void circle(Canvas c, float x, float y, float r, boolean down) {
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(down ? 0xffff8c1a : 0xff101020);
        paint.setAlpha(alpha * (down ? 3 : 2) / 4);
        c.drawCircle(x, y, r, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1.5f * density);
        paint.setColor(0xffffffff);
        paint.setAlpha(alpha);
        c.drawCircle(x, y, r, paint);
    }

    private void text(Canvas c, String t, float x, float y, float height) {
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xffffffff);
        paint.setAlpha(Math.min(255, alpha * 3 / 2));
        paint.setTextSize(height);
        c.drawText(t, x, y + height * 0.35f, paint);
    }
}
