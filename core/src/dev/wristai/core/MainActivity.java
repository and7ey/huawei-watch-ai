package dev.wristai.core;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.function.IntConsumer;

/**
 * WristAI main screen.
 *
 * Material-3-inspired layout built with platform views (the app has no
 * AndroidX/Compose dependencies): grouped cards, segmented controls, clear
 * status indicators and a single primary action.
 */
public class MainActivity extends Activity {

    // ------------------------------------------------------------- design tokens
    private boolean dark;
    private int bg;
    private int surface;
    private int surfaceVariant;
    private int textPrimary;
    private int textSecondary;
    private int outline;
    private int accent;
    private int onAccent;
    private int accentSoft;
    private int green;
    private int red;
    private int redSoft;
    private int rippleColor;

    private EditText keyField;
    private Segmented providerSeg;
    private Segmented voiceSeg;
    private LinearLayout deepseekCard;
    private LinearLayout aliceCard;
    private LinearLayout voiceSelector;
    private Toggle voiceSwitch;
    private Status keyStatus;
    private Status aliceStatus;
    private Status assistantStatus;
    private TextView aliceAction;
    private TextView assistantButton;
    private Status daemonStatus;
    private ImageButton eyeButton;
    private final Handler statusHandler = new Handler(Looper.getMainLooper());
    private volatile boolean daemonOnline;
    private volatile boolean daemonKnown;
    private volatile boolean daemonChecking;

    private final Runnable statusPoll = new Runnable() {
        @Override
        public void run() {
            refreshDaemonStatus();
            statusHandler.postDelayed(this, 4000);
        }
    };
    private boolean keyVisible;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        dark = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        setTheme(dark ? android.R.style.Theme_Material_NoActionBar
                : android.R.style.Theme_Material_Light_NoActionBar);
        super.onCreate(savedInstanceState);

        loadTokens();

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(bg);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        scroll.setBackgroundColor(bg);

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(0, 0, 0, 0);

        content.addView(buildHeader());
        content.addView(buildProviderCard());
        deepseekCard = buildDeepseekCard();
        content.addView(deepseekCard);
        aliceCard = buildAliceCard();
        content.addView(aliceCard);
        content.addView(buildVoiceCard());

        scroll.addView(content, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Settings scroll only if the font scale makes them taller than the
        // space left by the pinned action bar; at normal scale everything fits.
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.VERTICAL);
        bar.addView(buildAssistantCard());

        TextView footer = text("WristAI · ответы в AI Voice на часах",
                11, textSecondary, false);
        footer.setGravity(Gravity.CENTER);
        footer.setPadding(0, dp(2), 0, dp(2));
        bar.addView(footer);
        root.addView(bar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        setContentView(root);
        // Must run after setContentView: the window's decor (and its insets
        // controller) does not exist before the content view is attached.
        applySystemBars();
        applyInsets(root, content);

        requestPermissions();
        CoreService.start(this);
        updateAll();
        // The service starts asynchronously; refresh once it is alive.
        assistantButton.postDelayed(this::updateAssistant, 400);
        refreshDaemonStatus();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (assistantButton != null) {
            updateAll();
        }
        statusHandler.removeCallbacks(statusPoll);
        statusHandler.post(statusPoll);
    }

