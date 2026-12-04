package dev.wristai.core;

import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Control screen: DeepSeek key, voice on/off, start/stop. */
public class MainActivity extends Activity {
    private TextView status;
    private EditText keyField;
    private CheckBox voice;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        int pad = (int) (20 * getResources().getDisplayMetrics().density);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("WristAI");
        title.setTextSize(24);
        root.addView(title);

        status = new TextView(this);
        status.setTextSize(15);
        status.setPadding(0, pad / 2, 0, pad);
        root.addView(status);

        TextView keyLabel = new TextView(this);
        keyLabel.setText("Ключ DeepSeek (platform.deepseek.com → API keys):");
        root.addView(keyLabel);

        keyField = new EditText(this);
        keyField.setHint("sk-...");
        keyField.setSingleLine(true);
        keyField.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        keyField.setText(Prefs.deepseek(this));
        root.addView(keyField);

        Button save = new Button(this);
        save.setText("Сохранить ключ");
        save.setOnClickListener(v -> {
            Prefs.setDeepseek(this, keyField.getText().toString());
            status.setText("Ключ сохранён (" + mask(Prefs.deepseek(this)) + ")");
        });
        root.addView(save);

        voice = new CheckBox(this);
        voice.setText("Озвучивать ответ на часах");
        voice.setChecked(Prefs.voiceEnabled(this));
        voice.setOnCheckedChangeListener((v, checked) -> {
            Prefs.setVoiceEnabled(this, checked);
            status.setText(checked ? "Голос включён" : "Только текст");
        });
        root.addView(voice);

        Button start = new Button(this);
        start.setText("Запустить");
        start.setOnClickListener(v -> {
            requestPermissions();
            CoreService.start(this);
            status.setText("WristAI запущен; голосовой демон: "
                    + (HelperPlayer.available() ? "найден" : "не найден (только текст)"));
        });
        root.addView(start);

        Button stop = new Button(this);
        stop.setText("Остановить");
        stop.setOnClickListener(v -> {
            stopService(new android.content.Intent(this, CoreService.class));
            status.setText("WristAI остановлен");
        });
        root.addView(stop);

        TextView hint = new TextView(this);
        hint.setTextSize(13);
        hint.setPadding(0, pad, 0, 0);
        hint.setText("Для голоса нужен привилегированный демон (см. docs/USER-GUIDE.md). "
                + "Без него ответы приходят текстом.");
        root.addView(hint);
        root.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        ScrollView scroll = new ScrollView(this);
        scroll.addView(root);
        setContentView(scroll);

        requestPermissions();
        // The activity is the entry point for the launcher and for adb; a
        // foreground service cannot be started from the shell if not exported.
        CoreService.start(this);
        status.setText("WristAI запущен; голосовой демон: "
                + (HelperPlayer.available() ? "найден" : "не найден (только текст)"));
    }

    private static String mask(String key) {
        if (key == null || key.length() < 8) {
            return "не задан";
        }
        return key.substring(0, 4) + "…" + key.substring(key.length() - 4);
    }

    private void requestPermissions() {
        if (Build.VERSION.SDK_INT >= 31) {
            java.util.List<String> wanted = new java.util.ArrayList<>();
            if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)
                    != PackageManager.PERMISSION_GRANTED) {
                wanted.add(Manifest.permission.BLUETOOTH_CONNECT);
            }
            if (Build.VERSION.SDK_INT >= 33
                    && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) {
                wanted.add(Manifest.permission.POST_NOTIFICATIONS);
            }
            if (!wanted.isEmpty()) {
                requestPermissions(wanted.toArray(new String[0]), 1);
            }
        }
    }
}
