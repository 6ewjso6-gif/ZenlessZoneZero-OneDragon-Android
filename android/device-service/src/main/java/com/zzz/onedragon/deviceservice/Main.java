package com.zzz.onedragon.deviceservice;

import android.annotation.SuppressLint;
import android.content.AttributionSource;
import android.content.Context;
import android.content.ContextWrapper;
import android.os.Process;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.AudioManager;
import android.media.AudioPlaybackConfiguration;
import android.media.Image;
import android.media.ImageReader;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.Surface;

import java.io.BufferedReader;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Root 虛擬螢幕常駐服務（透過 app_process 執行）。
 * 建立 1920x1080 VirtualDisplay 並透過 127.0.0.1:27016 提供 RGBA 幀與背景啟動指令。
 */

/** app_process 里没有 Application；用系统 Context 底座并伪装成 com.android.shell，供 shell/shizuku 身份调用系统服务。 */
final class ShellContext extends ContextWrapper {
    private static ShellContext instance;
    private ShellContext(Context base) { super(base); }
    static synchronized ShellContext get() throws ReflectiveOperationException {
        if (instance == null) {
            Context base = (Context) SystemContext.resolve(Build.VERSION.SDK_INT, ShellContext.class.getClassLoader());
            instance = new ShellContext(base);
        }
        return instance;
    }
    @Override public String getPackageName() { return "com.android.shell"; }
    @Override public String getOpPackageName() { return "com.android.shell"; }
    @Override public AttributionSource getAttributionSource() {
        return new AttributionSource.Builder(Process.SHELL_UID).setPackageName("com.android.shell").build();
    }
    @Override public String getAttributionTag() { return null; }
    @Override public int getDeviceId() { return 0; }
    @Override public Context getApplicationContext() { return this; }
    public int getUserId() { return 0; }
}

/** 构造 ActivityThread 的系统 Context（Android 14+ 必需），参考 March7th Assistant 的实现。 */
final class SystemContext {
    static Object resolve(int sdk, ClassLoader loader) throws ReflectiveOperationException {
        if (sdk < 34) return null;
        Class<?> at = loader.loadClass("android.app.ActivityThread");
        java.lang.reflect.Field cur = at.getDeclaredField("sCurrentActivityThread");
        cur.setAccessible(true);
        Object thread = cur.get(null);
        if (thread == null) {
            Constructor<?> c = at.getDeclaredConstructor();
            c.setAccessible(true);
            thread = c.newInstance();
            java.lang.reflect.Field sys = at.getDeclaredField("mSystemThread");
            sys.setAccessible(true);
            sys.setBoolean(thread, true);
            cur.set(null, thread);
            try {
                java.lang.reflect.Field config = at.getDeclaredField("mConfigurationController");
                config.setAccessible(true);
                if (config.get(thread) == null) {
                    Constructor<?> init = config.getType().getDeclaredConstructor(loader.loadClass("android.app.ActivityThreadInternal"));
                    init.setAccessible(true);
                    config.set(thread, init.newInstance(thread));
                }
            } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {}
        }
        java.lang.reflect.Method m = at.getDeclaredMethod("getSystemContext");
        m.setAccessible(true);
        return m.invoke(thread);
    }
}

public final class Main {
    private static final int FLAG_SUPPORTS_TOUCH = 1 << 6;
    private static final int FLAG_ROTATES_WITH_CONTENT = 1 << 7;
    private static final int FLAG_DESTROY_CONTENT_ON_REMOVAL = 1 << 8;
    private static final int FLAG_TRUSTED = 1 << 10;
    private static final int FLAG_OWN_DISPLAY_GROUP = 1 << 11;
    private static final int FLAG_ALWAYS_UNLOCKED = 1 << 12;
    private static final int FLAG_TOUCH_FEEDBACK_DISABLED = 1 << 13;
    private static final int FLAG_OWN_FOCUS = 1 << 14;
    private static final int FLAG_DEVICE_DISPLAY_GROUP = 1 << 15;
    /** 不抢占实体屏的顶层焦点：否则 MIUI/HyperOS 会判定游戏到了前台，触发 GameClean 把本应用强制停止。 */
    private static final int FLAG_STEAL_TOP_FOCUS_DISABLED = 1 << 16;

    private static int sWidth = 1920;
    private static int sHeight = 1080;
    private static int sDpi = 320;
    private static int sPort = 27016;
    /** 协议版本：2 = 支持 PACKAGEUID / MUTEAUDIO / UNMUTEAUDIO。旧进程没有该字段，App 据此判断需要重启。 */
    private static final int sProtocol = 2;

    private static final Object sFrameLock = new Object();
    private static Image sLatestImage = null;
    private static byte[] sFrameBuffer = null;
    private static VirtualDisplay sVirtualDisplay = null;
    private static ImageReader sImageReader = null;
    private static int sDisplayId = -1;
    private static volatile boolean sRunning = true;
    private static ServerSocket sServerSocket = null;

