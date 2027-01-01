package com.kimyootak.gummy;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.os.Build;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Runs one gummy task: the Blood brain (libblood_score.so, `agent` mode) decides each step over
 * stdin/stdout, this class feeds it screenshots and accessibility elements, posts the chat
 * completions request it writes to an OpenAI-compatible server (Open Uncensored by default),
 * and executes the action it sends back on the phone.
 */
public class AgentRunner {
    public static final int MAX_STEPS = 30;
    private static final int MAX_IMAGE = 1280;
    private static final String CHANNEL = "gummy";
    private static final String[][] ALIASES = {
            {"유튜브", "youtube"}, {"설정", "settings"}, {"카메라", "camera"}, {"갤러리", "gallery"},
            {"크롬", "chrome"}, {"인터넷", "internet"}, {"메시지", "messages"}, {"문자", "messages"},
            {"전화", "phone"}, {"계산기", "calculator"}, {"시계", "clock"}, {"지도", "maps"},
            {"지메일", "gmail"}, {"캘린더", "calendar"}, {"플레이 스토어", "play store"},
            {"스포티파이", "spotify"}, {"넷플릭스", "netflix"}, {"노션", "notion"}, {"슬랙", "slack"},
            {"텔레그램", "telegram"}, {"카카오톡", "kakao"}, {"인스타그램", "instagram"},
            {"내 파일", "my files"}, {"파일", "files"}, {"포토", "photos"},
    };

    private static AgentRunner instance;

    public static synchronized AgentRunner get() {
        if (instance == null) {
            instance = new AgentRunner();
        }
        return instance;
    }

    private final StringBuilder log = new StringBuilder();
    private Context ctx;
    private Process proc;
    private OutputStream stdin;
    private BufferedReader stdout;
    private volatile boolean running;
    private volatile boolean stopRequested;
    private volatile String status = "준비됨";
    private volatile String answer = "";
    private volatile String phase = "idle";
    private int imgW;
    private int imgH;
    private int screenW;
    private int screenH;

    public boolean isRunning() {
        return running;
    }

    public String getStatus() {
        return status;
    }

    public String getAnswer() {
        return answer;
    }

    /** idle, running, done, ask, error or stopped */
    public String getPhase() {
        return phase;
    }

    public String getLog() {
        synchronized (log) {
            return log.toString();
        }
    }

    public boolean start(Context c, String goal, String baseUrl, String model, String key) {
        if (running) {
            return false;
        }
        ctx = c.getApplicationContext();
        synchronized (log) {
            log.setLength(0);
        }
        running = true;
        stopRequested = false;
        answer = "";
        phase = "running";
        status = "gummy 작업 중…";
        final String g = goal;
        final String b = baseUrl;
        final String m = model;
        final String k = key;
        Thread t = new Thread(new Runnable() {
            public void run() {
                loop(g, b, m, k);
            }
        }, "gummy-agent");
        t.setDaemon(true);
        t.start();
        return true;
    }

    /** Asks the running task to stop; the worker thread winds down on its own. */
    public void stop() {
        stopRequested = true;
        Process p = proc;
        if (p != null) {
            try {
                p.destroy();
            } catch (Throwable ignored) {
            }
        }
    }

    private void say(String line) {
        android.util.Log.i("gummy", line);
        synchronized (log) {
            if (log.length() > 40000) {
                log.delete(0, 20000);
            }
            log.append(line).append('\n');
        }
    }

