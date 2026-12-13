package com.qemuemu.boost;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.LayoutTransition;
import android.animation.ObjectAnimator;
import android.animation.PropertyValuesHolder;
import android.app.Activity;
import android.app.ActivityManager;
import android.app.AlertDialog;
import android.content.Context;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.os.Build;
import android.os.Debug;
import android.os.Environment;
import android.os.PerformanceHintManager;
import android.os.PowerManager;
import android.os.Process;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.animation.AccelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.SpinnerAdapter;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.OutputStream;
import java.io.InputStreamReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * QemuEmulator: приоритет процесса, быстрая загрузка, анимации.
 * Любая ошибка внутри проглатывается: на работу эмулятора модуль влиять не может.
 */
public final class PerfBoost {
    /** Параметры QEMU для быстрой загрузки (добавляются в «Extra params» виртуальной машины). */
    static final String FAST = "-boot menu=off,strict=off -no-hpet";

    /** Профили производительности: подставляются в Extra params выбранной виртуальной машины. */
    static final String[] PROFILE_NAMES = {
            "Не выбран", "Windows 10 / 11", "Windows 7 / 8", "Windows XP / 2000",
            "Windows 98 / ME / DOS", "Linux"};
    static final String[] PROFILE_ARGS = {
            "",
            "-cpu max -no-hpet -tb-size 512 -rtc base=localtime,clock=host",
            "-cpu Nehalem -no-hpet -tb-size 256 -rtc base=localtime,clock=host",
            "-cpu pentium3 -no-hpet -tb-size 128 -rtc base=localtime,clock=host",
            "-cpu pentium2 -no-acpi -no-hpet -tb-size 64 -rtc base=localtime,clock=host",
            "-cpu max -no-hpet -tb-size 512 -rtc base=utc"};

    private static final String PREFS = "qemuemu_boost";
    private static final Object LOCK = new Object();
    private static volatile boolean enabled = false;
    private static Thread worker = null;
    private static PowerManager.WakeLock wakeLock = null;
    private static final Set<Integer> seen = new HashSet<Integer>();

    private PerfBoost() {}

    public static void apply(Activity a) {
        transitions(a);
        try {
            a.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        } catch (Throwable ignored) {
        }
        try {
            Context ctx = a.getApplicationContext();
            boolean on = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("boost", true);
            if (on) setBoost(ctx, true, false);
        } catch (Throwable ignored) {
        }
        panelsAndControls(a);
        kitty(a, "attach", null);
    }

    /** Помощница живёт в отдельном классе Kitty; вызываем через рефлексию, чтобы сбой в ней не задел остальное. */
    static void kitty(Activity a, String method, String arg) {
        try {
            Class<?> k = Class.forName("com.qemuemu.boost.Kitty");
            if (arg == null && "attach".equals(method)) {
                k.getMethod("attach", Activity.class).invoke(null, a);
            } else {
                k.getMethod(method, Activity.class, String.class).invoke(null, a, arg);
            }
        } catch (Throwable ignored) {
        }
    }

    // ---------------------------------------------------------------- приоритет

