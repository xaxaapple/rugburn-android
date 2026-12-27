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
        float x, y, r;
        Button(int what) { this.what = what; }
    }

    private static final class Finger {
        int role;
        float startX, startY, x, y;
    }

    private final Button[] buttons = {
        new Button(GAS), new Button(BRAKE), new Button(FIRE), new Button(ITEM), new Button(BOOST),
        new Button(HAND), new Button(SPECIAL), new Button(FLIP), new Button(BACK), new Button(LIGHTS),
        new Button(SCORE), new Button(PAUSE)};
    private final SparseArray<Finger> fingers = new SparseArray<>();
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float size, look, density;
    private final int alpha;
    private final boolean autogas;
    private boolean driving, byPad;
    private int menuFinger = -1;
        private Runnable down;
    private final boolean counter;
    private int fps;
    private float startX, startY, lastY;
    private int gesture;
    private static final int WAITING = 1, DRAGGING = 2, SCROLLING = 3;
    private final RectF keyboard = new RectF();

    TouchControls(Context context, SharedPreferences prefs) {
        super(context);
        density = getResources().getDisplayMetrics().density;
        size = prefs.getInt("size", 100) / 100f;
        alpha = prefs.getInt("alpha", 55) * 255 / 100;
        look = prefs.getInt("look", 100) / 100f * 1.7f / density;
        autogas = prefs.getBoolean("autogas", false);
        counter = prefs.getBoolean("fps", true);
    }

    void setFps(int now) {
        if (now == fps || !counter) return;
        fps = now;
        invalidate();
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        float u = h / 100f * size;
        // what, from the right edge, from the bottom edge, radius; in hundredths of the height
        float[][] place = {
            {15, 17, 11}, {39, 12, 8}, {14, 43, 10}, {34, 34, 7}, {35, 54, 7}, {57, 13, 7.5f},
            {54, 31, 6.5f}};
        for (int i = 0; i < place.length; i++) set(buttons[i], w - place[i][0] * u, h - place[i][1] * u, place[i][2] * u);
        // The rest stay clear of the game's own instruments: the radar in the top left corner, the
        // scores in the middle of the top edge and the dials in the middle of the bottom one.
        set(buttons[7], w * 0.06f, h * 0.44f, 5 * u);
        set(buttons[8], w - 8 * u, h * 0.40f, 5 * u);
        set(buttons[9], w * 0.06f, h * 0.58f, 5 * u);
        set(buttons[10], w * 0.29f, 6 * u, 4.5f * u);
        set(buttons[11], w * 0.71f, 6 * u, 4.5f * u);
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
        removeCallbacks(down);
        if (menuFinger >= 0 && gesture == DRAGGING) Bridge.click(false);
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

    /**
     * A finger in a menu: a tap presses, a sideways pull drags (sliders), and an upward or downward
     * pull scrolls the list under the finger without pressing anything.
     */
    private void menu(MotionEvent e, int action, int index, int id) {
        if (action == MotionEvent.ACTION_DOWN) {
            if (keyboard.contains(e.getX(), e.getY())) {
                type();
                return;
            }
            menuFinger = id;
            gesture = WAITING;
            startX = e.getX();
            startY = lastY = e.getY();
            Bridge.pointer(startX, startY);
            // A finger that rests is holding something.
            down = () -> {
                if (menuFinger == id && gesture == WAITING) press();
            };
            postDelayed(down, 180);
            return;
        }
        int i = e.findPointerIndex(menuFinger);
        if (i < 0) return;
        if (action == MotionEvent.ACTION_MOVE) {
            float x = e.getX(i), y = e.getY(i);
            if (gesture == WAITING && Math.hypot(x - startX, y - startY) > 8 * density) {
                removeCallbacks(down);
                if (Math.abs(y - startY) > Math.abs(x - startX)) gesture = SCROLLING;
                else press();
            }
            if (gesture == DRAGGING) Bridge.pointer(x, y);
            if (gesture == SCROLLING) {
                Bridge.scroll(y - lastY);
                lastY = y;
            }
        } else if ((action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP) && id == menuFinger) {
            removeCallbacks(down);
            menuFinger = -1;
            if (gesture == WAITING) {
                // A tap: the interface has to see the pointer, then the press, in different frames.
                postDelayed(() -> Bridge.click(true), 40);
                postDelayed(() -> Bridge.click(false), 120);
            } else if (gesture == DRAGGING) {
                Bridge.pointer(e.getX(i), e.getY(i));
                Bridge.click(false);
            }
        }
    }

    private void press() {
        gesture = DRAGGING;
        Bridge.click(true);
    }

    private void type() {
        EditText field = new EditText(getContext());
        field.setSingleLine();
        new AlertDialog.Builder(getContext()).setTitle(L.t("Ввод в выбранное поле", "Type into the selected field")).setView(field)
            .setPositiveButton(L.t("Вставить", "Insert"), (d, w) -> field.getText().toString().codePoints().forEach(Bridge::key))
            .setNeutralButton(L.t("Стереть поле", "Clear field"), (d, w) -> { for (int i = 0; i < 40; i++) Bridge.key(8); })
            .setNegativeButton(L.t("Отмена", "Cancel"), null).show();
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

    // The game's own colours: ink outlines on bright stickers.
    private static final int INK = 0x1b1426, PAPER = 0xfff3d1, ORANGE = 0xff7a1a, YELLOW = 0xffca29,
        BLUE = 0x2e70ed, RED = 0xe6362b, MINT = 0x25c299;
    private final Path path = new Path();
    private final RectF box = new RectF();

    private static int colour(int what) {
        switch (what) {
            case GAS: return MINT;
            case BRAKE: case FIRE: return RED;
            case BOOST: return ORANGE;
            case ITEM: case LIGHTS: return YELLOW;
            case HAND: case SPECIAL: return BLUE;
            default: return PAPER;
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setTypeface(Typeface.DEFAULT_BOLD);
        if (counter && fps > 0) {
            float h = getHeight() * 0.035f;
            box.set(getWidth() * 0.175f, h * 0.4f, getWidth() * 0.175f + h * 4.2f, h * 1.9f);
            fill(INK, 150);
            canvas.drawRoundRect(box, h, h, paint);
            text(canvas, fps + " FPS", box.centerX(), box.centerY(), h, PAPER, 255);
        }
        if (byPad) return;
        if (!driving) {
            sticker(canvas, keyboard.centerX(), keyboard.centerY(), keyboard.height() / 2, PAPER, false);
            keys(canvas, keyboard.centerX(), keyboard.centerY(), keyboard.height() / 2);
            return;
        }
        boolean steering = false;
        for (int i = 0; i < fingers.size(); i++) {
            Finger f = fingers.valueAt(i);
            if (f.role != STICK) continue;
            steering = true;
            float x = f.startX + Math.max(-reach(), Math.min(reach(), f.x - f.startX));
            // Drawn no nearer the middle or the radar than this, wherever the thumb came down.
            float cx = Math.min(f.startX, getWidth() * 0.235f);
            float cy = Math.max(f.startY, getHeight() * 0.44f);
            wheel(canvas, cx, cy, cx + x - f.startX, true);
        }
        if (!steering) wheel(canvas, getWidth() * 0.15f, getHeight() * 0.72f, getWidth() * 0.15f, false);
        for (Button b : buttons) {
            boolean held = false;
            for (int i = 0; i < fingers.size(); i++) held |= fingers.valueAt(i).role == b.what;
            float sink = held ? b.r * 0.08f : 0;
            sticker(canvas, b.x, b.y + sink, b.r, colour(b.what), held);
            face(canvas, b, b.x, b.y + sink);
        }
    }

    private void fill(int rgb, int a) {
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xff000000 | rgb);
        paint.setAlpha(Math.max(0, Math.min(255, a)));
    }

    private void stroke(int rgb, int a, float width) {
        fill(rgb, a);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(width);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
    }

    /** A round sticker: a shadow under it, colour, a paper rim and an ink edge. */
    private void sticker(Canvas c, float x, float y, float r, int rgb, boolean held) {
        int a = held ? Math.min(255, alpha * 2) : alpha;
        if (!held) {
            fill(INK, a * 2 / 3);
            c.drawCircle(x, y + r * 0.12f, r, paint);
        }
        fill(rgb, held ? a : a * 3 / 4);
        c.drawCircle(x, y, r, paint);
        stroke(PAPER, a, r * 0.07f);
        c.drawCircle(x, y, r * 0.86f, paint);
        stroke(INK, Math.min(255, a * 3 / 2), r * 0.10f);
        c.drawCircle(x, y, r, paint);
    }

    /** The steering stick: a track with an arrow on each side and a wheel for a knob. */
    private void wheel(Canvas c, float x, float y, float knobX, boolean held) {
        float r = reach(), k = r * 0.5f;
        box.set(x - r - k, y - k, x + r + k, y + k);
        fill(INK, alpha / 2);
        c.drawRoundRect(box, k, k, paint);
        stroke(PAPER, alpha, r * 0.04f);
        c.drawRoundRect(box, k, k, paint);
        for (int side = -1; side <= 1; side += 2) {
            float tip = x + side * (r + k * 0.55f);
            path.reset();
            path.moveTo(tip, y);
            path.lineTo(tip - side * k * 0.4f, y - k * 0.35f);
            path.lineTo(tip - side * k * 0.4f, y + k * 0.35f);
            path.close();
            fill(PAPER, alpha * 3 / 2);
            c.drawPath(path, paint);
        }
        sticker(c, knobX, y, k * 1.05f, ORANGE, held);
        stroke(INK, Math.min(255, alpha * 2), k * 0.13f);
        c.drawCircle(knobX, y, k * 0.55f, paint);
        c.drawLine(knobX - k * 0.55f, y, knobX + k * 0.55f, y, paint);
        c.drawLine(knobX, y, knobX, y + k * 0.55f, paint);
    }

    private void keys(Canvas c, float x, float y, float r) {
        stroke(INK, Math.min(255, alpha * 2), r * 0.09f);
        box.set(x - r * 0.55f, y - r * 0.35f, x + r * 0.55f, y + r * 0.35f);
        c.drawRoundRect(box, r * 0.1f, r * 0.1f, paint);
        for (int i = -1; i <= 1; i++) c.drawPoint(x + i * r * 0.28f, y - r * 0.1f, paint);
        c.drawLine(x - r * 0.25f, y + r * 0.15f, x + r * 0.25f, y + r * 0.15f, paint);
    }

    /** The sign on a button. No words: the same picture serves every language. */
    private void face(Canvas c, Button b, float x, float y) {
        int ink = b.what == ITEM || b.what == LIGHTS || colour(b.what) == PAPER ? INK : PAPER;
        int a = Math.min(255, alpha * 2);
        float s = b.r * 0.5f;
        path.reset();
        switch (b.what) {
            case GAS:
                pedal(c, x, y, s * 0.82f, s * 1.9f, 5, ink, a);
                return;
            case BRAKE:
                // Wide and ribbed the other way: not to be taken for the throttle.
                stroke(ink, a, s * 0.2f);
                box.set(x - s * 1.0f, y - s * 0.65f, x + s * 1.0f, y + s * 0.65f);
                c.drawRoundRect(box, s * 0.34f, s * 0.34f, paint);
                for (int i = -1; i <= 1; i++) c.drawLine(x + i * s * 0.48f, y - s * 0.3f, x + i * s * 0.48f, y + s * 0.3f, paint);
                return;
            case FIRE:
                stroke(ink, a, s * 0.18f);
                c.drawCircle(x, y, s * 0.72f, paint);
                c.drawLine(x - s * 1.1f, y, x - s * 0.4f, y, paint);
                c.drawLine(x + s * 0.4f, y, x + s * 1.1f, y, paint);
                c.drawLine(x, y - s * 1.1f, x, y - s * 0.4f, paint);
                c.drawLine(x, y + s * 0.4f, x, y + s * 1.1f, paint);
                fill(ink, a);
                c.drawCircle(x, y, s * 0.13f, paint);
                return;
            case BOOST:
                path.moveTo(x + s * 0.25f, y - s * 1.15f);
                path.lineTo(x - s * 0.72f, y + s * 0.15f);
                path.lineTo(x - s * 0.05f, y + s * 0.15f);
                path.lineTo(x - s * 0.3f, y + s * 1.15f);
                path.lineTo(x + s * 0.72f, y - s * 0.2f);
                path.lineTo(x + s * 0.05f, y - s * 0.2f);
                path.close();
                fill(ink, a);
                break;
            case ITEM: // A parcel with a bow.
                stroke(ink, a, s * 0.2f);
                box.set(x - s * 0.78f, y - s * 0.3f, x + s * 0.78f, y + s * 0.95f);
                c.drawRoundRect(box, s * 0.12f, s * 0.12f, paint);
                c.drawLine(x - s * 0.95f, y - s * 0.3f, x + s * 0.95f, y - s * 0.3f, paint);
                c.drawLine(x, y - s * 0.3f, x, y + s * 0.95f, paint);
                path.moveTo(x, y - s * 0.35f);
                path.cubicTo(x - s * 0.9f, y - s * 0.4f, x - s * 0.65f, y - s * 1.25f, x, y - s * 0.35f);
                path.cubicTo(x + s * 0.65f, y - s * 1.25f, x + s * 0.9f, y - s * 0.4f, x, y - s * 0.35f);
                break;
            case HAND: // The handbrake lamp of a dashboard.
                stroke(ink, a, s * 0.19f);
                c.drawCircle(x, y, s * 0.68f, paint);
                box.set(x - s * 1.1f, y - s * 1.1f, x + s * 1.1f, y + s * 1.1f);
                c.drawArc(box, 140, 80, false, paint);
                c.drawArc(box, -40, 80, false, paint);
                path.moveTo(x - s * 0.18f, y + s * 0.38f);
                path.lineTo(x - s * 0.18f, y - s * 0.36f);
                path.lineTo(x + s * 0.08f, y - s * 0.36f);
                path.cubicTo(x + s * 0.38f, y - s * 0.36f, x + s * 0.38f, y + s * 0.05f, x + s * 0.08f, y + s * 0.05f);
                path.lineTo(x - s * 0.18f, y + s * 0.05f);
                break;
            case SPECIAL:
                for (int i = 0; i < 10; i++) {
                    double turn = Math.PI * i / 5 - Math.PI / 2;
                    float d = i % 2 == 0 ? s * 1.15f : s * 0.5f;
                    float px = x + (float) Math.cos(turn) * d, py = y + (float) Math.sin(turn) * d;
                    if (i == 0) path.moveTo(px, py);
                    else path.lineTo(px, py);
                }
                path.close();
                fill(ink, a);
                break;
            case PAUSE:
                stroke(ink, a, s * 0.34f);
                c.drawLine(x - s * 0.35f, y - s * 0.6f, x - s * 0.35f, y + s * 0.6f, paint);
                c.drawLine(x + s * 0.35f, y - s * 0.6f, x + s * 0.35f, y + s * 0.6f, paint);
                return;
            case FLIP:
                box.set(x - s * 0.75f, y - s * 0.75f, x + s * 0.75f, y + s * 0.75f);
                stroke(ink, a, s * 0.24f);
                c.drawArc(box, -60, 290, false, paint);
                path.moveTo(x + s * 0.02f, y - s * 0.98f);
                path.lineTo(x + s * 0.42f, y - s * 0.65f);
                path.lineTo(x + s * 0.02f, y - s * 0.28f);
                break;
            case BACK: // A rear-view mirror.
                stroke(ink, a, s * 0.2f);
                box.set(x - s * 1.15f, y - s * 0.35f, x + s * 1.15f, y + s * 0.7f);
                c.drawRoundRect(box, s * 0.45f, s * 0.45f, paint);
                c.drawLine(x, y - s * 0.4f, x, y - s * 0.85f, paint);
                c.drawLine(x - s * 0.4f, y - s * 0.88f, x + s * 0.4f, y - s * 0.88f, paint);
                c.drawLine(x - s * 0.55f, y + s * 0.3f, x - s * 0.2f, y, paint);
                c.drawLine(x - s * 0.15f, y + s * 0.4f, x + s * 0.3f, y, paint);
                return;
            case LIGHTS: // A headlamp and its beams.
                stroke(ink, a, s * 0.2f);
                path.moveTo(x + s * 0.05f, y - s * 0.75f);
                path.cubicTo(x + s * 1.3f, y - s * 0.75f, x + s * 1.3f, y + s * 0.75f, x + s * 0.05f, y + s * 0.75f);
                path.close();
                for (int i = -1; i <= 1; i++)
                    c.drawLine(x - s * 1.05f, y + s * (i * 0.55f + 0.18f), x - s * 0.3f, y + s * (i * 0.55f - 0.04f), paint);
                break;
            case SCORE: // A cup.
                fill(ink, a);
                path.moveTo(x - s * 0.62f, y - s * 0.9f);
                path.lineTo(x + s * 0.62f, y - s * 0.9f);
                path.cubicTo(x + s * 0.6f, y - s * 0.05f, x + s * 0.3f, y + s * 0.25f, x, y + s * 0.25f);
                path.cubicTo(x - s * 0.3f, y + s * 0.25f, x - s * 0.6f, y - s * 0.05f, x - s * 0.62f, y - s * 0.9f);
                path.close();
                c.drawPath(path, paint);
                c.drawRect(x - s * 0.12f, y + s * 0.2f, x + s * 0.12f, y + s * 0.7f, paint);
                box.set(x - s * 0.5f, y + s * 0.65f, x + s * 0.5f, y + s * 0.95f);
                c.drawRoundRect(box, s * 0.08f, s * 0.08f, paint);
                stroke(ink, a, s * 0.16f);
                box.set(x - s * 1.05f, y - s * 0.75f, x - s * 0.3f, y - s * 0.05f);
                c.drawArc(box, 90, 180, false, paint);
                box.set(x + s * 0.3f, y - s * 0.75f, x + s * 1.05f, y - s * 0.05f);
                c.drawArc(box, -90, 180, false, paint);
                return;
            default:
                return;
        }
        c.drawPath(path, paint);
    }

    /** A pedal seen from the seat: a plate with ribbed grooves. */
    private void pedal(Canvas c, float x, float y, float width, float height, int ribs, int rgb, int a) {
        stroke(rgb, a, height * 0.085f);
        box.set(x - width / 2, y - height / 2, x + width / 2, y + height / 2);
        float round = Math.min(width, height) * 0.24f;
        c.drawRoundRect(box, round, round, paint);
        for (int i = 1; i <= ribs; i++) {
            float at = box.top + height * i / (ribs + 1);
            c.drawLine(x - width * 0.27f, at, x + width * 0.27f, at, paint);
        }
    }

    private void text(Canvas c, String t, float x, float y, float height, int rgb, int a) {
        fill(rgb, a);
        paint.setTextSize(height);
        c.drawText(t, x, y + height * 0.35f, paint);
    }
}