    private void loop(String goal, String baseUrl, String model, String key) {
        try {
            GummyAccessibilityService svc = GummyAccessibilityService.instance;
            if (svc == null) {
                throw new IllegalStateException("접근성 서비스가 꺼져 있어요. 설정 → 접근성 → gummy를 켜 주세요.");
            }
            startBrain();
            Bitmap shot = svc.screenshot();
            if (shot == null) {
                throw new IllegalStateException("화면 캡처를 못 했어요. Android 11 이상이 필요합니다.");
            }
            screenW = shot.getWidth();
            screenH = shot.getHeight();
            Bitmap small = shrink(shot, MAX_IMAGE);
            imgW = small.getWidth();
            imgH = small.getHeight();
            JSONObject g = new JSONObject();
            g.put("goal", goal);
            g.put("w", imgW);
            g.put("h", imgH);
            send("goal", g.toString());
            say("작업: " + goal);
            String last = "";
            for (int step = 1; step <= MAX_STEPS; step++) {
                if (stopRequested) {
                    break;
                }
                if (step > 1) {
                    shot = svc.screenshot();
                    if (shot != null) {
                        screenW = shot.getWidth();
                        screenH = shot.getHeight();
                        small = shrink(shot, MAX_IMAGE);
                        imgW = small.getWidth();
                        imgH = small.getHeight();
                    }
                }
                JSONObject obs = new JSONObject();
                obs.put("step", step);
                obs.put("w", imgW);
                obs.put("h", imgH);
                obs.put("pkg", svc.currentPackage());
                obs.put("title", svc.currentTitle());
                obs.put("folded", svc.folded());
                obs.put("last", last);
                obs.put("elements", elementsJson(svc.elements(140)));
                status = "gummy 작업 중… " + step + "단계";
                notifyProgress(status);
                send("observe", obs.toString());
                String img64 = Base64.encodeToString(jpeg(small), Base64.NO_WRAP);
                JSONObject action = awaitAction(baseUrl, model, key, img64);
                String name = action.optString("name");
                say("  " + step + ": " + describe(action));
                if (name.equals("done")) {
                    finish("done", action.optString("text"));
                    return;
                }
                if (name.equals("ask_user")) {
                    finish("ask", action.optString("question"));
                    return;
                }
                last = execute(svc, action);
                say("     → " + last);
                sleep(step == 1 ? 600 : 500);
            }
            if (stopRequested) {
                finish("stopped", "멈췄어요.");
            } else {
                finish("error", MAX_STEPS + "단계를 넘겨서 멈췄어요.");
            }
        } catch (Throwable e) {
            if (stopRequested) {
                finish("stopped", "멈췄어요.");
            } else {
                String msg = e.getMessage() == null ? e.toString() : e.getMessage();
                say("오류: " + msg);
                finish("error", msg);
            }
        }
    }

    // ------------------------------------------------------------ the Blood brain

