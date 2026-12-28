package com.shreyas.jarvis;

import android.app.Activity;
import android.content.Intent;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** First-time setup: the owner types their name and pastes the Gemini API key.
 *  Both are saved only in this phone's "jarvis" preferences, then the JARVIS panel opens. */
public class SetupActivity extends Activity {

    EditText nameBox, keyBox, elBox;
    TextView statusV;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        buildUi();
    }

    int dp(float v) { return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()); }

    TextView text(float size, int color) {
        TextView t = new TextView(this);
        t.setTextSize(size);
        t.setTextColor(color);
        t.setPadding(0, dp(8), 0, 0);
        return t;
    }

    EditText box(String hint, int inputType) {
        EditText e = new EditText(this);
        e.setSingleLine(true);
        e.setInputType(inputType);
        e.setHint(hint);
        e.setHintTextColor(0x66FFFFFF);
        e.setTextColor(0xFFFFFFFF);
        e.setTextSize(18);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(12));
        bg.setColor(0x22FFFFFF);
        bg.setStroke(dp(1), 0x55FFFFFF);
        e.setBackground(bg);
        e.setPadding(dp(14), dp(12), dp(14), dp(12));
        return e;
    }

    void buildUi() {
        int c = Brain.color(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFF050A12);
        root.setPadding(dp(24), dp(48), dp(24), dp(24));

        TextView title = text(24, c);
        title.setText("Set up JARVIS");
        title.setPadding(0, 0, 0, 0);
        root.addView(title);

        TextView info = text(15, 0xCCFFFFFF);
        info.setText("Tell JARVIS who you are and paste your Gemini API key. Both stay only on this phone.");
        root.addView(info);

        TextView nameLabel = text(14, 0x99FFFFFF);
        nameLabel.setText("Your name");
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(-1, -2);
        lp1.topMargin = dp(28);
        root.addView(nameLabel, lp1);

        nameBox = box("Type your name", InputType.TYPE_CLASS_TEXT);
        root.addView(nameBox, new LinearLayout.LayoutParams(-1, -2));

        TextView keyLabel = text(14, 0x99FFFFFF);
        keyLabel.setText("Gemini API key");
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(-1, -2);
        lp2.topMargin = dp(20);
        root.addView(keyLabel, lp2);

        keyBox = box("Paste your key here", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        root.addView(keyBox, new LinearLayout.LayoutParams(-1, -2));

        TextView elLabel = text(14, 0x99FFFFFF);
        elLabel.setText("ElevenLabs API key (for the voice)");
        root.addView(elLabel, lp2);
        elBox = box("Paste your ElevenLabs key here", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        root.addView(elBox, new LinearLayout.LayoutParams(-1, -2));

        TextView save = new TextView(this);
        save.setText("Save and start JARVIS");
        save.setTextSize(17);
        save.setTextColor(0xFF050A12);
        save.setGravity(Gravity.CENTER);
        GradientDrawable btn = new GradientDrawable();
        btn.setCornerRadius(dp(14));
        btn.setColor(c);
        save.setBackground(btn);
        save.setPadding(dp(16), dp(16), dp(16), dp(16));
        LinearLayout.LayoutParams lp3 = new LinearLayout.LayoutParams(-1, -2);
        lp3.topMargin = dp(28);
        root.addView(save, lp3);
        save.setOnClickListener(v -> onSave());

        TextView hint = text(13, 0x88FFFFFF);
        hint.setText("Get a free key at aistudio.google.com/apikey");
        hint.setPadding(0, dp(16), 0, 0);
        root.addView(hint);

        statusV = text(15, c);
        statusV.setPadding(0, dp(16), 0, 0);
        root.addView(statusV);

        // pre-fill: the name only. The key is never shown again.
        android.content.SharedPreferences sp = getSharedPreferences("jarvis", MODE_PRIVATE);
        String savedName = sp.getString("name", "");
        String savedKey = sp.getString("gkey", "");
        if (savedName != null && !savedName.isEmpty()) nameBox.setText(savedName);
        if (savedKey != null && !savedKey.isEmpty()) {
            keyBox.setHint("Paste your key here");
            statusV.setText("Key already saved. Paste again to change it.");
        }

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(0xFF050A12);
        scroll.addView(root);
        setContentView(scroll);
    }

    void onSave() {
        String name = nameBox.getText().toString().trim();
        String key = keyBox.getText().toString().trim();
        if (name.isEmpty()) {
            statusV.setText("Please type your name.");
            return;
        }
        if (key.length() < 20) {
            statusV.setText("That key looks too short. Paste the whole key from Google AI Studio.");
            return;
        }
        getSharedPreferences("jarvis", MODE_PRIVATE).edit().putString("name", name).putString("gkey", key).apply();
        String el = elBox.getText().toString().trim();
        if (!el.isEmpty()) getSharedPreferences("jarvis", MODE_PRIVATE).edit().putString("elKey", el).apply();
        try {
            startActivity(new Intent(this, AssistActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Exception e) { }
        finish();
    }
}