    @SuppressWarnings("deprecation")
    public static void main(String[] args) {
        parseArgs(args);
        Looper.prepareMainLooper();

        try {
            initVirtualDisplay();
            // 不再创建设备级 uinput 手柄：它是全局输入设备，虚拟屏不抢焦点时按键会落到实体屏
            // （B 键还会被系统转成 BACK 把本应用退出）。手柄改为带 displayId 的定向注入（见 injectGamepadState）。
            startSocketServer();
            System.out.println("ZZZ_DEVICE_SERVICE_READY displayId=" + sDisplayId + " port=" + sPort + " gamepad=direct");
            System.out.flush();
            Looper.loop();
        } catch (Throwable t) {
            t.printStackTrace(System.err);
            System.exit(1);
        } finally {
            if (sGamepadReady) {
                try {
                    nativeGamepadDestroy();
                } catch (Throwable ignored) {
                }
            }
            cleanup();
        }
    }

    private static Object sInputManager = null;
    private static Method sInjectInputEvent = null;
    private static Method sSetDisplayId = null;
    private static Object sWindowManager = null;
    private static Method sGetTopFocusedDisplayId = null;
    private static boolean sWmChecked = false;

    private static int getTopFocusedDisplayId() {
        try {
            if (!sWmChecked) {
                sWmChecked = true;
                Class<?> smClass = Class.forName("android.os.ServiceManager");
                Method getService = smClass.getDeclaredMethod("getService", String.class);
                Object binder = getService.invoke(null, "window");
                if (binder != null) {
                    Class<?> stubClass = Class.forName("android.view.IWindowManager$Stub");
                    Method asInterface = stubClass.getDeclaredMethod("asInterface", android.os.IBinder.class);
                    sWindowManager = asInterface.invoke(null, binder);
                    if (sWindowManager != null) {
                        sGetTopFocusedDisplayId = sWindowManager.getClass().getMethod("getTopFocusedDisplayId");
                    }
                }
            }
            if (sWindowManager != null && sGetTopFocusedDisplayId != null) {
                Object res = sGetTopFocusedDisplayId.invoke(sWindowManager);
                if (res instanceof Integer) {
                    return (Integer) res;
                }
            }
        } catch (Throwable ignored) {
        }
        return -1;
    }

    private static Method sInjectTargeted = null;

    @SuppressLint("PrivateApi")
    private static void ensureInputInjector() throws Exception {
        if (sInjectInputEvent != null && sInputManager != null) return;
        Object manager = null;
        if (Build.VERSION.SDK_INT >= 34) {
            try {
                Context base = ShellContext.get();
                manager = base.getSystemService("input");
            } catch (Throwable ignored) {}
            if (manager == null) {
                Class<?> global = Class.forName("android.hardware.input.InputManagerGlobal");
                manager = global.getDeclaredMethod("getInstance").invoke(null);
            }
        } else {
            Class<?> imClass = Class.forName("android.hardware.input.InputManager");
            manager = imClass.getDeclaredMethod("getInstance").invoke(null);
        }
        if (manager == null) throw new IllegalStateException("input manager unavailable");
        sInputManager = manager;
        Class<?> type = manager.getClass();
        sInjectInputEvent = type.getMethod("injectInputEvent", InputEvent.class, int.class);
        sInjectInputEvent.setAccessible(true);
        sInjectTargeted = null;
        if (Build.VERSION.SDK_INT >= 34) {
            try {
                sInjectTargeted = type.getMethod("injectInputEvent", InputEvent.class, int.class, int.class);
                sInjectTargeted.setAccessible(true);
            } catch (NoSuchMethodException ignored) {}
        }
        sSetDisplayId = InputEvent.class.getMethod("setDisplayId", int.class);
    }

    private static long sLastFocusTouchMs = 0L;

    private static void ensureVirtualDisplayFocus() {
        if (sDisplayId > 0 && getTopFocusedDisplayId() == sDisplayId) {
            return;
        }
        long now = SystemClock.uptimeMillis();
        if (now - sLastFocusTouchMs < 400L) return;
        sLastFocusTouchMs = now;
        try {
            injectTouchTap(2f, 2f, 2);
            Thread.sleep(25L);
        } catch (Throwable ignored) {
        }
    }


    // ---- 定向手柄注入（走 displayId，不用 uinput 全局设备）----
    // 虚拟屏开了 FLAG_STEAL_TOP_FOCUS_DISABLED 不抢焦点，uinput 手柄的按键会全部落到实体屏的焦点窗口，
    // 其中 B 键被系统转成 BACK 把我们自己的 App 退回桌面。改成带 displayId 的定向注入后事件只进虚拟屏。
    private static final int[] sButtonKeycodes = {
            KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BUTTON_X,
            KeyEvent.KEYCODE_BUTTON_Y, KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_BUTTON_R1,
            KeyEvent.KEYCODE_BUTTON_SELECT, KeyEvent.KEYCODE_BUTTON_START,
            KeyEvent.KEYCODE_BUTTON_THUMBL, KeyEvent.KEYCODE_BUTTON_THUMBR, KeyEvent.KEYCODE_BUTTON_MODE,
    };
    private static int sInjectedButtons = 0;
    private static float[] sInjectedAxes = new float[8];
    private static boolean sAxesInitialized = false;

