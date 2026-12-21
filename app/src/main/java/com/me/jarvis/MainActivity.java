package com.me.jarvis;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.InputType;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

public class MainActivity extends Activity {
    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        SharedPreferences prefs = getSharedPreferences("jarvis", MODE_PRIVATE);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(48, 96, 48, 48);

        TextView help = new TextView(this);
        help.setText("Do steps 1 to 4, then press Start.\nSay: Jarvis, open YouTube.");
        box.addView(help);

        button(box, "1. Allow microphone and notifications", () -> {
            if (Build.VERSION.SDK_INT >= 33) {
                requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS}, 1);
            } else {
                requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 1);
            }
        });
        button(box, "2. Allow reading messages", () ->
                startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)));
        button(box, "3. Allow opening apps (display over other apps)", () ->
                startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + getPackageName()))));

        EditText key = field(box, "4. Paste your Gemini API key", prefs.getString("key", ""));
        key.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        EditText model = field(box, "AI model", prefs.getString("model", "gemini-flash-latest"));

        button(box, "Start Jarvis", () -> {
            prefs.edit().putString("key", key.getText().toString().trim())
                    .putString("model", model.getText().toString().trim()).apply();
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                Toast.makeText(this, "Do step 1 first", Toast.LENGTH_LONG).show();
                return;
            }
            startForegroundService(new Intent(this, JarvisService.class));
        });
        button(box, "Stop Jarvis", () -> stopService(new Intent(this, JarvisService.class)));

        ScrollView scroll = new ScrollView(this);
        scroll.addView(box);
        setContentView(scroll);
    }

    private void button(LinearLayout box, String label, Runnable action) {
        Button b = new Button(this);
        b.setText(label);
        b.setOnClickListener(v -> action.run());
        box.addView(b);
    }

    private EditText field(LinearLayout box, String label, String value) {
        TextView t = new TextView(this);
        t.setText(label);
        box.addView(t);
        EditText e = new EditText(this);
        e.setSingleLine(true);
        e.setText(value);
        box.addView(e);
        return e;
    }
}
