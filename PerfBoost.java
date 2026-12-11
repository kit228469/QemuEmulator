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
import android.os.Build;
import android.os.Debug;
import android.net.Uri;
import android.os.Environment;
import android.os.PerformanceHintManager;
import android.os.PowerManager;
import android.os.Process;
import android.system.Os;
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
import java.io.InputStreamReader;
import java.io.RandomAccessFile;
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
        setTmpDir(a);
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

    // ------------------------------------------- автоустановка Windows (аналог Easy Install)

    static final class EasyParams {
        int version;          // 0 = Windows 10, 1 = Windows 11, 2 = Windows 7/8
        boolean x64 = true;
        boolean ru = true;
        int edition;          // 0 = Pro, 1 = Home, 2 = свой ключ / номер образа
        String custom = "";
        String user = "user";
        String pass = "";
        String pc = "QEMU-PC";
        boolean optimize = true;
    }

    static final String KEY_PRO = "VK7JG-NPHTM-C97JM-9MPGT-3V66T";   // общедоступный ключ установки Pro (не активирует)
    static final String KEY_HOME = "YTMG3-N6DKC-DKB77-7M9GH-8HVX7";  // общедоступный ключ установки Home (не активирует)

    static String xmlEscape(String s) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '&': b.append("&amp;"); break;
                case '<': b.append("&lt;"); break;
                case '>': b.append("&gt;"); break;
                case '"': b.append("&quot;"); break;
                case '\'': b.append("&apos;"); break;
                default: b.append(c);
            }
        }
        return b.toString();
    }

    static String cleanName(String s, String def, int max) {
        if (s == null) return def;
        String t = s.trim().replaceAll("[\\\\/:*?\"<>|,;=\\[\\]+ ]", "");
        if (t.length() > max) t = t.substring(0, max);
        return t.length() == 0 ? def : t;
    }

    static String buildUnattend(EasyParams p) {
        String arch = p.x64 ? "amd64" : "x86";
        String lang = p.ru ? "ru-RU" : "en-US";
        String tz = p.ru ? "Russian Standard Time" : "UTC";
        boolean modern = p.version != 2;
        String attrs = " processorArchitecture=\"" + arch + "\" publicKeyToken=\"31bf3856ad364e35\""
                + " language=\"neutral\" versionScope=\"nonSxS\""
                + " xmlns:wcm=\"http://schemas.microsoft.com/WMIConfig/2002/State\""
                + " xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\"";

        String key = null;
        String index = null;
        String c = p.custom == null ? "" : p.custom.trim();
        if (c.indexOf('-') >= 0) {
            key = c;
        } else if (c.matches("\\d{1,2}")) {
            index = c;
        } else if (modern) {
            key = p.edition == 1 ? KEY_HOME : KEY_PRO;
        } else {
            index = "1";
        }
        String user = xmlEscape(cleanName(p.user, "user", 20));
        String pass = xmlEscape(p.pass == null ? "" : p.pass);
        String pc = xmlEscape(cleanName(p.pc, "QEMU-PC", 15));

        StringBuilder x = new StringBuilder();
        x.append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n");
        x.append("<unattend xmlns=\"urn:schemas-microsoft-com:unattend\">\n");

        // ---- windowsPE
        x.append("  <settings pass=\"windowsPE\">\n");
        x.append("    <component name=\"Microsoft-Windows-International-Core-WinPE\"").append(attrs).append(">\n");
        x.append("      <SetupUILanguage><UILanguage>").append(lang).append("</UILanguage></SetupUILanguage>\n");
        x.append("      <InputLocale>").append(lang).append("</InputLocale>\n");
        x.append("      <SystemLocale>").append(lang).append("</SystemLocale>\n");
        x.append("      <UILanguage>").append(lang).append("</UILanguage>\n");
        x.append("      <UserLocale>").append(lang).append("</UserLocale>\n");
        x.append("    </component>\n");
        x.append("    <component name=\"Microsoft-Windows-Setup\"").append(attrs).append(">\n");
        if (p.version == 1) {
            String[] bypass = {"BypassTPMCheck", "BypassSecureBootCheck", "BypassRAMCheck", "BypassCPUCheck", "BypassStorageCheck"};
            x.append("      <RunSynchronous>\n");
            for (int i = 0; i < bypass.length; i++) {
                x.append("        <RunSynchronousCommand wcm:action=\"add\"><Order>").append(i + 1)
                        .append("</Order><Path>reg add HKLM\\SYSTEM\\Setup\\LabConfig /v ").append(bypass[i])
                        .append(" /t REG_DWORD /d 1 /f</Path></RunSynchronousCommand>\n");
            }
            x.append("      </RunSynchronous>\n");
        }
        x.append("      <DiskConfiguration>\n");
        x.append("        <WillShowUI>OnError</WillShowUI>\n");
        x.append("        <Disk wcm:action=\"add\">\n");
        x.append("          <DiskID>0</DiskID>\n");
        x.append("          <WillWipeDisk>true</WillWipeDisk>\n");
        x.append("          <CreatePartitions>\n");
        x.append("            <CreatePartition wcm:action=\"add\"><Order>1</Order><Type>Primary</Type><Extend>true</Extend></CreatePartition>\n");
        x.append("          </CreatePartitions>\n");
        x.append("          <ModifyPartitions>\n");
        x.append("            <ModifyPartition wcm:action=\"add\"><Order>1</Order><PartitionID>1</PartitionID><Active>true</Active><Format>NTFS</Format><Label>Windows</Label><Letter>C</Letter></ModifyPartition>\n");
        x.append("          </ModifyPartitions>\n");
        x.append("        </Disk>\n");
        x.append("      </DiskConfiguration>\n");
        x.append("      <ImageInstall>\n");
        x.append("        <OSImage>\n");
        if (index != null) {
            x.append("          <InstallFrom><MetaData wcm:action=\"add\"><Key>/IMAGE/INDEX</Key><Value>").append(index)
                    .append("</Value></MetaData></InstallFrom>\n");
        }
        x.append("          <InstallTo><DiskID>0</DiskID><PartitionID>1</PartitionID></InstallTo>\n");
        x.append("          <WillShowUI>OnError</WillShowUI>\n");
        x.append("        </OSImage>\n");
        x.append("      </ImageInstall>\n");
        x.append("      <UserData>\n");
        x.append("        <AcceptEula>true</AcceptEula>\n");
        if (key != null) {
            x.append("        <ProductKey><Key>").append(xmlEscape(key)).append("</Key><WillShowUI>OnError</WillShowUI></ProductKey>\n");
        }
        x.append("      </UserData>\n");
        x.append("    </component>\n");
        x.append("  </settings>\n");

        // ---- specialize
        x.append("  <settings pass=\"specialize\">\n");
        x.append("    <component name=\"Microsoft-Windows-Shell-Setup\"").append(attrs).append(">\n");
        x.append("      <ComputerName>").append(pc).append("</ComputerName>\n");
        x.append("      <TimeZone>").append(tz).append("</TimeZone>\n");
        x.append("    </component>\n");
        x.append("  </settings>\n");

        // ---- oobeSystem
        x.append("  <settings pass=\"oobeSystem\">\n");
        x.append("    <component name=\"Microsoft-Windows-International-Core\"").append(attrs).append(">\n");
        x.append("      <InputLocale>").append(lang).append("</InputLocale>\n");
        x.append("      <SystemLocale>").append(lang).append("</SystemLocale>\n");
        x.append("      <UILanguage>").append(lang).append("</UILanguage>\n");
        x.append("      <UserLocale>").append(lang).append("</UserLocale>\n");
        x.append("    </component>\n");
        x.append("    <component name=\"Microsoft-Windows-Shell-Setup\"").append(attrs).append(">\n");
        x.append("      <OOBE>\n");
        x.append("        <HideEULAPage>true</HideEULAPage>\n");
        if (modern) {
            x.append("        <HideOEMRegistrationScreen>true</HideOEMRegistrationScreen>\n");
            x.append("        <HideOnlineAccountScreens>true</HideOnlineAccountScreens>\n");
            x.append("        <HideWirelessSetupInOOBE>true</HideWirelessSetupInOOBE>\n");
        }
        x.append("        <NetworkLocation>Home</NetworkLocation>\n");
        x.append("        <ProtectYourPC>3</ProtectYourPC>\n");
        x.append("        <SkipMachineOOBE>true</SkipMachineOOBE>\n");
        x.append("        <SkipUserOOBE>true</SkipUserOOBE>\n");
        x.append("      </OOBE>\n");
        x.append("      <UserAccounts>\n");
        x.append("        <LocalAccounts>\n");
        x.append("          <LocalAccount wcm:action=\"add\">\n");
        x.append("            <Name>").append(user).append("</Name>\n");
        x.append("            <Group>Administrators</Group>\n");
        x.append("            <Password><Value>").append(pass).append("</Value><PlainText>true</PlainText></Password>\n");
        x.append("          </LocalAccount>\n");
        x.append("        </LocalAccounts>\n");
        x.append("      </UserAccounts>\n");
        x.append("      <AutoLogon>\n");
        x.append("        <Enabled>true</Enabled>\n");
        x.append("        <LogonCount>1</LogonCount>\n");
        x.append("        <Username>").append(user).append("</Username>\n");
        x.append("        <Password><Value>").append(pass).append("</Value><PlainText>true</PlainText></Password>\n");
        x.append("      </AutoLogon>\n");
        x.append("      <TimeZone>").append(tz).append("</TimeZone>\n");
        if (p.optimize) {
            String[] cmds = {
                "powercfg /h off",
                "powercfg /change monitor-timeout-ac 0",
                "powercfg /change standby-timeout-ac 0",
                "sc config SysMain start= disabled",
                "sc config WSearch start= disabled",
                "reg add \"HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Explorer\\VisualEffects\" /v VisualFXSetting /t REG_DWORD /d 2 /f"};
            x.append("      <FirstLogonCommands>\n");
            for (int i = 0; i < cmds.length; i++) {
                x.append("        <SynchronousCommand wcm:action=\"add\"><Order>").append(i + 1)
                        .append("</Order><CommandLine>").append(xmlEscape(cmds[i]))
                        .append("</CommandLine></SynchronousCommand>\n");
            }
            x.append("      </FirstLogonCommands>\n");
        }
        x.append("    </component>\n");
        x.append("  </settings>\n");
        x.append("</unattend>\n");
        return x.toString();
    }

    // ----- минимальный ISO9660 + Joliet с одним файлом в корне

    private static void le32(byte[] b, int o, int v) {
        b[o] = (byte) v; b[o + 1] = (byte) (v >> 8); b[o + 2] = (byte) (v >> 16); b[o + 3] = (byte) (v >> 24);
    }

    private static void be32(byte[] b, int o, int v) {
        b[o] = (byte) (v >> 24); b[o + 1] = (byte) (v >> 16); b[o + 2] = (byte) (v >> 8); b[o + 3] = (byte) v;
    }

    private static void both32(byte[] b, int o, int v) {
        le32(b, o, v);
        be32(b, o + 4, v);
    }

    private static void both16(byte[] b, int o, int v) {
        b[o] = (byte) v; b[o + 1] = (byte) (v >> 8); b[o + 2] = (byte) (v >> 8); b[o + 3] = (byte) v;
    }

    private static void fill(byte[] b, int from, int to, int v) {
        for (int i = from; i < to; i++) b[i] = (byte) v;
    }

    private static void fillUcs(byte[] b, int from, int to) {
        for (int i = from; i < to; i++) b[i] = (byte) (((i - from) & 1) == 0 ? 0 : 0x20);
    }

    private static byte[] ucs2(String s) {
        byte[] o = new byte[s.length() * 2];
        for (int i = 0; i < s.length(); i++) {
            o[2 * i] = (byte) (s.charAt(i) >> 8);
            o[2 * i + 1] = (byte) s.charAt(i);
        }
        return o;
    }

    private static int dirRecord(byte[] b, int off, int extent, int size, int flags, byte[] name) {
        int len = 33 + name.length;
        if ((len & 1) == 1) len++;
        b[off] = (byte) len;
        b[off + 1] = 0;
        both32(b, off + 2, extent);
        both32(b, off + 10, size);
        b[off + 18] = 124; b[off + 19] = 1; b[off + 20] = 1; b[off + 21] = 0; b[off + 22] = 0; b[off + 23] = 0; b[off + 24] = 0;
        b[off + 25] = (byte) flags;
        b[off + 26] = 0;
        b[off + 27] = 0;
        both16(b, off + 28, 1);
        b[off + 32] = (byte) name.length;
        System.arraycopy(name, 0, b, off + 33, name.length);
        return len;
    }

    private static void volDescriptor(byte[] img, int sector, boolean joliet, int volSectors,
                                      int ptL, int ptM, int root) {
        int o = sector * 2048;
        byte[] sp = new byte[2048];
        sp[0] = (byte) (joliet ? 2 : 1);
        sp[1] = 'C'; sp[2] = 'D'; sp[3] = '0'; sp[4] = '0'; sp[5] = '1';
        sp[6] = 1;
        if (joliet) {
            fillUcs(sp, 8, 40);
            fillUcs(sp, 40, 72);
            byte[] vid = ucs2("QEMUUNATTEND");
            System.arraycopy(vid, 0, sp, 40, vid.length);
            sp[88] = 0x25; sp[89] = 0x2F; sp[90] = 0x45;
            fillUcs(sp, 190, 702);
            fillUcs(sp, 702, 813);
        } else {
            fill(sp, 8, 40, 0x20);
            fill(sp, 40, 72, 0x20);
            byte[] vid = "QEMUUNATTEND".getBytes();
            System.arraycopy(vid, 0, sp, 40, vid.length);
            fill(sp, 190, 813, 0x20);
        }
        both32(sp, 80, volSectors);
        both16(sp, 120, 1);
        both16(sp, 124, 1);
        both16(sp, 128, 2048);
        both32(sp, 132, 10);
        le32(sp, 140, ptL);
        be32(sp, 148, ptM);
        dirRecord(sp, 156, root, 2048, 2, new byte[] {0});
        String d0 = "2024010100000000";
        String dz = "0000000000000000";
        String[] dates = {d0, d0, dz, dz};
        for (int i = 0; i < 4; i++) {
            byte[] d = dates[i].getBytes();
            System.arraycopy(d, 0, sp, 813 + i * 17, 16);
            sp[813 + i * 17 + 16] = 0;
        }
        sp[881] = 1;
        System.arraycopy(sp, 0, img, o, 2048);
    }

    static byte[] buildIso(String isoName, String jolietName, byte[] data) {
        final int PVD = 16, SVD = 17, END = 18, PTL = 19, PTM = 20, JPTL = 21, JPTM = 22, ROOT = 23, JROOT = 24, FILE = 25;
        int fileSectors = Math.max(1, (data.length + 2047) / 2048);
        int total = FILE + fileSectors;
        byte[] img = new byte[total * 2048];

        volDescriptor(img, PVD, false, total, PTL, PTM, ROOT);
        volDescriptor(img, SVD, true, total, JPTL, JPTM, JROOT);
        int e = END * 2048;
        img[e] = (byte) 255; img[e + 1] = 'C'; img[e + 2] = 'D'; img[e + 3] = '0'; img[e + 4] = '0'; img[e + 5] = '1'; img[e + 6] = 1;

        // таблицы путей: единственная запись — корень
        int[] ptSectors = {PTL, JPTL};
        for (int i = 0; i < 2; i++) {
            int o = ptSectors[i] * 2048;
            img[o] = 1; img[o + 1] = 0;
            le32(img, o + 2, i == 0 ? ROOT : JROOT);
            img[o + 6] = 1; img[o + 7] = 0;
            img[o + 8] = 0; img[o + 9] = 0;
        }
        int[] ptmSectors = {PTM, JPTM};
        for (int i = 0; i < 2; i++) {
            int o = ptmSectors[i] * 2048;
            img[o] = 1; img[o + 1] = 0;
            be32(img, o + 2, i == 0 ? ROOT : JROOT);
            img[o + 6] = 0; img[o + 7] = 1;
            img[o + 8] = 0; img[o + 9] = 0;
        }

        // корневые каталоги
        for (int k = 0; k < 2; k++) {
            int rootSector = k == 0 ? ROOT : JROOT;
            int o = rootSector * 2048;
            int off = 0;
            off += dirRecord(img, o + off, rootSector, 2048, 2, new byte[] {0});
            off += dirRecord(img, o + off, rootSector, 2048, 2, new byte[] {1});
            byte[] nm = k == 0 ? isoName.getBytes() : ucs2(jolietName);
            dirRecord(img, o + off, FILE, data.length, 0, nm);
        }
        System.arraycopy(data, 0, img, FILE * 2048, data.length);
        return img;
    }

    static byte[] unattendIso(EasyParams p) {
        byte[] xml;
        try {
            xml = buildUnattend(p).getBytes("UTF-8");
        } catch (java.io.UnsupportedEncodingException e) {
            xml = buildUnattend(p).getBytes();
        }
        return buildIso("AUTOUNATTEND.XML;1", "autounattend.xml", xml);
    }

    static String easyArgs(String isoPath) {
        return "-device ahci,id=qeahci -drive if=none,id=qeunat,media=cdrom,readonly=on,file=" + isoPath
                + " -device ide-cd,drive=qeunat,bus=qeahci.0";
    }

    static String withEasy(String cur, String isoPath, boolean on) {
        String t = cur;
        int i = t.indexOf("-device ahci,id=qeahci -drive");
        while (i >= 0) {
            int endMark = t.indexOf("bus=qeahci.0", i);
            if (endMark < 0) break;
            t = (t.substring(0, i) + " " + t.substring(endMark + "bus=qeahci.0".length())).trim();
            i = t.indexOf("-device ahci,id=qeahci -drive");
        }
        t = t.replaceAll("\\s+", " ").trim();
        if (on) t = t.length() == 0 ? easyArgs(isoPath) : t + " " + easyArgs(isoPath);
        return t;
    }

    private static TextView label(Activity a, String text) {
        TextView t = new TextView(a);
        t.setText(text);
        t.setTextSize(13f);
        t.setPadding(0, 14, 0, 2);
        return t;
    }

    private static Spinner choice(Activity a, String[] items) {
        Spinner s = new Spinner(a);
        ArrayAdapter<String> ad = new ArrayAdapter<String>(a, android.R.layout.simple_spinner_item, items);
        ad.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        s.setAdapter(ad);
        return s;
    }

    private static EditText field(Activity a, String def, String hint) {
        EditText e = new EditText(a);
        e.setSingleLine(true);
        e.setText(def);
        e.setHint(hint);
        return e;
    }

    private static void showEasyInstall(final Activity a, final EditText extra) {
        try {
            final LinearLayout root = new LinearLayout(a);
            root.setOrientation(LinearLayout.VERTICAL);
            root.setPadding(36, 12, 36, 12);

            TextView intro = new TextView(a);
            intro.setText("Windows поставится сама, без вопросов. Нужен ISO-образ Windows (его вы подключаете сами) и пустой диск.");
            intro.setTextSize(13f);
            root.addView(intro);

            root.addView(label(a, "Версия Windows"));
            final Spinner sv = choice(a, new String[] {"Windows 10", "Windows 11", "Windows 7 / 8"});
            root.addView(sv);
            root.addView(label(a, "Разрядность образа"));
            final Spinner sa = choice(a, new String[] {"64 бит", "32 бита"});
            root.addView(sa);
            root.addView(label(a, "Язык"));
            final Spinner sl = choice(a, new String[] {"Русский", "English"});
            root.addView(sl);
            root.addView(label(a, "Редакция"));
            final Spinner se = choice(a, new String[] {"Pro", "Home", "Свой ключ или номер образа (поле ниже)"});
            root.addView(se);
            root.addView(label(a, "Свой ключ (XXXXX-XXXXX-…) или номер образа в ISO (1, 2, …) — необязательно"));
            final EditText ek = field(a, "", "пусто = общий ключ установки");
            root.addView(ek);
            root.addView(label(a, "Имя пользователя"));
            final EditText eu = field(a, "user", "user");
            root.addView(eu);
            root.addView(label(a, "Пароль (можно пустой)"));
            final EditText ep = field(a, "", "пусто = без пароля");
            root.addView(ep);
            root.addView(label(a, "Имя компьютера"));
            final EditText ec = field(a, "QEMU-PC", "QEMU-PC");
            root.addView(ec);
            final CheckBox co = new CheckBox(a);
            co.setText("Оптимизировать Windows для эмулятора (без гибернации, индексации и эффектов)");
            co.setChecked(true);
            root.addView(co);

            ScrollView sc = new ScrollView(a);
            sc.addView(root);

            new AlertDialog.Builder(a).setTitle("Автоустановка Windows").setView(sc)
                    .setPositiveButton("Подготовить", new DialogInterface.OnClickListener() {
                        public void onClick(DialogInterface d, int w) {
                            EasyParams p = new EasyParams();
                            p.version = sv.getSelectedItemPosition();
                            p.x64 = sa.getSelectedItemPosition() == 0;
                            p.ru = sl.getSelectedItemPosition() == 0;
                            p.edition = se.getSelectedItemPosition();
                            p.custom = ek.getText().toString();
                            p.user = eu.getText().toString();
                            p.pass = ep.getText().toString();
                            p.pc = ec.getText().toString();
                            p.optimize = co.isChecked();
                            prepareEasyInstall(a, extra, p);
                        }
                    })
                    .setNeutralButton("Убрать автоустановку", new DialogInterface.OnClickListener() {
                        public void onClick(DialogInterface d, int w) {
                            if (extra != null) extra.setText(withEasy(extra.getText().toString(), "", false));
                            Toast.makeText(a, "Автоустановка убрана из параметров", Toast.LENGTH_LONG).show();
                        }
                    })
                    .setNegativeButton("Отмена", null).show();
        } catch (Throwable ignored) {
        }
    }

    private static void prepareEasyInstall(Activity a, EditText extra, EasyParams p) {
        try {
            File dir = new File(a.getFilesDir(), "easyinstall");
            dir.mkdirs();
            File iso = new File(dir, "unattend.iso");
            FileOutputStream fo = new FileOutputStream(iso);
            try {
                fo.write(unattendIso(p));
            } finally {
                fo.close();
            }
            if (extra != null) {
                extra.setText(withEasy(extra.getText().toString(), iso.getAbsolutePath(), true));
            }
            int pos = p.version == 2 ? 2 : 1;
            String tune = tuneSettings(a, pos);
            String msg = "Файл ответов записан и подключён к машине как второй CD-диск.\n\n"
                    + (tune != null ? tune + "\n" : "")
                    + "Осталось 4 шага:\n"
                    + "1. «Сменные диски» → CDROM: выберите ISO Windows.\n"
                    + "2. «Диски» → создайте пустой диск (qcow2, от 40 ГБ) и назначьте его как HDA.\n"
                    + "3. «Загрузка» → Загружаться с: CD-ROM.\n"
                    + "4. Нажмите «Запуск» и ждите: установка пройдёт сама (30–90 минут). "
                    + "После установки нажмите «Автоустановка → Убрать», а загрузку верните на жёсткий диск.";
            new AlertDialog.Builder(a).setTitle("Автоустановка подготовлена").setMessage(msg)
                    .setPositiveButton("Понятно", null).show();
        } catch (Throwable t) {
            try {
                Toast.makeText(a, "Не удалось подготовить автоустановку", Toast.LENGTH_LONG).show();
            } catch (Throwable ignored) {
            }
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

    // ------------------------------------- запуск систем без установки (Live-режим)

    static String liveArgs(String isoPath) {
        return "-device ahci,id=qelive -drive if=none,id=qelive0,media=cdrom,readonly=on,file=" + isoPath
                + " -device ide-cd,drive=qelive0,bus=qelive.0,bootindex=0";
    }

    static boolean hasLive(String t) {
        return t.contains("-device ahci,id=qelive -drive");
    }

    /** Убирает/добавляет Live-образ и токен -snapshot («без сохранения изменений»). */
    static String withLive(String cur, String isoPath, boolean on, boolean snapshot) {
        String t = cur;
        int i = t.indexOf("-device ahci,id=qelive -drive");
        while (i >= 0) {
            int endMark = t.indexOf("bootindex=0", i);
            if (endMark < 0) break;
            t = (t.substring(0, i) + " " + t.substring(endMark + "bootindex=0".length())).trim();
            i = t.indexOf("-device ahci,id=qelive -drive");
        }
        StringBuilder b = new StringBuilder();
        for (String tok : t.split("\\s+")) {
            if (tok.length() == 0 || tok.equals("-snapshot")) continue;
            if (b.length() > 0) b.append(' ');
            b.append(tok);
        }
        t = b.toString();
        if (on) {
            t = t.length() == 0 ? liveArgs(isoPath) : t + " " + liveArgs(isoPath);
            if (snapshot) t = t + " -snapshot";
        }
        return t;
    }

    static boolean hasSnapshot(String t) {
        for (String tok : t.split("\\s+")) {
            if (tok.equals("-snapshot")) return true;
        }
        return false;
    }

    /** QEMU пишет временные файлы режима -snapshot в TMPDIR; на Android /tmp нет. */
    private static void setTmpDir(Activity a) {
        try {
            Os.setenv("TMPDIR", a.getCacheDir().getAbsolutePath(), true);
        } catch (Throwable ignored) {
        }
    }

    static String sizeText(long bytes) {
        if (bytes >= 1024L * 1024L * 1024L) return (bytes * 10 / (1024L * 1024L * 1024L)) / 10.0 + " ГБ";
        return (bytes / (1024L * 1024L)) + " МБ";
    }

    private static boolean isImage(String name) {
        String n = name.toLowerCase();
        return n.endsWith(".iso") || n.endsWith(".img");
    }

    interface PickCallback {
        void onPick(File f);
    }

    /** Простой выбор образа (.iso/.img) из памяти телефона. */
    private static void pickImage(final Activity a, File dir, final PickCallback cb) {
        try {
            File[] kids = dir.listFiles();
            final List<File> shown = new ArrayList<File>();
            final List<String> labels = new ArrayList<String>();
            File parent = dir.getParentFile();
            if (parent != null && parent.canRead()) {
                shown.add(parent);
                labels.add("↑ Вверх");
            }
            if (kids != null) {
                List<File> folders = new ArrayList<File>();
                List<File> files = new ArrayList<File>();
                for (File k : kids) {
                    if (k.getName().startsWith(".")) continue;
                    if (k.isDirectory()) folders.add(k);
                    else if (isImage(k.getName())) files.add(k);
                }
                Comparator<File> byName = new Comparator<File>() {
                    public int compare(File x, File y) {
                        return x.getName().compareToIgnoreCase(y.getName());
                    }
                };
                Collections.sort(folders, byName);
                Collections.sort(files, byName);
                for (File f : folders) {
                    shown.add(f);
                    labels.add("▸ " + f.getName());
                }
                for (File f : files) {
                    shown.add(f);
                    labels.add(f.getName() + "  (" + sizeText(f.length()) + ")");
                }
            }
            if (labels.isEmpty()) labels.add("(пусто или нет доступа)");
            String[] arr = labels.toArray(new String[0]);
            new AlertDialog.Builder(a).setTitle(dir.getAbsolutePath()).setItems(arr,
                    new DialogInterface.OnClickListener() {
                        public void onClick(DialogInterface d, int which) {
                            if (which >= shown.size()) return;
                            File f = shown.get(which);
                            if (f.isDirectory()) {
                                a.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                                        .putString("lastdir", f.getAbsolutePath()).apply();
                                pickImage(a, f, cb);
                            } else {
                                cb.onPick(f);
                            }
                        }
                    }).setNegativeButton("Отмена", null).show();
        } catch (Throwable ignored) {
        }
    }

    private static File startDir(Activity a) {
        try {
            String last = a.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("lastdir", null);
            if (last != null && new File(last).isDirectory()) return new File(last);
        } catch (Throwable ignored) {
        }
        try {
            File d = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
            if (d != null && d.isDirectory()) return d;
        } catch (Throwable ignored) {
        }
        return Environment.getExternalStorageDirectory();
    }

    static final String[] SITE_NAMES = {
            "Ubuntu (Live)", "Debian Live", "Linux Mint", "Alpine Linux (очень лёгкий)", "Tiny Core Linux (~20 МБ)",
            "Puppy Linux", "KolibriOS (~2 МБ)", "ReactOS (Windows-совместимая)", "FreeDOS", "Haiku", "Android-x86"};
    static final String[] SITE_URLS = {
            "https://ubuntu.com/download/desktop", "https://www.debian.org/CD/live/",
            "https://linuxmint.com/download.php", "https://alpinelinux.org/downloads/",
            "http://tinycorelinux.net/downloads.html", "https://puppylinux-woof-ce.github.io/",
            "https://kolibrios.org/en/", "https://reactos.org/download/", "https://www.freedos.org/download/",
            "https://www.haiku-os.org/get-haiku/", "https://www.android-x86.org/download"};

    private static void showSites(final Activity a) {
        try {
            new AlertDialog.Builder(a).setTitle("Где взять образы (официальные сайты)")
                    .setItems(SITE_NAMES, new DialogInterface.OnClickListener() {
                        public void onClick(DialogInterface d, int which) {
                            try {
                                a.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(SITE_URLS[which])));
                            } catch (Throwable t) {
                                Toast.makeText(a, "Не удалось открыть браузер", Toast.LENGTH_LONG).show();
                            }
                        }
                    }).setNegativeButton("Назад", null).show();
        } catch (Throwable ignored) {
        }
    }

    private static void showLive(final Activity a, final EditText extra) {
        try {
            final File[] chosen = new File[1];
            final LinearLayout root = new LinearLayout(a);
            root.setOrientation(LinearLayout.VERTICAL);
            root.setPadding(36, 12, 36, 12);

            String curText = extra != null ? extra.getText().toString() : "";
            TextView intro = new TextView(a);
            intro.setText("Система загрузится прямо с образа, как с флешки. Ничего не устанавливается, жёсткий диск не нужен."
                    + (hasLive(curText) ? "\n\nСейчас Live-образ уже подключён к этой машине." : ""));
            intro.setTextSize(13f);
            root.addView(intro);

            final TextView pickedLabel = label(a, "Образ не выбран");
            Button pick = new Button(a);
            pick.setText("Выбрать образ ISO / IMG…");
            pick.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    pickImage(a, startDir(a), new PickCallback() {
                        public void onPick(File f) {
                            chosen[0] = f;
                            pickedLabel.setText("Выбран: " + f.getName() + "  (" + sizeText(f.length()) + ")");
                        }
                    });
                }
            });
            root.addView(pick);
            root.addView(pickedLabel);

            root.addView(label(a, "Тип системы (подберёт параметры)"));
            final Spinner st = choice(a, new String[] {"Linux (Live)", "Windows PE / Live", "DOS / старые системы", "Другое"});
            root.addView(st);

            final CheckBox cs = new CheckBox(a);
            cs.setText("Не сохранять изменения на диск (режим «без следов», может не работать на некоторых устройствах)");
            cs.setChecked(hasSnapshot(curText));
            root.addView(cs);

            ScrollView sc = new ScrollView(a);
            sc.addView(root);

            new AlertDialog.Builder(a).setTitle("Запуск без установки").setView(sc)
                    .setPositiveButton("Подготовить запуск", new DialogInterface.OnClickListener() {
                        public void onClick(DialogInterface d, int w) {
                            if (chosen[0] == null) {
                                Toast.makeText(a, "Сначала выберите образ", Toast.LENGTH_LONG).show();
                                showLive(a, extra);
                                return;
                            }
                            int[] map = {5, 2, 4, 0};
                            prepareLive(a, extra, chosen[0], map[st.getSelectedItemPosition()], cs.isChecked());
                        }
                    })
                    .setNeutralButton("Убрать Live-образ", new DialogInterface.OnClickListener() {
                        public void onClick(DialogInterface d, int w) {
                            if (extra != null) extra.setText(withLive(extra.getText().toString(), "", false, false));
                            Toast.makeText(a, "Live-образ убран из параметров", Toast.LENGTH_LONG).show();
                        }
                    })
                    .setNegativeButton("Где взять образы", new DialogInterface.OnClickListener() {
                        public void onClick(DialogInterface d, int w) {
                            showSites(a);
                        }
                    }).show();
        } catch (Throwable ignored) {
        }
    }

    private static void prepareLive(Activity a, EditText extra, File image, int profile, boolean snapshot) {
        try {
            File dir = new File(a.getFilesDir(), "live");
            dir.mkdirs();
            File link = new File(dir, "live.iso");
            String useLink = link.getAbsolutePath();
            try {
                link.delete();
                Os.symlink(image.getAbsolutePath(), useLink);
            } catch (Throwable t) {
                // без символической ссылки годится только путь без пробелов и запятых
                String p = image.getAbsolutePath();
                if (p.indexOf(' ') >= 0 || p.indexOf(',') >= 0) {
                    Toast.makeText(a, "Путь к образу содержит пробелы или запятые: переименуйте файл или папку",
                            Toast.LENGTH_LONG).show();
                    return;
                }
                useLink = p;
            }
            if (extra != null) {
                extra.setText(withLive(extra.getText().toString(), useLink, true, snapshot));
            }
            String tune = profile > 0 ? tuneSettings(a, profile) : null;
            String msg = preflight(a, image) + "Образ «" + image.getName() + "» подключён и будет загружен первым.\n\n"
                    + (tune != null ? tune + "\n" : "")
                    + (snapshot ? "Режим «без следов»: всё, что система запишет, исчезнет после выключения.\n\n" : "")
                    + "Нажмите «Запуск». Жёсткий диск не нужен. Если приложение всё же попросит диск, "
                    + "выберите любой пустой.\n\nЧтобы вернуться к обычной работе, откройте это окно и нажмите «Убрать Live-образ».";
            new AlertDialog.Builder(a).setTitle("Live-запуск подготовлен").setMessage(msg)
                    .setPositiveButton("Понятно", null).show();
        } catch (Throwable t) {
            try {
                Toast.makeText(a, "Не удалось подготовить запуск", Toast.LENGTH_LONG).show();
            } catch (Throwable ignored) {
            }
        }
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

    /** Проверка образа и настроек перед Live-запуском: список вероятных причин «чёрного экрана». */
    static String preflight(Activity a, File image) {
        StringBuilder w = new StringBuilder();
        try {
            if (Build.VERSION.SDK_INT >= 30 && image.getAbsolutePath().startsWith("/storage")
                    && !Environment.isExternalStorageManager()) {
                w.append("• Нет «Доступа ко всем файлам»: QEMU не сможет открыть образ. Включите его (кнопка в «Дополнительно»).\n");
            }
            if (!image.canRead() || image.length() == 0) {
                w.append("• Образ не читается или пустой.\n");
            } else if (image.getName().toLowerCase().endsWith(".iso") && image.length() > 33000) {
                RandomAccessFile f = new RandomAccessFile(image, "r");
                try {
                    byte[] sig = new byte[5];
                    f.seek(32769);
                    f.readFully(sig);
                    if (!"CD001".equals(new String(sig))) {
                        w.append("• Файл не похож на ISO-образ (возможно, недокачан или повреждён).\n");
                    }
                } finally {
                    f.close();
                }
            }
        } catch (Throwable t) {
            w.append("• Не удалось проверить образ: ").append(t.getClass().getSimpleName()).append("\n");
        }
        String bios = selectedText(a, "biosval");
        if (MY_BIOS.equals(bios)) {
            w.append("• В списке BIOS выбран ваш BIOS напрямую: приложение подключит его как UEFI-флеш, и экран будет чёрным. Выберите его заново, чтобы он подключился через -bios.\n");
        }
        String vga = selectedText(a, "vgacfgval").toLowerCase();
        if (vga.contains("vmware") || vga.contains("qxl") || vga.contains("virtio")) {
            w.append("• Видеокарта «").append(selectedText(a, "vgacfgval"))
                    .append("»: для Live-систем надёжнее std или cirrus.\n");
        }
        return w.length() == 0 ? "" : "ВОЗМОЖНЫЕ ПРОБЛЕМЫ:\n" + w + "\n";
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
        int idEasy = findId(a, "qe_easy_btn");
        if (idEasy != 0) {
            View eb = a.findViewById(idEasy);
            if (eb instanceof Button) {
                eb.setOnClickListener(new View.OnClickListener() {
                    public void onClick(View v) {
                        showEasyInstall(a, extra);
                    }
                });
            }
        }
        int idLive = findId(a, "qe_live_btn");
        if (idLive != 0) {
            View lb = a.findViewById(idLive);
            if (lb instanceof Button) {
                lb.setOnClickListener(new View.OnClickListener() {
                    public void onClick(View v) {
                        showLive(a, extra);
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
