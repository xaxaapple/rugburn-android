package dev.rugburn.android;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.*;
import android.text.InputType;
import android.util.TypedValue;
import android.view.*;
import android.widget.*;
import java.util.function.IntConsumer;

/** The game's own look for plain Android views: cream cards, ink outlines, hard shadows, heavy type. */
final class Ui {
    static final int INK = 0xff1b1426, PAPER = 0xfffff3d1, SAND = 0xffe8d6a0, ORANGE = 0xffff7a1a,
        YELLOW = 0xffffca29, BLUE = 0xff2e70ed, NIGHT = 0xff0d0820, DUSK = 0xff2a1a4a, FADED = 0xff6b5f78;

    final Context context;
    private final float density;
    final Typeface display, bold, regular;

    Ui(Context context) {
        this.context = context;
        density = context.getResources().getDisplayMetrics().density;
        display = font("fonts/NotoSans-BlackItalic.ttf", Typeface.DEFAULT_BOLD);
        bold = font("fonts/NotoSans-Bold.ttf", Typeface.DEFAULT_BOLD);
        regular = font("fonts/NotoSans-Regular.ttf", Typeface.DEFAULT);
    }

    private Typeface font(String name, Typeface otherwise) {
        try {
            return Typeface.createFromAsset(context.getAssets(), name);
        } catch (RuntimeException e) {
            return otherwise;
        }
    }

    int dp(float v) {
        return Math.round(v * density);
    }

    /** A sticker: outline, fill and a shadow straight below. */
    Drawable card(int fill, float radius, float drop) {
        GradientDrawable shadow = new GradientDrawable();
        shadow.setColor(INK);
        shadow.setCornerRadius(dp(radius));
        GradientDrawable face = new GradientDrawable();
        face.setColor(fill);
        face.setCornerRadius(dp(radius));
        face.setStroke(dp(3), INK);
        LayerDrawable both = new LayerDrawable(new Drawable[] {shadow, face});
        both.setLayerInset(0, 0, dp(drop), 0, 0);
        both.setLayerInset(1, 0, 0, 0, dp(drop));
        return both;
    }

    TextView text(String words, float sp, Typeface face, int colour) {
        TextView t = new TextView(context);
        t.setText(words);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTypeface(face);
        t.setTextColor(colour);
        return t;
    }

    TextView button(String words, float sp, int fill, Runnable action) {
        TextView b = text(words, sp, display, fill == PAPER || fill == YELLOW || fill == SAND ? INK : 0xffffffff);
        b.setGravity(Gravity.CENTER);
        b.setBackground(card(fill, 12, 4));
        b.setPadding(dp(16), dp(8), dp(16), dp(12));
        b.setClickable(true);
        b.setFocusable(true);
        b.setOnClickListener(v -> action.run());
        // Pressed, it sinks a little; a pad's focus lifts it.
        b.setOnTouchListener((v, e) -> {
            if (e.getAction() == MotionEvent.ACTION_DOWN) v.setTranslationY(dp(3));
            else if (e.getAction() == MotionEvent.ACTION_UP || e.getAction() == MotionEvent.ACTION_CANCEL) v.setTranslationY(0);
            return false;
        });
        b.setOnFocusChangeListener((v, on) -> {
            v.setScaleX(on ? 1.05f : 1);
            v.setScaleY(on ? 1.05f : 1);
        });
        return b;
    }