    static void setBoost(Context ctx, boolean on, boolean save) {
        try {
            if (save) {
                ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("boost", on).apply();
            }
        } catch (Throwable ignored) {
        }
        synchronized (LOCK) {
            if (on) {
                enabled = true;
                try {
                    Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_DISPLAY);
                } catch (Throwable ignored) {
                }
                try {
                    if (wakeLock == null) {
                        PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
                        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "QemuEmulator:boost");
                        wakeLock.setReferenceCounted(false);
                    }
                    wakeLock.acquire(12L * 60L * 60L * 1000L);
                } catch (Throwable ignored) {
                }
                if (worker == null || !worker.isAlive()) {
                    final Context c = ctx;
                    worker = new Thread(new Runnable() {
                        public void run() {
                            loop(c);
                        }
                    }, "qe-boost");
                    worker.setDaemon(true);
                    worker.start();
                }
            } else {
                enabled = false;
                try {
                    if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
                } catch (Throwable ignored) {
                }
                for (Integer tid : seen) {
                    try {
                        Process.setThreadPriority(tid.intValue(), 0);
                    } catch (Throwable ignored) {
                    }
                }
                seen.clear();
                try {
                    Process.setThreadPriority(Process.THREAD_PRIORITY_DEFAULT);
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static void loop(Context ctx) {
        Hint hint = null;
        while (true) {
            try {
                if (enabled) {
                    File[] tasks = new File("/proc/self/task").listFiles();
                    if (tasks != null) {
                        List<long[]> load = new ArrayList<long[]>();
                        for (File f : tasks) {
                            int tid;
                            try {
                                tid = Integer.parseInt(f.getName());
                            } catch (NumberFormatException e) {
                                continue;
                            }
                            boolean fresh;
                            synchronized (LOCK) {
                                fresh = seen.add(Integer.valueOf(tid));
                            }
                            if (fresh) {
                                try {
                                    Process.setThreadPriority(tid, -8);
                                } catch (Throwable ignored) {
                                }
                            }
                            load.add(new long[] {tid, readCpu(tid)});
                        }
                        Collections.sort(load, new Comparator<long[]>() {
                            public int compare(long[] x, long[] y) {
                                return x[1] == y[1] ? 0 : (x[1] < y[1] ? 1 : -1);
                            }
                        });
                        int n = Math.min(4, load.size());
                        int[] hot = new int[n];
                        for (int i = 0; i < n; i++) {
                            hot[i] = (int) load.get(i)[0];
                            try {
                                Process.setThreadPriority(hot[i], -19);
                            } catch (Throwable ignored) {
                            }
                        }
                        if (Build.VERSION.SDK_INT >= 31 && n > 0) {
                            if (hint == null) hint = new Hint();
                            hint.update(ctx, hot);
                        }
                    }
                } else if (hint != null) {
                    hint.close();
                    hint = null;
                }
            } catch (Throwable ignored) {
            }
            try {
                Thread.sleep(2000);
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    private static long readCpu(int tid) {
        BufferedReader r = null;
        try {
            r = new BufferedReader(new FileReader("/proc/self/task/" + tid + "/stat"));
            String s = r.readLine();
            if (s == null) return 0;
            int p = s.lastIndexOf(')');
            String[] f = s.substring(p + 2).split(" ");
            return Long.parseLong(f[11]) + Long.parseLong(f[12]);
        } catch (Throwable e) {
            return 0;
        } finally {
            if (r != null) {
                try {
                    r.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /** Только для Android 12+ (API 31). */
    private static final class Hint {
        private PerformanceHintManager.Session session;
        private int[] tids = new int[0];

        void update(Context ctx, int[] hot) {
            try {
                if (session == null || !Arrays.equals(tids, hot)) {
                    close();
                    PerformanceHintManager m =
                            (PerformanceHintManager) ctx.getSystemService(Context.PERFORMANCE_HINT_SERVICE);
                    if (m == null) return;
                    session = m.createHintSession(hot, 4000000L);
                    tids = hot.clone();
                }
                if (session != null) {
                    session.reportActualWorkDuration(12000000L);
                }
            } catch (Throwable ignored) {
            }
        }

        void close() {
            try {
                if (session != null) session.close();
            } catch (Throwable ignored) {
            }
            session = null;
        }
    }

    // ------------------------------------------------------- авто-настройка под устройство

    static int ramTargetMb(int pos, long totalMb, long availMb) {
        int base;
        switch (pos) {
            case 1: base = 3072; break;
            case 2: base = 2048; break;
            case 3: base = 1024; break;
            case 4: base = 256; break;
            default: base = 2048; break;
        }
        long cap1 = totalMb / 3;
        long cap2 = (long) (availMb * 0.7);
        long t = Math.min((long) base, Math.min(cap1, cap2));
        return (int) Math.max(t, 64L);
    }

    static int minRamMb(int pos) {
        switch (pos) {
            case 1: return 2048;
            case 2: return 1536;
            case 3: return 256;
            case 4: return 64;
            default: return 512;
        }
    }

    static int coresTarget(int pos, int deviceCores) {
        if (pos == 3 || pos == 4) return 1;
        return deviceCores >= 4 ? 2 : 1;
    }

    /** Наибольший пункт списка, не превышающий n; -1, если такого нет. */
    static int findNumberAtMost(SpinnerAdapter ad, int n) {
        int best = -1;
        int bestVal = -1;
        for (int i = 0; i < ad.getCount(); i++) {
            int v = leadingInt(String.valueOf(ad.getItem(i)));
            if (v >= 0 && v <= n && v > bestVal) {
                best = i;
                bestVal = v;
            }
        }
        return best;
    }

    private static String tuneSettings(Activity a, int pos) {
        try {
            ActivityManager am = (ActivityManager) a.getSystemService(Context.ACTIVITY_SERVICE);
            ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            long totalMb = mi.totalMem / (1024L * 1024L);
            long availMb = mi.availMem / (1024L * 1024L);
            int devCores = Runtime.getRuntime().availableProcessors();
            StringBuilder done = new StringBuilder();
            StringBuilder warn = new StringBuilder();

            // профиль (Extra params) и защита от BSOD
            Spinner prof = spinnerById(a, "qe_profile_val");
            if (prof != null && prof.getSelectedItemPosition() != pos) prof.setSelection(pos);

            int idM = findId(a, "enablemttcgval");
            View m = idM != 0 ? a.findViewById(idM) : null;
            if (m instanceof CheckBox) {
                if (((CheckBox) m).isChecked()) ((CheckBox) m).setChecked(false);
                done.append("• MTTCG выключен (стабильность Windows)\n");
            }

            int cores = coresTarget(pos, devCores);
            Spinner sc = spinnerById(a, "cpunumval");
            if (sc != null && sc.getAdapter() != null) {
                int idx = findNumberAtMost(sc.getAdapter(), cores);
                if (idx >= 0) {
                    sc.setSelection(idx);
                    done.append("• Ядер: ").append(leadingInt(String.valueOf(sc.getAdapter().getItem(idx)))).append("\n");
                }
            }

            int ram = ramTargetMb(pos, totalMb, availMb);
            Spinner sr = spinnerById(a, "rammemval");
            if (sr != null && sr.getAdapter() != null) {
                int idx = findNumberAtMost(sr.getAdapter(), ram);
                if (idx >= 0) {
                    int chosen = leadingInt(String.valueOf(sr.getAdapter().getItem(idx)));
                    sr.setSelection(idx);
                    done.append("• Память: ").append(chosen).append(" МБ\n");
                    if (chosen < minRamMb(pos)) {
                        warn.append("\nВНИМАНИЕ: для этой системы нужно не меньше ")
                                .append(minRamMb(pos)).append(" МБ, а устройству сейчас доступно ")
                                .append(availMb).append(" МБ. Закройте фоновые приложения или возьмите облегчённую сборку системы.");
                    }
                }
            }

            String msg = "Устройство: ядер " + devCores + ", ОЗУ " + totalMb + " МБ (свободно " + availMb + " МБ)\n"
                    + "Система: " + PROFILE_NAMES[pos] + "\n\n"
                    + (done.length() > 0 ? done.toString() : "Подходящих настроек не найдено\n")
                    + "• Параметры QEMU: профиль добавлен в Extra params\n" + warn;
            return msg;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void autoTune(Activity a, int pos) {
        String msg = tuneSettings(a, pos);
        if (msg == null) return;
        try {
            new AlertDialog.Builder(a).setTitle("Настройки подобраны").setMessage(msg)
                    .setPositiveButton("Готово", null).show();
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------ общая папка телефон <-> система

    static String shareArgs(String path, boolean rw) {
        return "-device ahci,id=qeahci2 -drive if=none,id=qeshare,format=raw,file=fat:" + (rw ? "rw:" : "") + path
                + " -device ide-hd,drive=qeshare,bus=qeahci2.0";
    }

    static boolean hasShare(String t) {
        return t.contains("-device ahci,id=qeahci2 -drive");
    }

    static boolean shareIsRw(String t) {
        return t.contains("file=fat:rw:");
    }

    static String withShare(String cur, String path, boolean on, boolean rw) {
        String t = cur;
        int i = t.indexOf("-device ahci,id=qeahci2 -drive");
        while (i >= 0) {
            int endMark = t.indexOf("bus=qeahci2.0", i);
            if (endMark < 0) break;
            t = (t.substring(0, i) + " " + t.substring(endMark + "bus=qeahci2.0".length())).trim();
            i = t.indexOf("-device ahci,id=qeahci2 -drive");
        }
        t = t.replaceAll("\\s+", " ").trim();
        if (on) t = t.length() == 0 ? shareArgs(path, rw) : t + " " + shareArgs(path, rw);
        return t;
    }

    /** Папка QemuEmulator/Share в памяти телефона (если нет доступа — каталог приложения). */
    private static File shareDir(Activity a) {
        try {
            File d = new File(Environment.getExternalStorageDirectory(), "QemuEmulator/Share");
            if ((d.isDirectory() || d.mkdirs()) && d.canWrite()) return d;
        } catch (Throwable ignored) {
        }
        try {
            File d = new File(a.getExternalFilesDir(null), "Share");
            if (d.isDirectory() || d.mkdirs()) return d;
        } catch (Throwable ignored) {
        }
        File d = new File(a.getFilesDir(), "Share");
        d.mkdirs();
        return d;
    }

    private static void bindShare(final Activity a, final EditText et) {
        int idS = findId(a, "qe_share_val");
        int idR = findId(a, "qe_sharerw_val");
        if (idS == 0 || et == null) return;
        View sv = a.findViewById(idS);
        View rv = idR != 0 ? a.findViewById(idR) : null;
        if (!(sv instanceof CheckBox)) return;
        final CheckBox cs = (CheckBox) sv;
        final CheckBox cr = rv instanceof CheckBox ? (CheckBox) rv : null;
        final boolean[] sync = {false};

        String t0 = et.getText().toString();
        sync[0] = true;
        cs.setChecked(hasShare(t0));
        if (cr != null && hasShare(t0)) cr.setChecked(shareIsRw(t0));
        sync[0] = false;

        final CompoundButton.OnCheckedChangeListener apply = new CompoundButton.OnCheckedChangeListener() {
            public void onCheckedChanged(CompoundButton b, boolean unused) {
                if (sync[0]) return;
                try {
                    String cur = et.getText().toString();
                    boolean on = cs.isChecked();
                    boolean rw = cr != null && cr.isChecked();
                    String path = shareDir(a).getAbsolutePath();
                    String next = withShare(cur, path, on, rw);
                    if (!next.equals(cur)) et.setText(next);
                    if (on && b == cs) {
                        Toast.makeText(a, "Общая папка: " + path
                                + "\nВ системе появится новый диск", Toast.LENGTH_LONG).show();
                    }
                } catch (Throwable ignored) {
                }
            }
        };
        cs.setOnCheckedChangeListener(apply);
        if (cr != null) cr.setOnCheckedChangeListener(apply);

        et.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            public void afterTextChanged(Editable e) {
                String t = e.toString();
                boolean has = hasShare(t);
                sync[0] = true;
                if (cs.isChecked() != has) cs.setChecked(has);
                if (cr != null && has && cr.isChecked() != shareIsRw(t)) cr.setChecked(shareIsRw(t));
                sync[0] = false;
            }
        });
    }

    // ------------------------------------------------------------------ диагностика

    static String selectedText(Activity a, String id) {
        try {
            Spinner s = spinnerById(a, id);
            if (s != null && s.getSelectedItem() != null) return String.valueOf(s.getSelectedItem());
        } catch (Throwable ignored) {
        }
        return "?";
    }

    private static String checkedText(Activity a, String id) {
        try {
            int i = findId(a, id);
            View v = i != 0 ? a.findViewById(i) : null;
            if (v instanceof CheckBox) return ((CheckBox) v).isChecked() ? "да" : "нет";
        } catch (Throwable ignored) {
        }
        return "?";
    }

    /** Сводка настроек машины для журнала и проверки. */
    static String settingsSummary(Activity a) {
        StringBuilder b = new StringBuilder();
        b.append("Android ").append(Build.VERSION.SDK_INT).append(", ").append(Build.MODEL).append("\n");
        b.append("BIOS: ").append(selectedText(a, "biosval")).append("\n");
        b.append("Видео: ").append(selectedText(a, "vgacfgval")).append("\n");
        b.append("Загрузка с: ").append(selectedText(a, "bootfromval")).append("\n");
        b.append("CD-ROM: ").append(selectedText(a, "cdromimgval")).append("\n");
        b.append("HDA: ").append(selectedText(a, "hdimgval")).append("\n");
        b.append("Ядер: ").append(selectedText(a, "cpunumval")).append(", память: ")
                .append(selectedText(a, "rammemval")).append(", MTTCG: ").append(checkedText(a, "enablemttcgval")).append("\n");
        try {
            int ie = findId(a, "extraparamsval");
            View ev = ie != 0 ? a.findViewById(ie) : null;
            if (ev instanceof EditText) b.append("Параметры QEMU: ").append(((EditText) ev).getText()).append("\n");
        } catch (Throwable ignored) {
        }
        return b.toString();
    }

    /** Последние строки журнала приложения (logcat своего процесса), только важное. */
    static String readLog(boolean importantOnly) {
        StringBuilder all = new StringBuilder();
        List<String> lines = new ArrayList<String>();
        try {
            java.lang.Process p = Runtime.getRuntime().exec(new String[] {"logcat", "-d", "-v", "time", "-t", "1500"});
            BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()));
            String s;
            while ((s = r.readLine()) != null) lines.add(s);
            r.close();
        } catch (Throwable t) {
            return "Не удалось прочитать журнал: " + t;
        }
        List<String> keep = new ArrayList<String>();
        for (String s : lines) {
            String l = s.toLowerCase();
            boolean hit = l.contains("limbo") || l.contains("qemu") || l.contains("vmexecutor") || l.contains("sdl")
                    || l.contains("error") || l.contains("fail") || l.contains("could not") || l.contains("invalid")
                    || l.contains("unknown") || l.contains("property") || l.contains("denied") || l.contains("fatal")
                    || l.contains("exception") || l.contains("no such") || l.contains("-device") || l.contains("-drive");
            if (hit) keep.add(s);
        }
        List<String> use = importantOnly && !keep.isEmpty() ? keep : lines;
        int from = Math.max(0, use.size() - (importantOnly ? 160 : 120));
        for (int i = from; i < use.size(); i++) all.append(use.get(i)).append('\n');
        return all.length() == 0 ? "(журнал пуст)" : all.toString();
    }

    private static void showLog(final Activity a) {
        try {
            final String text = "=== Настройки ===\n" + settingsSummary(a) + "\n=== Журнал ===\n" + readLog(true);
            TextView tv = new TextView(a);
            tv.setText(text);
            tv.setTextSize(10f);
            tv.setTypeface(Typeface.MONOSPACE);
            tv.setTextIsSelectable(true);
            tv.setPadding(24, 12, 24, 12);
            ScrollView sc = new ScrollView(a);
            sc.addView(tv);
            new AlertDialog.Builder(a).setTitle("Журнал эмулятора").setView(sc)
                    .setPositiveButton("Копировать", new DialogInterface.OnClickListener() {
                        public void onClick(DialogInterface d, int w) {
                            try {
                                ClipboardManager cm = (ClipboardManager) a.getSystemService(Context.CLIPBOARD_SERVICE);
                                cm.setPrimaryClip(ClipData.newPlainText("QemuEmulator log", text));
                                Toast.makeText(a, "Скопировано", Toast.LENGTH_LONG).show();
                            } catch (Throwable ignored) {
                            }
                        }
                    })
                    .setNeutralButton("Сохранить в файл", new DialogInterface.OnClickListener() {
                        public void onClick(DialogInterface d, int w) {
                            try {
                                File dir = new File(Environment.getExternalStorageDirectory(), "QemuEmulator");
                                dir.mkdirs();
                                File f = new File(dir, "qemu-log.txt");
                                FileOutputStream fo = new FileOutputStream(f);
                                try {
                                    fo.write(("=== Настройки ===\n" + settingsSummary(a) + "\n=== Журнал (всё) ===\n"
                                            + readLog(false)).getBytes("UTF-8"));
                                } finally {
                                    fo.close();
                                }
                                Toast.makeText(a, "Сохранено: " + f.getAbsolutePath(), Toast.LENGTH_LONG).show();
                            } catch (Throwable t) {
                                Toast.makeText(a, "Не удалось сохранить", Toast.LENGTH_LONG).show();
                            }
                        }
                    })
                    .setNegativeButton("Закрыть", null).show();
        } catch (Throwable ignored) {
        }
    }

    // ----------------------------------- очистка остатков удалённых режимов (Live, автоустановка)

    static boolean hasLegacy(String t) {
        return t.contains("-device ahci,id=qelive -drive") || t.contains("-device ahci,id=qeahci -drive");
    }

    static String stripLegacy(String cur) {
        String t = cur;
        String[][] blocks = {{"-device ahci,id=qelive -drive", "bootindex=0"}, {"-device ahci,id=qeahci -drive", "bus=qeahci.0"}};
        for (String[] bl : blocks) {
            int i = t.indexOf(bl[0]);
            while (i >= 0) {
                int end = t.indexOf(bl[1], i);
                if (end < 0) break;
                t = (t.substring(0, i) + " " + t.substring(end + bl[1].length())).trim();
                i = t.indexOf(bl[0]);
            }
        }
        StringBuilder b = new StringBuilder();
        for (String tok : t.split("\\s+")) {
            if (tok.length() == 0 || tok.equals("-snapshot")) continue;
            if (b.length() > 0) b.append(' ');
            b.append(tok);
        }
        return b.toString();
    }

    private static void bindCleanup(final EditText et) {
        if (et == null) return;
        String t0 = et.getText().toString();
        if (hasLegacy(t0)) et.setText(stripLegacy(t0));
        et.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            public void afterTextChanged(Editable e) {
                final String t = e.toString();
                if (hasLegacy(t)) {
                    et.post(new Runnable() {
                        public void run() {
                            String cur = et.getText().toString();
                            if (hasLegacy(cur)) et.setText(stripLegacy(cur));
                        }
                    });
                }
            }
        });
    }

    // ---------------------------------- управление запущенной машиной (как в VirtualBox / VMware)

    /** Одна команда QMP по unix-сокету cache/qmpsocket; возвращает строку ответа ({"return":...} или {"error":...}). */
    static String qmpRaw(File cacheDir, String command, int timeoutMs) throws IOException {
        LocalSocket s = new LocalSocket();
        try {
            s.connect(new LocalSocketAddress(new File(cacheDir, "qmpsocket").getAbsolutePath(),
                    LocalSocketAddress.Namespace.FILESYSTEM));
            s.setSoTimeout(timeoutMs);
            BufferedReader r = new BufferedReader(new InputStreamReader(s.getInputStream(), "UTF-8"));
            OutputStream o = s.getOutputStream();
            r.readLine();                                   // приветствие QEMU
            o.write("{\"execute\":\"qmp_capabilities\"}\n".getBytes("UTF-8"));
            o.flush();
            readQmpReply(r);
            o.write((command + "\n").getBytes("UTF-8"));
            o.flush();
            return readQmpReply(r);
        } finally {
            try {
                s.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private static String readQmpReply(BufferedReader r) throws IOException {
        String line;
        while ((line = r.readLine()) != null) {
            if (line.contains("\"return\"") || line.contains("\"error\"")) return line;
        }
        throw new IOException("QMP закрыл соединение");
    }

    static boolean qmpIsError(String reply) {
        return reply.contains("\"error\"");
    }

    /** Достаёт строку из {"return": "..."} или описание ошибки; раскрывает экранированные символы и юникод-коды. */
    static String qmpText(String reply) {
        String key = qmpIsError(reply) ? "\"desc\"" : "\"return\"";
        int k = reply.indexOf(key);
        if (k < 0) return "";
        int q = reply.indexOf('"', reply.indexOf(':', k) + 1);
        if (q < 0) return "";
        StringBuilder b = new StringBuilder();
        for (int i = q + 1; i < reply.length(); i++) {
            char c = reply.charAt(i);
            if (c == '"') break;
            if (c == '\\' && i + 1 < reply.length()) {
                char n = reply.charAt(++i);
                switch (n) {
                    case 'n': b.append('\n'); break;
                    case 't': b.append('\t'); break;
                    case 'r': break;
                    case 'u':
                        if (i + 4 < reply.length()) {
                            try {
                                b.append((char) Integer.parseInt(reply.substring(i + 1, i + 5), 16));
                            } catch (NumberFormatException e) {
                                // пропускаем
                            }
                            i += 4;
                        }
                        break;
                    default: b.append(n);
                }
            } else {
                b.append(c);
            }
        }
        return b.toString().trim();
    }

    static String hmpCommand(String line) {
        return "{\"execute\":\"human-monitor-command\",\"arguments\":{\"command-line\":\"" + line + "\"}}";
    }

    static String sendKeysCommand(String... qcodes) {
        StringBuilder b = new StringBuilder("{\"execute\":\"send-key\",\"arguments\":{\"keys\":[");
        for (int i = 0; i < qcodes.length; i++) {
            if (i > 0) b.append(',');
            b.append("{\"type\":\"qcode\",\"data\":\"").append(qcodes[i]).append("\"}");
        }
        return b.append("],\"hold-time\":120}}").toString();
    }

    static String cleanSnapName(String s) {
        String t = s == null ? "" : s.trim().replaceAll("[^A-Za-z0-9_-]", "");
        if (t.length() > 40) t = t.substring(0, 40);
        return t;
    }

    interface QmpDone {
        void done(boolean ok, String text);
    }

    /** Выполняет QMP-команду в фоне и возвращает результат в основном потоке. */
    static void qmpAsync(final Activity a, final String command, final int timeoutMs, final QmpDone cb) {
        new Thread(new Runnable() {
            public void run() {
                boolean ok;
                String text;
                try {
                    String reply = qmpRaw(a.getCacheDir(), command, timeoutMs);
                    ok = !qmpIsError(reply);
                    text = qmpText(reply);
                } catch (Throwable t) {
                    ok = false;
                    text = "Машина не запущена или канал управления занят";
                }
                final boolean fok = ok;
                final String ftext = text;
                a.runOnUiThread(new Runnable() {
                    public void run() {
                        try {
                            cb.done(fok, ftext);
                        } catch (Throwable ignored) {
                        }
                    }
                });
            }
        }, "qe-qmp").start();
    }

    private static void qmpToast(final Activity a, String command, final String okText) {
        qmpAsync(a, command, 8000, new QmpDone() {
            public void done(boolean ok, String text) {
                String msg = ok ? okText : (text.length() > 0 ? text : "Ошибка");
                Toast.makeText(a, msg, Toast.LENGTH_LONG).show();
                if (!ok) kitty(a, "event", "fail");
            }
        });
    }

    static final String[] KEY_NAMES = {"Ctrl+Alt+Del", "Win (меню «Пуск»)", "Alt+Tab", "Alt+F4",
            "Ctrl+Shift+Esc (диспетчер задач)", "Ctrl+Esc", "Print Screen", "Esc", "Tab",
            "F1", "F2", "F3", "F4", "F5", "F6", "F7", "F8", "F9", "F10", "F11", "F12"};
    static final String[][] KEY_CODES = {{"ctrl", "alt", "delete"}, {"meta_l"}, {"alt", "tab"}, {"alt", "f4"},
            {"ctrl", "shift", "esc"}, {"ctrl", "esc"}, {"print"}, {"esc"}, {"tab"},
            {"f1"}, {"f2"}, {"f3"}, {"f4"}, {"f5"}, {"f6"}, {"f7"}, {"f8"}, {"f9"}, {"f10"}, {"f11"}, {"f12"}};

    private static void showKeys(final Activity a) {
        try {
            new AlertDialog.Builder(a).setTitle("Отправить клавиши в систему").setItems(KEY_NAMES,
                    new DialogInterface.OnClickListener() {
                        public void onClick(DialogInterface d, int which) {
                            qmpToast(a, sendKeysCommand(KEY_CODES[which]), "Отправлено: " + KEY_NAMES[which]);
                        }
                    }).setNegativeButton("Назад", null).show();
        } catch (Throwable ignored) {
        }
    }

    static final String[] VM_MENU = {"Ctrl+Alt+Del", "Другие клавиши…", "Пауза", "Продолжить",
            "Перезагрузить (reset)", "Выключить через ACPI", "Снимки…"};

    static void showVmMenu(final Activity a) {
        try {
            new AlertDialog.Builder(a).setTitle("Управление машиной").setItems(VM_MENU,
                    new DialogInterface.OnClickListener() {
                        public void onClick(DialogInterface d, int which) {
                            switch (which) {
                                case 0: qmpToast(a, sendKeysCommand("ctrl", "alt", "delete"), "Отправлено: Ctrl+Alt+Del"); break;
                                case 1: showKeys(a); break;
                                case 2: qmpToast(a, "{\"execute\":\"stop\"}", "Машина на паузе"); break;
                                case 3: qmpToast(a, "{\"execute\":\"cont\"}", "Машина продолжает работу"); break;
                                case 4: qmpToast(a, "{\"execute\":\"system_reset\"}", "Машина перезагружается"); break;
                                case 5: qmpToast(a, "{\"execute\":\"system_powerdown\"}", "Отправлен сигнал выключения"); break;
                                default: showSnapshots(a); break;
                            }
                        }
                    }).setNegativeButton("Закрыть", null).show();
        } catch (Throwable ignored) {
        }
    }

    private static void snapAction(final Activity a, final String hmp, final String okText) {
        Toast.makeText(a, "Выполняется… (может занять минуту)", Toast.LENGTH_LONG).show();
        qmpAsync(a, hmpCommand(hmp), 300000, new QmpDone() {
            public void done(boolean ok, String text) {
                String msg = !ok ? text : (text.length() > 0 ? text : okText);
                Toast.makeText(a, msg, Toast.LENGTH_LONG).show();
                kitty(a, "event", ok ? "snapshot" : "fail");
                showSnapshots(a);
            }
        });
    }

    static void showSnapshots(final Activity a) {
        qmpAsync(a, hmpCommand("info snapshots"), 15000, new QmpDone() {
            public void done(boolean ok, String text) {
                try {
                    final EditText name = new EditText(a);
                    name.setSingleLine(true);
                    name.setText("snap1");
                    name.setHint("имя снимка (латиница, цифры, - _)");
                    TextView info = new TextView(a);
                    info.setText(ok ? text : "Не удалось получить список: " + text);
                    info.setTextSize(11f);
                    info.setTypeface(Typeface.MONOSPACE);
                    info.setTextIsSelectable(true);
                    TextView hint = new TextView(a);
                    hint.setText("Снимки работают на дисках qcow2. Во время создания и восстановления машина замирает.");
                    hint.setTextSize(11f);
                    LinearLayout root = new LinearLayout(a);
                    root.setOrientation(LinearLayout.VERTICAL);
                    root.setPadding(36, 12, 36, 12);
                    root.addView(info);
                    root.addView(name);
                    root.addView(hint);
                    ScrollView sc = new ScrollView(a);
                    sc.addView(root);
                    new AlertDialog.Builder(a).setTitle("Снимки машины").setView(sc)
                            .setPositiveButton("Создать", new DialogInterface.OnClickListener() {
                                public void onClick(DialogInterface d, int w) {
                                    String n = cleanSnapName(name.getText().toString());
                                    if (n.length() == 0) n = "snap" + (System.currentTimeMillis() / 1000L % 100000L);
                                    snapAction(a, "savevm " + n, "Снимок «" + n + "» создан");
                                }
                            })
                            .setNeutralButton("Восстановить", new DialogInterface.OnClickListener() {
                                public void onClick(DialogInterface d, int w) {
                                    String n = cleanSnapName(name.getText().toString());
                                    if (n.length() == 0) {
                                        Toast.makeText(a, "Введите имя снимка", Toast.LENGTH_LONG).show();
                                        return;
                                    }
                                    snapAction(a, "loadvm " + n, "Снимок «" + n + "» восстановлен");
                                }
                            })
                            .setNegativeButton("Удалить", new DialogInterface.OnClickListener() {
                                public void onClick(DialogInterface d, int w) {
                                    String n = cleanSnapName(name.getText().toString());
                                    if (n.length() == 0) {
                                        Toast.makeText(a, "Введите имя снимка", Toast.LENGTH_LONG).show();
                                        return;
                                    }
                                    snapAction(a, "delvm " + n, "Снимок «" + n + "» удалён");
                                }
                            }).show();
                } catch (Throwable ignored) {
                }
            }
        });
    }

    /** Кнопка «VM» в углу окна запущенной машины. */
    private static void attachVmButton(final Activity a) {
        try {
            String cn = a.getClass().getName();
            if (!(cn.contains("SDL") || cn.contains("VNC"))) return;
            if (!a.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("vmbtn", true)) return;
            View decor = a.getWindow().getDecorView();
            if (!(decor instanceof FrameLayout)) return;
            TextView b = new TextView(a);
            b.setText("☰ VM");
            b.setTextSize(12f);
            b.setTextColor(Color.WHITE);
            b.setBackgroundColor(0x88000000);
            b.setPadding(24, 12, 24, 12);
            b.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    showVmMenu(a);
                }
            });
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP | Gravity.END);
            lp.setMargins(0, 8, 8, 0);
            ((FrameLayout) decor).addView(b, lp);
        } catch (Throwable ignored) {
        }
    }

    private static void startWizard(final Activity a, EditText extra) {
        int pos = detectProfile(extra != null ? extra.getText().toString() : "");
        if (pos > 0) {
            autoTune(a, pos);
            return;
        }
        final String[] names = new String[PROFILE_NAMES.length - 1];
        for (int i = 1; i < PROFILE_NAMES.length; i++) names[i - 1] = PROFILE_NAMES[i];
        try {
            new AlertDialog.Builder(a).setTitle("Какую систему запускаем?")
                    .setItems(names, new DialogInterface.OnClickListener() {
                        public void onClick(DialogInterface d, int which) {
                            autoTune(a, which + 1);
                        }
                    }).show();
        } catch (Throwable ignored) {
        }
    }

    private static void bindExtras(final Activity a, final EditText extra) {
        int idBtn = findId(a, "qe_auto_btn");
        if (idBtn != 0) {
            View b = a.findViewById(idBtn);
            if (b instanceof Button) {
                b.setOnClickListener(new View.OnClickListener() {
                    public void onClick(View v) {
                        startWizard(a, extra);
                    }
                });
            }
        }
        int idLog = findId(a, "qe_log_btn");
        if (idLog != 0) {
            View gb = a.findViewById(idLog);
            if (gb instanceof Button) {
                gb.setOnClickListener(new View.OnClickListener() {
                    public void onClick(View v) {
                        showLog(a);
                    }
                });
            }
        }
        int idVm = findId(a, "qe_vm_btn");
        if (idVm != 0) {
            View vb = a.findViewById(idVm);
            if (vb instanceof Button) {
                vb.setOnClickListener(new View.OnClickListener() {
                    public void onClick(View v) {
                        showVmMenu(a);
                    }
                });
            }
        }
        int idVb = findId(a, "qe_vmbtn_val");
        if (idVb != 0) {
            View c = a.findViewById(idVb);
            if (c instanceof CheckBox) {
                final Context ctx2 = a.getApplicationContext();
                CheckBox cb2 = (CheckBox) c;
                cb2.setChecked(ctx2.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("vmbtn", true));
                cb2.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
                    public void onCheckedChanged(CompoundButton b, boolean on) {
                        ctx2.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("vmbtn", on).apply();
                    }
                });
            }
        }
        int idMon = findId(a, "qe_mon_val");
        if (idMon != 0) {
            View c = a.findViewById(idMon);
            if (c instanceof CheckBox) {
                final Context ctx = a.getApplicationContext();
                CheckBox cb = (CheckBox) c;
                cb.setChecked(ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("monitor", false));
                cb.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
                    public void onCheckedChanged(CompoundButton b, boolean on) {
                        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("monitor", on).apply();
                    }
                });
            }
        }
    }

    // ------------------------------------------------------ монитор производительности

    private static long[] readProc() {
        // {суммарные тики процесса, максимальные тики одного потока}
        long total = 0;
        long maxThread = 0;
        try {
            File[] tasks = new File("/proc/self/task").listFiles();
            if (tasks != null) {
                for (File f : tasks) {
                    int tid;
                    try {
                        tid = Integer.parseInt(f.getName());
                    } catch (NumberFormatException e) {
                        continue;
                    }
                    long c = readCpu(tid);
                    total += c;
                    if (c > maxThread) maxThread = c;
                }
            }
        } catch (Throwable ignored) {
        }
        return new long[] {total, maxThread};
    }

    static String thermalName(int s) {
        switch (s) {
            case 0: return "норма";
            case 1: return "тепло";
            case 2: return "умеренный нагрев";
            case 3: return "ПЕРЕГРЕВ";
            case 4: return "КРИТИЧЕСКИЙ ПЕРЕГРЕВ";
            default: return "аварийный нагрев";
        }
    }

    private static void attachMonitor(final Activity a) {
        try {
            String cn = a.getClass().getName();
            if (!(cn.contains("SDL") || cn.contains("VNC"))) return;
            final Context ctx = a.getApplicationContext();
            if (!ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("monitor", false)) return;
            View decor = a.getWindow().getDecorView();
            if (!(decor instanceof FrameLayout)) return;
            final TextView tv = new TextView(a);
            tv.setTypeface(Typeface.MONOSPACE);
            tv.setTextSize(11f);
            tv.setTextColor(Color.WHITE);
            tv.setBackgroundColor(0x99000000);
            tv.setPadding(12, 6, 12, 6);
            tv.setText("монитор…");
            ((FrameLayout) decor).addView(tv, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP | Gravity.START));
            final long[] prev = readProc();
            final long[] prevT = {System.nanoTime()};
            final int[] tick = {0};
            final String[] slow = {"", ""};
            final boolean[] warned = {false};
            tv.postDelayed(new Runnable() {
                public void run() {
                    try {
                        long now = System.nanoTime();
                        long[] cur = readProc();
                        double dt = (now - prevT[0]) / 1e9;
                        if (dt <= 0) dt = 1;
                        double cpu = (cur[0] - prev[0]) / (dt * 100.0) * 100.0;
                        double top = (cur[1] - prev[1]) / (dt * 100.0) * 100.0;
                        prev[0] = cur[0];
                        prev[1] = cur[1];
                        prevT[0] = now;
                        if (tick[0] % 3 == 0) {
                            Debug.MemoryInfo mi = new Debug.MemoryInfo();
                            Debug.getMemoryInfo(mi);
                            long mb = mi.getTotalPss() / 1024L;
                            String temp = "";
                            Intent bat = ctx.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
                            if (bat != null) {
                                temp = (bat.getIntExtra("temperature", 0) / 10.0) + " °C, ак. "
                                        + bat.getIntExtra("level", 0) + "%";
                            }
                            String th = "";
                            if (Build.VERSION.SDK_INT >= 29) {
                                PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
                                int st = pm.getCurrentThermalStatus();
                                th = thermalName(st);
                                if (st >= 3 && !warned[0]) {
                                    warned[0] = true;
                                    Toast.makeText(a, "Устройство перегрето: снизьте ядра/профиль или дайте остыть",
                                            Toast.LENGTH_LONG).show();
                                }
                                tv.setTextColor(st >= 3 ? Color.RED : Color.WHITE);
                            }
                            slow[0] = "RAM " + mb + " МБ";
                            slow[1] = temp + (th.length() > 0 ? " · " + th : "");
                        }
                        tick[0]++;
                        String hint = top > 85 ? "  ← упор в 1 ядро" : "";
                        tv.setText("CPU " + (int) cpu + "%  поток " + (int) top + "%" + hint + "\n"
                                + slow[0] + "\n" + slow[1]);
                    } catch (Throwable ignored) {
                    }
                    if (tv.isAttachedToWindow()) tv.postDelayed(this, 1000);
                }
            }, 1000);
        } catch (Throwable ignored) {
        }
    }

    // ---------------------------------------------------- переключатели в «Дополнительно»

    private static int findId(Activity a, String name) {
        return a.getResources().getIdentifier(name, "id", a.getPackageName());
    }

    static String addFast(String t) {
        if (t.contains(FAST)) return t;
        String s = t.trim();
        return s.length() == 0 ? FAST : s + " " + FAST;
    }

    static String removeFast(String t) {
        return t.replace(FAST, " ").replaceAll("\\s+", " ").trim();
    }

    // ------------------------------------------------ защита Windows от синего экрана (BSOD)

    static int leadingInt(String s) {
        if (s == null) return -1;
        int i = 0;
        while (i < s.length() && !Character.isDigit(s.charAt(i))) i++;
        int j = i;
        while (j < s.length() && Character.isDigit(s.charAt(j))) j++;
        if (j == i) return -1;
        try {
            return Integer.parseInt(s.substring(i, j));
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** Индекс пункта: ровно n (exact) либо наименьший пункт не меньше n. -1, если не найден. */
    static int findNumberIndex(SpinnerAdapter ad, int n, boolean exact) {
        int best = -1;
        int bestVal = Integer.MAX_VALUE;
        for (int i = 0; i < ad.getCount(); i++) {
            int v = leadingInt(String.valueOf(ad.getItem(i)));
            if (v < 0) continue;
            if (exact) {
                if (v == n) return i;
            } else if (v >= n && v < bestVal) {
                best = i;
                bestVal = v;
            }
        }
        return best;
    }

    private static Spinner spinnerById(Activity a, String name) {
        int id = findId(a, name);
        if (id == 0) return null;
        View v = a.findViewById(id);
        return v instanceof Spinner ? (Spinner) v : null;
    }

    /**
     * Windows в QEMU без KVM падает в BSOD (ATTEMPTED_WRITE_TO_READONLY_MEMORY и т.п.) из-за MTTCG
     * (x86-гость на ARM) и нехватки памяти. При выборе профиля Windows: MTTCG выкл., мало ядер, ОЗУ >= 2 ГБ.
     */
    private static void applySafety(Activity a, int pos) {
        if (pos < 1 || pos > 4) return;
        StringBuilder sb = new StringBuilder();
        try {
            int idM = findId(a, "enablemttcgval");
            View m = idM != 0 ? a.findViewById(idM) : null;
            if (m instanceof CheckBox && ((CheckBox) m).isChecked()) {
                ((CheckBox) m).setChecked(false);
                sb.append("MTTCG выключен");
            }
        } catch (Throwable ignored) {
        }
        try {
            int maxCores = pos <= 2 ? 2 : 1;
            Spinner sp = spinnerById(a, "cpunumval");
            if (sp != null && sp.getAdapter() != null) {
                int cur = leadingInt(String.valueOf(sp.getSelectedItem()));
                if (cur > maxCores) {
                    int idx = findNumberIndex(sp.getAdapter(), maxCores, true);
                    if (idx >= 0) {
                        sp.setSelection(idx);
                        if (sb.length() > 0) sb.append(", ");
                        sb.append("ядер: ").append(maxCores);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            if (pos <= 2) {
                Spinner sp = spinnerById(a, "rammemval");
                if (sp != null && sp.getAdapter() != null) {
                    int cur = leadingInt(String.valueOf(sp.getSelectedItem()));
                    if (cur >= 0 && cur < 2048) {
                        int idx = findNumberIndex(sp.getAdapter(), 2048, false);
                        if (idx >= 0) {
                            sp.setSelection(idx);
                            if (sb.length() > 0) sb.append(", ");
                            sb.append("память: ").append(leadingInt(String.valueOf(sp.getAdapter().getItem(idx)))).append(" МБ");
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        if (sb.length() > 0) {
            try {
                Toast.makeText(a, "Для Windows: " + sb, Toast.LENGTH_LONG).show();
            } catch (Throwable ignored) {
            }
        }
    }

    static int detectProfile(String t) {
        for (int i = 1; i < PROFILE_ARGS.length; i++) {
            if (t.contains(PROFILE_ARGS[i])) return i;
        }
        return 0;
    }

    static String withProfile(String cur, int pos) {
        String t = cur;
        for (int i = 1; i < PROFILE_ARGS.length; i++) {
            t = t.replace(PROFILE_ARGS[i], " ");
        }
        t = t.replaceAll("\\s+", " ").trim();
        if (pos > 0 && pos < PROFILE_ARGS.length) {
            t = t.length() == 0 ? PROFILE_ARGS[pos] : t + " " + PROFILE_ARGS[pos];
        }
        return t;
    }

    private static void bindProfile(final Activity a, final EditText et) {
        int id = findId(a, "qe_profile_val");
        if (id == 0) return;
        View v = a.findViewById(id);
        if (!(v instanceof Spinner)) return;
        final Spinner sp = (Spinner) v;
        String pkg = a.getPackageName();
        int item = a.getResources().getIdentifier("custom_spinner_item", "layout", pkg);
        int drop = a.getResources().getIdentifier("custom_spinner_dropdown_item", "layout", pkg);
        ArrayAdapter<String> ad = new ArrayAdapter<String>(a,
                item != 0 ? item : android.R.layout.simple_spinner_item, PROFILE_NAMES);
        ad.setDropDownViewResource(drop != 0 ? drop : android.R.layout.simple_spinner_dropdown_item);
        sp.setAdapter(ad);
        sp.setSelection(detectProfile(et.getText().toString()), false);
        sp.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            public void onItemSelected(AdapterView<?> parent, View view, int pos, long rowId) {
                String cur = et.getText().toString();
                if (detectProfile(cur) == pos) return;
                String next = withProfile(cur, pos);
                if (!next.equals(cur)) et.setText(next);
                applySafety(a, pos);
            }

            public void onNothingSelected(AdapterView<?> parent) {
            }
        });
        et.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            public void afterTextChanged(Editable e) {
                int idx = detectProfile(e.toString());
                if (sp.getSelectedItemPosition() != idx) sp.setSelection(idx, false);
            }
        });
    }

    /** Наш BIOS должен стоять в списке «BIOS» последним (после edk2-*.fd). */
    static final String MY_BIOS = "bios-qemuemulator-bootmenu.bin";

    /** Приложение подключает «чужие» BIOS как UEFI-флеш (pflash), SeaBIOS так не стартует. Поэтому свой BIOS даём через -bios. */
    static final String MYBIOS_ARGS = "-bios " + MY_BIOS;

    static boolean hasMyBios(String t) {
        return t.contains(MYBIOS_ARGS);
    }

    static String withMyBios(String cur, boolean on) {
        String t = cur.replace(MYBIOS_ARGS, " ").replaceAll("\\s+", " ").trim();
        if (on) t = t.length() == 0 ? MYBIOS_ARGS : t + " " + MYBIOS_ARGS;
        return t;
    }

    private static EditText extraField(Activity a) {
        int id = findId(a, "extraparamsval");
        View v = id != 0 ? a.findViewById(id) : null;
        return v instanceof EditText ? (EditText) v : null;
    }

    /** Перехватывает выбор нашего BIOS: Limbo видит обычное имя, а наш файл уходит в Extra params как -bios. */
    static final class BiosListener implements AdapterView.OnItemSelectedListener {
        final AdapterView.OnItemSelectedListener delegate;
        final Activity act;
        int lastGood = -1;

        BiosListener(AdapterView.OnItemSelectedListener delegate, Activity act) {
            this.delegate = delegate;
            this.act = act;
        }

        public void onItemSelected(AdapterView<?> parent, View view, int pos, long id) {
            String name = null;
            try {
                name = String.valueOf(parent.getItemAtPosition(pos));
            } catch (Throwable ignored) {
            }
            if (MY_BIOS.equals(name)) {
                handleMine(parent, pos);
                return;                      // Limbo этот пункт не получает никогда
            }
            lastGood = pos;
            if (delegate != null) delegate.onItemSelected(parent, view, pos, id);
        }

        private void handleMine(AdapterView<?> parent, int pos) {
            try {
                EditText et = extraField(act);
                if (et != null) et.setText(withMyBios(et.getText().toString(), true));
            } catch (Throwable ignored) {
            }
            int back = lastGood;
            try {
                if (back < 0 || back == pos) {
                    back = -1;
                    for (int i = 0; i < parent.getCount(); i++) {
                        if ("bios-256k.bin".equals(String.valueOf(parent.getItemAtPosition(i)))) {
                            back = i;
                            break;
                        }
                    }
                    if (back < 0) {
                        for (int i = 0; i < parent.getCount(); i++) {
                            String n = String.valueOf(parent.getItemAtPosition(i));
                            if (!n.equals(MY_BIOS) && !n.endsWith(".fd")) {
                                back = i;
                                break;
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
            try {
                Toast.makeText(act, "Ваш BIOS включён (через параметр -bios)", Toast.LENGTH_LONG).show();
            } catch (Throwable ignored) {
            }
            try {
                if (back >= 0 && back != pos) parent.setSelection(back);
            } catch (Throwable ignored) {
            }
        }

        public void onNothingSelected(AdapterView<?> parent) {
            if (delegate != null) delegate.onNothingSelected(parent);
        }
    }

    private static void wrapBiosListener(Activity a, Spinner sp) {
        try {
            AdapterView.OnItemSelectedListener cur = sp.getOnItemSelectedListener();
            if (cur instanceof BiosListener) return;
            BiosListener bl = new BiosListener(cur, a);
            Object sel = sp.getSelectedItem();
            if (sel != null && !MY_BIOS.equals(String.valueOf(sel))) bl.lastGood = sp.getSelectedItemPosition();
            sp.setOnItemSelectedListener(bl);
        } catch (Throwable ignored) {
        }
    }

    private static void bindMyBios(final Activity a, final EditText et) {
        int id = findId(a, "qe_mybios_val");
        if (id == 0 || et == null) return;
        View v = a.findViewById(id);
        if (!(v instanceof CheckBox)) return;
        final CheckBox cb = (CheckBox) v;
        final boolean[] sync = {true};
        cb.setChecked(hasMyBios(et.getText().toString()));
        sync[0] = false;
        cb.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            public void onCheckedChanged(CompoundButton b, boolean on) {
                if (sync[0]) return;
                String cur = et.getText().toString();
                String next = withMyBios(cur, on);
                if (!next.equals(cur)) et.setText(next);
            }
        });
        et.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            public void afterTextChanged(Editable e) {
                boolean has = hasMyBios(e.toString());
                if (cb.isChecked() != has) {
                    sync[0] = true;
                    cb.setChecked(has);
                    sync[0] = false;
                }
            }
        });
    }

    static List<String> biosOrder(List<String> cur) {
        List<String> out = new ArrayList<String>();
        for (String s : cur) {
            if (!MY_BIOS.equals(s)) out.add(s);
        }
        out.add(MY_BIOS);
        return out;
    }

    private static Activity actOf(Spinner sp) {
        android.content.Context c = sp.getContext();
        return c instanceof Activity ? (Activity) c : null;
    }

    private static void fixBios(Spinner sp) {
        try {
            SpinnerAdapter ad = sp.getAdapter();
            if (ad == null || ad.getCount() == 0) return;
            int n = ad.getCount();
            if (MY_BIOS.equals(String.valueOf(ad.getItem(n - 1)))) {
                wrapBiosListener(actOf(sp), sp);
                return;
            }
            List<String> cur = new ArrayList<String>();
            for (int i = 0; i < n; i++) {
                cur.add(String.valueOf(ad.getItem(i)));
            }
            Object sel = sp.getSelectedItem();
            String selName = sel == null ? null : String.valueOf(sel);
            List<String> items = biosOrder(cur);
            String pkg = sp.getContext().getPackageName();
            int item = sp.getContext().getResources().getIdentifier("custom_spinner_item", "layout", pkg);
            int drop = sp.getContext().getResources().getIdentifier("custom_spinner_dropdown_item", "layout", pkg);
            ArrayAdapter<String> na = new ArrayAdapter<String>(sp.getContext(),
                    item != 0 ? item : android.R.layout.simple_spinner_item, items);
            na.setDropDownViewResource(drop != 0 ? drop : android.R.layout.simple_spinner_dropdown_item);
            sp.setAdapter(na);
            if (selName != null) {
                int idx = items.indexOf(selName);
                if (idx >= 0) sp.setSelection(idx, false);
            }
            wrapBiosListener(actOf(sp), sp);
        } catch (Throwable ignored) {
        }
    }

    private static void keepBiosLast(final Activity a) {
        int id = findId(a, "biosval");
        if (id == 0) return;
        View v = a.findViewById(id);
        if (!(v instanceof Spinner)) return;
        final Spinner sp = (Spinner) v;
        sp.post(new Runnable() {
            public void run() {
                fixBios(sp);
                if (sp.isAttachedToWindow()) sp.postDelayed(this, 1500);
            }
        });
    }

    private static void bindControls(final Activity a) {
        try {
            keepBiosLast(a);
        } catch (Throwable ignored) {
        }
        // 1. максимальный приоритет (общий для приложения)
        int idBoost = findId(a, "qe_boost_val");
        if (idBoost != 0) {
            View v = a.findViewById(idBoost);
            if (v instanceof CheckBox) {
                CheckBox cb = (CheckBox) v;
                cb.setChecked(enabled);
                final Context ctx = a.getApplicationContext();
                cb.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
                    public void onCheckedChanged(CompoundButton b, boolean on) {
                        setBoost(ctx, on, true);
                    }
                });
            }
        }
        // 2. быстрая загрузка (для выбранной виртуальной машины: правит поле Extra params)
        int idFast = findId(a, "qe_fast_val");
        int idExtra = findId(a, "extraparamsval");
        if (idExtra != 0) {
            View fv = idFast != 0 ? a.findViewById(idFast) : null;
            View ev = a.findViewById(idExtra);
            if (ev instanceof EditText) {
                bindCleanup((EditText) ev);
                bindProfile(a, (EditText) ev);
            }
            bindExtras(a, ev instanceof EditText ? (EditText) ev : null);
            if (ev instanceof EditText) {
                bindShare(a, (EditText) ev);
                bindMyBios(a, (EditText) ev);
            }
            if (fv instanceof CheckBox && ev instanceof EditText) {
                final CheckBox fc = (CheckBox) fv;
                final EditText et = (EditText) ev;
                final boolean[] sync = {false};
                sync[0] = true;
                fc.setChecked(et.getText().toString().contains(FAST));
                sync[0] = false;
                fc.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
                    public void onCheckedChanged(CompoundButton b, boolean on) {
                        if (sync[0]) return;
                        String cur = et.getText().toString();
                        String next = on ? addFast(cur) : removeFast(cur);
                        if (!next.equals(cur)) et.setText(next);
                    }
                });
                et.addTextChangedListener(new TextWatcher() {
                    public void beforeTextChanged(CharSequence s, int start, int count, int after) {
                    }

                    public void onTextChanged(CharSequence s, int start, int before, int count) {
                    }

                    public void afterTextChanged(Editable e) {
                        boolean has = e.toString().contains(FAST);
                        if (fc.isChecked() != has) {
                            sync[0] = true;
                            fc.setChecked(has);
                            sync[0] = false;
                        }
                    }
                });
            }
        }
    }

    // ---------------------------------------------------------------- анимации

    private static void panelsAndControls(final Activity a) {
        try {
            final View decor = a.getWindow().getDecorView();
            final float d = a.getResources().getDisplayMetrics().density;
            decor.post(new Runnable() {
                public void run() {
                    try {
                        walk(decor, d);
                    } catch (Throwable ignored) {
                    }
                    try {
                        bindControls(a);
                    } catch (Throwable ignored) {
                    }
                    attachMonitor(a);
                    attachVmButton(a);
                }
            });
        } catch (Throwable ignored) {
        }
    }

    private static void walk(View v, float d) {
        if (!(v instanceof ViewGroup)) return;
        ViewGroup g = (ViewGroup) v;
        if (g.getLayoutTransition() != null) {
            g.setLayoutTransition(makeTransition(d));
        }
        for (int i = 0; i < g.getChildCount(); i++) {
            walk(g.getChildAt(i), d);
        }
    }

    private static LayoutTransition makeTransition(float d) {
        LayoutTransition lt = new LayoutTransition();
        lt.enableTransitionType(LayoutTransition.CHANGING);

        int[] types = {LayoutTransition.APPEARING, LayoutTransition.DISAPPEARING,
                LayoutTransition.CHANGE_APPEARING, LayoutTransition.CHANGE_DISAPPEARING,
                LayoutTransition.CHANGING};
        for (int t : types) {
            lt.setStartDelay(t, 0);
        }
        lt.setDuration(LayoutTransition.APPEARING, 380);
        lt.setDuration(LayoutTransition.DISAPPEARING, 220);
        lt.setDuration(LayoutTransition.CHANGE_APPEARING, 400);
        lt.setDuration(LayoutTransition.CHANGE_DISAPPEARING, 320);
        lt.setDuration(LayoutTransition.CHANGING, 400);
        lt.setInterpolator(LayoutTransition.APPEARING, new DecelerateInterpolator(1.8f));
        lt.setInterpolator(LayoutTransition.DISAPPEARING, new AccelerateInterpolator(1.4f));
        lt.setInterpolator(LayoutTransition.CHANGE_APPEARING, new OvershootInterpolator(0.7f));
        lt.setInterpolator(LayoutTransition.CHANGE_DISAPPEARING, new DecelerateInterpolator(1.6f));
        lt.setInterpolator(LayoutTransition.CHANGING, new OvershootInterpolator(0.7f));

        ObjectAnimator in = ObjectAnimator.ofPropertyValuesHolder((Object) null,
                PropertyValuesHolder.ofFloat("alpha", 0f, 1f),
                PropertyValuesHolder.ofFloat("translationY", -26f * d, 0f));
        lt.setAnimator(LayoutTransition.APPEARING, in);

        ObjectAnimator out = ObjectAnimator.ofPropertyValuesHolder((Object) null,
                PropertyValuesHolder.ofFloat("alpha", 1f, 0f),
                PropertyValuesHolder.ofFloat("translationY", 0f, -16f * d));
        out.addListener(new AnimatorListenerAdapter() {
            public void onAnimationEnd(Animator animation) {
                try {
                    Object tg = ((ObjectAnimator) animation).getTarget();
                    if (tg instanceof View) {
                        ((View) tg).setTranslationY(0f);
                        ((View) tg).setAlpha(1f);
                    }
                } catch (Throwable ignored) {
                }
            }
        });
        lt.setAnimator(LayoutTransition.DISAPPEARING, out);
        return lt;
    }

    /** Плавные переходы между экранами (ресурсы qe_act_* добавляет патчер). */
    private static void transitions(Activity a) {
        try {
            String pkg = a.getPackageName();
            int in = a.getResources().getIdentifier("qe_act_enter", "anim", pkg);
            int out = a.getResources().getIdentifier("qe_act_exit", "anim", pkg);
            int bin = a.getResources().getIdentifier("qe_act_back_enter", "anim", pkg);
            int bout = a.getResources().getIdentifier("qe_act_back_exit", "anim", pkg);
            if (in == 0 || out == 0) return;
            if (Build.VERSION.SDK_INT >= 34) {
                a.overrideActivityTransition(Activity.OVERRIDE_TRANSITION_OPEN, in, out);
                if (bin != 0 && bout != 0) {
                    a.overrideActivityTransition(Activity.OVERRIDE_TRANSITION_CLOSE, bin, bout);
                }
            } else {
                a.overridePendingTransition(in, out);
            }
        } catch (Throwable ignored) {
        }
    }
}