    private void startBrain() throws Exception {
        String bin = new File(ctx.getApplicationInfo().nativeLibraryDir, "libblood_score.so").getAbsolutePath();
        ProcessBuilder pb = new ProcessBuilder(bin, "agent");
        pb.directory(ctx.getFilesDir());
        pb.redirectErrorStream(false);
        final Process p = pb.start();
        proc = p;
        stdin = p.getOutputStream();
        stdout = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8), 1 << 16);
        final InputStream err = p.getErrorStream();
        Thread drain = new Thread(new Runnable() {
            public void run() {
                try {
                    BufferedReader r = new BufferedReader(new InputStreamReader(err, StandardCharsets.UTF_8));
                    String line;
                    while ((line = r.readLine()) != null) {
                        say("[brain] " + line);
                    }
                } catch (Throwable ignored) {
                }
            }
        }, "gummy-brain-err");
        drain.setDaemon(true);
        drain.start();
    }

    private void send(String verb, String json) throws Exception {
        OutputStream out = stdin;
        if (out == null) {
            throw new IllegalStateException("gummy 두뇌가 꺼져 있어요.");
        }
        out.write((verb + "\t" + json + "\n").getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    private JSONObject awaitAction(String baseUrl, String model, String key, String img64) throws Exception {
        JSONObject lastResponse = null;
        int httpTries = 0;
        while (true) {
            if (stopRequested) {
                throw new IllegalStateException("stopped");
            }
            String line = stdout.readLine();
            if (line == null) {
                throw new IllegalStateException("gummy 두뇌가 끝났어요.");
            }
            String verb = line;
            String rest = "";
            int tab = line.indexOf('\t');
            if (tab >= 0) {
                verb = line.substring(0, tab);
                rest = line.substring(tab + 1);
            }
            if (verb.equals("request")) {
                lastResponse = post(rest, baseUrl, model, key, img64);
                send("response", lastResponse.toString());
            } else if (verb.equals("action")) {
                return new JSONObject(rest);
            } else if (verb.equals("error")) {
                boolean retryable = lastResponse != null && lastResponse.optInt("status", 0) != 200;
                if (retryable && httpTries++ < 2) {
                    say("  다시 시도 (" + rest + ")");
                    sleep(1200L * (httpTries));
                    lastResponse = post(currentBody, baseUrl, model, key, img64);
                    send("response", lastResponse.toString());
                } else {
                    throw new IllegalStateException(rest);
                }
            }
        }
    }

    private String currentBody = "";

    private JSONObject post(String body, String baseUrl, String model, String key, String img64) {
        currentBody = body;
        JSONObject out = new JSONObject();
        try {
            String mq = JSONObject.quote(model);
            String payload = body
                    .replace("__MODEL__", mq.substring(1, mq.length() - 1))
                    .replace("__IMAGE__", "data:image/jpeg;base64," + img64);
            String base = baseUrl.trim();
            while (base.endsWith("/")) {
                base = base.substring(0, base.length() - 1);
            }
            HttpURLConnection c = (HttpURLConnection) new URL(base + "/chat/completions").openConnection();
            c.setConnectTimeout(20000);
            c.setReadTimeout(240000);
            c.setRequestMethod("POST");
            c.setRequestProperty("Content-Type", "application/json");
            c.setRequestProperty("Authorization", "Bearer " + key.trim());
            c.setDoOutput(true);
            byte[] bytes = payload.getBytes(StandardCharsets.UTF_8);
            OutputStream os = c.getOutputStream();
            os.write(bytes);
            os.flush();
            os.close();
            int code = c.getResponseCode();
            InputStream in = code / 100 == 2 ? c.getInputStream() : c.getErrorStream();
            String text = readAll(in);
            out.put("status", code);
            out.put("error", "");
            if (code / 100 == 2) {
                JSONObject j = new JSONObject(text);
                JSONArray choices = j.getJSONArray("choices");
                JSONObject msg = choices.getJSONObject(0).getJSONObject("message");
                out.put("message", msg);
            } else {
                out.put("error", "HTTP " + code + ": " + excerpt(text, 400));
                out.put("message", new JSONObject());
            }
        } catch (Throwable e) {
            try {
                out.put("status", 0);
                out.put("error", "network: " + (e.getMessage() == null ? e.toString() : e.getMessage()));
                out.put("message", new JSONObject());
            } catch (Throwable ignored) {
            }
        }
        return out;
    }

    private void finish(String resultPhase, String text) {
        phase = resultPhase;
        answer = text == null ? "" : text;
        running = false;
        try {
            if (stdin != null) {
                send("quit", "");
            }
        } catch (Throwable ignored) {
        }
        Process p = proc;
        if (p != null) {
            try {
                p.destroy();
            } catch (Throwable ignored) {
            }
        }
        proc = null;
        stdin = null;
        stdout = null;
        String title;
        if (resultPhase.equals("done")) {
            status = answer.isEmpty() ? "끝났어요." : answer;
            title = "gummy: " + status;
        } else if (resultPhase.equals("ask")) {
            status = answer.isEmpty() ? "질문이 있어요." : answer;
            title = "gummy가 물어봐요: " + status;
        } else if (resultPhase.equals("stopped")) {
            status = "멈췄어요.";
            title = "gummy: 멈췄어요";
        } else {
            status = answer.isEmpty() ? "문제가 생겼어요." : answer;
            title = "gummy 문제: " + status;
        }
        say(status);
        notifyDone(title, status);
    }

    // ------------------------------------------------------------ screen → brain

    private JSONArray elementsJson(List<GummyAccessibilityService.El> els) throws Exception {
        float fx = imgW > 0 ? (float) imgW / screenW : 1f;
        float fy = imgH > 0 ? (float) imgH / screenH : 1f;
        JSONArray arr = new JSONArray();
        for (GummyAccessibilityService.El el : els) {
            JSONObject o = new JSONObject();
            o.put("i", el.i);
            o.put("t", el.t);
            o.put("d", el.d);
            o.put("x", Math.round(el.x * fx));
            o.put("y", Math.round(el.y * fy));
            o.put("w", Math.round(el.w * fx));
            o.put("h", Math.round(el.h * fy));
            o.put("c", el.clickable);
            o.put("e", el.editable);
            arr.put(o);
        }
        return arr;
    }

    private static Bitmap shrink(Bitmap src, int max) {
        int w = src.getWidth();
        int h = src.getHeight();
        int big = Math.max(w, h);
        if (big <= max) {
            return src;
        }
        float s = (float) max / big;
        return Bitmap.createScaledBitmap(src, Math.max(1, Math.round(w * s)), Math.max(1, Math.round(h * s)), true);
    }

    private static byte[] jpeg(Bitmap bmp) {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        bmp.compress(Bitmap.CompressFormat.JPEG, 72, buf);
        return buf.toByteArray();
    }

    // ------------------------------------------------------------ action execution

    private String execute(GummyAccessibilityService svc, JSONObject a) {
        String name = a.optString("name");
        float sx = imgW > 0 ? (float) screenW / imgW : 1f;
        float sy = imgH > 0 ? (float) screenH / imgH : 1f;
        if (name.equals("tap") || name.equals("long_press") || name.equals("double_tap")) {
            float x = (float) a.optDouble("x", 0) * sx;
            float y = (float) a.optDouble("y", 0) * sy;
            boolean ok;
            if (name.equals("tap")) {
                ok = svc.tap(x, y);
            } else if (name.equals("long_press")) {
                ok = svc.longPress(x, y);
            } else {
                ok = svc.doubleTap(x, y);
            }
            return ok ? name + " (" + Math.round(x) + "," + Math.round(y) + ")" : name + " failed";
        }
        if (name.equals("swipe")) {
            float x1 = (float) a.optDouble("x1", 0) * sx;
            float y1 = (float) a.optDouble("y1", 0) * sy;
            float x2 = (float) a.optDouble("x2", 0) * sx;
            float y2 = (float) a.optDouble("y2", 0) * sy;
            long ms = a.optLong("ms", 300L);
            boolean ok = svc.swipe(x1, y1, x2, y2, ms);
            return ok ? "swiped (" + Math.round(x1) + "," + Math.round(y1) + ") → (" + Math.round(x2) + "," + Math.round(y2) + ")" : "swipe failed";
        }
        if (name.equals("scroll")) {
            String dir = a.optString("dir", "down");
            float cx = (float) a.optDouble("x", imgW / 2.0) * sx;
            float cy = (float) a.optDouble("y", imgH / 2.0) * sy;
            float dy = Math.max(screenH * 0.22f, 180f);
            float dx = Math.max(screenW * 0.22f, 180f);
            float x1 = cx, y1 = cy, x2 = cx, y2 = cy;
            if (dir.equals("down")) {
                y1 = clamp(cy + dy, screenH);
                y2 = clamp(cy - dy, screenH);
            } else if (dir.equals("up")) {
                y1 = clamp(cy - dy, screenH);
                y2 = clamp(cy + dy, screenH);
            } else if (dir.equals("right")) {
                x1 = clamp(cx + dx, screenW);
                x2 = clamp(cx - dx, screenW);
            } else {
                x1 = clamp(cx - dx, screenW);
                x2 = clamp(cx + dx, screenW);
            }
            boolean ok = svc.swipe(x1, y1, x2, y2, 260L);
            return ok ? "scrolled " + dir : "scroll failed";
        }
        if (name.equals("type_text")) {
            return svc.setText(a.optString("text", ""));
        }
        if (name.equals("open_app")) {
            return openApp(a.optString("app", ""));
        }
        if (name.equals("back")) {
            return svc.global(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK) ? "pressed back" : "back failed";
        }
        if (name.equals("home")) {
            return svc.global(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME) ? "went home" : "home failed";
        }
        if (name.equals("recents")) {
            return svc.global(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_RECENTS) ? "opened recents" : "recents failed";
        }
        if (name.equals("wait")) {
            long ms = a.optLong("ms", 800L);
            sleep(ms);
            return "waited " + ms + " ms";
        }
        return "unknown action " + name;
    }

    private static float clamp(float v, int hi) {
        if (v < 0f) {
            return 0f;
        }
        if (v > hi) {
            return hi;
        }
        return v;
    }

    private String openApp(String query) {
        String q = query == null ? "" : query.trim().toLowerCase();
        if (q.isEmpty()) {
            return "open_app needs an app name";
        }
        PackageManager pm = ctx.getPackageManager();
        Intent main = new Intent(Intent.ACTION_MAIN, null);
        main.addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> apps = pm.queryIntentActivities(main, 0);
        String needle = q;
        for (String[] pair : ALIASES) {
            if (q.contains(pair[0])) {
                needle = pair[1];
                break;
            }
            if (q.contains(pair[1]) && pair[1].length() > 2) {
                needle = pair[0];
                break;
            }
        }
        ResolveInfo best = null;
        String bestLabel = "";
        for (ResolveInfo ri : apps) {
            CharSequence cl = ri.loadLabel(pm);
            String label = cl == null ? ri.activityInfo.packageName : cl.toString();
            String ll = label.toLowerCase();
            String pkg = ri.activityInfo.packageName.toLowerCase();
            if (ll.equals(q) || pkg.equals(q) || ll.equals(needle) || pkg.contains("." + needle)) {
                best = ri;
                bestLabel = label;
                break;
            }
            if (best == null && (ll.contains(needle) || pkg.contains(needle))) {
                best = ri;
                bestLabel = label;
            }
        }
        if (best == null) {
            return "no installed app matches " + query;
        }
        Intent launch = new Intent(Intent.ACTION_MAIN);
        launch.addCategory(Intent.CATEGORY_LAUNCHER);
        launch.setClassName(best.activityInfo.packageName, best.activityInfo.name);
        launch.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        try {
            ctx.startActivity(launch);
            return "opened " + bestLabel;
        } catch (Throwable e) {
            return "could not open " + bestLabel + ": " + e.getMessage();
        }
    }

    private static String describe(JSONObject a) {
        String name = a.optString("name");
        StringBuilder sb = new StringBuilder(name);
        if (a.has("x") && a.has("y")) {
            sb.append(" (").append(a.optInt("x")).append(",").append(a.optInt("y")).append(")");
        }
        if (a.has("text")) {
            sb.append(" \"").append(excerpt(a.optString("text"), 60)).append("\"");
        }
        if (a.has("app")) {
            sb.append(" ").append(a.optString("app"));
        }
        if (a.has("question")) {
            sb.append(" \"").append(excerpt(a.optString("question"), 120)).append("\"");
        }
        return sb.toString();
    }

    private static String excerpt(String s, int max) {
        if (s == null) {
            return "";
        }
        String flat = s.replaceAll("\\s+", " ").trim();
        return flat.length() <= max ? flat : flat.substring(0, max) + "…";
    }

    private static String readAll(InputStream in) throws Exception {
        if (in == null) {
            return "";
        }
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        byte[] chunk = new byte[16384];
        int n;
        while ((n = in.read(chunk)) > 0) {
            buf.write(chunk, 0, n);
        }
        in.close();
        return new String(buf.toByteArray(), StandardCharsets.UTF_8);
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }

    // ------------------------------------------------------------ notifications

    private NotificationManager nm() {
        return (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
    }

    private void channel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "gummy", NotificationManager.IMPORTANCE_LOW);
            nm().createNotificationChannel(ch);
        }
    }

    private PendingIntent openIntent() {
        Intent open = new Intent(ctx, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        return PendingIntent.getActivity(ctx, 0, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private void notifyProgress(String text) {
        try {
            channel();
            Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(ctx, CHANNEL) : new Notification.Builder(ctx);
            b.setSmallIcon(R.mipmap.ic_launcher)
                    .setContentTitle("gummy 작업 중")
                    .setContentText(text)
                    .setContentIntent(openIntent())
                    .setOngoing(true);
            Intent stop = new Intent(ctx, GummyStopReceiver.class);
            PendingIntent sp = PendingIntent.getBroadcast(ctx, 1, stop, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            b.addAction(new Notification.Action.Builder(android.R.drawable.ic_media_pause, "중지", sp).build());
            nm().notify(1, b.build());
        } catch (Throwable ignored) {
        }
    }

    private void notifyDone(String title, String text) {
        try {
            channel();
            Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(ctx, CHANNEL) : new Notification.Builder(ctx);
            b.setSmallIcon(R.mipmap.ic_launcher)
                    .setContentTitle(title)
                    .setContentText(text)
                    .setStyle(new Notification.BigTextStyle().bigText(text))
                    .setContentIntent(openIntent())
                    .setAutoCancel(true);
            nm().notify(1, b.build());
        } catch (Throwable ignored) {
        }
    }
}
