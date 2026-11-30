package app.kinet.test;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Small helpers so every screen uses the same Kinet colours and shapes. */
final class Ui {

    static final int VIOLET = 0xFF5B3DF5;
    static final int TEAL = 0xFF13C2B3;
    static final int INK = 0xFF14112E;
    static final int PAPER = 0xFFF7F6FB;
    static final int MUTED = 0xFF4B4766;
    static final int SOFT = 0xFFECEAF6;

    private Ui() {
    }

    static int dp(Context c, float value) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, c.getResources().getDisplayMetrics()));
    }

    static LinearLayout column(Context c) {
        LinearLayout col = new LinearLayout(c);
        col.setOrientation(LinearLayout.VERTICAL);
        int p = dp(c, 24);
        col.setPadding(p, p, p, p);
        col.setBackgroundColor(PAPER);
        return col;
    }

    static TextView text(Context c, String value, float sp, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(value);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    static TextView centered(Context c, String value, float sp, int color, boolean bold) {
        TextView t = text(c, value, sp, color, bold);
        t.setGravity(Gravity.CENTER);
        return t;
    }

    static Button button(Context c, String label, boolean primary) {
        Button b = new Button(c);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        b.setTextColor(primary ? PAPER : VIOLET);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(c, 16));
        bg.setColor(primary ? VIOLET : SOFT);
        b.setBackground(bg);
        int p = dp(c, 14);
        b.setPadding(p, p, p, p);
        return b;
    }

    static EditText input(Context c, String hint, int inputType) {
        EditText e = new EditText(c);
        e.setHint(hint);
        e.setInputType(inputType);
        e.setSingleLine(true);
        e.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        e.setTextColor(INK);
        return e;
    }

    /** A card-like box for showing the address and code. */
    static GradientDrawable card(Context c) {
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(c, 20));
        bg.setColor(0xFFFDFCFF);
        bg.setStroke(dp(c, 1), 0xFFE4E1F2);
        return bg;
    }

    static LinearLayout.LayoutParams wide(Context c, int topMarginDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(c, topMarginDp);
        return lp;
    }
}
