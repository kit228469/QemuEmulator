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
import android.content.DialogInterface;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Debug;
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
import android.widget.Spinner;
import android.widget.SpinnerAdapter;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.File;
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

    private static void autoTune(Activity a, int pos) {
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
            new AlertDialog.Builder(a).setTitle("Настройки подобраны").setMessage(msg)
                    .setPositiveButton("Готово", null).show();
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

    static List<String> biosOrder(List<String> cur) {
        List<String> out = new ArrayList<String>();
        for (String s : cur) {
            if (!MY_BIOS.equals(s)) out.add(s);
        }
        out.add(MY_BIOS);
        return out;
    }

    private static void fixBios(Spinner sp) {
        try {
            SpinnerAdapter ad = sp.getAdapter();
            if (ad == null || ad.getCount() == 0) return;
            int n = ad.getCount();
            if (MY_BIOS.equals(String.valueOf(ad.getItem(n - 1)))) return;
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
                bindProfile(a, (EditText) ev);
            }
            bindExtras(a, ev instanceof EditText ? (EditText) ev : null);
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
