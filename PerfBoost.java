package com.qemuemu.boost;

import android.app.Activity;
import android.content.Context;
import android.os.Build;
import android.os.PerformanceHintManager;
import android.os.PowerManager;
import android.os.Process;
import android.view.WindowManager;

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
 * QemuEmulator: максимальный приоритет процесса эмулятора.
 * - экран не гаснет, CPU не засыпает (wake lock);
 * - все потоки получают повышенный приоритет, самые «горячие» (vCPU/TCG) получают максимальный;
 * - на Android 12+ горячие потоки регистрируются в ADPF hint session: система поднимает им частоту/большие ядра.
 * Любая ошибка проглатывается: на работу эмулятора модуль влиять не может.
 */
public final class PerfBoost {
    private static boolean started = false;

    private PerfBoost() {}

    public static void apply(Activity a) {
        transitions(a);
        try {
            a.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        } catch (Throwable ignored) {
        }
        try {
            start(a.getApplicationContext());
        } catch (Throwable ignored) {
        }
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

    private static synchronized void start(final Context ctx) {
        if (started) return;
        started = true;
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_DISPLAY);
        } catch (Throwable ignored) {
        }
        try {
            PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
            PowerManager.WakeLock wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "QemuEmulator:boost");
            wl.setReferenceCounted(false);
            wl.acquire(12L * 60L * 60L * 1000L);
        } catch (Throwable ignored) {
        }
        Thread t = new Thread(new Runnable() {
            public void run() {
                loop(ctx);
            }
        }, "qe-boost");
        t.setDaemon(true);
        t.start();
    }

    private static void loop(Context ctx) {
        Set<Integer> seen = new HashSet<Integer>();
        Hint hint = null;
        while (true) {
            try {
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
                        if (seen.add(tid)) {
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
                    if (session != null) {
                        try {
                            session.close();
                        } catch (Throwable ignored) {
                        }
                        session = null;
                    }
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
    }
}