    private static boolean injectKeyEvent(int keyCode, int action) throws Exception {
        ensureInputInjector();
        long now = SystemClock.uptimeMillis();
        KeyEvent ev = new KeyEvent(now, now, action, keyCode, 0, 0, 0, 0, 0, InputDevice.SOURCE_GAMEPAD);
        sSetDisplayId.invoke(ev, sDisplayId);
        return invokeInject(ev);
    }

    private static void injectJoystickAxes(float hatX, float hatY, float lx, float ly,
                                           float rx, float ry, float lt, float rt) throws Exception {
        ensureInputInjector();
        long now = SystemClock.uptimeMillis();
        MotionEvent.PointerProperties[] props = new MotionEvent.PointerProperties[1];
        props[0] = new MotionEvent.PointerProperties();
        props[0].id = 0;
        props[0].toolType = MotionEvent.TOOL_TYPE_UNKNOWN;
        MotionEvent.PointerCoords[] coords = new MotionEvent.PointerCoords[1];
        coords[0] = new MotionEvent.PointerCoords();
        coords[0].setAxisValue(MotionEvent.AXIS_HAT_X, hatX);
        coords[0].setAxisValue(MotionEvent.AXIS_HAT_Y, hatY);
        coords[0].setAxisValue(MotionEvent.AXIS_X, lx);
        coords[0].setAxisValue(MotionEvent.AXIS_Y, ly);
        coords[0].setAxisValue(MotionEvent.AXIS_RX, rx);
        coords[0].setAxisValue(MotionEvent.AXIS_RY, ry);
        coords[0].setAxisValue(MotionEvent.AXIS_LTRIGGER, lt);
        coords[0].setAxisValue(MotionEvent.AXIS_RTRIGGER, rt);
        MotionEvent ev = MotionEvent.obtain(now, now, MotionEvent.ACTION_MOVE, 1, props, coords,
                0, 0, 1.0f, 1.0f, 0, 0, InputDevice.SOURCE_JOYSTICK, 0);
        try {
            injectMotion(ev);
        } finally {
            ev.recycle();
        }
    }

    private static String injectGamepadState(int buttons, int hatX, int hatY, int lx, int ly,
                                             int rx, int ry, int lt, int rt) {
        if (sDisplayId <= 0) return "ERR no_virtual_display";
        try {
            // 1) 按键变化 → KeyEvent(DOWN/UP)，source=GAMEPAD，displayId=虚拟屏
            int changed = buttons ^ sInjectedButtons;
            for (int i = 0; i < sButtonKeycodes.length; i++) {
                int bit = 1 << i;
                if ((changed & bit) == 0) continue;
                int action = (buttons & bit) != 0 ? KeyEvent.ACTION_DOWN : KeyEvent.ACTION_UP;
                injectKeyEvent(sButtonKeycodes[i], action);
            }
            sInjectedButtons = buttons;

            // 2) 轴变化 → MotionEvent(SOURCE_JOYSTICK)，同样带 displayId
            float[] axes = new float[] {
                    hatX, hatY,
                    lx / 32767.0f, ly / 32767.0f,
                    rx / 32767.0f, ry / 32767.0f,
                    lt / 255.0f, rt / 255.0f,
            };
            boolean diff = !sAxesInitialized;
            if (!diff) {
                for (int i = 0; i < axes.length; i++) {
                    if (Math.abs(axes[i] - sInjectedAxes[i]) > 1e-4f) { diff = true; break; }
                }
            }
            if (diff) {
                sInjectedAxes = axes;
                sAxesInitialized = true;
                injectJoystickAxes(axes[0], axes[1], axes[2], axes[3], axes[4], axes[5], axes[6], axes[7]);
            }
            return "OK\n";
        } catch (Throwable t) {
            return "ERR " + t.getClass().getSimpleName() + ": " + t.getMessage() + "\n";
        }
    }

    private static boolean injectMotion(MotionEvent ev) throws Exception {
        ensureInputInjector();
        sSetDisplayId.invoke(ev, sDisplayId);
        return invokeInject(ev);
    }

    /** 按事件上已设置的 displayId 注入，返回系统是否把它派发给了窗口。 */
    private static boolean invokeInject(InputEvent ev) throws Exception {
        Object res = sInjectInputEvent.invoke(sInputManager, ev, 1);
        return Boolean.TRUE.equals(res);
    }

