package com.qemuemu.boost;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.text.Spannable;
import android.text.SpannableString;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;

/**
 * QemuEmulator: помощник-кошка. Рисуется программно, говорит голосом (TTS) и шевелит ртом
 * в такт речи. Модель можно заменить набором PNG-слоёв (см. kitty/README.md); набор
 * подхватывается с диска и сам обновляется из репозитория.
 * Любая ошибка внутри проглатывается: на работу эмулятора модуль влиять не может.
 */
public final class Kitty {
    static final String NAME = "Микоша";
    static final String DEFAULT_URL =
            "https://raw.githubusercontent.com/kit228469/QemuEmulator/main/kitty/";
    private static final String PREFS = "qemuemu_kitty";
    private static final long UPDATE_EVERY_MS = 6L * 60L * 60L * 1000L;

    // формы рта (виземы)
    static final int M_CLOSED = 0, M_SMALL = 1, M_WIDE = 2, M_ROUND = 3, M_HALF = 4;
    static final int M_COUNT = 5;
    private static final float[] OPEN = {0f, 0.28f, 1f, 0.65f, 0.5f};
    private static final float[] WIDTH = {0.5f, 0.5f, 0.9f, 0.1f, 0.8f};

    private static final Handler UI = new Handler(Looper.getMainLooper());
    private static final Random RND = new Random();
    private static boolean greeted = false;
    private static volatile Pack pack = null;
    private static volatile boolean packTried = false;
    private static Voice voice = null;
    private static volatile Stage speaker = null;
    private static int seq = 0;

    private Kitty() {}

    // ------------------------------------------------------------------ публичное API

    /** Добавляет помощника поверх окна активности. Безопасно вызывать повторно. */
    public static void attach(final Activity a) {
        UI.postDelayed(new Runnable() {
            public void run() {
                try {
                    doAttach(a);
                } catch (Throwable ignored) {
                }
            }
        }, 900);
    }

    /** Помощница говорит фразу (пузырь + голос + рот). */
    public static void say(Activity a, String text) {
        try {
            Stage s = find(a);
            if (s != null) s.speak(text);
        } catch (Throwable ignored) {
        }
    }

    /** Реакция на событие приложения: ok / fail / snapshot / updated. */
    public static void event(Activity a, String key) {
        String[] pool = EVENTS_OK;
        if ("fail".equals(key)) pool = EVENTS_FAIL;
        else if ("snapshot".equals(key)) pool = EVENTS_SNAP;
        else if ("updated".equals(key)) pool = EVENTS_UPD;
        say(a, pick(pool));
    }

    // ------------------------------------------------------------------ тексты

    static final String[] HELLO = {
            "Привет! Я Микоша, твоя помощница. Нажми на меня, если нужна подсказка.",
            "Мур! Я на месте. Спрашивай про скорость, звук или снимки.",
            "Привет-привет! Давай запустим что-нибудь интересное."};
    static final String[] EVENTS_OK = {"Готово!", "Всё получилось.", "Сделано, мур."};
    static final String[] EVENTS_FAIL = {
            "Ой, не получилось. Загляни в журнал эмулятора, там будет причина.",
            "Что-то пошло не так. Давай посмотрим журнал."};
    static final String[] EVENTS_SNAP = {
            "Снимок готов. Теперь можно смело экспериментировать, вернуться всегда получится."};
    static final String[] EVENTS_UPD = {
            "Я обновилась! Как тебе мой новый вид?", "Ура, у меня новая модель!"};
    static final String[] TIPS = {
            "Совет: профиль производительности подбирай под систему. Для Windows XP нужен лёгкий, для Windows 11 мощный.",
            "Совет: не отдавай виртуальной машине всю память телефона, иначе всё начнёт тормозить.",
            "Совет: перед рискованными действиями сделай снимок в меню «VM». Откатиться можно за минуту.",
            "Совет: если телефон греется, понизь число ядер. Монитор покажет нагрузку процессора.",
            "Совет: для старых систем вроде XP или 98 звук лучше ставить SB16 или AC97.",
            "Совет: комбинации вроде Ctrl+Alt+Del можно отправить через меню «VM», клавиатуры для этого не нужно.",
            "Совет: включи быструю загрузку, и меню выбора загрузки не будет тратить время."};
    static final String[] POKE = {
            "Мяу?", "Я тут!", "Щекотно!", "Мур-мур.", "Нужна помощь? Подержи меня подольше, откроется меню.",
            "Тыкай сколько хочешь, мне нравится."};
    static final String[] IDLE_FALLBACK = {
            "Хм, этого я пока не знаю. Спроси про скорость, звук, снимки, мышь или BIOS.",
            "Не поняла. Попробуй другими словами: например, «почему тормозит»."};

