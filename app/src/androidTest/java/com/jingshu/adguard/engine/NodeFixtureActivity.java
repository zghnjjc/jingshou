package com.jingshu.adguard.engine;

import android.app.Activity;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Runs in the test APK's own process, which does not include the target's Kotlin runtime. */
public class NodeFixtureActivity extends Activity {
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        TextView title = new TextView(this);
        title.setText("返回");
        root.addView(title);
        root.addView(button("取消"));
        Button disabled = button("返回");
        disabled.setEnabled(false);
        root.addView(disabled);
        Button hidden = button("返回");
        hidden.setVisibility(View.INVISIBLE);
        root.addView(hidden);
        root.addView(button("返回"));
        TextView leaf = new TextView(this);
        leaf.setText("立即下载");
        leaf.setContentDescription("1 1 0");
        View deep = leaf;
        for (int depth = 0; depth < 40; depth++) {
            FrameLayout wrapper = new FrameLayout(this);
            wrapper.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
            wrapper.addView(deep);
            deep = wrapper;
        }
        root.addView(deep);
        setContentView(root);
    }

    private Button button(String text) {
        Button button = new Button(this);
        button.setText(text);
        return button;
    }
}
