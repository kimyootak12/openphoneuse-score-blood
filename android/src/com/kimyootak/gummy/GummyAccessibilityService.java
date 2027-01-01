package com.kimyootak.gummy;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.graphics.Bitmap;
import android.graphics.Path;
import android.graphics.Rect;
import android.hardware.HardwareBuffer;
import android.os.Build;
import android.os.Bundle;
import android.view.Display;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * gummy's hands: reads the screen's accessibility tree, takes screenshots and performs
 * taps, swipes, typing and the system keys. The Blood brain never touches Android itself;
 * it only names an action and AgentRunner calls these methods.
 */
public class GummyAccessibilityService extends AccessibilityService {
    public static volatile GummyAccessibilityService instance;

    /** One labelled thing on screen, in device pixels. */
    public static class El {
        public int i;
        public String t = "";
        public String d = "";
        public int x;
        public int y;
        public int w;
        public int h;
        public boolean clickable;
        public boolean editable;
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
    }

    @Override
    public void onInterrupt() {
    }

    @Override
    public boolean onUnbind(android.content.Intent intent) {
        if (instance == this) {
            instance = null;
        }
        return super.onUnbind(intent);
    }

    /** The package of the window in front, or "" when Android will not say. */
    public String currentPackage() {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null || root.getPackageName() == null) {
            return "";
        }
        return root.getPackageName().toString();
    }

    /** The active window's title, best effort. */
    public String currentTitle() {
        try {
            for (AccessibilityWindowInfo w : getWindows()) {
                if (w.isActive() && w.getType() == AccessibilityWindowInfo.TYPE_APPLICATION) {
                    CharSequence t = w.getTitle();
                    if (t != null) {
                        return t.toString();
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    /** True when the phone's short side is too narrow for the unfolded inner screen. */
    public boolean folded() {
        return getResources().getConfiguration().smallestScreenWidthDp < 600;
    }

    /** Visible, labelled nodes in reading order (breadth first from the root). */
    public List<El> elements(int max) {
        List<El> out = new ArrayList<El>();
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) {
            return out;
        }
        ArrayDeque<AccessibilityNodeInfo> queue = new ArrayDeque<AccessibilityNodeInfo>();
        queue.add(root);
        int visited = 0;
        while (!queue.isEmpty() && out.size() < max && visited < 4000) {
            AccessibilityNodeInfo n = queue.poll();
            visited++;
            Rect r = new Rect();
            n.getBoundsInScreen(r);
            if (n.isVisibleToUser() && r.width() > 0 && r.height() > 0) {
                CharSequence tx = n.getText();
                CharSequence de = n.getContentDescription();
                String t = tx == null ? "" : tx.toString().trim();
                String d = de == null ? "" : de.toString().trim();
                boolean editable = n.isEditable();
                boolean clickable = n.isClickable();
                if (editable && t.isEmpty() && Build.VERSION.SDK_INT >= 26) {
                    CharSequence hint = n.getHintText();
                    if (hint != null) {
                        d = hint.toString().trim();
                    }
                }
                if (editable || clickable || !t.isEmpty() || !d.isEmpty()) {
                    El el = new El();
                    el.i = out.size() + 1;
                    el.t = t;
                    el.d = d;
                    el.x = r.left;
                    el.y = r.top;
                    el.w = r.width();
                    el.h = r.height();
                    el.clickable = clickable;
                    el.editable = editable;
                    out.add(el);
                }
            }
            for (int i = 0; i < n.getChildCount(); i++) {
                AccessibilityNodeInfo c = n.getChild(i);
                if (c != null) {
                    queue.add(c);
                }
            }
        }
        return out;
    }

    private boolean gesture(Path path, long ms) {
        final CountDownLatch latch = new CountDownLatch(1);
        final boolean[] ok = {false};
        GestureDescription.StrokeDescription stroke =
                new GestureDescription.StrokeDescription(path, 0, Math.max(1L, ms));
        GestureDescription gd = new GestureDescription.Builder().addStroke(stroke).build();
        boolean sent = dispatchGesture(gd, new GestureResultCallback() {
            @Override
            public void onCompleted(GestureDescription g) {
                ok[0] = true;
                latch.countDown();
            }

            @Override
            public void onCancelled(GestureDescription g) {
                latch.countDown();
            }
        }, null);
        if (!sent) {
            return false;
        }
        try {
            latch.await(ms + 2500L, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ignored) {
        }
        return ok[0];
    }

    public boolean tap(float x, float y) {
        Path p = new Path();
        p.moveTo(x, y);
        return gesture(p, 60L);
    }

    public boolean longPress(float x, float y) {
        Path p = new Path();
        p.moveTo(x, y);
        return gesture(p, 650L);
    }

    public boolean doubleTap(float x, float y) {
        if (!tap(x, y)) {
            return false;
        }
        try {
            Thread.sleep(90L);
        } catch (InterruptedException ignored) {
        }
        return tap(x, y);
    }

    public boolean swipe(float x1, float y1, float x2, float y2, long ms) {
        Path p = new Path();
        p.moveTo(x1, y1);
        p.lineTo(x2, y2);
        return gesture(p, ms);
    }

    /** Replaces the focused field's text, or the first editable field on screen. */
    public String setText(String text) {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) {
            return "no window to type into";
        }
        AccessibilityNodeInfo target = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
        if (target == null || !(target.isEditable() || target.isFocusable())) {
            target = null;
            ArrayDeque<AccessibilityNodeInfo> queue = new ArrayDeque<AccessibilityNodeInfo>();
            queue.add(root);
            int visited = 0;
            while (!queue.isEmpty() && target == null && visited < 4000) {
                AccessibilityNodeInfo n = queue.poll();
                visited++;
                if (n.isEditable() && n.isVisibleToUser()) {
                    target = n;
                }
                for (int i = 0; i < n.getChildCount(); i++) {
                    AccessibilityNodeInfo c = n.getChild(i);
                    if (c != null) {
                        queue.add(c);
                    }
                }
            }
        }
        if (target == null) {
            return "no text field is focused, tap one first";
        }
        Bundle args = new Bundle();
        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text);
        boolean ok = target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);
        return ok ? "typed " + text.length() + " characters" : "the text field refused the text";
    }

    public boolean global(int action) {
        return performGlobalAction(action);
    }

    /** A full-screen capture as a software bitmap, or null. Needs Android 11+. */
    public Bitmap screenshot() {
        if (Build.VERSION.SDK_INT < 30) {
            return null;
        }
        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicReference<Bitmap> ref = new AtomicReference<Bitmap>();
        takeScreenshot(Display.DEFAULT_DISPLAY, getMainExecutor(), new TakeScreenshotCallback() {
            @Override
            public void onSuccess(ScreenshotResult result) {
                HardwareBuffer hb = result.getHardwareBuffer();
                try {
                    Bitmap bmp = Bitmap.wrapHardwareBuffer(hb, result.getColorSpace());
                    if (bmp != null) {
                        ref.set(bmp.copy(Bitmap.Config.ARGB_8888, false));
                    }
                } finally {
                    hb.close();
                    latch.countDown();
                }
            }

            @Override
            public void onFailure(int errorCode) {
                latch.countDown();
            }
        });
        try {
            latch.await(4L, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
        }
        return ref.get();
    }
}