    @Override
    protected void onPause() {
        super.onPause();
        statusHandler.removeCallbacks(statusPoll);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            refreshDaemonStatus();
        }
    }

    // ------------------------------------------------------------------ header

    private View buildHeader() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, 0, 0, dp(16));

        android.widget.ImageView logo = new android.widget.ImageView(this);
        int iconId = getResources().getIdentifier(
                "ic_launcher_bg", "drawable", getPackageName());
        if (iconId != 0) {
            logo.setImageResource(iconId);
        } else {
            logo.setImageResource(android.R.drawable.ic_btn_speak_now);
        }
        logo.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
        // Match the launcher icon: the system masks it to a circle.
        GradientDrawable round = new GradientDrawable();
        round.setShape(GradientDrawable.OVAL);
        logo.setBackground(round);
        logo.setClipToOutline(true);
        logo.setContentDescription("WristAI");
        LinearLayout.LayoutParams logoParams = new LinearLayout.LayoutParams(dp(44), dp(44));
        logoParams.rightMargin = dp(14);
        row.addView(logo, logoParams);

        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        TextView title = text("WristAI", 26, textPrimary, true);
        TextView subtitle = text("Голосовой ассистент на часах", 13, textSecondary, false);
        subtitle.setPadding(0, dp(2), 0, 0);
        titles.addView(title);
        titles.addView(subtitle);
        row.addView(titles, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return row;
    }

    // ----------------------------------------------------------------- provider

    private View buildProviderCard() {
        LinearLayout card = card();
        card.addView(sectionTitle("ИИ-ассистент"));
        providerSeg = new Segmented(
                new String[]{"DeepSeek", "Алиса"},
                "alice".equals(Prefs.llm(this)) ? 1 : 0,
                index -> {
                    Prefs.setLlm(this, index == 1 ? "alice" : "deepseek");
                    updateAll();
                });
        card.addView(providerSeg);
        return card;
    }

    // ----------------------------------------------------------------- deepseek

    private LinearLayout buildDeepseekCard() {
        LinearLayout card = card();
        card.addView(sectionTitle("Подключение DeepSeek"));

        LinearLayout fieldRow = new LinearLayout(this);
        fieldRow.setOrientation(LinearLayout.HORIZONTAL);
        fieldRow.setGravity(Gravity.CENTER_VERTICAL);

        keyField = new EditText(this);
        keyField.setSingleLine(true);
        keyField.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        keyField.setTextColor(textPrimary);
        keyField.setHintTextColor(textSecondary);
        keyField.setHint("sk-...");
        keyField.setText(Prefs.deepseek(this));
        keyField.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        keyField.setPadding(dp(14), dp(12), dp(14), dp(12));
        keyField.setBackground(rounded(surfaceVariant, dp(12), outline));
        fieldRow.addView(keyField, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        eyeButton = new ImageButton(this);
        eyeButton.setBackground(ripple(rippleColor, rounded(surfaceVariant, dp(12), outline)));
        eyeButton.setContentDescription("Показать ключ");
        eyeButton.setPadding(dp(12), dp(12), dp(12), dp(12));
        eyeButton.setImageDrawable(new EyeDrawable(textSecondary, dp(1.7f)));
        LinearLayout.LayoutParams eyeParams = new LinearLayout.LayoutParams(dp(48), dp(48));
        eyeParams.leftMargin = dp(8);
        eyeButton.setOnClickListener(v -> toggleKeyVisibility());
        fieldRow.addView(eyeButton, eyeParams);
        card.addView(fieldRow);

        keyStatus = new Status();
        keyStatus.view.setPadding(0, dp(10), 0, dp(2));
        card.addView(keyStatus.view);

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        actions.setPadding(0, dp(8), 0, 0);

        TextView paste = textButton("Вставить");
        paste.setOnClickListener(v -> pasteKey());
        actions.addView(paste);

        TextView spacer = new TextView(this);
        actions.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));

        TextView save = button("Сохранить ключ", true);
        save.setMinHeight(dp(46));
        save.setOnClickListener(v -> {
            Prefs.setDeepseek(this, keyField.getText().toString());
            keyField.clearFocus();
            updateAll();
            toast("Ключ сохранён");
        });
        actions.addView(save);
        card.addView(actions);
        return card;
    }

    private void toggleKeyVisibility() {
        keyVisible = !keyVisible;
        keyField.setInputType(InputType.TYPE_CLASS_TEXT
                | (keyVisible ? InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                : InputType.TYPE_TEXT_VARIATION_PASSWORD));
        keyField.setSelection(keyField.getText().length());
        ((EyeDrawable) eyeButton.getDrawable()).setOpen(keyVisible);
        eyeButton.setContentDescription(keyVisible ? "Скрыть ключ" : "Показать ключ");
    }

    private void pasteKey() {
        try {
            ClipboardManager clipboard =
                    (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            ClipData clip = clipboard.getPrimaryClip();
            if (clip != null && clip.getItemCount() > 0) {
                CharSequence text = clip.getItemAt(0).coerceToText(this);
                if (text != null) {
                    keyField.setText(text.toString().trim());
                    keyField.setSelection(keyField.getText().length());
                }
            }
        } catch (Throwable t) {
            toast("Не удалось вставить из буфера");
        }
    }

    // -------------------------------------------------------------------- alice

    private LinearLayout buildAliceCard() {
        LinearLayout card = card();
        card.addView(sectionTitle("Аккаунт Яндекса"));

        aliceStatus = new Status();
        card.addView(aliceStatus.view);

        TextView hint = text("Можно без входа; аккаунт — для персональных сценариев.",
                12, textSecondary, false);
        hint.setPadding(0, dp(8), 0, dp(12));
        card.addView(hint);

        aliceAction = button("Войти в Яндекс", false);
        aliceAction.setMinHeight(dp(46));
        aliceAction.setOnClickListener(v -> {
            if (Prefs.aliceToken(this).isEmpty()) {
                startAliceLogin();
            } else {
                Prefs.setAliceToken(this, "");
                Alice.reset();
                updateAll();
            }
        });
        card.addView(aliceAction);
        return card;
    }

    /** Passport magic-code login: open the link, poll until confirmed, save token. */
    private void startAliceLogin() {
        aliceAction.setEnabled(false);
        aliceAction.setText("Ожидание подтверждения…");
        aliceStatus.set("Открываю Яндекс…", textSecondary);

        new Thread(() -> {
            try {
                String userAgent = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 "
                        + "(KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36";
                dev.wristai.core.alice.PassportLogin login =
                        new dev.wristai.core.alice.PassportLogin(userAgent);
                String link = login.start();
                runOnUiThread(() -> {
                    startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(link)));
                    aliceStatus.set("Подтверди вход в браузере…", textSecondary);
                });
                for (int i = 0; i < 90; i++) {
                    Thread.sleep(2000);
                    String token = login.poll();
                    if (token != null && !token.isEmpty()) {
                        Prefs.setAliceToken(this, token);
                        Alice.reset();
                        runOnUiThread(() -> {
                            updateAll();
                            toast("Вход выполнен");
                        });
                        return;
                    }
                }
                runOnUiThread(() -> {
                    aliceStatus.set("Вход не подтверждён", red);
                    aliceAction.setEnabled(true);
                    aliceAction.setText("Войти в Яндекс");
                });
            } catch (Throwable t) {
                runOnUiThread(() -> {
                    aliceStatus.set("Ошибка входа: " + shortError(t), red);
                    aliceAction.setEnabled(true);
                    aliceAction.setText("Войти в Яндекс");
                });
            }
        }, "alice-login").start();
    }

    // -------------------------------------------------------------------- voice

    private LinearLayout buildVoiceCard() {
        LinearLayout card = card();

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = sectionTitle("Голос");
        title.setPadding(0, 0, 0, 0);
        header.addView(title, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        voiceSwitch = new Toggle(Prefs.voiceEnabled(this), checked -> {
            Prefs.setVoiceEnabled(this, checked);
            updateVoiceState();
        });
        LinearLayout.LayoutParams toggleParams =
                new LinearLayout.LayoutParams(dp(52), dp(32));
        header.addView(voiceSwitch, toggleParams);
        card.addView(header);

        voiceSelector = new LinearLayout(this);
        voiceSelector.setOrientation(LinearLayout.VERTICAL);
        voiceSelector.setPadding(0, dp(12), 0, 0);
        voiceSeg = new Segmented(
                new String[]{"Наш голос", "Голос Алисы"},
                "alice".equals(Prefs.voiceProvider(this)) ? 1 : 0,
                index -> Prefs.setVoiceProvider(this, index == 1 ? "alice" : "android"));
        voiceSelector.addView(voiceSeg);
        card.addView(voiceSelector);

        TextView hint = text("Голос Алисы работает и для DeepSeek.",
                12, textSecondary, false);
        hint.setPadding(0, dp(10), 0, 0);
        card.addView(hint);

        card.addView(infoBox("Для звука нужен демон — иначе только текст."));
        return card;
    }

    private void updateVoiceState() {
        if (voiceSelector == null) {
            return;
        }
        boolean enabled = Prefs.voiceEnabled(this);
        voiceSelector.setAlpha(enabled ? 1f : 0.45f);
        setEnabled(voiceSelector, enabled);
        updateAssistant();
        if (enabled) {
            refreshDaemonStatus();
        }
    }

    // ---------------------------------------------------------------- assistant

    private LinearLayout buildAssistantCard() {
        LinearLayout card = card();
        card.setBackground(rounded(accentSoft, dp(22), withAlpha(accent, 0.18f)));

        card.addView(sectionTitle("Ассистент"));
        assistantStatus = new Status();
        card.addView(assistantStatus.view);

        assistantButton = button("Запустить", true);
        assistantButton.setMinHeight(dp(52));
        assistantButton.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        assistantButton.setOnClickListener(v -> {
            if (CoreService.isRunning()) {
                stopService(new Intent(this, CoreService.class));
                assistantButton.postDelayed(this::updateAssistant, 250);
            } else {
                requestPermissions();
                CoreService.start(this);
                assistantButton.postDelayed(this::updateAssistant, 350);
                refreshDaemonStatus();
            }
        });
        card.addView(assistantButton);

        // Daemon is only about voice and lives below the assistant action, so
        // the stop button is not read as applying to it.
        daemonStatus = new Status();
        daemonStatus.view.setPadding(0, dp(10), 0, 0);
        card.addView(daemonStatus.view);
        return card;
    }

    private void updateAssistant() {
        boolean running = CoreService.isRunning();
        assistantStatus.set(running ? "Ассистент работает" : "Ассистент остановлен",
                running ? green : red);

        boolean voice = Prefs.voiceEnabled(this);
        daemonStatus.view.setVisibility(voice ? View.VISIBLE : View.GONE);
        if (voice) {
            if (!daemonKnown) {
                daemonStatus.set("Проверяю демон…", textSecondary);
            } else if (daemonOnline) {
                daemonStatus.set("Демон подключён — голос доступен", green);
            } else {
                daemonStatus.set("Демон не найден — ответы только текстом", red);
            }
        }
        if (running) {
            assistantButton.setText("Остановить");
            assistantButton.setTextColor(red);
            assistantButton.setBackground(ripple(rippleColor, rounded(redSoft, dp(16))));
        } else {
            assistantButton.setText("Запустить");
            assistantButton.setTextColor(onAccent);
            assistantButton.setBackground(ripple(rippleColor, rounded(accent, dp(16))));
        }
    }

    /** PING the privileged daemon off the UI thread and refresh the card. */
    private void refreshDaemonStatus() {
        if (!Prefs.voiceEnabled(this)) {
            daemonKnown = false;
            return;
        }
        if (daemonChecking) {
            return;
        }
        daemonChecking = true;
        new Thread(() -> {
            boolean online = HelperPlayer.available();
            runOnUiThread(() -> {
                daemonChecking = false;
                daemonOnline = online;
                daemonKnown = true;
                updateAssistant();
            });
        }, "daemon-check").start();
    }

    // ------------------------------------------------------------------- update

    private void updateAll() {
        boolean alice = "alice".equals(Prefs.llm(this));
        deepseekCard.setVisibility(alice ? View.GONE : View.VISIBLE);
        aliceCard.setVisibility(alice ? View.VISIBLE : View.GONE);
        providerSeg.select(alice ? 1 : 0, false);

        String key = Prefs.deepseek(this);
        if (key.isEmpty()) {
            keyStatus.set("Ключ не задан", red);
        } else {
            keyStatus.set("Ключ сохранён · " + mask(key), green);
        }

        String token = Prefs.aliceToken(this);
        if (token.isEmpty()) {
            aliceStatus.set("Не подключён · анонимный режим", textSecondary);
            aliceAction.setText("Войти в Яндекс");
        } else {
            aliceStatus.set("Подключён · токен " + mask(token), green);
            aliceAction.setText("Выйти");
        }
        aliceAction.setEnabled(true);

        voiceSwitch.setChecked(Prefs.voiceEnabled(this), false);
        voiceSeg.select("alice".equals(Prefs.voiceProvider(this)) ? 1 : 0, false);
        updateVoiceState();
        updateAssistant();
    }

    // ------------------------------------------------------------------ helpers

    private final class Status {
        final LinearLayout view;
        final View dot;
        final TextView label;

        Status() {
            view = new LinearLayout(MainActivity.this);
            view.setOrientation(LinearLayout.HORIZONTAL);
            view.setGravity(Gravity.CENTER_VERTICAL);
            dot = new View(MainActivity.this);
            LinearLayout.LayoutParams dotParams = new LinearLayout.LayoutParams(dp(9), dp(9));
            dotParams.rightMargin = dp(9);
            view.addView(dot, dotParams);
            label = text("", 13, textSecondary, false);
            view.addView(label);
        }

        void set(String value, int color) {
            label.setText(value);
            label.setTextColor(color);
            GradientDrawable shape = new GradientDrawable();
            shape.setShape(GradientDrawable.OVAL);
            shape.setColor(color);
            dot.setBackground(shape);
        }
    }

    private final class Segmented extends LinearLayout {
        private final List<TextView> tabs = new ArrayList<>();
        private final IntConsumer listener;
        private int selected;

        Segmented(String[] labels, int selected, IntConsumer listener) {
            super(MainActivity.this);
            this.selected = selected;
            this.listener = listener;
            setOrientation(LinearLayout.HORIZONTAL);
            setPadding(dp(3), dp(3), dp(3), dp(3));
            setBackground(rounded(surfaceVariant, dp(14), 0));
            for (int i = 0; i < labels.length; i++) {
                final int index = i;
                TextView tab = text(labels[i], 14, textSecondary, true);
                tab.setGravity(Gravity.CENTER);
                tab.setMinHeight(dp(44));
                tab.setClickable(true);
                tab.setFocusable(true);
                tab.setOnClickListener(v -> {
                    if (this.selected == index) {
                        return;
                    }
                    this.selected = index;
                    render();
                    if (this.listener != null) {
                        this.listener.accept(index);
                    }
                });
                tabs.add(tab);
                LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                addView(tab, params);
            }
            render();
        }

        void select(int index, boolean notify) {
            if (index < 0 || index >= tabs.size()) {
                return;
            }
            selected = index;
            render();
            if (notify && listener != null) {
                listener.accept(index);
            }
        }

        private void render() {
            for (int i = 0; i < tabs.size(); i++) {
                TextView tab = tabs.get(i);
                boolean active = i == selected;
                tab.setTextColor(active ? onAccent : textSecondary);
                if (active) {
                    tab.setBackground(ripple(rippleColor, rounded(accent, dp(11))));
                } else {
                    tab.setBackground(ripple(rippleColor, rounded(Color.TRANSPARENT, dp(11))));
                }
            }
        }
    }

    private LinearLayout card() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable shape = rounded(surface, dp(22), outline);
        card.setBackground(shape);
        card.setPadding(dp(16), dp(14), dp(16), dp(14));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.bottomMargin = dp(10);
        card.setLayoutParams(params);
        return card;
    }

    private TextView sectionTitle(String value) {
        TextView title = text(value, 13, textSecondary, true);
        title.setLetterSpacing(0.04f);
        title.setPadding(0, 0, 0, dp(10));
        return title;
    }

    private TextView text(String value, float size, int color, boolean medium) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, size);
        view.setTextColor(color);
        view.setTypeface(Typeface.create(medium ? "sans-serif-medium" : "sans-serif",
                Typeface.NORMAL));
        return view;
    }

    private TextView button(String value, boolean filled) {
        TextView view = text(value, 16, filled ? onAccent : accent, true);
        view.setGravity(Gravity.CENTER);
        view.setMinHeight(dp(50));
        view.setPadding(dp(14), dp(10), dp(14), dp(10));
        view.setClickable(true);
        view.setFocusable(true);
        view.setBackground(ripple(rippleColor,
                rounded(filled ? accent : surfaceVariant, dp(14))));
        return view;
    }

    private TextView textButton(String value) {
        TextView view = text(value, 14, accent, true);
        view.setGravity(Gravity.CENTER);
        view.setMinHeight(dp(44));
        view.setPadding(dp(6), dp(6), dp(6), dp(6));
        view.setClickable(true);
        view.setFocusable(true);
        view.setBackground(ripple(rippleColor, rounded(Color.TRANSPARENT, dp(12))));
        return view;
    }

    private View infoBox(String value) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setPadding(dp(10), dp(8), dp(10), dp(8));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(10);
        box.setLayoutParams(params);
        box.setBackground(rounded(surfaceVariant, dp(12), 0));
        TextView icon = text("ⓘ", 13, accent, false);
        icon.setPadding(0, 0, dp(8), 0);
        box.addView(icon);
        TextView label = text(value, 11, textSecondary, false);
        label.setLineSpacing(dp(2), 1f);
        box.addView(label, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return box;
    }

    private GradientDrawable rounded(int color, int radius) {
        return rounded(color, radius, 0);
    }

    private GradientDrawable rounded(int color, int radius, int strokeColor) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(radius);
        if (strokeColor != 0) {
            shape.setStroke(dp(1), strokeColor);
        }
        return shape;
    }

    private RippleDrawable ripple(int color, GradientDrawable content) {
        return new RippleDrawable(ColorStateList.valueOf(color), content, null);
    }

    private void loadTokens() {
        if (dark) {
            bg = Color.parseColor("#0E1015");
            surface = Color.parseColor("#171A21");
            surfaceVariant = Color.parseColor("#20242D");
            textPrimary = Color.parseColor("#F2F4F7");
            textSecondary = Color.parseColor("#98A2B3");
            outline = Color.parseColor("#2A2F3A");
            accent = Color.parseColor("#7C83FF");
            onAccent = Color.parseColor("#12131A");
            accentSoft = Color.parseColor("#262A4A");
            green = Color.parseColor("#32D583");
            red = Color.parseColor("#F97066");
            redSoft = Color.parseColor("#3A1D1F");
            rippleColor = Color.parseColor("#33FFFFFF");
        } else {
            bg = Color.parseColor("#F5F6F8");
            surface = Color.parseColor("#FFFFFF");
            surfaceVariant = Color.parseColor("#F0F2F6");
            textPrimary = Color.parseColor("#101828");
            textSecondary = Color.parseColor("#667085");
            outline = Color.parseColor("#E4E7EC");
            accent = Color.parseColor("#4F46E5");
            onAccent = Color.WHITE;
            accentSoft = Color.parseColor("#EEF0FF");
            green = Color.parseColor("#12B76A");
            red = Color.parseColor("#D92D20");
            redSoft = Color.parseColor("#FEECEB");
            rippleColor = Color.parseColor("#1A101828");
        }
    }

    private void applySystemBars() {
        getWindow().setStatusBarColor(bg);
        getWindow().setNavigationBarColor(bg);
        if (Build.VERSION.SDK_INT >= 30) {
            int light = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                    | android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
            getWindow().getInsetsController().setSystemBarsAppearance(dark ? 0 : light, light);
        } else {
            int flags = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                    | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            getWindow().getDecorView().setSystemUiVisibility(dark ? 0 : flags);
        }
    }

    private void applyInsets(View root, LinearLayout content) {
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int top;
            int bottom;
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars());
                top = bars.top;
                bottom = bars.bottom;
            } else {
                top = insets.getSystemWindowInsetTop();
                bottom = insets.getSystemWindowInsetBottom();
            }
            root.setPadding(dp(16), dp(14) + top, dp(16), dp(8) + bottom);
            content.setPadding(0, 0, 0, 0);
            return insets;
        });
    }

    private void setEnabled(View view, boolean enabled) {
        view.setEnabled(enabled);
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                setEnabled(group.getChildAt(i), enabled);
            }
        }
    }

    private static int withAlpha(int color, float alpha) {
        return Color.argb(Math.round(alpha * 255), Color.red(color),
                Color.green(color), Color.blue(color));
    }

    private static String mask(String value) {
        if (value == null || value.length() < 8) {
            return "…";
        }
        return value.substring(0, 4) + "…" + value.substring(value.length() - 4);
    }

    private static String shortError(Throwable t) {
        String message = t.getMessage();
        return message == null ? t.getClass().getSimpleName() : message;
    }

    private void toast(String message) {
        android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_SHORT).show();
    }

    private int dp(float value) {
        return Math.round(getResources().getDisplayMetrics().density * value);
    }

    private void requestPermissions() {
        if (Build.VERSION.SDK_INT >= 31) {
            List<String> wanted = new ArrayList<>();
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

    private interface OnToggle {
        void onChanged(boolean value);
    }

    /** Small Material-style switch (platform Switch tints poorly on this theme). */
    private final class Toggle extends android.widget.FrameLayout {
        private final View thumb;
        private final OnToggle listener;
        private boolean checked;

        Toggle(boolean checked, OnToggle listener) {
            super(MainActivity.this);
            this.checked = checked;
            this.listener = listener;
            setClickable(true);
            setFocusable(true);
            setContentDescription("Озвучивать ответы");
            thumb = new View(MainActivity.this);
            thumb.setElevation(dp(2));
            addView(thumb, thumbParams());
            setOnClickListener(v -> {
                this.checked = !this.checked;
                render();
                if (this.listener != null) {
                    this.listener.onChanged(this.checked);
                }
            });
            render();
        }

        void setChecked(boolean value, boolean notify) {
            if (checked == value) {
                render();
                return;
            }
            checked = value;
            render();
            if (notify && listener != null) {
                listener.onChanged(value);
            }
        }

        private android.widget.FrameLayout.LayoutParams thumbParams() {
            android.widget.FrameLayout.LayoutParams params = new android.widget.FrameLayout.LayoutParams(
                    dp(26), dp(26));
            params.leftMargin = checked ? dp(23) : dp(3);
            params.topMargin = dp(3);
            return params;
        }

        private void render() {
            setBackground(rounded(checked ? accent : surfaceVariant, dp(16),
                    checked ? 0 : outline));
            GradientDrawable circle = new GradientDrawable();
            circle.setShape(GradientDrawable.OVAL);
            circle.setColor(checked ? Color.WHITE : textSecondary);
            thumb.setBackground(circle);
            thumb.setLayoutParams(thumbParams());
        }
    }

    /** Minimal eye icon: open = oval + pupil, hidden = same with a slash. */
    private static final class EyeDrawable extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private boolean open = true;

        EyeDrawable(int color, float stroke) {
            paint.setColor(color);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(stroke);
            paint.setStrokeCap(Paint.Cap.ROUND);
        }

        void setOpen(boolean value) {
            open = value;
            invalidateSelf();
        }

        @Override
        public void draw(Canvas canvas) {
            android.graphics.Rect bounds = getBounds();
            float cx = bounds.exactCenterX();
            float cy = bounds.exactCenterY();
            float w = bounds.width() * 0.82f;
            float h = bounds.height() * 0.46f;
            RectF oval = new RectF(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2);
            canvas.drawOval(oval, paint);
            Paint fill = new Paint(paint);
            fill.setStyle(Paint.Style.FILL);
            canvas.drawCircle(cx, cy, h * 0.34f, fill);
            if (!open) {
                canvas.drawLine(cx - w / 2, cy + h / 2, cx + w / 2, cy - h / 2, paint);
            }
        }

        @Override
        public void setAlpha(int alpha) {
            paint.setAlpha(alpha);
        }

        @Override
        public void setColorFilter(android.graphics.ColorFilter colorFilter) {
            paint.setColorFilter(colorFilter);
        }

        @Override
        public int getOpacity() {
            return android.graphics.PixelFormat.TRANSLUCENT;
        }
    }
}
