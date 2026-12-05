package dev.wristai.core;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;

/** Control screen: answer source, DeepSeek key / Yandex login, voice choice. */
public class MainActivity extends Activity {
    private TextView status;
    private EditText keyField;
    private LinearLayout keySection;
    private CheckBox voiceEnabled;
    private RadioGroup llmGroup;
    private RadioGroup voiceGroup;
    private TextView aliceStatus;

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
        status.setPadding(0, pad / 2, 0, pad / 2);
        root.addView(status);

        // ---------------------------------------------------------- answer source
        root.addView(section("Кто отвечает"));

        llmGroup = new RadioGroup(this);
        llmGroup.setOrientation(RadioGroup.HORIZONTAL);
        RadioButton deepseek = radio("DeepSeek");
        RadioButton alice = radio("Алиса");
        llmGroup.addView(deepseek);
        llmGroup.addView(alice);
        root.addView(llmGroup);
        boolean isAlice = "alice".equals(Prefs.llm(this));
        (isAlice ? alice : deepseek).setChecked(true);
        llmGroup.setOnCheckedChangeListener((group, checkedId) -> {
            Prefs.setLlm(this, checkedId == alice.getId() ? "alice" : "deepseek");
            updateStatus();
        });

        TextView keyLabel = new TextView(this);
        keyLabel.setText("Ключ DeepSeek (platform.deepseek.com → API keys):");

        keyField = new EditText(this);
        keyField.setHint("sk-...");
        keyField.setSingleLine(true);
        keyField.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        keyField.setText(Prefs.deepseek(this));

        Button saveKey = new Button(this);
        saveKey.setText("Сохранить ключ");
        saveKey.setOnClickListener(v -> {
            Prefs.setDeepseek(this, keyField.getText().toString());
            updateStatus();
        });

        // DeepSeek-only block: hidden when Alice is the selected brain.
        keySection = new LinearLayout(this);
        keySection.setOrientation(LinearLayout.VERTICAL);
        keySection.addView(keyLabel);
        keySection.addView(keyField);
        keySection.addView(saveKey);
        root.addView(keySection);

        // ---------------------------------------------------------- Alice login
        root.addView(section("Аккаунт Яндекса (для Алисы)"));
        aliceStatus = new TextView(this);
        root.addView(aliceStatus);
        updateAliceStatus();

        LinearLayout aliceButtons = new LinearLayout(this);
        aliceButtons.setOrientation(LinearLayout.HORIZONTAL);

        Button login = new Button(this);
        login.setText("Войти в Яндекс");
        login.setOnClickListener(v -> startAliceLogin());
        aliceButtons.addView(login);

        Button logout = new Button(this);
        logout.setText("Выйти");
        logout.setOnClickListener(v -> {
            Prefs.setAliceToken(this, "");
            Alice.reset();
            updateAliceStatus();
        });
        aliceButtons.addView(logout);
        root.addView(aliceButtons);

        TextView aliceHint = new TextView(this);
        aliceHint.setTextSize(12);
        aliceHint.setText("Можно не входить: Алиса работает анонимно. "
                + "Вход нужен для персональных ответов и истории.");
        root.addView(aliceHint);

        // ---------------------------------------------------------------- voice
        root.addView(section("Голос"));

        voiceEnabled = new CheckBox(this);
        voiceEnabled.setText("Озвучивать ответ на часах");
        voiceEnabled.setChecked(Prefs.voiceEnabled(this));
        voiceEnabled.setOnCheckedChangeListener((v, checked) -> {
            Prefs.setVoiceEnabled(this, checked);
            updateStatus();
        });
        root.addView(voiceEnabled);

        voiceGroup = new RadioGroup(this);
        voiceGroup.setOrientation(RadioGroup.HORIZONTAL);
        RadioButton ourVoice = radio("Наш голос");
        RadioButton aliceVoice = radio("Голос Алисы");
        voiceGroup.addView(ourVoice);
        voiceGroup.addView(aliceVoice);
        root.addView(voiceGroup);
        boolean aliceVoiceOn = "alice".equals(Prefs.voiceProvider(this));
        (aliceVoiceOn ? aliceVoice : ourVoice).setChecked(true);
        voiceGroup.setOnCheckedChangeListener((group, checkedId) ->
                Prefs.setVoiceProvider(this, checkedId == aliceVoice.getId() ? "alice" : "android"));

        TextView voiceHint = new TextView(this);
        voiceHint.setTextSize(12);
        voiceHint.setText("Голос Алисы можно включить и для ответов DeepSeek. "
                + "Для звука нужен демон (см. USER-GUIDE).");
        root.addView(voiceHint);

        // --------------------------------------------------------------- service
        Button start = new Button(this);
        start.setText("Запустить");
        start.setOnClickListener(v -> {
            requestPermissions();
            CoreService.start(this);
            updateStatus();
        });
        root.addView(start);

        Button stop = new Button(this);
        stop.setText("Остановить");
        stop.setOnClickListener(v -> {
            stopService(new Intent(this, CoreService.class));
            status.setText("WristAI остановлен");
        });
        root.addView(stop);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(root);
        setContentView(scroll);

        requestPermissions();
        CoreService.start(this);
        updateStatus();
    }

    private void updateStatus() {
        if (keySection != null) {
            keySection.setVisibility("alice".equals(Prefs.llm(this))
                    ? View.GONE : View.VISIBLE);
        }
        status.setText("Мозг: " + ("alice".equals(Prefs.llm(this)) ? "Алиса" : "DeepSeek")
                + " · голос: " + (Prefs.voiceEnabled(this)
                ? ("alice".equals(Prefs.voiceProvider(this)) ? "Алиса" : "наш") : "выкл")
                + " · демон: " + (HelperPlayer.available() ? "найден" : "нет (только текст)"));
    }

    private void updateAliceStatus() {
        String token = Prefs.aliceToken(this);
        aliceStatus.setText(token.isEmpty()
                ? "Статус: анонимно (без входа)"
                : "Статус: вход выполнен (токен " + token.substring(0, Math.min(4, token.length())) + "…)");
    }

    /** Passport magic-code login: open the link, poll until confirmed, save token. */
    private void startAliceLogin() {
        aliceStatus.setText("Открываю Яндекс…");
        new Thread(() -> {
            try {
                String userAgent = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 "
                        + "(KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36";
                dev.wristai.core.alice.PassportLogin login =
                        new dev.wristai.core.alice.PassportLogin(userAgent);
                String link = login.start();
                runOnUiThread(() -> {
                    startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(link)));
                    aliceStatus.setText("Подтверди вход в браузере и вернись в WristAI…");
                });
                for (int i = 0; i < 90; i++) {
                    Thread.sleep(2000);
                    String token = login.poll();
                    if (token != null && !token.isEmpty()) {
                        Prefs.setAliceToken(this, token);
                        Alice.reset();
                        runOnUiThread(() -> {
                            updateAliceStatus();
                            updateStatus();
                        });
                        return;
                    }
                }
                runOnUiThread(() -> aliceStatus.setText("Вход не подтверждён"));
            } catch (Throwable t) {
                runOnUiThread(() -> aliceStatus.setText("Ошибка входа: " + t));
            }
        }, "alice-login").start();
    }

    private TextView section(String text) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(18);
        view.setPadding(0, (int) (16 * getResources().getDisplayMetrics().density), 0, 4);
        return view;
    }

    private RadioButton radio(String text) {
        RadioButton button = new RadioButton(this);
        button.setText(text);
        button.setId(android.view.View.generateViewId());
        button.setGravity(Gravity.CENTER_VERTICAL);
        return button;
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
