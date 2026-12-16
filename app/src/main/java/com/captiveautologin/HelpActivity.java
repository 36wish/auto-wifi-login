package com.captiveautologin;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.widget.ScrollView;

/** All the longer explanations live here, so the working screens stay uncluttered. */
public final class HelpActivity extends Activity {

    static final String EXTRA_SECTION = "section";

    static void open(Context c, int sectionId) {
        c.startActivity(new Intent(c, HelpActivity.class).putExtra(EXTRA_SECTION, sectionId));
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        setContentView(R.layout.activity_help);
        Ui.systemBars(this);
        Ui.backButton(this);
        final int section = getIntent().getIntExtra(EXTRA_SECTION, 0);
        if (section != 0 && b == null) {
            final ScrollView scroll = findViewById(R.id.scroll);
            final View target = findViewById(section);
            if (target != null) scroll.post(new Runnable() {
                @Override public void run() { scroll.scrollTo(0, Math.max(0, target.getTop() - Ui.dp(HelpActivity.this, 8))); }
            });
        }
    }
}