    private static String answer(String q) {
        String s = q.toLowerCase(Locale.ROOT);
        if (has(s, "привет", "здравств", "хай", "добрый")) return pick(HELLO);
        if (has(s, "кто ты", "как зовут", "имя", "тебя зовут"))
            return "Я " + NAME + ", помощница QemuEmulator. Подсказываю, как ускорить виртуалку, и просто составляю компанию.";
        if (has(s, "тормоз", "медлен", "лаг", "быстр", "ускор", "fps", "фпс"))
            return "Включи ускорение и выбери профиль под свою систему. Ядер много не ставь: лучше половина, чем перегрев. Память тоже оставь телефону.";
        if (has(s, "звук", "аудио", "музык", "не слышно"))
            return "Если нет звука, выбери звуковую карту в настройках машины: AC97 для новых систем, SB16 для самых старых.";
        if (has(s, "мыш", "курсор", "тач"))
            return "Курсор неудобный? Попробуй другой режим мыши в настройках машины. Тачпад обычно удобнее всего.";
        if (has(s, "снимк", "снапшот", "сохран", "откат"))
            return "Снимки в меню «VM»: сохраняешь состояние и возвращаешься к нему в любой момент. Работают на дисках qcow2.";
        if (has(s, "bios", "биос", "uefi", "загруз"))
            return "С загрузкой помогает быстрый режим. Свой BIOS можно выбрать в списке BIOS, если нужен особый.";
        if (has(s, "клавиш", "ctrl", "alt", "del"))
            return "Особые сочетания клавиш отправляются через меню «VM». Там есть Ctrl+Alt+Del, Alt+Tab и другие.";
        if (has(s, "win", "виндовс", "винд", "xp", "linux", "линукс", "систем"))
            return "Для старта выбери профиль системы: Windows 10 и 11, 7 и 8, XP, 98 или Linux. Параметры подставятся сами.";
        if (has(s, "обнов", "модел", "вид", "скин"))
            return "UPDATE";
        if (has(s, "спасиб", "круто", "молодец", "умница")) return "Всегда пожалуйста! Мур.";
        if (has(s, "пока", "до свид", "споки")) return "Пока-пока! Я рядом, если что.";
        if (has(s, "совет", "подскажи", "помоги")) return pick(TIPS);
        return pick(IDLE_FALLBACK);
    }

    private static boolean has(String s, String... keys) {
        for (String k : keys) if (s.contains(k)) return true;
        return false;
    }

    private static String pick(String[] a) {
        return a[RND.nextInt(a.length)];
    }

    // ------------------------------------------------------------------ подключение

    private static Stage find(Activity a) {
        ViewGroup root = (ViewGroup) a.getWindow().getDecorView();
        for (int i = 0; i < root.getChildCount(); i++) {
            View v = root.getChildAt(i);
            if (v instanceof Stage) return (Stage) v;
        }
        return null;
    }