    private LinearLayout row(LinearLayout to, String label) {
        LinearLayout row = new LinearLayout(context);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(7), 0, dp(7));
        TextView name = text(label, 14, bold, INK);
        row.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
        to.addView(row, new LinearLayout.LayoutParams(-1, -2));
        return row;
    }

    void heading(LinearLayout to, String words) {
        TextView t = text(words, 18, display, INK);
        t.setPadding(0, dp(10), 0, dp(2));
        to.addView(t);
    }

    TextView note(LinearLayout to, String words) {
        TextView t = text(words, 12, regular, FADED);
        t.setPadding(0, 0, 0, dp(6));
        to.addView(t);
        return t;
    }

    /** "‹ value ›", as in the game's own settings. */
    void stepper(LinearLayout to, String label, String[] items, int at, IntConsumer changed) {
        LinearLayout row = row(to, label);
        // The name's column is at least as wide as its longest word, so that no word is ever cut
        // in two; the value takes what is left.
        TextView name = (TextView) row.getChildAt(0);
        float longest = 0;
        for (String word : label.split(" ")) longest = Math.max(longest, name.getPaint().measureText(word));
        name.setLayoutParams(new LinearLayout.LayoutParams(Math.max(dp(112), (int) Math.ceil(longest) + dp(8)), -2));
        int[] now = {Math.max(0, Math.min(items.length - 1, at))};
        TextView value = text(items[now[0]], 13, display, INK);
        value.setGravity(Gravity.CENTER);
        value.setBackground(card(0xfffffbee, 8, 0));
        value.setPadding(dp(6), dp(6), dp(6), dp(6));
        IntConsumer step = by -> {
            now[0] = (now[0] + by + items.length) % items.length;
            value.setText(items[now[0]]);
            changed.accept(now[0]);
        };
        row.addView(button("‹", 18, SAND, () -> step.accept(-1)), new LinearLayout.LayoutParams(dp(44), dp(44)));
        LinearLayout.LayoutParams middle = new LinearLayout.LayoutParams(0, -2, 1);
        middle.setMargins(dp(4), 0, dp(4), 0);
        row.addView(value, middle);
        row.addView(button("›", 18, SAND, () -> step.accept(1)), new LinearLayout.LayoutParams(dp(44), dp(44)));
    }

    void toggle(LinearLayout to, String label, boolean on, java.util.function.Consumer<Boolean> changed) {
        LinearLayout row = row(to, label);
        boolean[] now = {on};
        TextView knob = button("", 13, SAND, () -> {});
        Runnable paint = () -> {
            knob.setText(now[0] ? L.t("ВКЛ", "ON") : L.t("ВЫКЛ", "OFF"));
            knob.setBackground(card(now[0] ? ORANGE : SAND, 20, 3));
            knob.setTextColor(now[0] ? 0xffffffff : INK);
        };
        paint.run();
        knob.setOnClickListener(v -> {
            now[0] = !now[0];
            paint.run();
            changed.accept(now[0]);
        });
        row.addView(knob, new LinearLayout.LayoutParams(dp(92), dp(42)));
    }

    void slider(LinearLayout to, String label, int min, int max, int at, IntConsumer changed) {
        LinearLayout row = row(to, label);
        SeekBar bar = new SeekBar(context);
        bar.setMin(min);
        bar.setMax(max);
        bar.setProgress(at);
        bar.setProgressTintList(ColorStateList.valueOf(ORANGE));
        bar.setProgressBackgroundTintList(ColorStateList.valueOf(INK));
        bar.setThumbTintList(ColorStateList.valueOf(INK));
        bar.setMinimumHeight(dp(40));
        TextView value = text(bar.getProgress() + "%", 13, display, INK);
        value.setGravity(Gravity.END);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int v, boolean user) {
                value.setText(v + "%");
                changed.accept(v);
            }
            public void onStartTrackingTouch(SeekBar s) {}
            public void onStopTrackingTouch(SeekBar s) {}
        });
        row.addView(bar, new LinearLayout.LayoutParams(0, -2, 1.1f));
        row.addView(value, new LinearLayout.LayoutParams(dp(56), -2));
    }

    EditText field(LinearLayout to, String hint, String value) {
        EditText e = new EditText(context);
        e.setText(value);
        e.setHint(hint);
        e.setSingleLine(true);
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        e.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        e.setTypeface(regular);
        e.setTextColor(INK);
        e.setHintTextColor(FADED);
        e.setBackground(card(0xfffffbee, 8, 0));
        e.setPadding(dp(10), dp(8), dp(10), dp(8));
        to.addView(e, new LinearLayout.LayoutParams(-1, -2));
        return e;
    }

    /** The big letters of the title: sunset fill, cream rim, ink rim around that. */
    static final class Logo extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Ui ui;

        Logo(Ui ui) {
            super(ui.context);
            this.ui = ui;
            paint.setTypeface(ui.display);
        }

        private void word(Canvas c, String word, float x, float y, float size, int top, int bottom) {
            paint.setShader(null);
            paint.setTextSize(size);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeJoin(Paint.Join.ROUND);
            paint.setStrokeWidth(size * 0.22f);
            paint.setColor(INK);
            c.drawText(word, x, y + size * 0.06f, paint);
            c.drawText(word, x, y, paint);
            paint.setStrokeWidth(size * 0.12f);
            paint.setColor(PAPER);
            c.drawText(word, x, y, paint);
            paint.setStyle(Paint.Style.FILL);
            paint.setShader(new LinearGradient(0, y - size * 0.75f, 0, y, top, bottom, Shader.TileMode.CLAMP));
            c.drawText(word, x, y, paint);
        }

        @Override
        protected void onDraw(Canvas c) {
            String scale = L.t("МАСШТАБ 1:64", "1:64 SCALE");
            // Sized from the letters themselves, outlines included, so that nothing is cut off.
            paint.setTextSize(100);
            float wide = Math.max(Math.max(paint.measureText("RUG"), paint.measureText("BURN") + 30),
                paint.measureText(scale) * 0.3f) / 100 + 0.34f;
            float tall = 2.62f;
            float size = Math.min(getWidth() / wide, getHeight() / tall);
            float x = (getWidth() - size * wide) / 2 + size * 0.14f;
            float y = (getHeight() - size * tall) / 2;
            word(c, scale, x, y + size * 0.36f, size * 0.3f, 0xff9cc0ff, BLUE);
            word(c, "RUG", x, y + size * 1.36f, size, 0xffffe98a, ORANGE);
            word(c, "BURN", x + size * 0.3f, y + size * 2.44f, size, 0xffffe98a, ORANGE);
        }
    }
}
