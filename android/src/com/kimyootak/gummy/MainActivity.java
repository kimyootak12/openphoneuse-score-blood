package com.kimyootak.gummy;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputType;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * gummy's window: type a task, press start, and the Blood brain drives the phone through
 * GummyAccessibilityService. The OpenPhoneUse score demo buttons stay at the bottom.
 */
public class MainActivity extends Activity {
    private static final String DEFAULT_BASE = "https://api.openuncensored.com/v1";
    private static final String DEFAULT_MODEL = "deepseek-rsi";

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());

    private EditText task;
    private EditText base;
    private EditText model;
    private EditText key;
    private TextView status;
    private TextView logView;
    private TextView a11yStatus;
    private TextView output;
    private File demoDir;
    private File packetsDir;
    private long lastSeenStamp = -1L;

    private final Runnable poll = new Runnable() {
        public void run() {
            AgentRunner r = AgentRunner.get();
            AgentRunner fresh = r;
            String log = fresh.getLog();
            if (log.length() > 16000) {
                log = log.substring(log.length() - 16000);
            }
            if (!log.contentEquals(logView.getText())) {
                logView.setText(log);
            }
            status.setText(fresh.getPhase().equals("idle") ? "준비됨" : fresh.getStatus());
            if (fresh.isRunning()) {
                hideKeyboard();
            }
            main.postDelayed(this, 500);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        demoDir = new File(getFilesDir(), "demo");
        packetsDir = new File(getFilesDir(), "packets");

        SharedPreferences prefs = getSharedPreferences("gummy", Context.MODE_PRIVATE);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(12);
        root.setPadding(pad, pad, pad, pad);

        root.addView(label("gummy", 24, true, null));
        root.addView(label("Blood로 다시 쓴 OpenPhoneUse. 폰 화면을 보고 탭·입력·스크롤을 하고, "
                + "OpenAI 호환 서버(기본: Open Uncensored)의 모델이 판단해요.", 12, false, null));

        a11yStatus = label("", 12, true, null);
        root.addView(a11yStatus);
        root.addView(button("접근성 설정 열기", new Runnable() {
            public void run() {
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            }
        }));

        task = field("할 일 (예: 유튜브 열어서 구독 목록 보여줘)", false);
        root.addView(task);
        base = field(DEFAULT_BASE, false);
        base.setText(prefs.getString("base", DEFAULT_BASE));
        root.addView(base);
        model = field("모델", false);
        model.setText(prefs.getString("model", DEFAULT_MODEL));
        root.addView(model);
        key = field("API 키", true);
        key.setText(prefs.getString("key", ""));
        root.addView(key);

        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        Button startBtn = button("시작", new Runnable() {
            public void run() {
                startTask();
            }
        });
        buttons.addView(startBtn, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        buttons.addView(button("중지", new Runnable() {
            public void run() {
                AgentRunner.get().stop();
            }
        }), new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(buttons);

        status = label("준비됨", 13, true, null);
        root.addView(status);

        logView = label("", 11, false, Typeface.MONOSPACE);
        logView.setTextIsSelectable(true);
        ScrollView logScroll = new ScrollView(this);
        logScroll.addView(logView);
        LinearLayout.LayoutParams lp =
                new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        lp.topMargin = dp(6);
        root.addView(logScroll, lp);

        root.addView(label("Blood score 데모 (bench/score.py 이식)", 12, true, null));
        LinearLayout scoreButtons = new LinearLayout(this);
        scoreButtons.setOrientation(LinearLayout.HORIZONTAL);
        scoreButtons.addView(button("Report", new Runnable() {
            public void run() {
                report(false);
            }
        }), new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        scoreButtons.addView(button("+judge", new Runnable() {
            public void run() {
                report(true);
            }
        }), new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        scoreButtons.addView(button("Packets", new Runnable() {
            public void run() {
                packets();
            }
        }), new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(scoreButtons);
        output = label("", 10, false, Typeface.MONOSPACE);
        output.setTextIsSelectable(true);
        ScrollView scoreScroll = new ScrollView(this);
        scoreScroll.addView(output);
        root.addView(scoreScroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(90)));

        ScrollView page = new ScrollView(this);
        page.addView(root);
        setContentView(page);
        refreshA11y();
        applyIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        applyIntent(intent);
    }

    /** Lets adb or a shortcut fill the form: --es task ... --es key ... --ez start true */
    private void applyIntent(Intent it) {
        if (it == null) {
            return;
        }
        String t = it.getStringExtra("task");
        if (t == null) {
            t = it.getStringExtra("goal");
        }
        if (t != null) {
            task.setText(t);
        }
        String b = it.getStringExtra("base");
        if (b != null) {
            base.setText(b);
        }
        String m = it.getStringExtra("model");
        if (m != null) {
            model.setText(m);
        }
        String k = it.getStringExtra("key");
        if (k != null) {
            key.setText(k);
        }
        if (it.getBooleanExtra("start", false)) {
            main.postDelayed(new Runnable() {
                public void run() {
                    startTask();
                }
            }, 400L);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshA11y();
        main.post(poll);
    }

    @Override
    protected void onPause() {
        super.onPause();
        main.removeCallbacks(poll);
    }

    private void refreshA11y() {
        boolean on = a11yOn();
        a11yStatus.setText(on ? "접근성: 켜짐 ✓" : "접근성: 꺼짐 — 설정 → 접근성 → gummy → 사용");
        a11yStatus.setTextColor(on ? 0xFF1B7F3B : 0xFFB3261E);
    }

    private boolean a11yOn() {
        if (GummyAccessibilityService.instance != null) {
            return true;
        }
        String flat = Settings.Secure.getString(getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        if (flat == null) {
            return false;
        }
        String pkg = getPackageName();
        String full = GummyAccessibilityService.class.getName();
        String shortName = full.substring(pkg.length() + 1);
        return flat.contains(pkg + "/" + full) || flat.contains(pkg + "/" + shortName) || flat.contains(pkg + "/." + shortName);
    }

    private void startTask() {
        String goal = task.getText().toString().trim();
        String b = base.getText().toString().trim();
        String m = model.getText().toString().trim();
        String k = key.getText().toString().trim();
        if (goal.isEmpty()) {
            toast("할 일을 적어 주세요.");
            return;
        }
        if (b.isEmpty() || m.isEmpty()) {
            toast("서버 주소와 모델을 적어 주세요.");
            return;
        }
        if (k.isEmpty()) {
            toast("API 키를 넣어 주세요.");
            return;
        }
        getSharedPreferences("gummy", Context.MODE_PRIVATE).edit()
                .putString("base", b).putString("model", m).putString("key", k)
                .putString("task", goal).apply();
        if (!a11yOn()) {
            toast("접근성에서 gummy를 먼저 켜 주세요.");
            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            return;
        }
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 7);
        }
        if (!AgentRunner.get().start(this, goal, b, m, k)) {
            toast("이미 작업이 돌고 있어요.");
            return;
        }
        logView.setText("");
        status.setText("시작…");
        hideKeyboard();
        main.postDelayed(new Runnable() {
            public void run() {
                GummyAccessibilityService svc = GummyAccessibilityService.instance;
                if (svc != null) {
                    svc.global(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME);
                } else {
                    moveTaskToBack(true);
                }
            }
        }, 500L);
    }

    private void hideKeyboard() {
        try {
            android.view.inputmethod.InputMethodManager imm =
                    (android.view.inputmethod.InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            View v = getCurrentFocus();
            if (imm != null && v != null) {
                imm.hideSoftInputFromWindow(v.getWindowToken(), 0);
            }
        } catch (Throwable ignored) {
        }
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    private EditText field(String hint, boolean secret) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setTextSize(13);
        e.setSingleLine(true);
        if (secret) {
            e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        }
        return e;
    }

    private TextView label(String text, int sp, boolean bold, Typeface face) {
        TextView v = new TextView(this);
        v.setText(text);
        v.setTextSize(sp);
        if (bold) {
            v.setTypeface(Typeface.DEFAULT_BOLD);
        } else if (face != null) {
            v.setTypeface(face);
        }
        return v;
    }

    private Button button(String text, final Runnable onClick) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(13);
        b.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                onClick.run();
            }
        });
        return b;
    }

    // ---------------------------------------------------------- Blood score demo

    private String binary() {
        return new File(getApplicationInfo().nativeLibraryDir, "libblood_score.so").getAbsolutePath();
    }

    private void report(final boolean withJudge) {
        worker.execute(new Runnable() {
            public void run() {
                try {
                    ensureDemo();
                    String a = new File(demoDir, "run_a").getAbsolutePath();
                    String b = new File(demoDir, "run_b").getAbsolutePath();
                    String[] args;
                    if (withJudge) {
                        args = new String[] { binary(), "report", a, b, "--judge",
                                new File(demoDir, "judge").getAbsolutePath() };
                    } else {
                        args = new String[] { binary(), "report", a, b };
                    }
                    String result = exec(args);
                    show("$ score " + join(Arrays.copyOfRange(args, 1, args.length)) + "\n\n" + result);
                } catch (Exception e) {
                    show("error: " + e);
                }
            }
        });
    }

    private void packets() {
        worker.execute(new Runnable() {
            public void run() {
                try {
                    ensureDemo();
                    deleteTree(packetsDir);
                    String[] args = new String[] { binary(), "packets",
                            new File(demoDir, "run_a").getAbsolutePath(), "--out", packetsDir.getAbsolutePath() };
                    String result = exec(args);
                    String[] files = packetsDir.list();
                    Arrays.sort(files == null ? new String[0] : files);
                    show("$ score " + join(Arrays.copyOfRange(args, 1, args.length)) + "\n\n" + result
                            + "\nfiles in " + packetsDir + ":\n  " + join(files == null ? new String[0] : files, "\n  "));
                } catch (Exception e) {
                    show("error: " + e);
                }
            }
        });
    }

    private void show(final String text) {
        main.post(new Runnable() {
            public void run() {
                output.setText(text);
            }
        });
    }

    private String exec(String[] cmd) throws IOException, InterruptedException {
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(getFilesDir());
        pb.redirectErrorStream(true);
        Process p = pb.start();
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        InputStream in = p.getInputStream();
        byte[] chunk = new byte[8192];
        int n;
        while ((n = in.read(chunk)) > 0) {
            buf.write(chunk, 0, n);
        }
        int code = p.waitFor();
        return new String(buf.toByteArray(), StandardCharsets.UTF_8) + "[exit " + code + "]";
    }

    private static String join(String[] parts) {
        return join(parts, " ");
    }

    private static String join(String[] parts, String sep) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) {
                sb.append(sep);
            }
            sb.append(parts[i]);
        }
        return sb.toString();
    }

    private void ensureDemo() throws IOException {
        copyAssetTree("demo", demoDir);
        String a = new File(demoDir, "run_a").getAbsolutePath();
        String b = new File(demoDir, "run_b").getAbsolutePath();
        String key = "{\n \"alarm\": {\n  \"A\": \"" + b + "\",\n  \"B\": \"" + a + "\"\n },\n"
                + " \"shop\": {\n  \"A\": \"" + a + "\",\n  \"B\": \"" + b + "\"\n }\n}";
        File judgeKey = new File(demoDir, "judge/key.json");
        judgeKey.getParentFile().mkdirs();
        writeFile(judgeKey, key.getBytes(StandardCharsets.UTF_8));
    }

    private void copyAssetTree(String assetPath, File dest) throws IOException {
        String[] names = getAssets().list(assetPath);
        if (names == null || names.length == 0) {
            dest.getParentFile().mkdirs();
            InputStream in = getAssets().open(assetPath);
            try {
                OutputStream out = new FileOutputStream(dest);
                try {
                    byte[] b = new byte[8192];
                    int n;
                    while ((n = in.read(b)) > 0) {
                        out.write(b, 0, n);
                    }
                } finally {
                    out.close();
                }
            } finally {
                in.close();
            }
            return;
        }
        dest.mkdirs();
        for (String name : names) {
            copyAssetTree(assetPath + "/" + name, new File(dest, name));
        }
    }

    private static void writeFile(File file, byte[] bytes) throws IOException {
        OutputStream out = new FileOutputStream(file);
        try {
            out.write(bytes);
        } finally {
            out.close();
        }
    }

    private static void deleteTree(File f) {
        if (f == null || !f.exists()) {
            return;
        }
        File[] kids = f.listFiles();
        if (kids != null) {
            for (File k : kids) {
                deleteTree(k);
            }
        }
        f.delete();
    }
}