    private static void doAttach(Activity a) {
        if (a.isFinishing()) return;
        if (Build.VERSION.SDK_INT >= 17 && a.isDestroyed()) return;
        if (find(a) != null) return;
        Context app = a.getApplicationContext();
        if (!packTried) {
            packTried = true;
            pack = Pack.load(modelDir(app));
        }
        Stage s = new Stage(a);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.END);
        int m = dp(app, 10);
        lp.setMargins(m, m, m, dp(app, 56));
        ((ViewGroup) a.getWindow().getDecorView()).addView(s, lp);
        maybeUpdate(a, false);
        if (!greeted && !s.sleeping) {
            greeted = true;
            s.speakLater(pick(HELLO), 1200);
        }
    }

    static int dp(Context c, float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    // ------------------------------------------------------------------ сцена

    /** Контейнер: пузырь с текстом сверху, кошка снизу. Управляет речью и жестами. */
    static final class Stage extends LinearLayout {
        final Activity act;
        final TextView bubble;
        final CatView cat;
        boolean sleeping;
        boolean voiceOn;
        boolean chatty;

        // речь
        String talkText = "";
        String talkId = "";
        boolean talking, ttsDriven, started;
        float pos;
        int wordEnd;
        boolean ranged;
        long lastTick, talkStart, finishedAt, idleAt, nextBlink, blinkStart;
        float charMs = 62f;
        long bubbleHideAt;
        int lastShown = -1;
        final ForegroundColorSpan hidden = new ForegroundColorSpan(Color.TRANSPARENT);

        // жесты
        float downX, downY, startTx, startTy;
        boolean dragging, longFired;
        final int slop;

        Stage(Activity a) {
            super(a);
            act = a;
            setOrientation(VERTICAL);
            setGravity(Gravity.END);
            setClipChildren(false);
            SharedPreferences p = prefs(a);
            sleeping = p.getBoolean("sleep", false);
            voiceOn = p.getBoolean("voice", true);
            chatty = p.getBoolean("chatty", true);
            slop = ViewConfiguration.get(a).getScaledTouchSlop();

            bubble = new TextView(a);
            bubble.setTextColor(0xFFEAF0FF);
            bubble.setTextSize(13f);
            bubble.setMaxWidth(dp(a, 230));
            int pd = dp(a, 10);
            bubble.setPadding(pd, dp(a, 8), pd, dp(a, 8));
            GradientDrawable g = new GradientDrawable();
            g.setColor(0xEE141B2D);
            g.setCornerRadius(dp(a, 16));
            g.setStroke(dp(a, 1), 0xFF7C5CFF);
            bubble.setBackground(g);
            bubble.setVisibility(GONE);
            LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            bl.gravity = Gravity.END;
            addView(bubble, bl);

            cat = new CatView(a);
            addView(cat, new LinearLayout.LayoutParams(dp(a, 110), dp(a, 110)));
            applySleep();
            setTranslationX(p.getFloat("tx", 0f));
            setTranslationY(p.getFloat("ty", 0f));
        }

        void applySleep() {
            ViewGroup.LayoutParams lp = cat.getLayoutParams();
            lp.width = lp.height = dp(act, sleeping ? 56 : (pack != null ? 150 : 110));
            cat.setLayoutParams(lp);
            cat.sleeping = sleeping;
            if (sleeping) bubble.setVisibility(GONE);
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            long now = System.currentTimeMillis();
            lastTick = now;
            nextBlink = now + 2000;
            idleAt = now + 3L * 60L * 1000L + RND.nextInt(120000);
            UI.post(ticker);
            post(new Runnable() {
                public void run() {
                    clamp();
                }
            });
        }

        @Override
        protected void onDetachedFromWindow() {
            super.onDetachedFromWindow();
            UI.removeCallbacks(ticker);
            if (speaker == this) {
                speaker = null;
                if (voice != null) voice.stop();
            }
        }

        final Runnable ticker = new Runnable() {
            public void run() {
                try {
                    tick();
                } catch (Throwable ignored) {
                }
                if (isAttachedToWindow()) UI.postDelayed(this, getWindowVisibility() != VISIBLE ? 700 : (talking ? 33 : 66));
            }
        };

        void clamp() {
            ViewGroup par = (ViewGroup) getParent();
            if (par == null) return;
            float tx = getTranslationX(), ty = getTranslationY();
            float minX = -getLeft(), maxX = par.getWidth() - getWidth() - getLeft();
            float minY = -getTop(), maxY = par.getHeight() - getHeight() - getTop();
            if (maxX < minX) maxX = minX;
            if (maxY < minY) maxY = minY;
            setTranslationX(Math.max(minX, Math.min(maxX, tx)));
            setTranslationY(Math.max(minY, Math.min(maxY, ty)));
        }

        // ---------------------------------------------------------- такт анимации

        void tick() {
            long now = System.currentTimeMillis();
            long dt = Math.min(100, now - lastTick);
            lastTick = now;
            if (getWindowVisibility() != VISIBLE) return;

            // моргание
            if (blinkStart == 0 && now >= nextBlink) blinkStart = now;
            float blink = 1f;
            if (blinkStart != 0) {
                float k = (now - blinkStart) / 150f;
                if (k >= 1f) {
                    blinkStart = 0;
                    nextBlink = now + 1800 + RND.nextInt(3500);
                } else {
                    blink = Math.abs(k * 2f - 1f);
                }
            }
            cat.blink = sleeping ? 0.05f : blink;

            int viseme = M_CLOSED;
            if (talking) {
                if (!ttsDriven || started) {
                    pos += dt / charMs;
                    if (ranged && pos > wordEnd) pos = wordEnd;
                }
                if (ttsDriven && !started && now - talkStart > 4500) ttsDriven = false;
                int idx = (int) pos;
                if (idx >= talkText.length()) {
                    idx = talkText.length();
                    if (finishedAt == 0) finishedAt = now;
                    // голос обычно сам сообщает о конце (onDone); запас на случай, если движок промолчит
                    if (now - finishedAt > (ttsDriven ? 3000 : 400)) endTalk();
                } else {
                    viseme = visemeOf(talkText.charAt(idx));
                }
                if (talking && idx != lastShown) reveal(idx);
            } else if (bubble.getVisibility() == VISIBLE && now > bubbleHideAt) {
                bubble.setVisibility(GONE);
            }
            cat.setViseme(viseme, talking);

            // сама заговаривает иногда
            if (!talking && !sleeping && chatty && now > idleAt && hasWindowFocus()) {
                idleAt = now + 4L * 60L * 1000L + RND.nextInt(180000);
                speak(pick(TIPS));
            }
            cat.step(dt);
        }

        void reveal(int idx) {
            lastShown = idx;
            SpannableString sp = new SpannableString(talkText);
            if (idx < talkText.length()) {
                sp.setSpan(hidden, idx, talkText.length(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            bubble.setText(sp);
        }

        void endTalk() {
            talking = false;
            ttsDriven = false;
            lastShown = -1;
            bubble.setText(talkText);
            bubbleHideAt = System.currentTimeMillis() + 2200 + 25L * talkText.length();
            if (speaker == this) speaker = null;
        }

        // ---------------------------------------------------------- речь

        void speakLater(final String text, long delay) {
            UI.postDelayed(new Runnable() {
                public void run() {
                    speak(text);
                }
            }, delay);
        }

        void speak(String text) {
            if (text == null || text.length() == 0 || sleeping) return;
            if (talking && voice != null) voice.stop();
            Kitty.Stage prev = speaker;
            if (prev != null && prev != this) prev.endTalk();
            long now = System.currentTimeMillis();
            talkText = text;
            pos = 0;
            wordEnd = text.length();
            ranged = false;
            started = false;
            finishedAt = 0;
            talkStart = now;
            lastShown = -1;
            talking = true;
            speaker = this;
            talkId = "k" + (++seq);
            bubble.setVisibility(VISIBLE);
            bubbleHideAt = Long.MAX_VALUE;
            ttsDriven = false;
            charMs = 45f;
            if (voiceOn) {
                if (voice == null) voice = new Voice(act.getApplicationContext());
                if (voice.speak(text, talkId)) {
                    ttsDriven = true;
                    charMs = 62f;
                }
            }
            reveal(0);
        }

        // колбэки голоса (в главном потоке)
        void onVoiceStart(String id) {
            if (talking && id.equals(talkId)) started = true;
        }

        void onVoiceRange(String id, int start, int end) {
            if (!talking || !id.equals(talkId)) return;
            started = true;
            start = Math.max(0, Math.min(start, talkText.length()));
            end = Math.max(start, Math.min(end, talkText.length()));
            if (!ranged || pos < start) pos = start;
            ranged = true;
            wordEnd = end > start ? end : talkText.length();
        }

        void onVoiceDone(String id) {
            if (talking && id.equals(talkId)) endTalk();
        }

        // ---------------------------------------------------------- жесты

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = e.getRawX();
                    downY = e.getRawY();
                    startTx = getTranslationX();
                    startTy = getTranslationY();
                    dragging = false;
                    longFired = false;
                    postDelayed(longPress, ViewConfiguration.getLongPressTimeout());
                    return true;
                case MotionEvent.ACTION_MOVE:
                    float dx = e.getRawX() - downX, dy = e.getRawY() - downY;
                    if (!dragging && (Math.abs(dx) > slop || Math.abs(dy) > slop)) {
                        dragging = true;
                        removeCallbacks(longPress);
                    }
                    if (dragging) {
                        setTranslationX(startTx + dx);
                        setTranslationY(startTy + dy);
                        clamp();
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                    removeCallbacks(longPress);
                    if (dragging) {
                        prefs(act).edit().putFloat("tx", getTranslationX())
                                .putFloat("ty", getTranslationY()).apply();
                    } else if (!longFired) {
                        poke();
                    }
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    removeCallbacks(longPress);
                    return true;
                default:
                    return super.onTouchEvent(e);
            }
        }

        final Runnable longPress = new Runnable() {
            public void run() {
                longFired = true;
                performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
                menu();
            }
        };

        void poke() {
            if (sleeping) {
                setSleeping(false);
                speak("Ой, я проснулась! Привет.");
                return;
            }
            speak(RND.nextInt(3) == 0 ? pick(TIPS) : pick(POKE));
        }

        void setSleeping(boolean on) {
            sleeping = on;
            prefs(act).edit().putBoolean("sleep", on).apply();
            if (on && voice != null) voice.stop();
            if (on && talking) endTalk();
            applySleep();
            clamp();
        }

        // ---------------------------------------------------------- меню

        void menu() {
            final String[] items = {
                    "Поболтать",
                    "Совет",
                    voiceOn ? "Голос: включён" : "Голос: выключен",
                    chatty ? "Сама заговаривает: да" : "Сама заговаривает: нет",
                    "Обновить модель",
                    "Уйти поспать"};
            new AlertDialog.Builder(act).setTitle(NAME)
                    .setItems(items, new DialogInterface.OnClickListener() {
                        public void onClick(DialogInterface d, int which) {
                            switch (which) {
                                case 0: chat(); break;
                                case 1: speak(pick(TIPS)); break;
                                case 2:
                                    voiceOn = !voiceOn;
                                    prefs(act).edit().putBoolean("voice", voiceOn).apply();
                                    if (!voiceOn && voice != null) voice.stop();
                                    speak(voiceOn ? "Голос включён." : "Буду говорить текстом.");
                                    break;
                                case 3:
                                    chatty = !chatty;
                                    prefs(act).edit().putBoolean("chatty", chatty).apply();
                                    speak(chatty ? "Буду иногда давать советы." : "Буду молчать, пока не позовёшь.");
                                    break;
                                case 4: maybeUpdate(act, true); break;
                                default: setSleeping(true);
                            }
                        }
                    }).show();
        }

        void chat() {
            final EditText et = new EditText(act);
            et.setHint("Спроси что-нибудь");
            et.setSingleLine(true);
            new AlertDialog.Builder(act).setTitle("Поболтать с " + NAME).setView(et)
                    .setPositiveButton("Спросить", new DialogInterface.OnClickListener() {
                        public void onClick(DialogInterface d, int w) {
                            String r = answer(et.getText().toString());
                            if ("UPDATE".equals(r)) {
                                speak("Сейчас проверю, нет ли новой модели.");
                                maybeUpdate(act, true);
                            } else {
                                speak(r);
                            }
                        }
                    }).setNegativeButton("Отмена", null).show();
        }
    }

    // ------------------------------------------------------------------ рот по буквам

    static int visemeOf(char c) {
        char ch = Character.toLowerCase(c);
        switch (ch) {
            case 'а': case 'я': case 'a':
                return M_WIDE;
            case 'о': case 'ё': case 'у': case 'ю': case 'o': case 'u': case 'w':
                return M_ROUND;
            case 'э': case 'е': case 'e':
                return M_HALF;
            case 'и': case 'ы': case 'i': case 'y': case 'й':
                return M_SMALL;
            case 'м': case 'б': case 'п': case 'm': case 'b': case 'p':
                return M_CLOSED;
            case ' ': case '.': case ',': case '!': case '?': case ':': case ';': case '-':
            case '\n': case '«': case '»': case '"': case '(': case ')':
                return M_CLOSED;
            default:
                return M_SMALL;
        }
    }

    // ------------------------------------------------------------------ голос

    /** Общий TTS. Говорит по-русски, чуть повышенным тоном. */
    static final class Voice {
        private final Context ctx;
        private TextToSpeech tts;
        private boolean ready, failed;
        private String pendingText, pendingId;

        Voice(Context c) {
            ctx = c.getApplicationContext();
            try {
                tts = new TextToSpeech(ctx, new TextToSpeech.OnInitListener() {
                    public void onInit(int status) {
                        final boolean ok = status == TextToSpeech.SUCCESS;
                        UI.post(new Runnable() {
                            public void run() {
                                init(ok);
                            }
                        });
                    }
                });
            } catch (Throwable t) {
                failed = true;
            }
        }

        private void init(boolean ok) {
            try {
                if (!ok || tts == null) {
                    failed = true;
                    silentNow();
                    return;
                }
                int r = tts.setLanguage(new Locale("ru", "RU"));
                if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
                    r = tts.setLanguage(Locale.getDefault());
                }
                pickSoftVoice();
                // выше тон и чуть медленнее темп: мягче и «мимимишнее», меньше похоже на робота
                tts.setPitch(1.45f);
                tts.setSpeechRate(0.93f);
                tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                    public void onStart(final String id) {
                        route(id, 0, 0, 0);
                    }

                    public void onDone(final String id) {
                        route(id, 2, 0, 0);
                    }

                    public void onError(final String id) {
                        route(id, 2, 0, 0);
                    }

                    public void onStop(final String id, boolean interrupted) {
                        // новая реплика уже запущена, а эта прервана: ничего не делаем
                    }

                    public void onRangeStart(final String id, final int start, final int end, int frame) {
                        route(id, 1, start, end);
                    }
                });
                ready = true;
                if (pendingText != null) {
                    String t = pendingText, id = pendingId;
                    pendingText = null;
                    doSpeak(t, id);
                }
            } catch (Throwable t) {
                failed = true;
                silentNow();
            }
        }

        /**
         * Выбирает самый «живой» русский голос: сначала нейросетевые/высокого качества,
         * без сетевых (они не дают синхронизацию рта и пропадают без интернета),
         * мужские варианты Google (rud, rue) пропускаются.
         */
        private void pickSoftVoice() {
            try {
                java.util.Set<android.speech.tts.Voice> all = tts.getVoices();
                if (all == null) return;
                android.speech.tts.Voice best = null;
                int bestScore = Integer.MIN_VALUE;
                for (android.speech.tts.Voice v : all) {
                    if (v.getLocale() == null || !"ru".equals(v.getLocale().getLanguage())) continue;
                    String n = v.getName().toLowerCase(Locale.ROOT);
                    if (n.contains("-rud-") || n.contains("-rue-") || n.contains("male") && !n.contains("female")) continue;
                    int score = v.getQuality();
                    if (v.isNetworkConnectionRequired()) score -= 1000;
                    if (n.contains("female")) score += 200;
                    if (n.contains("-dfc-") || n.contains("-ruf-") || n.contains("-ruc-")) score += 100;
                    if (score > bestScore) {
                        bestScore = score;
                        best = v;
                    }
                }
                if (best != null) tts.setVoice(best);
            } catch (Throwable ignored) {
            }
        }

        /** Голоса нет: текущая реплика пойдёт без звука, не дожидаясь таймаута. */
        private void silentNow() {
            pendingText = null;
            Stage s = speaker;
            if (s != null) s.ttsDriven = false;
        }

        private void route(final String id, final int kind, final int a, final int b) {
            UI.post(new Runnable() {
                public void run() {
                    Stage s = speaker;
                    if (s == null) return;
                    if (kind == 0) s.onVoiceStart(id);
                    else if (kind == 1) s.onVoiceRange(id, a, b);
                    else s.onVoiceDone(id);
                }
            });
        }

        /** true, если голос взялся озвучивать (синхронизация рта по нему). */
        boolean speak(String text, String id) {
            if (failed || tts == null) return false;
            String clean = text.replace("~", "").replace("«", "").replace("»", "");
            if (!ready) {
                pendingText = clean;
                pendingId = id;
                return true;
            }
            return doSpeak(clean, id);
        }

        private boolean doSpeak(String text, String id) {
            try {
                Bundle params = new Bundle();
                int r = tts.speak(text, TextToSpeech.QUEUE_FLUSH, params, id);
                return r == TextToSpeech.SUCCESS;
            } catch (Throwable t) {
                return false;
            }
        }

        void stop() {
            pendingText = null;
            try {
                if (tts != null && ready) tts.stop();
            } catch (Throwable ignored) {
            }
        }
    }

    // ------------------------------------------------------------------ модель (набор PNG)

    /**
     * Набор слоёв одного размера: body, eyes_open, eyes_closed, mouth0..mouth4 (минимум mouth0).
     * Описывается manifest.json: {"version":1,"body":"body.png","eyes_open":"...",
     * "eyes_closed":"...","mouths":["m0.png","m1.png",...]}.
     */
    static final class Pack {
        Bitmap body, eyesOpen, eyesClosed;
        Bitmap[] mouths;
        int version;

        static Pack load(File dir) {
            try {
                File mf = new File(dir, "manifest.json");
                if (!mf.isFile()) return null;
                JSONObject o = new JSONObject(new String(readAll(new FileInputStream(mf)), "UTF-8"));
                Pack p = new Pack();
                p.version = o.optInt("version", 0);
                p.body = bmp(dir, o.optString("body", ""));
                p.eyesOpen = bmp(dir, o.optString("eyes_open", ""));
                p.eyesClosed = bmp(dir, o.optString("eyes_closed", ""));
                JSONArray ms = o.optJSONArray("mouths");
                if (p.body == null || ms == null || ms.length() == 0) return null;
                List<Bitmap> list = new ArrayList<Bitmap>();
                for (int i = 0; i < ms.length() && i < M_COUNT; i++) {
                    Bitmap b = bmp(dir, ms.optString(i, ""));
                    if (b == null) return null;
                    list.add(b);
                }
                p.mouths = list.toArray(new Bitmap[0]);
                return p;
            } catch (Throwable t) {
                return null;
            }
        }

        private static Bitmap bmp(File dir, String name) {
            if (name == null || name.length() == 0 || !safeName(name)) return null;
            File f = new File(dir, name);
            return f.isFile() ? BitmapFactory.decodeFile(f.getPath()) : null;
        }

        /** Какой кадр рта соответствует виземе, если кадров меньше пяти. */
        Bitmap mouth(int viseme) {
            int n = mouths.length;
            int i;
            if (n >= M_COUNT) i = viseme;
            else if (n == 1) i = 0;
            else if (n == 2) i = viseme == M_CLOSED ? 0 : 1;
            else if (n == 3) i = viseme == M_CLOSED ? 0 : (viseme == M_SMALL || viseme == M_HALF ? 1 : 2);
            else i = viseme == M_HALF ? 1 : viseme;
            return mouths[Math.min(i, n - 1)];
        }
    }

    static boolean safeName(String n) {
        if (n.length() > 64 || !n.matches("[A-Za-z0-9_.\\-]+") || n.contains("..")) return false;
        String l = n.toLowerCase(Locale.ROOT);
        return l.endsWith(".png") || l.endsWith(".webp") || l.endsWith(".json");
    }

    static File modelDir(Context c) {
        File base = null;
        try {
            base = c.getExternalFilesDir("kitty");
        } catch (Throwable ignored) {
        }
        if (base == null) base = new File(c.getFilesDir(), "kitty");
        base.mkdirs();
        return base;
    }

    static byte[] readAll(InputStream in) throws Exception {
        try {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) {
                bo.write(buf, 0, n);
                if (bo.size() > 6 * 1024 * 1024) throw new Exception("too large");
            }
            return bo.toByteArray();
        } finally {
            in.close();
        }
    }

    // ------------------------------------------------------------------ обновление модели

    /** Проверяет репозиторий. force=true — по запросу пользователя, с сообщением о результате. */
    static void maybeUpdate(final Activity a, final boolean force) {
        final Context app = a.getApplicationContext();
        final SharedPreferences p = prefs(app);
        long last = p.getLong("upd_at", 0);
        if (!force && System.currentTimeMillis() - last < UPDATE_EVERY_MS) return;
        new Thread(new Runnable() {
            public void run() {
                String result;
                boolean changed = false;
                try {
                    changed = updateFrom(app, p.getString("url", DEFAULT_URL));
                    p.edit().putLong("upd_at", System.currentTimeMillis()).apply();
                    result = changed ? "updated" : "same";
                } catch (Throwable t) {
                    result = "error";
                }
                final String res = result;
                UI.post(new Runnable() {
                    public void run() {
                        try {
                            if ("updated".equals(res)) {
                                pack = Pack.load(modelDir(app));
                                Stage s = find(a);
                                if (s != null) {
                                    s.applySleep();
                                    s.cat.invalidate();
                                    event(a, "updated");
                                }
                            } else if (force) {
                                Stage s = find(a);
                                if (s != null) {
                                    s.speak("same".equals(res)
                                            ? "У меня самая свежая модель."
                                            : "Не смогла проверить обновление. Нужен интернет.");
                                }
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                });
            }
        }, "kitty-update").start();
    }

    /** Скачивает набор, если версия на сервере новее. true — модель заменена. */
    private static boolean updateFrom(Context app, String base) throws Exception {
        if (!base.startsWith("https://")) throw new Exception("https only");
        if (!base.endsWith("/")) base += "/";
        JSONObject remote = new JSONObject(new String(
                readAll(open(base + "manifest.json")), "UTF-8"));
        int rv = remote.optInt("version", 0);
        File dir = modelDir(app);
        Pack cur = pack != null ? pack : Pack.load(dir);
        if (cur != null && rv <= cur.version) return false;

        List<String> names = new ArrayList<String>();
        addName(names, remote.optString("body", ""));
        addName(names, remote.optString("eyes_open", ""));
        addName(names, remote.optString("eyes_closed", ""));
        JSONArray ms = remote.optJSONArray("mouths");
        if (ms != null) for (int i = 0; i < ms.length() && i < M_COUNT; i++) addName(names, ms.optString(i, ""));
        if (names.size() < 2 || names.size() > 12) throw new Exception("bad manifest");

        File tmp = new File(dir.getParentFile(), "kitty_tmp");
        deleteDir(tmp);
        tmp.mkdirs();
        for (String n : names) {
            byte[] data = readAll(open(base + n));
            FileOutputStream fo = new FileOutputStream(new File(tmp, n));
            try {
                fo.write(data);
            } finally {
                fo.close();
            }
        }
        FileOutputStream mo = new FileOutputStream(new File(tmp, "manifest.json"));
        try {
            mo.write(remote.toString().getBytes("UTF-8"));
        } finally {
            mo.close();
        }
        // проверка: набор должен читаться целиком, иначе старую модель не трогаем
        Pack test = Pack.load(tmp);
        if (test == null) {
            deleteDir(tmp);
            throw new Exception("bad pack");
        }
        File[] old = dir.listFiles();
        if (old != null) for (File f : old) f.delete();
        File[] fresh = tmp.listFiles();
        if (fresh != null) {
            for (File f : fresh) {
                if (!f.renameTo(new File(dir, f.getName()))) copy(f, new File(dir, f.getName()));
            }
        }
        deleteDir(tmp);
        return true;
    }

    private static void addName(List<String> l, String n) throws Exception {
        if (n == null || n.length() == 0) return;
        if (!safeName(n)) throw new Exception("bad name");
        if (!l.contains(n)) l.add(n);
    }

    private static InputStream open(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(8000);
        c.setReadTimeout(15000);
        c.setRequestProperty("User-Agent", "QemuEmulator-Kitty");
        if (c.getResponseCode() != 200) throw new Exception("http " + c.getResponseCode());
        return c.getInputStream();
    }

    private static void copy(File a, File b) throws Exception {
        FileOutputStream fo = new FileOutputStream(b);
        try {
            fo.write(readAll(new FileInputStream(a)));
        } finally {
            fo.close();
        }
    }

    private static void deleteDir(File d) {
        File[] fs = d.listFiles();
        if (fs != null) for (File f : fs) f.delete();
        d.delete();
    }

    // ------------------------------------------------------------------ рисование кошки

    static final class CatView extends View {
        boolean sleeping;
        float blink = 1f;
        private float openCur, widthCur = 0.5f, openTgt, widthTgt = 0.5f;
        private int visemeNow = M_CLOSED;
        private boolean speaking;
        private float t;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final RectF r = new RectF();
        private final Paint bmpPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);

        CatView(Context c) {
            super(c);
        }

        void setViseme(int v, boolean talk) {
            visemeNow = v;
            speaking = talk;
            openTgt = OPEN[v];
            widthTgt = WIDTH[v];
        }

        void step(long dtMs) {
            t += dtMs / 1000f;
            float k = speaking ? 0.55f : 0.35f;
            openCur += (openTgt - openCur) * k;
            widthCur += (widthTgt - widthCur) * k;
            invalidate();
        }

        private void oval(float l, float tp, float rt, float b, int color) {
            p.setStyle(Paint.Style.FILL);
            p.setColor(color);
            r.set(l, tp, rt, b);
            cvs.drawOval(r, p);
        }

        private void tri(float x1, float y1, float x2, float y2, float x3, float y3, int color) {
            path.reset();
            path.moveTo(x1, y1);
            path.lineTo(x2, y2);
            path.lineTo(x3, y3);
            path.close();
            p.setStyle(Paint.Style.FILL);
            p.setColor(color);
            p.setStrokeJoin(Paint.Join.ROUND);
            cvs.drawPath(path, p);
        }

        private Canvas cvs;

        @Override
        protected void onDraw(Canvas c) {
            cvs = c;
            Pack pk = pack;
            if (pk != null && !sleeping) drawPack(c, pk);
            else drawProcedural(c);
        }

        private void drawPack(Canvas c, Pack pk) {
            float bob = (float) Math.sin(t * 2f) * 0.012f * getHeight();
            c.save();
            c.translate(0, bob);
            RectF dst = new RectF(0, 0, getWidth(), getHeight());
            c.drawBitmap(pk.body, null, dst, bmpPaint);
            Bitmap eyes = blink < 0.5f && pk.eyesClosed != null ? pk.eyesClosed : pk.eyesOpen;
            if (eyes != null) c.drawBitmap(eyes, null, dst, bmpPaint);
            c.drawBitmap(pk.mouth(visemeNow), null, dst, bmpPaint);
            c.restore();
        }

        private void drawProcedural(Canvas c) {
            final int BODY = 0xFF8F6BFF, DARK = 0xFF6B47E0, BELLY = 0xFFE3D9FF, PINK = 0xFFFF9CC8;
            c.save();
            c.scale(getWidth() / 200f, getHeight() / 200f);
            float breathe = (float) Math.sin(t * 2.0f) * 1.2f;
            float talkBob = speaking ? (float) Math.sin(t * 11f) * 1.6f * openCur : 0f;

            // тень
            oval(52, 188, 148, 198, 0x33000000);

            // хвост
            float w = (float) Math.sin(t * 2.4f) * 9f;
            path.reset();
            path.moveTo(142, 172);
            path.cubicTo(186, 176, 192, 134 + w, 170, 114 + w);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeWidth(14f);
            p.setColor(DARK);
            c.drawPath(path, p);
            p.setStrokeCap(Paint.Cap.BUTT);

            c.save();
            c.translate(0, breathe * 0.5f);
            // тело и живот
            oval(58, 108, 152, 192, BODY);
            oval(78, 128, 132, 190, BELLY);
            oval(66, 180, 96, 198, DARK);
            oval(104, 180, 134, 198, DARK);
            c.restore();

            // голова
            c.save();
            c.translate(0, breathe + talkBob + (sleeping ? 6f : 0f));
            // уши
            tri(46, 66, 50, 12, 90, 44, BODY);
            tri(154, 66, 150, 12, 110, 44, BODY);
            tri(56, 56, 58, 26, 80, 46, PINK);
            tri(144, 56, 142, 26, 120, 46, PINK);
            // голова
            oval(36, 38, 164, 142, BODY);
            // полоски на лбу
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeWidth(4f);
            p.setColor(DARK);
            c.drawLine(100, 42, 100, 56, p);
            c.drawLine(88, 44, 90, 54, p);
            c.drawLine(112, 44, 110, 54, p);

            // глаза
            float lookX = (float) Math.sin(t * 0.7f) * 1.5f;
            float lookY = (float) Math.cos(t * 0.5f) * 1f;
            float ey = 88;
            for (int i = 0; i < 2; i++) {
                float ex = i == 0 ? 72 : 128;
                float b = Math.max(0.08f, blink);
                if (sleeping) {
                    p.setStyle(Paint.Style.STROKE);
                    p.setStrokeWidth(4f);
                    p.setColor(0xFF1B1035);
                    r.set(ex - 11, ey - 6, ex + 11, ey + 8);
                    c.drawArc(r, 0, 180, false, p);
                    continue;
                }
                oval(ex - 12, ey - 15 * b, ex + 12, ey + 15 * b, 0xFF1B1035);
                if (b > 0.3f) {
                    oval(ex - 8 + lookX, ey - 11 * b + lookY, ex + 8 + lookX, ey + 11 * b + lookY, 0xFFB58CFF);
                    oval(ex - 4 + lookX, ey - 7 * b + lookY, ex + 4 + lookX, ey + 7 * b + lookY, 0xFF1B1035);
                    oval(ex - 7 + lookX, ey - 9 * b + lookY, ex - 2 + lookX, ey - 4 * b + lookY, 0xFFFFFFFF);
                }
            }
            // румянец
            oval(48, 102, 68, 114, 0x55FF7AB8);
            oval(132, 102, 152, 114, 0x55FF7AB8);
            // нос
            tri(95, 100, 105, 100, 100, 107, PINK);

            // рот
            drawMouth(c);

            // усы
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(2f);
            p.setColor(0xCCFFFFFF);
            c.drawLine(62, 108, 36, 102, p);
            c.drawLine(62, 114, 36, 116, p);
            c.drawLine(138, 108, 164, 102, p);
            c.drawLine(138, 114, 164, 116, p);
            c.restore();

            if (sleeping) {
                p.setStyle(Paint.Style.FILL);
                p.setColor(0xFFEAF0FF);
                p.setTextSize(30f);
                c.drawText("z", 150, 40 + (float) Math.sin(t * 2f) * 3f, p);
                p.setTextSize(22f);
                c.drawText("z", 168, 24 + (float) Math.sin(t * 2f + 1f) * 3f, p);
            }
            c.restore();
        }

        private void drawMouth(Canvas c) {
            float cx = 100, top = 109;
            if (openCur < 0.06f) {
                // закрытый рот «ω»
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeCap(Paint.Cap.ROUND);
                p.setStrokeWidth(2.6f);
                p.setColor(0xFF4A1530);
                path.reset();
                path.moveTo(cx - 9, top + 1);
                path.quadTo(cx - 5, top + 9, cx, top + 2);
                path.quadTo(cx + 5, top + 9, cx + 9, top + 1);
                c.drawPath(path, p);
                return;
            }
            float h = 3f + openCur * 15f;
            float wd = 6f + widthCur * 14f;
            if (widthCur < 0.3f) wd = Math.min(wd, h * 0.9f + 4f);
            r.set(cx - wd / 2f, top, cx + wd / 2f, top + h);
            p.setStyle(Paint.Style.FILL);
            p.setColor(0xFF4A1530);
            c.drawOval(r, p);
            if (h > 9f) {
                c.save();
                c.clipRect(r);
                p.setColor(0xFFFF8FB6);
                r.set(cx - wd * 0.3f, top + h * 0.55f, cx + wd * 0.3f, top + h * 1.2f);
                c.drawOval(r, p);
                c.restore();
            }
        }
    }
}
