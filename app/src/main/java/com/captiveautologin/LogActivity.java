package com.captiveautologin;

import android.app.Activity;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.List;

/** The full activity log, newest first. */
public final class LogActivity extends Activity {

    private Store store;
    private LinearLayout list;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        setContentView(R.layout.activity_log);
        Ui.systemBars(this);
        Ui.backButton(this);
        store = new Store(this);
        list = findViewById(R.id.log_list);
        Ui.click(findViewById(R.id.btn_clear_log), new Runnable() {
            @Override public void run() { store.clearLog(); render(); }
        });
    }

    @Override protected void onResume() {
        super.onResume();
        render();
    }

    private void render() {
        list.removeAllViews();
        LayoutInflater inf = getLayoutInflater();
        List<String[]> entries = store.logEntries(300);
        if (entries.isEmpty()) {
            TextView t = new TextView(this, null, 0, 0);
            t.setTextAppearance(R.style.Text_Body);
            t.setText(R.string.log_empty);
            t.setPadding(0, Ui.dp(this, 16), 0, 0);
            list.addView(t);
        }
        for (String[] e : entries) list.addView(logRow(inf, list, e));
        findViewById(R.id.btn_clear_log).setVisibility(entries.isEmpty() ? View.GONE : View.VISIBLE);
    }

    static View logRow(LayoutInflater inf, LinearLayout parent, String[] e) {
        View v = inf.inflate(R.layout.item_log, parent, false);
        TextView time = v.findViewById(R.id.log_time);
        time.setText(e[0]);
        time.setVisibility(e[0].isEmpty() ? View.GONE : View.VISIBLE);
        ((TextView) v.findViewById(R.id.log_msg)).setText(e[1]);
        return v;
    }
}
