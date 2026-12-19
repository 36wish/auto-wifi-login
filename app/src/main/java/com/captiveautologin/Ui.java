package com.captiveautologin;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.res.Configuration;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

/** Small helpers shared by the screens. */
final class Ui {
    private Ui() { }

    static int dp(Context c, float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    static boolean isNight(Context c) {
        return (c.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
    }

    /** Dark icons on light system bars in light mode, light icons in dark mode. */
    @SuppressWarnings("deprecation")
    static void systemBars(Activity a) {
        View decor = a.getWindow().getDecorView();
        int flags = decor.getSystemUiVisibility();
        int light = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        decor.setSystemUiVisibility(isNight(a) ? flags & ~light : flags | light);
    }

    /** Wires the back arrow in a sub screen's top bar. */
    static void backButton(final Activity a) {
        View back = a.findViewById(R.id.btn_back);
        if (back != null) back.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { a.finish(); }
        });
    }

    /**
     * Asks Android's Settings to scroll to one option and flash it, the way its own search results do
     * (":settings:fragment_args_key"). Screens that don't know the key just open normally.
     */
    static android.content.Intent highlight(android.content.Intent i, String key) {
        android.os.Bundle args = new android.os.Bundle();
        args.putString(":settings:fragment_args_key", key);
        return i.putExtra(":settings:fragment_args_key", key).putExtra(":settings:show_fragment_args", args);
    }

    static void click(View v, final Runnable r) {
        v.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View view) { r.run(); }
        });
    }

    static View listItem(LayoutInflater inf, ViewGroup parent, int icon, boolean warn,
                         CharSequence title, CharSequence sub, CharSequence chip) {
        View v = inf.inflate(R.layout.item_list, parent, false);
        ImageView ic = v.findViewById(R.id.item_icon);
        ic.setImageResource(icon);
        if (warn) {
            ic.setBackgroundResource(R.drawable.bg_icon_circle_error);
            ic.setImageTintList(android.content.res.ColorStateList.valueOf(
                    parent.getContext().getColor(R.color.md_on_error_container)));
        }
        ((TextView) v.findViewById(R.id.item_title)).setText(title);
        TextView s = v.findViewById(R.id.item_sub);
        if (sub == null || sub.length() == 0) s.setVisibility(View.GONE); else s.setText(sub);
        if (chip != null) {
            TextView c = v.findViewById(R.id.item_chip);
            c.setText(chip);
            c.setVisibility(View.VISIBLE);
        }
        return v;
    }

    static View emptyItem(LayoutInflater inf, ViewGroup parent, int icon, CharSequence text) {
        TextView v = (TextView) inf.inflate(R.layout.item_empty, parent, false);
        v.setText(text);
        v.setCompoundDrawablesRelativeWithIntrinsicBounds(icon, 0, 0, 0);
        return v;
    }

    static void confirm(Context c, int title, int body, int yes, final Runnable onYes) {
        new AlertDialog.Builder(c)
                .setTitle(title)
                .setMessage(body)
                .setNegativeButton(R.string.btn_cancel, null)
                .setPositiveButton(yes, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) { onYes.run(); }
                })
                .show();
    }
}
