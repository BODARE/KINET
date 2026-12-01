package app.kinet.test;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

public class MainActivity extends Activity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Ui.PAPER);
        scroll.setFillViewport(true);

        LinearLayout col = Ui.column(this);
        col.setGravity(Gravity.CENTER_HORIZONTAL);

        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.ic_kinet_full);
        LinearLayout.LayoutParams logoLp = new LinearLayout.LayoutParams(Ui.dp(this, 96), Ui.dp(this, 96));
        logoLp.topMargin = Ui.dp(this, 32);
        col.addView(logo, logoLp);

        TextView title = Ui.centered(this, "Trustlink", 36, Ui.INK, true);
        col.addView(title, Ui.wide(this, 16));

        TextView tagline = Ui.centered(this, "Secure collaboration across every device", 17, Ui.MUTED, false);
        col.addView(tagline, Ui.wide(this, 4));

        TextView badge = Ui.centered(this, "Version 0.5 · Join with a link", 13, Ui.VIOLET, true);
        col.addView(badge, Ui.wide(this, 8));

        Button meeting = Ui.button(this, "Meetings: create or join", true);
        meeting.setOnClickListener(v -> startActivity(new Intent(this, MeetingActivity.class)));
        col.addView(meeting, Ui.wide(this, 40));

        Button share = Ui.button(this, "Share my screen", false);
        share.setOnClickListener(v -> startActivity(new Intent(this, ShareActivity.class)));
        col.addView(share, Ui.wide(this, 12));

        Button view = Ui.button(this, "View another phone", false);
        view.setOnClickListener(v -> startActivity(new Intent(this, ViewActivity.class)));
        col.addView(view, Ui.wide(this, 12));

        TextView privacy = Ui.text(this, Privacy.SHORT, 14, Ui.MUTED, false);
        privacy.setBackground(Ui.card(this));
        int p = Ui.dp(this, 16);
        privacy.setPadding(p, p, p, p);
        col.addView(privacy, Ui.wide(this, 32));

        Button policy = Ui.button(this, "Read the full privacy policy", false);
        policy.setOnClickListener(v -> new AlertDialog.Builder(this)
                .setTitle("Privacy policy")
                .setMessage(Privacy.TEXT)
                .setPositiveButton("OK", null)
                .show());
        col.addView(policy, Ui.wide(this, 12));

        scroll.addView(col);
        setContentView(scroll);
    }
}