    private static void injectTouchTap(float x, float y, int holdMs) throws Exception {
        long downTime = SystemClock.uptimeMillis();
        MotionEvent.PointerProperties[] props = new MotionEvent.PointerProperties[1];
        props[0] = new MotionEvent.PointerProperties();
        props[0].id = 0;
        props[0].toolType = MotionEvent.TOOL_TYPE_FINGER;
        MotionEvent.PointerCoords[] coords = new MotionEvent.PointerCoords[1];
        coords[0] = new MotionEvent.PointerCoords();
        coords[0].x = x;
        coords[0].y = y;
        coords[0].pressure = 1.0f;
        coords[0].size = 1.0f;
        coords[0].touchMajor = 12.0f;
        coords[0].touchMinor = 12.0f;

        MotionEvent down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, 1, props, coords,
                0, 0, 1.0f, 1.0f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0);
        try {
            injectMotion(down);
        } finally {
            down.recycle();
        }
        int half = Math.max(20, holdMs / 2);
        Thread.sleep(half);
        long moveTime = SystemClock.uptimeMillis();
        MotionEvent move = MotionEvent.obtain(downTime, moveTime, MotionEvent.ACTION_MOVE, 1, props, coords,
                0, 0, 1.0f, 1.0f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0);
        try {
            injectMotion(move);
        } finally {
            move.recycle();
        }
        Thread.sleep(half);
        long upTime = SystemClock.uptimeMillis();
        MotionEvent up = MotionEvent.obtain(downTime, upTime, MotionEvent.ACTION_UP, 1, props, coords,
                0, 0, 1.0f, 1.0f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0);
        try {
            injectMotion(up);
        } finally {
            up.recycle();
        }
    }

    private static void injectMouseClick(float x, float y, int holdMs) throws Exception {
        long t0 = SystemClock.uptimeMillis();
        MotionEvent.PointerProperties[] props = new MotionEvent.PointerProperties[1];
        props[0] = new MotionEvent.PointerProperties();
        props[0].id = 0;
        props[0].toolType = MotionEvent.TOOL_TYPE_MOUSE;
        MotionEvent.PointerCoords[] coords = new MotionEvent.PointerCoords[1];
        coords[0] = new MotionEvent.PointerCoords();
        coords[0].x = x;
        coords[0].y = y;
        coords[0].pressure = 1.0f;
        coords[0].size = 1.0f;

        MotionEvent hover = MotionEvent.obtain(t0, t0, MotionEvent.ACTION_HOVER_MOVE, 1, props, coords,
                0, 0, 1.0f, 1.0f, 0, 0, InputDevice.SOURCE_MOUSE, 0);
        try {
            injectMotion(hover);
        } finally {
            hover.recycle();
        }
        Thread.sleep(30);
        long downTime = SystemClock.uptimeMillis();
        MotionEvent down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, 1, props, coords,
                0, MotionEvent.BUTTON_PRIMARY, 1.0f, 1.0f, 0, 0, InputDevice.SOURCE_MOUSE, 0);
        try {
            injectMotion(down);
        } finally {
            down.recycle();
        }
        Method setActionButton = MotionEvent.class.getMethod("setActionButton", int.class);
        MotionEvent press = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_BUTTON_PRESS, 1, props, coords,
                0, MotionEvent.BUTTON_PRIMARY, 1.0f, 1.0f, 0, 0, InputDevice.SOURCE_MOUSE, 0);
        try {
            setActionButton.invoke(press, MotionEvent.BUTTON_PRIMARY);
            injectMotion(press);
        } finally {
            press.recycle();
        }
        if (holdMs > 0) {
            Thread.sleep(holdMs);
        }
        long upTime = SystemClock.uptimeMillis();
        MotionEvent release = MotionEvent.obtain(downTime, upTime, MotionEvent.ACTION_BUTTON_RELEASE, 1, props, coords,
                0, 0, 1.0f, 1.0f, 0, 0, InputDevice.SOURCE_MOUSE, 0);
        try {
            setActionButton.invoke(release, MotionEvent.BUTTON_PRIMARY);
            injectMotion(release);
        } finally {
            release.recycle();
        }
        MotionEvent up = MotionEvent.obtain(downTime, upTime, MotionEvent.ACTION_UP, 1, props, coords,
                0, 0, 1.0f, 1.0f, 0, 0, InputDevice.SOURCE_MOUSE, 0);
        try {
            injectMotion(up);
        } finally {
            up.recycle();
        }
    }

    // ---- 第二层静音：直接压低游戏播放器的音量 ----
    // 有些 ROM（如这台 MIUI）不把 AppOps 的 PLAY_AUDIO=ignore 当回事，
    // 所以照 March7thAssistant 的 PlayerVolumeFallback 再来一层：对指定 UID 的播放器 setVolume(0)。
    // shell 身份不受隐藏 API 限制，反射能拿到 AudioPlaybackConfiguration.getClientUid / getIPlayer。
    private static Object sAudioManager = null;
    private static Method sGetClientUid = null;
    private static Method sGetIPlayer = null;
    private static Method sSetPlayerVolume = null;
    private static HandlerThread sAudioThread = null;
    private static final java.util.Set<Integer> sMutedUids = new java.util.HashSet<>();
    private static AudioManager.AudioPlaybackCallback sAudioCallback = null;

    private static void ensureAudioControl() throws Exception {
        if (sAudioManager != null) return;
        Class<?> amClass = Class.forName("android.media.AudioManager");
        java.lang.reflect.Constructor<?> ctor = amClass.getDeclaredConstructor();
        ctor.setAccessible(true);
        sAudioManager = ctor.newInstance();
        Class<?> cfgClass = Class.forName("android.media.AudioPlaybackConfiguration");
        sGetClientUid = cfgClass.getMethod("getClientUid");
        sGetIPlayer = cfgClass.getDeclaredMethod("getIPlayer");
        sGetIPlayer.setAccessible(true);
        sSetPlayerVolume = Class.forName("android.media.IPlayer").getMethod("setVolume", float.class);
    }

    /** 把指定 UID 当前活跃的播放器音量设成 volume，返回改了几个；-1 表示失败。 */
    private static int applyVolumeToUid(int uid, float volume) {
        try {
            ensureAudioControl();
            Object list = sAudioManager.getClass().getMethod("getActivePlaybackConfigurations").invoke(sAudioManager);
            if (!(list instanceof java.util.List)) return 0;
            int n = 0;
            for (Object cfg : (java.util.List<?>) list) {
                try {
                    Object u = sGetClientUid.invoke(cfg);
                    if (!(u instanceof Integer) || ((Integer) u) != uid) continue;
                    Object player = sGetIPlayer.invoke(cfg);
                    if (player == null) continue;
                    sSetPlayerVolume.invoke(player, volume);
                    n++;
                } catch (Throwable ignored) {
                }
            }
            return n;
        } catch (Throwable t) {
            return -1;
        }
    }

    private static void startAudioWatch(int uid) throws Exception {
        ensureAudioControl();
        synchronized (sMutedUids) {
            sMutedUids.add(uid);
        }
        if (sAudioThread != null) return;
        HandlerThread ht = new HandlerThread("ZZZAudioWatch");
        ht.start();
        sAudioThread = ht;
        sAudioCallback = new AudioManager.AudioPlaybackCallback() {
            @Override
            public void onPlaybackConfigChanged(java.util.List<AudioPlaybackConfiguration> configurations) {
                java.util.List<Integer> snapshot;
                synchronized (sMutedUids) {
                    snapshot = new java.util.ArrayList<>(sMutedUids);
                }
                for (int u : snapshot) {
                    applyVolumeToUid(u, 0f);
                }
            }
        };
        AudioManager am = (AudioManager) sAudioManager;
        am.registerAudioPlaybackCallback(sAudioCallback, new Handler(sAudioThread.getLooper()));
    }

    private static String muteAudioForUid(int uid, boolean on) {
        try {
            if (!on) {
                synchronized (sMutedUids) {
                    sMutedUids.remove(uid);
                }
                int n = applyVolumeToUid(uid, 1.0f);
                return n >= 0 ? "OK restored=" + n + "\n" : "ERR cannot_restore\n";
            }
            startAudioWatch(uid);
            int n = applyVolumeToUid(uid, 0f);
            if (n < 0) return "ERR cannot_control_audio\n";
            return "OK muted=" + n + "\n";
        } catch (Throwable t) {
            return "ERR " + t.getClass().getSimpleName() + ": " + t.getMessage() + "\n";
        }
    }

    /** shell 身份查包 UID，不依赖 AppOps 权限。 */
    private static String resolvePackageUid(String pkg) {
        try {
            java.lang.Process p = new ProcessBuilder("/system/bin/sh", "-c",
                    "cmd package list packages -U " + pkg + " 2>/dev/null").redirectErrorStream(true).start();
            java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(p.getInputStream()));
            String line;
            int uid = -1;
            while ((line = r.readLine()) != null) {
                int i = line.indexOf("uid:");
                if (i >= 0) {
                    try {
                        uid = Integer.parseInt(line.substring(i + 4).trim());
                        break;
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
            p.waitFor();
            return uid > 0 ? ("OK uid=" + uid + "\n") : "ERR uid_not_found\n";
        } catch (Throwable t) {
            return "ERR " + t.getClass().getSimpleName() + ": " + t.getMessage() + "\n";
        }
    }

    private static void restoreAllMutedAudio() {
        java.util.List<Integer> snapshot;
        synchronized (sMutedUids) {
            snapshot = new java.util.ArrayList<>(sMutedUids);
            sMutedUids.clear();
        }
        for (int u : snapshot) {
            applyVolumeToUid(u, 1.0f);
        }
    }

    private static String sLibDir = "";
    private static volatile boolean sGamepadReady = false;
    private static volatile String sGamepadError = "not initialized";

    private static native int nativeGamepadInit();
    private static native int nativeGamepadSetState(int buttons, int lx, int ly, int rx, int ry, int lt, int rt, int hatx, int haty);
    private static native void nativeGamepadDestroy();

    private static void initGamepad() {
        if (sLibDir == null || sLibDir.isEmpty()) {
            sGamepadError = "missing --lib-dir";
            return;
        }
        try {
            System.load(sLibDir + "/libuinput_gamepad.so");
            int rc = nativeGamepadInit();
            if (rc == 0) {
                sGamepadReady = true;
                sGamepadError = "";
            } else {
                sGamepadReady = false;
                sGamepadError = "nativeGamepadInit rc=" + rc;
            }
        } catch (Throwable t) {
            sGamepadReady = false;
            sGamepadError = t.getClass().getSimpleName() + ": " + t.getMessage();
        }
    }

    private static void parseArgs(String[] args) {
        for (int i = 0; i < args.length - 1; i++) {
            switch (args[i]) {
                case "--width" -> sWidth = Integer.parseInt(args[++i]);
                case "--height" -> sHeight = Integer.parseInt(args[++i]);
                case "--dpi" -> sDpi = Integer.parseInt(args[++i]);
                case "--port" -> sPort = Integer.parseInt(args[++i]);
                case "--lib-dir" -> sLibDir = args[++i];
            }
        }
    }

    @SuppressLint("PrivateApi")
    private static Context getSystemContext() throws Exception {
        return ShellContext.get();
    }

    private static int buildDisplayFlags() {
        // flags 照 March7thAssistant 的 VirtualScreen.flagsFor 配：公开、独立内容、支持触摸、随内容旋转。
        // 关键是 Android 14 起加上 FLAG_STEAL_TOP_FOCUS_DISABLED，让虚拟屏里的游戏不抢实体屏顶层焦点，
        // 否则 MIUI/HyperOS 的「游戏加速」会判定游戏已到前台，触发 GameClean 把本应用整个强制停止。
        int flags = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC
                | DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION
                | DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
                | FLAG_SUPPORTS_TOUCH
                | FLAG_ROTATES_WITH_CONTENT
                | FLAG_DESTROY_CONTENT_ON_REMOVAL;
        if (Build.VERSION.SDK_INT >= 33) {
            flags |= FLAG_TRUSTED | FLAG_OWN_DISPLAY_GROUP | FLAG_ALWAYS_UNLOCKED | FLAG_TOUCH_FEEDBACK_DISABLED;
        }
        if (Build.VERSION.SDK_INT >= 34) {
            flags |= FLAG_OWN_FOCUS | FLAG_DEVICE_DISPLAY_GROUP | FLAG_STEAL_TOP_FOCUS_DISABLED;
        }
        return flags;
    }

    private static void initVirtualDisplay() throws Exception {
        Context ctx = getSystemContext();
        Constructor<DisplayManager> ctor = DisplayManager.class.getDeclaredConstructor(Context.class);
        ctor.setAccessible(true);
        DisplayManager dm = ctor.newInstance(ctx);

        HandlerThread ht = new HandlerThread("ZZZVirtualCapture");
        ht.start();
        Handler handler = new Handler(ht.getLooper());

        sImageReader = ImageReader.newInstance(sWidth, sHeight, PixelFormat.RGBA_8888, 4);
        sImageReader.setOnImageAvailableListener(reader -> {
            Image img = null;
            try {
                img = reader.acquireLatestImage();
                if (img == null) return;
                synchronized (sFrameLock) {
                    if (sLatestImage != null) {
                        sLatestImage.close();
                    }
                    sLatestImage = img;
                    img = null;
                }
            } catch (Throwable ignored) {
            } finally {
                if (img != null) {
                    img.close();
                }
            }
        }, handler);

        Surface surface = sImageReader.getSurface();
        int flags = buildDisplayFlags();
        sVirtualDisplay = dm.createVirtualDisplay(
                "ZZZ-OneDragon",
                sWidth,
                sHeight,
                sDpi,
                surface,
                flags
        );
        if (sVirtualDisplay == null) {
            throw new IllegalStateException("createVirtualDisplay returned null");
        }
        sDisplayId = sVirtualDisplay.getDisplay().getDisplayId();
        sFrameBuffer = new byte[sWidth * sHeight * 4];
    }

    private static byte[] copyLatestFrameRgba() {
        synchronized (sFrameLock) {
            if (sLatestImage == null) {
                return null;
            }
            Image.Plane[] planes = sLatestImage.getPlanes();
            if (planes == null || planes.length == 0) {
                return null;
            }
            Image.Plane plane = planes[0];
            ByteBuffer buf = plane.getBuffer();
            buf.rewind();
            int rowStride = plane.getRowStride();
            int pixelStride = plane.getPixelStride();
            int rowBytes = sWidth * 4;
            if (pixelStride == 4 && rowStride == rowBytes) {
                buf.get(sFrameBuffer, 0, sFrameBuffer.length);
            } else {
                for (int y = 0; y < sHeight; y++) {
                    buf.position(y * rowStride);
                    buf.get(sFrameBuffer, y * rowBytes, rowBytes);
                }
            }
            return sFrameBuffer;
        }
    }

    private static String launchOnVirtualDisplay(String target) {
        if (sDisplayId <= 0) {
            return "ERR no_virtual_display";
        }
        try {
            String component = target.trim();
            if (!component.contains("/")) {
                java.lang.Process p = new ProcessBuilder(
                        "sh", "-c",
                        "cmd package resolve-activity --brief " + component + " | tail -n 1"
                ).redirectErrorStream(true).start();
                try (BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                    String line = br.readLine();
                    if (line != null && line.contains("/")) {
                        component = line.trim();
                    }
                }
                p.waitFor();
            }
            if (!component.contains("/")) {
                return "ERR cannot_resolve_activity " + target;
            }
            java.lang.Process start = new ProcessBuilder(
                    "am", "start",
                    "--display", String.valueOf(sDisplayId),
                    "-n", component
            ).redirectErrorStream(true).start();
            int code = start.waitFor();
            return code == 0 ? ("OK launched " + component + " display=" + sDisplayId)
                             : ("ERR am_start_exit=" + code);
        } catch (Exception e) {
            return "ERR " + e.getMessage();
        }
    }

    private static void startSocketServer() throws IOException {
        sServerSocket = new ServerSocket(sPort, 16, InetAddress.getByName("127.0.0.1"));
        ExecutorService pool = Executors.newCachedThreadPool();
        Thread acceptThread = new Thread(() -> {
            while (sRunning) {
                try {
                    Socket client = sServerSocket.accept();
                    client.setTcpNoDelay(true);
                    pool.submit(() -> handleClient(client));
                } catch (IOException e) {
                    if (sRunning) {
                        e.printStackTrace(System.err);
                    }
                }
            }
        }, "ZZZDeviceServiceAccept");
        acceptThread.setDaemon(true);
        acceptThread.start();
    }

    private static void handleClient(Socket client) {
        try (Socket s = client;
             BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
             DataOutputStream out = new DataOutputStream(s.getOutputStream())) {
            String line;
            while ((line = in.readLine()) != null) {
                String cmd = line.trim();
                if (cmd.isEmpty()) continue;

                if (cmd.equals("PING")) {
                    boolean hasFrame;
                    synchronized (sFrameLock) {
                        hasFrame = sLatestImage != null;
                    }
                    String resp = "OK displayId=" + sDisplayId + " width=" + sWidth + " height=" + sHeight
                            + " hasFrame=" + (hasFrame ? 1 : 0) + " protocol=" + sProtocol + "\n";
                    out.write(resp.getBytes(StandardCharsets.UTF_8));
                    out.flush();
                } else if (cmd.equals("FRAME")) {
                    byte[] rgba = copyLatestFrameRgba();
                    if (rgba == null) {
                        ByteBuffer hdr = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN);
                        hdr.putInt(0).putInt(0).putInt(0);
                        out.write(hdr.array());
                        out.flush();
                    } else {
                        ByteBuffer hdr = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN);
                        hdr.putInt(sWidth).putInt(sHeight).putInt(rgba.length);
                        out.write(hdr.array());
                        out.write(rgba);
                        out.flush();
                    }
                } else if (cmd.startsWith("LAUNCH ")) {
                    String resp = launchOnVirtualDisplay(cmd.substring(7)) + "\n";
                    out.write(resp.getBytes(StandardCharsets.UTF_8));
                    out.flush();
                } else if (cmd.startsWith("TAP ")) {
                    String[] parts = cmd.substring(4).trim().split("\\s+");
                    String resp;
                    if (parts.length >= 2 && sDisplayId > 0) {
                        try {
                            int tx = Integer.parseInt(parts[0]);
                            int ty = Integer.parseInt(parts[1]);
                            injectTouchTap(tx, ty, 50);
                            resp = "OK tapped " + tx + " " + ty + "\n";
                        } catch (Exception e) {
                            resp = "ERR " + e.getMessage() + "\n";
                        }
                    } else {
                        resp = "ERR invalid TAP or no display\n";
                    }
                    out.write(resp.getBytes(StandardCharsets.UTF_8));
                    out.flush();
                } else if (cmd.startsWith("MCLICK ")) {
                    String[] parts = cmd.substring(7).trim().split("\\s+");
                    String resp;
                    if (parts.length >= 2 && sDisplayId > 0) {
                        try {
                            int tx = Integer.parseInt(parts[0]);
                            int ty = Integer.parseInt(parts[1]);
                            injectMouseClick(tx, ty, 50);
                            resp = "OK mclicked " + tx + " " + ty + "\n";
                        } catch (Exception e) {
                            resp = "ERR " + e.getMessage() + "\n";
                        }
                    } else {
                        resp = "ERR invalid MCLICK or no display\n";
                    }
                    out.write(resp.getBytes(StandardCharsets.UTF_8));
                    out.flush();
                } else if (cmd.startsWith("SWIPE ")) {
                    String[] parts = cmd.substring(6).trim().split("\\s+");
                    String resp;
                    if (parts.length >= 4 && sDisplayId > 0) {
                        try {
                            int x1 = Integer.parseInt(parts[0]);
                            int y1 = Integer.parseInt(parts[1]);
                            int x2 = Integer.parseInt(parts[2]);
                            int y2 = Integer.parseInt(parts[3]);
                            int ms = parts.length >= 5 ? Integer.parseInt(parts[4]) : 300;
                            java.lang.Process sp = new ProcessBuilder(
                                    "input", "-d", String.valueOf(sDisplayId),
                                    "swipe", String.valueOf(x1), String.valueOf(y1),
                                    String.valueOf(x2), String.valueOf(y2), String.valueOf(ms)
                            ).redirectErrorStream(true).start();
                            int code = sp.waitFor();
                            resp = code == 0 ? ("OK swiped\n") : ("ERR swipe exit=" + code + "\n");
                        } catch (Exception e) {
                            resp = "ERR " + e.getMessage() + "\n";
                        }
                    } else {
                        resp = "ERR invalid SWIPE or no display\n";
                    }
                    out.write(resp.getBytes(StandardCharsets.UTF_8));
                    out.flush();

                } else if (cmd.equals("GP_PING")) {
                    String resp = sDisplayId > 0 ? "OK gamepad=1\n" : "ERR no_virtual_display\n";
                    out.write(resp.getBytes(StandardCharsets.UTF_8));
                    out.flush();
                } else if (cmd.startsWith("GP_TAP ")) {
                    String[] parts = cmd.substring(7).trim().split("\\s+");
                    String resp;
                    if (parts.length >= 10) {
                        try {
                            int btns = Integer.parseInt(parts[0]);
                            int hx = Integer.parseInt(parts[1]);
                            int hy = Integer.parseInt(parts[2]);
                            int lx = Integer.parseInt(parts[3]);
                            int ly = Integer.parseInt(parts[4]);
                            int rx = Integer.parseInt(parts[5]);
                            int ry = Integer.parseInt(parts[6]);
                            int lt = Integer.parseInt(parts[7]);
                            int rt = Integer.parseInt(parts[8]);
                            int ms = Math.max(1, Math.min(500, Integer.parseInt(parts[9])));
                            int rBtns = parts.length >= 19 ? Integer.parseInt(parts[10]) : 0;
                            int rHx = parts.length >= 19 ? Integer.parseInt(parts[11]) : 0;
                            int rHy = parts.length >= 19 ? Integer.parseInt(parts[12]) : 0;
                            int rLx = parts.length >= 19 ? Integer.parseInt(parts[13]) : 0;
                            int rLy = parts.length >= 19 ? Integer.parseInt(parts[14]) : 0;
                            int rRx = parts.length >= 19 ? Integer.parseInt(parts[15]) : 0;
                            int rRy = parts.length >= 19 ? Integer.parseInt(parts[16]) : 0;
                            int rLt = parts.length >= 19 ? Integer.parseInt(parts[17]) : 0;
                            int rRt = parts.length >= 19 ? Integer.parseInt(parts[18]) : 0;
                            resp = injectGamepadState(btns, hx, hy, lx, ly, rx, ry, lt, rt);
                            if (resp.startsWith("OK")) {
                                Thread.sleep(ms);
                                resp = injectGamepadState(rBtns, rHx, rHy, rLx, rLy, rRx, rRy, rLt, rRt);
                            }
                        } catch (Exception e) {
                            resp = "ERR " + e.getMessage() + "\n";
                        }
                    } else {
                        resp = "ERR invalid GP_TAP args\n";
                    }
                    out.write(resp.getBytes(StandardCharsets.UTF_8));
                    out.flush();
                } else if (cmd.startsWith("GP ")) {
                    String[] parts = cmd.substring(3).trim().split("\\s+");
                    String resp;
                    if (parts.length >= 9) {
                        try {
                            int btns = Integer.parseInt(parts[0]);
                            int hx = Integer.parseInt(parts[1]);
                            int hy = Integer.parseInt(parts[2]);
                            int lx = Integer.parseInt(parts[3]);
                            int ly = Integer.parseInt(parts[4]);
                            int rx = Integer.parseInt(parts[5]);
                            int ry = Integer.parseInt(parts[6]);
                            int lt = Integer.parseInt(parts[7]);
                            int rt = Integer.parseInt(parts[8]);
                            resp = injectGamepadState(btns, hx, hy, lx, ly, rx, ry, lt, rt);
                        } catch (Exception e) {
                            resp = "ERR " + e.getMessage() + "\n";
                        }
                    } else {
                        resp = "ERR invalid GP args\n";
                    }
                    out.write(resp.getBytes(StandardCharsets.UTF_8));
                    out.flush();
                } else if (cmd.startsWith("PACKAGEUID ")) {
                    String pkg = cmd.substring(11).trim();
                    out.write(resolvePackageUid(pkg).getBytes(StandardCharsets.UTF_8));
                    out.flush();
                } else if (cmd.startsWith("MUTEAUDIO ")) {
                    int uid = -1;
                    try {
                        uid = Integer.parseInt(cmd.substring(10).trim());
                    } catch (NumberFormatException ignored) {
                    }
                    String resp = uid < 0 ? "ERR invalid_uid\n" : muteAudioForUid(uid, true);
                    out.write(resp.getBytes(StandardCharsets.UTF_8));
                    out.flush();
                } else if (cmd.startsWith("UNMUTEAUDIO ")) {
                    int uid = -1;
                    try {
                        uid = Integer.parseInt(cmd.substring(12).trim());
                    } catch (NumberFormatException ignored) {
                    }
                    String resp = uid < 0 ? "ERR invalid_uid\n" : muteAudioForUid(uid, false);
                    out.write(resp.getBytes(StandardCharsets.UTF_8));
                    out.flush();
                } else if (cmd.equals("QUIT")) {
                    if (sGamepadReady) {
                        try {
                            nativeGamepadDestroy();
                        } catch (Throwable ignored) {
                        }
                    }
                    out.write("OK bye\n".getBytes(StandardCharsets.UTF_8));
                    out.flush();
                    sRunning = false;
                    cleanup();
                    System.exit(0);
                    return;
                } else {
                    out.write(("ERR unknown " + cmd + "\n").getBytes(StandardCharsets.UTF_8));
                    out.flush();
                }
            }
        } catch (IOException ignored) {
        }
    }

    private static void cleanup() {
        restoreAllMutedAudio();
        synchronized (sFrameLock) {
            if (sLatestImage != null) {
                sLatestImage.close();
                sLatestImage = null;
            }
        }
        if (sVirtualDisplay != null) {
            sVirtualDisplay.release();
            sVirtualDisplay = null;
        }
        if (sImageReader != null) {
            sImageReader.close();
            sImageReader = null;
        }
        if (sServerSocket != null) {
            try {
                sServerSocket.close();
            } catch (IOException ignored) {
            }
            sServerSocket = null;
        }
    }
}
