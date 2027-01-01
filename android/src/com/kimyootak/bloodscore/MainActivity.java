package com.kimyootak.bloodscore;

import android.app.Activity;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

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
 * Thin Android shell around the Blood-compiled scorer.
 *
 * The scoring core (OpenPhoneUse bench/score.py, rewritten in Blood 0.0.30 and
 * cross-compiled for aarch64-linux-android28) ships as lib/arm64-v8a/libblood_score.so.
 * Android extracts it to nativeLibraryDir, where the app is allowed to execute it.
 */
public class MainActivity extends Activity {
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private TextView status;
    private TextView output;
    private File demoDir;
    private File packetsDir;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        demoDir = new File(getFilesDir(), "demo");
        packetsDir = new File(getFilesDir(), "packets");

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(12);
        root.setPadding(pad, pad, pad, pad);

        root.addView(label("Blood Score · OpenPhoneUse", 22, true, null));
        root.addView(label("OpenPhoneUse bench/score.py rewritten in Blood 0.0.30.\n"
                + "The scoring core is a Blood cross-compiled aarch64-linux-android28 binary (libblood_score.so); "
                + "these buttons run it on bundled demo runs and show its exact output.", 13, false, null));

        status = label("Ready.", 13, false, null);
        root.addView(status);

        root.addView(button("Report: two demo runs", new Runnable() {
            public void run() {
                report(false);
            }
        }));
        root.addView(button("Report: with judge scores", new Runnable() {
            public void run() {
                report(true);
            }
        }));
        root.addView(button("Packets: blind judge files", new Runnable() {
            public void run() {
                packets();
            }
        }));

        output = label("", 12, false, Typeface.MONOSPACE);
        output.setTextIsSelectable(true);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(output);
        LinearLayout.LayoutParams lp =
                new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        lp.topMargin = pad;
        root.addView(scroll, lp);

        setContentView(root);
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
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
        b.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                onClick.run();
            }
        });
        return b;
    }

    private String binary() {
        return new File(getApplicationInfo().nativeLibraryDir, "libblood_score.so").getAbsolutePath();
    }

    private void report(final boolean withJudge) {
        status.setText("Running report" + (withJudge ? " --judge" : "") + "...");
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
        status.setText("Running packets...");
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
                status.setText("Done (exit 0 = ok).");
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
