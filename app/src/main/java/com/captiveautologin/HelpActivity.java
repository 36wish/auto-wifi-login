package com.captiveautologin;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * How it works: all the longer explanations, so the working screens stay uncluttered.
 * Opened with no section it lists the sections; tapping one opens it on its own page.
 */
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
        LinearLayout list = findViewById(R.id.help_list);
        for (int i = 0; i < list.getChildCount(); i++) {
            View card = list.getChildAt(i);
            if (!(card instanceof ViewGroup) || ((ViewGroup) card).getChildCount() < 2) continue;
            TextView title = (TextView) ((ViewGroup) card).getChildAt(0);
            View body = ((ViewGroup) card).getChildAt(1);
            if (section == 0) {
                // The list: titles only, each opening its section.
                body.setVisibility(View.GONE);
                ((ViewGroup.MarginLayoutParams) title.getLayoutParams()).bottomMargin = 0;
                Drawable chevron = getDrawable(R.drawable.ic_chevron).mutate();
                chevron.setTintList(ColorStateList.valueOf(getColor(R.color.md_on_surface_variant)));
                title.setCompoundDrawablesRelativeWithIntrinsicBounds(null, null, chevron, null);
                android.util.TypedValue tv = new android.util.TypedValue();
                getTheme().resolveAttribute(android.R.attr.selectableItemBackground, tv, true);
                card.setForeground(getDrawable(tv.resourceId));
                final int id = card.getId();
                Ui.click(card, new Runnable() {
                    @Override public void run() { open(HelpActivity.this, id); }
                });
            } else if (card.getId() == section) {
                ((TextView) findViewById(R.id.top_title)).setText(title.getText());
                title.setVisibility(View.GONE);
            } else {
                card.setVisibility(View.GONE);
            }
        }
    }
}
