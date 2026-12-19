package com.anlandnext;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.content.res.Configuration;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import com.anlandnext.awl.Awl;
import com.anlandnext.awl.AwlOverlayHost;
import com.anlandnext.awl.AwlWindowActivity;
import com.anlandnext.terminal.AppIconLoader;
import com.anlandnext.terminal.ContainerInfo;
import com.anlandnext.terminal.DesktopApp;
import com.anlandnext.terminal.DesktopApps;
import com.anlandnext.terminal.Droidspaces;
import com.anlandnext.terminal.EnvConfig;
import com.anlandnext.terminal.TermuxSession;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Owns the floating taskbar, every Linux GUI overlay and every terminal
 * overlay.  It runs as a foreground service so Android 10–16 do not freeze
 * the taskbar when the host Activity is in the background.
 */
public class TaskbarService extends Service
        implements TaskbarView.Host, FloatingGuiWindow.Host, TerminalWindow.Host {

    private static final String ACTION_STOP = "com.anlandnext.taskbar.STOP";
    private static final int NOTIFICATION_ID = 4101;
    private static final String CHANNEL = "anland_taskbar";

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "anland-taskbar-io");
        t.setDaemon(true);
        return t;
    });
    private final List<FloatingGuiWindow> guiWindows = new ArrayList<>();
    private final List<TerminalWindow> terminalWindows = new ArrayList<>();
    private final List<TermuxSession> sessions = new ArrayList<>();
    private final Map<String, Integer> terminalSeq = new HashMap<>();
    private final List<Awl.WlWindow> knownWindows = new ArrayList<>();
    private final Set<Long> openGuiIds = new HashSet<>();
    private final Set<Long> dismissedGuiIds = new HashSet<>();
    private final Set<Long> autoOpenIds = new HashSet<>();
    private final Set<FloatingWindowFrame> fullscreenFrames = new HashSet<>();
    private FloatingGuiWindow fullscreenGuiFrame;
    private boolean fullscreenActivityResumed;
    private final Set<FloatingGuiWindow> fullscreenGuiFrames = new HashSet<>();
    private final Map<Long, Boolean> fullscreenResumed = new HashMap<>();
    private boolean autoCollapsedForFullscreen;
    private boolean fullscreenReceiverRegistered;
    private boolean startupPruned;
    private final Set<Long> lastAliveIds = new HashSet<>();
    private final Map<Long, Runnable> pendingPersist = new HashMap<>();

    private Prefs prefs;
    private AppIconLoader iconLoader;
    private TaskbarView taskbar;
    private FloatingWindowFrame topFrame;
    private OverlayPanel panel;
    private OverlayPanel startMenuPanel;   /* the currently shown start menu, for toggle */
    private OverlayPanel stopDialog;       /* container long-press confirmation */
    private boolean refreshInFlight;
    private boolean taskbarRaisePending;
    private int hostSeqCounter = 1000;
    private int savedAutoAttach = -1;

    private final BroadcastReceiver fullscreenGone = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            long id = intent.getLongExtra("id", -1);
            FloatingGuiWindow f = findGui(id);
            if (AwlWindowActivity.ACTION_FULLSCREEN_TOUCHED.equals(intent.getAction())) {
                if (f != null && isFullscreen(f)) {
                    fullscreenGuiFrame = f;
                    fullscreenActivityResumed = true;
                    minimizeOtherWindowsForFullscreen(f);
                    topFrame = null;
                    bringTaskbarToFrontNow();
                    refreshTaskbar();
                }
                return;
            }
            if (AwlWindowActivity.ACTION_FULLSCREEN_HOST_STATE.equals(intent.getAction())) {
                if (f != null && isFullscreen(f)) {
                    boolean resumed = intent.getBooleanExtra("resumed", false);
                    fullscreenResumed.put(id, resumed);
                    if (resumed) {
                        fullscreenGuiFrame = f;
                        fullscreenActivityResumed = true;
                        // A full task selected from Recents must cover any
                        // floating window that was on top of it.
                        if (topFrame != null && topFrame != f && topFrame.isWindowShown()) {
                            minimizeOtherWindowsForFullscreen(f);
                            topFrame = null;
                        }
                        refreshTaskbar();
                    } else if (fullscreenGuiFrame == f) {
                        fullscreenActivityResumed = false;
                    }
                }
                return;
            }
            if (f != null && isFullscreen(f)) {
                if (intent.getBooleanExtra("backRequested", false)) {
                    onFullscreenActivityGone(f);
                } else {
                    onFullscreenTaskRemoved(f);
                }
            }
        }
    };

    private final Runnable scheduledRefresh = this::refreshWindows;
    private final Runnable poll = new Runnable() {
        @Override public void run() {
            refreshWindows();
            main.postDelayed(this, 1800);
        }
    };

    private final Awl.Callback events = new Awl.Callback() {
        @Override public void onWindowCreated(long id, String title) {
            // Only processes that connect AFTER the taskbar started get an
            // automatic floating window.  Existing windows stay as taskbar
            // entries until the user opens them.
            main.post(() -> {
                if (taskbar != null) {
                    autoOpenIds.add(id);
                    scheduleRefresh();
                }
            });
        }
        @Override public void onWindowDestroyed(long id) {
            autoOpenIds.remove(id);
            scheduleRefresh();
        }
        @Override public void onWindowAttached(long id) { scheduleRefresh(); }
        @Override public void onWindowDetached(long id) { scheduleRefresh(); }
    };

    private final FloatingWindowFrame.Callbacks frameCallbacks =
            new FloatingWindowFrame.Callbacks() {
        @Override public void onMinimize(FloatingWindowFrame frame) {
            main.post(() -> {
                if (frame instanceof FloatingGuiWindow) {
                    FloatingGuiWindow g = (FloatingGuiWindow) frame;
                    g.setRestoreAsFullscreen(false);
                    persistWindow(g);
                }
                frame.hideWindow();
                if (topFrame == frame) topFrame = null;
                refreshTaskbar();
            });
        }
        @Override public void onClose(FloatingWindowFrame frame) {
            main.post(() -> {
                if (frame instanceof TerminalWindow) {
                    closeTerminal((TerminalWindow) frame);
                } else if (frame instanceof FloatingGuiWindow) {
                    closeGuiWindow((FloatingGuiWindow) frame);
                }
            });
        }
        @Override public void onWindowFocusChanged(FloatingWindowFrame frame, boolean focused) {
            // raising is driven by onWindowTouched (like v25_2), not focus:
            // re-adding a window on focus would fight the IME.
        }
        @Override public void onWindowTouched(FloatingWindowFrame frame) {
            raiseWindow(frame);
        }
        @Override public void onFullscreenChanged(FloatingWindowFrame frame, boolean fullscreen) {
            if (fullscreen) fullscreenFrames.add(frame);
            else fullscreenFrames.remove(frame);
            updateTaskbarForFullscreen();
        }
        @Override public void onBoundsChanged(FloatingWindowFrame frame) {
            if (frame instanceof FloatingGuiWindow) {
                FloatingGuiWindow g = (FloatingGuiWindow) frame;
                prefs.saveWindowBounds(g.daemonId, g.windowX(), g.windowY(),
                        g.windowWidth(), g.windowHeight());
                persistWindow(g);
            }
        }
        @Override public void onStyleChanged(FloatingWindowFrame frame) {
            if (frame instanceof FloatingGuiWindow) persistWindow((FloatingGuiWindow) frame);
        }
    };

    @Override public void onCreate() {
        super.onCreate();
        prefs = new Prefs(this);
        EnvConfig.init(this);
        iconLoader = new AppIconLoader(this);
        Notification n = buildNotification();
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, n,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIFICATION_ID, n);
        }
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            shutdownTaskbar();
            return START_NOT_STICKY;
        }
        startTaskbar();
        return START_STICKY;
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    private void startTaskbar() {
        if (taskbar != null) return;
        // Some OEM builds report canDrawOverlays()==false even after the
        // permission was granted (the same quirk Termux:Float works around).
        // Try the actual addView first; only bail out when the window manager
        // rejects it.
        taskbar = new TaskbarView(this, this);
        if (!taskbar.showTaskbar()) {
            taskbar = null;
            Toast.makeText(this, "无法创建悬浮任务栏：请授予“显示在其他应用上层”权限",
                    Toast.LENGTH_LONG).show();
            stopSelf();
            return;
        }
        Awl.registerCallback(events);
        if (!fullscreenReceiverRegistered) {
            IntentFilter filter = new IntentFilter(AwlWindowActivity.ACTION_FULLSCREEN_HOST_GONE);
            filter.addAction(AwlWindowActivity.ACTION_FULLSCREEN_HOST_STATE);
            filter.addAction(AwlWindowActivity.ACTION_FULLSCREEN_TOUCHED);
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(fullscreenGone, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(fullscreenGone, filter);
            }
            fullscreenReceiverRegistered = true;
        }
        main.post(poll);
        io.execute(() -> {
            // Restore a value left behind by a previous killed process first,
            // then take auto-attach away from the daemon while the taskbar is
            // the window host.  Otherwise the daemon would launch a full-screen
            // AwlWindowActivity for every new toplevel.
            int stale = prefs.savedAutoAttach();
            if (stale >= 0) {
                WlBinder.configSet("auto_attach", stale);
                prefs.setSavedAutoAttach(-1);
            }
            int auto = WlBinder.configGet("auto_attach");
            if (auto >= 0) {
                savedAutoAttach = auto;
                prefs.setSavedAutoAttach(auto);
                if (auto != 0) WlBinder.configSet("auto_attach", 0);
            }
        });
        refreshWindows();
        Toast.makeText(this, "Anland 任务栏已启动", Toast.LENGTH_SHORT).show();
    }

    private void shutdownTaskbar() {
        main.removeCallbacks(poll);
        main.removeCallbacks(scheduledRefresh);
        dismissPanel();
        flushWindowStore();
        for (FloatingGuiWindow f : new ArrayList<>(fullscreenGuiFrames)) {
            AwlWindowActivity.finishById(f.daemonId);
            f.clearFullscreenHost();
        }
        fullscreenGuiFrames.clear();
        fullscreenResumed.clear();
        fullscreenGuiFrame = null;
        fullscreenActivityResumed = false;
        for (TerminalWindow w : new ArrayList<>(terminalWindows)) {
            w.session.close();
            w.hideWindow();
        }
        terminalWindows.clear();
        sessions.clear();
        for (FloatingGuiWindow w : new ArrayList<>(guiWindows)) w.hideWindow();
        guiWindows.clear();
        if (taskbar != null) { taskbar.hideTaskbar(); taskbar = null; }
        Awl.unregisterCallback(events);
        unregisterFullscreenReceiver();
        int restore = savedAutoAttach >= 0 ? savedAutoAttach : prefs.savedAutoAttach();
        if (restore >= 0) WlBinder.configSet("auto_attach", restore);
        prefs.setSavedAutoAttach(-1);
        stopForeground(true);
        stopSelf();
    }

    @Override public void onDestroy() {
        main.removeCallbacks(poll);
        main.removeCallbacks(scheduledRefresh);
        dismissPanel();
        flushWindowStore();
        for (FloatingGuiWindow f : new ArrayList<>(fullscreenGuiFrames)) {
            AwlWindowActivity.finishById(f.daemonId);
            f.clearFullscreenHost();
        }
        fullscreenGuiFrames.clear();
        fullscreenResumed.clear();
        fullscreenGuiFrame = null;
        fullscreenActivityResumed = false;
        for (TerminalWindow w : new ArrayList<>(terminalWindows)) w.session.close();
        for (TerminalWindow w : new ArrayList<>(terminalWindows)) w.hideWindow();
        for (FloatingGuiWindow w : new ArrayList<>(guiWindows)) w.hideWindow();
        terminalWindows.clear();
        guiWindows.clear();
        if (taskbar != null) taskbar.hideTaskbar();
        Awl.unregisterCallback(events);
        unregisterFullscreenReceiver();
        int restore = savedAutoAttach >= 0 ? savedAutoAttach : prefs.savedAutoAttach();
        if (restore >= 0) {
            WlBinder.configSet("auto_attach", restore);
            prefs.setSavedAutoAttach(-1);
        }
        io.shutdownNow();
        super.onDestroy();
    }

    @Override public FloatingWindowFrame.Callbacks callbacks() { return frameCallbacks; }

    /* ---------------- window discovery ---------------- */

    private void scheduleRefresh() {
        main.removeCallbacks(scheduledRefresh);
        main.postDelayed(scheduledRefresh, 90);
    }

    @Override public void refreshWindows() {
        if (taskbar == null || refreshInFlight) return;
        Awl.ensureSubscribed();   // daemon restarted / OEM froze the service
        refreshInFlight = true;
        io.execute(() -> {
            final List<Awl.WlWindow> wins = Awl.getWindows();
            main.post(() -> {
                refreshInFlight = false;
                if (taskbar == null) return;
                applyWindows(wins);
            });
        });
    }

    private void applyWindows(List<Awl.WlWindow> wins) {
        if (wins == null) {
            knownWindows.clear();
            refreshTaskbar();
            return;
        }
        knownWindows.clear();
        knownWindows.addAll(wins);
        Set<Long> alive = new HashSet<>();
        for (Awl.WlWindow w : wins) alive.add(w.id);

        if (!startupPruned) {
            startupPruned = true;
            // First successful snapshot after the service started: drop
            // window files and Recents cards whose id the daemon no longer
            // reports (processes that exited while we were not running).
            WindowStore.prune(this, alive);
        }
        // A window that disappeared since the previous snapshot takes its
        // state file and Recents task with it, even when it was minimized or
        // never opened.
        for (Long id : new ArrayList<>(lastAliveIds)) {
            if (alive.contains(id)) continue;
            deleteWindowFile(id);
        }
        lastAliveIds.clear();
        lastAliveIds.addAll(alive);
        dismissedGuiIds.retainAll(alive);
        for (int i = guiWindows.size() - 1; i >= 0; i--) {
            FloatingGuiWindow old = guiWindows.get(i);
            if (!alive.contains(old.daemonId)) {
                deleteWindowFile(old.daemonId);
                if (isFullscreen(old)) {
                    fullscreenGuiFrames.remove(old);
                    fullscreenResumed.remove(old.daemonId);
                    if (fullscreenGuiFrame == old) chooseActiveFullscreen();
                    AwlWindowActivity.finishById(old.daemonId);
                            updateTaskbarForFullscreen();
                }
                if (topFrame == old) topFrame = null;
                old.hideWindow();
                guiWindows.remove(i);
            } else {
                for (Awl.WlWindow w : wins) {
                    if (w.id == old.daemonId && w.title != null
                            && !w.title.equals(old.daemonTitle()))
                        old.updateDaemonTitle(w.title);
                }
            }
        }
        // Auto-open only windows whose created event arrived after the
        // taskbar service started.  Windows already connected at startup are
        // listed in the taskbar but not opened automatically.
        for (Awl.WlWindow w : wins) {
            if (dismissedGuiIds.contains(w.id)) { autoOpenIds.remove(w.id); continue; }
            if (findGui(w.id) == null && autoOpenIds.remove(w.id)) {
                FloatingGuiWindow frame = createGuiWindow(w);
                guiWindows.add(frame);
                if (frame.consumeInitialFullscreen()) {
                    maximizeGuiWindow(frame);
                } else {
                    activateOverlay(frame);
                }
            }
        }
        refreshTaskbar();
    }

    private void refreshTaskbar() {
        if (taskbar == null) return;
        openGuiIds.clear();
        if (topFrame != null && topFrame.isWindowShown()) {
            if (topFrame instanceof FloatingGuiWindow)
                openGuiIds.add(((FloatingGuiWindow) topFrame).daemonId);
        } else if (fullscreenGuiFrame != null && fullscreenActivityResumed) {
            openGuiIds.add(fullscreenGuiFrame.daemonId);
        }
        List<TaskbarView.TerminalSessionInfo> infos = new ArrayList<>();
        for (TermuxSession s : sessions)
            infos.add(new TaskbarView.TerminalSessionInfo(s.displayName(), s.isRunning()));
        taskbar.refreshWindows(new ArrayList<>(knownWindows), infos, new HashSet<>(openGuiIds));
    }

    /* ---------------- GUI windows ---------------- */

    @Override public void toggleGuiWindow(Awl.WlWindow win) {
        if (win == null) return;
        dismissPanel();
        FloatingGuiWindow frame = findGui(win.id);
        if (frame == null) {
            dismissedGuiIds.remove(win.id);
            frame = createGuiWindow(win);
            guiWindows.add(frame);
            if (frame.consumeInitialFullscreen()) {
                maximizeGuiWindow(frame);
            } else {
                activateOverlay(frame);
            }
            return;
        }
        // Single click uses exactly the long-press menu's restore/minimize
        // decisions: shown -> minimize, hidden -> restore.
        if (isFullscreen(frame)) {
            if (isFullscreenActive(frame)) minimizeFromTaskbar(frame);
            else maximizeGuiWindow(frame);
        } else if (frame.isWindowShown()) {
            // Clicking an already-top floating window collapses it.  A lower
            // floating window is raised instead of being minimized.
            if (topFrame == frame) minimizeFromTaskbar(frame);
            else activateOverlay(frame);
        } else {
            restoreFromTaskbar(frame);
        }
    }

    private boolean isFullscreen(FloatingGuiWindow f) {
        return f != null && fullscreenGuiFrames.contains(f);
    }

    private boolean isFullscreenActive(FloatingGuiWindow f) {
        if (!isFullscreen(f) || fullscreenGuiFrame != f) return false;
        boolean overlayAbove = topFrame != null && topFrame != f && topFrame.isWindowShown();
        return fullscreenActivityResumed && !overlayAbove;
    }

    /** Touch/minimize the fullscreen Task: minimize every other overlay. */
    private void minimizeOtherWindowsForFullscreen(FloatingGuiWindow keep) {
        for (FloatingGuiWindow g : new ArrayList<>(guiWindows)) {
            if (g != keep && g.isWindowShown()) {
                minimizeFromTaskbar(g);
            }
        }
        for (TerminalWindow t : new ArrayList<>(terminalWindows)) {
            if (t.isWindowShown()) t.hideWindow();
        }
    }

    /** Recents task swipe: keep FSCREEN and treat the window as minimized. */
    private void onFullscreenTaskRemoved(FloatingGuiWindow f) {
        if (f == null || !isFullscreen(f)) return;
        fullscreenGuiFrames.remove(f);
        fullscreenResumed.remove(f.daemonId);
        if (fullscreenGuiFrame == f) chooseActiveFullscreen();
        f.clearFullscreenHost();
        f.setRestoreAsFullscreen(true);
        persistWindow(f);
        if (topFrame == f) topFrame = null;
        updateTaskbarForFullscreen();
        refreshTaskbar();
    }

    private void onFullscreenActivityGone(FloatingGuiWindow f) {
        if (!isFullscreen(f)) return;
        fullscreenGuiFrames.remove(f);
        fullscreenResumed.remove(f.daemonId);
        if (fullscreenGuiFrame == f) chooseActiveFullscreen();
        f.clearFullscreenHost();
        f.setRestoreAsFullscreen(false);
        persistWindow(f);
        if (guiWindows.contains(f) && !dismissedGuiIds.contains(f.daemonId)) {
            activateOverlay(f);
        } else {
            }
        updateTaskbarForFullscreen();
        refreshTaskbar();
    }

    private FloatingGuiWindow findGui(long id) {
        for (FloatingGuiWindow w : guiWindows) if (w.daemonId == id) return w;
        return null;
    }

    private void minimizeFromTaskbar(FloatingGuiWindow frame) {
        if (frame == null) return;
        if (fullscreenGuiFrame == frame) {
            minimizeGuiFromFullscreen(frame);
            return;
        }
        if (!frame.isWindowShown()) return;
        frame.setRestoreAsFullscreen(false);
        persistWindow(frame);
        frame.hideWindow();
        if (topFrame == frame) topFrame = null;
        refreshTaskbar();
    }

    private void reloadFrameFromStore(FloatingGuiWindow frame) {
        if (frame == null) return;
        WindowStore.State st = WindowStore.read(this, frame.daemonId);
        if (st != null) frame.applyPersistedState(st);
    }

    private void restoreFromTaskbar(FloatingGuiWindow frame) {
        if (frame == null) return;
        reloadFrameFromStore(frame);
        if (isFullscreen(frame) || frame.shouldRestoreAsFullscreen()) {
            maximizeGuiWindow(frame);
        } else {
            activateOverlay(frame);
        }
    }

    /** Raise one floating window, release the others' IME focus, taskbar on top. */
    private void activateOverlay(FloatingGuiWindow frame) {
        if (frame == null) return;
        releaseAllWindowFocus(frame);
        frame.setRestoreAsFullscreen(false);
        persistWindow(frame);
        topFrame = frame;
        if (!frame.showWindow()) return;
        frame.raiseOverlay();
        bringTaskbarToFrontNow();
        if (topFrame != frame && frame.isWindowShown()) {
            topFrame = frame;
            frame.raiseOverlay();
        }
        refreshTaskbar();
    }

    @Override public void toggleFullscreen(FloatingGuiWindow window) {
        if (window == null) return;
        if (isFullscreen(window)) {
            restoreGuiFromFullscreen(window);
        } else {
            maximizeGuiWindow(window);
        }
    }

    /** Use the original Anland per-window Activity as a fullscreen exclusive display. */
    private void maximizeGuiWindow(FloatingGuiWindow frame) {
        if (frame == null) return;
        boolean already = isFullscreen(frame);
        minimizeOtherWindowsForFullscreen(frame);
        if (frame.isWindowShown()) frame.hideWindow();
        topFrame = null;
        if (!already) {
                frame.prepareFullscreenHost();
            frame.setRestoreAsFullscreen(true);
            persistWindow(frame);
            fullscreenGuiFrames.add(frame);
            fullscreenResumed.put(frame.daemonId, false);
        }
        fullscreenGuiFrame = frame;
        fullscreenActivityResumed = false;
        updateTaskbarForFullscreen();
        try {
            // A fullscreen Task for this window may already exist (background
            // fullscreen task or a task restored from Recents). Reuse it
            // instead of creating a second one.
            if (!AwlWindowActivity.moveTaskToFront(this, frame.daemonId)) {
                Awl.attachFullscreenWindow(this, frame.daemonId, frame.daemonTitle());
            }
        } catch (Throwable t) {
            fullscreenGuiFrames.remove(frame);
            fullscreenResumed.remove(frame.daemonId);
            if (fullscreenGuiFrame == frame) chooseActiveFullscreen();
            frame.clearFullscreenHost();
            frame.setRestoreAsFullscreen(false);
            persistWindow(frame);
            frame.showWindow();
            topFrame = frame;
            updateTaskbarForFullscreen();
            Toast.makeText(this, "无法进入全屏显示：" + t, Toast.LENGTH_LONG).show();
            return;
        }
        // OEMs may silently reject a background Activity start.
        main.postDelayed(() -> {
            if (isFullscreen(frame) && !AwlWindowActivity.isLive(frame.daemonId)) {
                fullscreenGuiFrames.remove(frame);
                fullscreenResumed.remove(frame.daemonId);
                if (fullscreenGuiFrame == frame) chooseActiveFullscreen();
                frame.clearFullscreenHost();
                frame.setRestoreAsFullscreen(false);
                persistWindow(frame);
                    activateOverlay(frame);
                updateTaskbarForFullscreen();
            }
        }, 1800);
        refreshTaskbar();
    }

    private void chooseActiveFullscreen() {
        if (fullscreenGuiFrames.isEmpty()) {
            fullscreenGuiFrame = null;
            fullscreenActivityResumed = false;
            return;
        }
        FloatingGuiWindow next = fullscreenGuiFrames.iterator().next();
        fullscreenGuiFrame = next;
        fullscreenActivityResumed = Boolean.TRUE.equals(
                fullscreenResumed.get(next.daemonId));
    }

    /** Return from the original fullscreen Activity to the floating window. */
    private void restoreGuiFromFullscreen(FloatingGuiWindow window) {
        if (window == null) return;
        fullscreenGuiFrames.remove(window);
        fullscreenResumed.remove(window.daemonId);
        if (fullscreenGuiFrame == window) chooseActiveFullscreen();
        window.clearFullscreenHost();
        window.setRestoreAsFullscreen(false);
        persistWindow(window);
        AwlWindowActivity.finishById(window.daemonId);
        if (taskbar == null || dismissedGuiIds.contains(window.daemonId)
                || !guiWindows.contains(window)) {
                updateTaskbarForFullscreen();
            return;
        }
        topFrame = window;
        window.showWindow();
        window.raiseOverlay();
        bringTaskbarToFrontNow();
        updateTaskbarForFullscreen();
        refreshTaskbar();
    }

    private void minimizeGuiFromFullscreen(FloatingGuiWindow window) {
        if (window == null) return;
        fullscreenGuiFrames.remove(window);
        fullscreenResumed.remove(window.daemonId);
        if (fullscreenGuiFrame == window) chooseActiveFullscreen();
        window.clearFullscreenHost();
        window.setRestoreAsFullscreen(true);
        persistWindow(window);
        AwlWindowActivity.finishById(window.daemonId);
        if (topFrame == window) topFrame = null;
        if (!fullscreenGuiFrames.isEmpty() && fullscreenGuiFrame != null) {
            // Show the next fullscreen task instead of dropping to home.
            Awl.attachFullscreenWindow(this, fullscreenGuiFrame.daemonId,
                    fullscreenGuiFrame.daemonTitle());
        }
        bringTaskbarToFront();
        updateTaskbarForFullscreen();
        refreshTaskbar();
    }

    private void unregisterFullscreenReceiver() {
        if (!fullscreenReceiverRegistered) return;
        fullscreenReceiverRegistered = false;
        try { unregisterReceiver(fullscreenGone); } catch (Exception ignored) { }
    }

    /** A click/focus on an overlay raises it above the other floating windows. */
    private void raiseWindow(FloatingWindowFrame frame) {
        if (frame == null || frame == topFrame || !frame.isWindowShown()) return;
        // Only the touched window may keep the temporary input focus/IME;
        // every other overlay goes back to NOT_FOCUSABLE so it can never
        // hold the IME away from the window the user is working in.
        releaseAllWindowFocus(frame);
        topFrame = frame;
        frame.raiseOverlay();
        if (!frame.isWindowShown()) topFrame = null;
        bringTaskbarToFrontNow();
        refreshTaskbar();
    }

    private void releaseAllWindowFocus(FloatingWindowFrame keep) {
        for (FloatingGuiWindow g : guiWindows) if (g != keep) g.releaseWindowFocus();
        for (TerminalWindow t : terminalWindows) if (t != keep) t.releaseWindowFocus();
    }

    private void persistWindow(FloatingGuiWindow w) {
        if (w == null || !guiWindows.contains(w)) return;
        long id = w.daemonId;
        Runnable old = pendingPersist.remove(id);
        if (old != null) main.removeCallbacks(old);
        Runnable task = () -> {
            pendingPersist.remove(id);
            writeWindowNow(w);
        };
        pendingPersist.put(id, task);
        main.postDelayed(task, 180);
    }

    private void writeWindowNow(FloatingGuiWindow w) {
        if (w == null || !guiWindows.contains(w)) return;
        WindowStore.State st = new WindowStore.State();
        st.opacity = w.windowAlpha() / 255f;
        st.windowScale = w.windowScalePercent() / 100f;
        st.titleBarDp = w.windowTitlebarHeightDp();
        st.borderDp = w.windowBorderWidthDp();
        st.fullscreen = isFullscreen(w) || w.shouldRestoreAsFullscreen();
        float density = getResources().getDisplayMetrics().density;
        st.widthDp = Math.max(220, Math.round(w.windowWidth() / density));
        st.heightDp = Math.max(160, Math.round(w.windowHeight() / density));
        WindowStore.write(this, w.daemonId, st);
    }

    private void cancelPersist(long id) {
        Runnable old = pendingPersist.remove(id);
        if (old != null) main.removeCallbacks(old);
    }

    private void deleteWindowFile(long id) {
        cancelPersist(id);
        WindowStore.delete(this, id);
    }

    private void flushWindowStore() {
        for (Runnable r : new ArrayList<>(pendingPersist.values())) main.removeCallbacks(r);
        pendingPersist.clear();
        for (FloatingGuiWindow w : new ArrayList<>(guiWindows)) writeWindowNow(w);
    }

    private FloatingGuiWindow createGuiWindow(Awl.WlWindow win) {
        int[] screen = Ui.screenSize(this);
        int sw = screen[0], sh = screen[1];
        int defW = prefs.defaultWindowWidth() > 0 ? prefs.defaultWindowWidth() : sw * 82 / 100;
        int defH = prefs.defaultWindowHeight() > 0 ? prefs.defaultWindowHeight() : sh * 54 / 100;
        int x = prefs.lastWindowX(win.id);
        int y = prefs.lastWindowY(win.id);
        int w = prefs.lastWindowW(win.id);
        int h = prefs.lastWindowH(win.id);
        WindowStore.State stored = WindowStore.read(this, win.id);
        if (stored != null && stored.widthDp > 0 && stored.heightDp > 0) {
            w = Math.max(Ui.dp(this, 220), Ui.dp(this, stored.widthDp));
            h = Math.max(Ui.dp(this, 160), Ui.dp(this, stored.heightDp));
        }
        if (w < Ui.dp(this, 260) || h < Ui.dp(this, 160)) {
            w = defW;
            h = defH;
        }
        if (x == Integer.MIN_VALUE || y == Integer.MIN_VALUE) {
            // No previous position for this id (e.g. restored from the file
            // after a process restart): cascade like the first open.
            int n = guiWindows.size();
            if (x == Integer.MIN_VALUE) x = Ui.dp(this, 12) + n * Ui.dp(this, 22);
            if (y == Integer.MIN_VALUE) y = Ui.dp(this, 34) + n * Ui.dp(this, 22);
        }
        x = Math.max(0, Math.min(x, Math.max(0, sw - w)));
        y = Math.max(0, Math.min(y, Math.max(0, sh - h)));
        int index = knownWindows.indexOf(win) + 1;
        if (index <= 0) index = guiWindows.size() + 1;
        FloatingGuiWindow frame = new FloatingGuiWindow(this, win.id, win.title, index, this,
                x, y, w, h, ++hostSeqCounter);
        if (stored != null) frame.applyPersistedState(stored);
        return frame;
    }

    @Override public void closeGuiWindow(FloatingGuiWindow window) {
        if (window == null) return;
        dismissedGuiIds.add(window.daemonId);
        deleteWindowFile(window.daemonId);
        if (isFullscreen(window)) {
            fullscreenGuiFrames.remove(window);
            fullscreenResumed.remove(window.daemonId);
            if (fullscreenGuiFrame == window) chooseActiveFullscreen();
            window.clearFullscreenHost();
            window.setRestoreAsFullscreen(false);
            persistWindow(window);
            AwlWindowActivity.finishById(window.daemonId);
            updateTaskbarForFullscreen();
        }
        AwlOverlayHost.close(window.daemonId);
        if (topFrame == window) topFrame = null;
        window.hideWindow();
        guiWindows.remove(window);
        refreshTaskbar();
        scheduleRefresh();
    }

    @Override public void showWindowMenu(Awl.WlWindow win, int anchorX) {
        final FloatingGuiWindow frame = findGui(win.id);
        OverlayPanel p = new OverlayPanel(this, Gravity.BOTTOM | Gravity.START,
                270, menuBottomInset(), 8, anchorX, true, true);
        p.setHeader(titleOf(win), "Anland 活动 · id " + win.id);
        final boolean fullscreen = frame != null && isFullscreen(frame);
        final boolean fullscreenActive = fullscreen && isFullscreenActive(frame);
        final boolean open = frame != null && frame.isWindowShown();
        WindowStore.State stored = WindowStore.read(this, win.id);
        // Per request the long-press label follows the persisted FSCREEN flag,
        // not the transient in-memory fullscreen set.
        final boolean fileFullscreen = stored != null && stored.fullscreen;
        p.addRow(p.menuRow(fileFullscreen ? "▣" : "□",
                fileFullscreen ? "窗口化" : "最大化",
                fileFullscreen ? "按 .window 的 FSCREEN=1 回到悬浮窗"
                        : "按 .window 的 FSCREEN=0 进入全屏 Task",
                v -> {
                    p.dismiss();
                    FloatingGuiWindow target = frame;
                    if (target == null) {
                        target = createGuiWindow(win);
                        guiWindows.add(target);
                        topFrame = target;
                        target.showWindow();
                    }
                    if (fileFullscreen) {
                        if (isFullscreen(target)) {
                            restoreGuiFromFullscreen(target);
                        } else {
                            // FSCREEN=1 but already minimized: windowize it.
                            target.setRestoreAsFullscreen(false);
                            persistWindow(target);
                            activateOverlay(target);
                        }
                    } else {
                        // FSCREEN=0: maximize, including a minimized window.
                        maximizeGuiWindow(target);
                    }
                }));
        boolean minimize = fullscreenActive || (!fullscreen && open);
        p.addRow(p.menuRow(minimize ? "—" : "▢",
                minimize ? "最小化窗口" : "恢复窗口",
                minimize ? "收入任务栏，Wayland 客户端保持运行"
                        : fullscreen ? "把这个全屏 Task 带到前台"
                        : "按收起前状态恢复窗口",
                v -> {
                    p.dismiss();
                    if (frame != null) {
                        if (minimize) minimizeFromTaskbar(frame);
                        else restoreFromTaskbar(frame);
                    } else {
                        toggleGuiWindow(win);
                    }
                }));
        p.addRow(p.menuRow("ⓘ", "窗口信息", "编号、命名与连接状态",
                v -> {
                    p.dismiss();
                    String state = frame == null
                            ? (win.attached ? "已 attach（非任务栏宿主）" : "未 attach")
                            : isFullscreen(frame) ? "原版 Anland 全屏独占"
                            : frame.isWindowShown() ? "已打开" : "已收入任务栏";
                    Toast.makeText(this, "窗口编号：" + win.id
                            + "\n活动名称：" + titleOf(win)
                            + "\n状态：" + state
                            + "\n宿主：Anland 悬浮任务栏", Toast.LENGTH_LONG).show();
                }));
        p.addRow(p.menuRow("✕", "删除窗口", "请求 Wayland 客户端关闭",
                v -> {
                    p.dismiss();
                    if (frame != null) closeGuiWindow(frame);
                    else AwlOverlayHost.close(win.id);
                    scheduleRefresh();
                }));
        p.addRow(p.menuRow("↩", "取消", null, v -> p.dismiss()));
        showPanel(p);
    }

    @Override public void openWindowDecoration(FloatingGuiWindow window) {
        showDecorationPanel(window, false);
    }

    @Override public void openTerminalDecoration(TerminalWindow window) {
        showDecorationPanel(window, true);
    }

    private void showDecorationPanel(FloatingWindowFrame frame, boolean terminal) {
        OverlayPanel p = new OverlayPanel(this, Gravity.CENTER, 340, 0, 8);
        p.setHeader("窗口装饰", frame == null ? "" : frame.titleText());
        if (frame == null) { showPanel(p); return; }
        addSeek(p, "窗口不透明度", 30, 100,
                Math.round(frame.windowAlpha() * 100f / 255f), "%",
                pct -> frame.setWindowAlpha(Math.round(pct * 255f / 100f)));
        addSeek(p, "窗口缩放", 50, 150, frame.windowScalePercent(), "%",
                frame::setWindowScalePercent);
        addSeek(p, "标题栏高度", 32, 64, frame.windowTitlebarHeightDp(), "dp",
                frame::setChromeTitlebarHeight);
        addSeek(p, "边框宽度", 0, 8, frame.windowBorderWidthDp(), "dp",
                frame::setChromeBorderWidth);
        if (terminal && frame instanceof TerminalWindow) {
            addSeek(p, "终端字号", 9, 26, prefs.terminalTextSizeSp(), "sp",
                    value -> ((TerminalWindow) frame).setFontSize(value));
        }
        p.addRow(buttonRow("恢复默认", "取消", v -> {
            frame.resetWindowStyle();
            if (terminal && frame instanceof TerminalWindow)
                ((TerminalWindow) frame).setFontSize(12);
            p.dismiss();
        }, v -> p.dismiss()));
        showPanel(p);
    }

    /* ---------------- terminal ---------------- */

    @Override public void showContainerPicker() {
        dismissPanel();
        ContainerPickerPanel p = new ContainerPickerPanel();
        showPanel(p);
    }

    @Override public void showSessionList() {
        dismissPanel();
        SessionListPanel p = new SessionListPanel();
        showPanel(p);
    }

    private void openTerminal(ContainerInfo c) {
        int seq = terminalSeq.getOrDefault(c.name, 0) + 1;
        terminalSeq.put(c.name, seq);
        String script = Droidspaces.terminalCommand(c);
        TermuxSession session;
        try {
            session = TermuxSession.open(this, c.name, seq, script);
        } catch (Throwable t) {
            Toast.makeText(this, "无法启动 Termux 终端：" + t, Toast.LENGTH_LONG).show();
            return;
        }
        sessions.add(session);
        int[] screen = Ui.screenSize(this);
        int sw = screen[0], sh = screen[1];
        int w = Math.max(Ui.dp(this, 320), sw * 9 / 10);
        int h = Math.max(Ui.dp(this, 240), sh * 55 / 100);
        int n = terminalWindows.size();
        int x = Math.max(0, (sw - w) / 2 + n * Ui.dp(this, 12));
        int y = Ui.dp(this, 40) + n * Ui.dp(this, 18);
        y = Math.max(0, Math.min(y, Math.max(0, sh - h)));
        TerminalWindow win;
        try {
            win = new TerminalWindow(this, session, this, x, y, w, h);
        } catch (Throwable t) {
            session.close();
            sessions.remove(session);
            Toast.makeText(this, "无法创建终端悬浮窗：" + t, Toast.LENGTH_LONG).show();
            return;
        }
        terminalWindows.add(win);
        topFrame = win;
        win.showWindow();
        bringTaskbarToFront();
        refreshTaskbar();
    }

    @Override public void closeTerminal(TerminalWindow window) {
        if (window == null) return;
        window.session.close();
        window.hideWindow();
        if (topFrame == window) topFrame = null;
        terminalWindows.remove(window);
        sessions.remove(window.session);
        refreshTaskbar();
    }

    /* ---------------- panels ---------------- */

    private void showPanel(OverlayPanel p) {
        dismissPanel();
        // Panels are NOT_FOCUSABLE overlays covering the screen; drop the
        // temporary IME focus of every float window so the panel owns input
        // and the keyboard does not stay attached to a window behind it.
        releaseAllWindowFocus(null);
        panel = p;
        p.show();
    }

    private void dismissPanel() {
        dismissStopDialog();
        if (panel != null) {
            panel.dismiss();
            panel = null;
        }
        startMenuPanel = null;
    }

    private void dismissStopDialog() {
        if (stopDialog != null) {
            stopDialog.dismiss();
            stopDialog = null;
        }
    }

    @Override public void showStartMenu(int anchorX) {
        // A second click on the start button while the start menu is open
        // collapses it; the other panels still switch back to the start menu.
        if (panel != null && panel == startMenuPanel && panel.isShown()) {
            dismissPanel();
            return;
        }
        OverlayPanel p = new OverlayPanel(this, Gravity.BOTTOM | Gravity.START,
                300, menuBottomInset(), 8, anchorX, true, true, true);
        // Tapping the start button while the menu is open must reach the
        // button (which toggles the menu) instead of being swallowed as an
        // outside touch that dismisses the menu first.
        p.setOutsideTouchFilter(e -> {
            if (taskbar == null) return true;
            if (taskbar.isStartButtonAt(e.getRawX(), e.getRawY())) return false;
            int[] origin = new int[2];
            p.root.getLocationOnScreen(origin);
            return !taskbar.isStartButtonAt(origin[0] + e.getX(), origin[1] + e.getY());
        });
        p.setHeader("开始菜单", "Droidspaces 容器 · 长按可关闭容器");
        // Right-to-left: close (×), settings gear, exit power.
        p.addHeaderAction(R.drawable.ic_exit_power, "退出悬浮窗任务栏", v -> {
            p.dismiss();
            shutdownTaskbar();
        });
        p.addHeaderAction("⚙", "设置菜单", v -> {
            p.dismiss();
            showSettingsMenu(anchorX);
        });
        addEnvButton(p);
        p.addRow(p.menuRow("…", "正在读取容器", "请稍候", v -> { }));
        showPanel(p);
        startMenuPanel = p;

        Droidspaces.loadAsync((containers, error) -> main.post(() -> {
            if (!p.isShown()) return;
            p.clearBody();
            addEnvButton(p);
            if (error != null && containers.isEmpty()) {
                p.addRow(p.menuRow("!", "读取容器失败", error, v -> { }));
                return;
            }
            if (containers.isEmpty()) {
                p.addRow(p.menuRow("▢", "没有容器", "未发现 Droidspaces 容器", v -> { }));
                return;
            }
            for (ContainerInfo c : containers) {
                View row = p.menuRow(c.running ? "▣" : "▢", c.name,
                        c.running
                                ? "已启动 · 点击打开应用 · 长按关闭容器"
                                : "未启动 · 点击自动启动并打开 · 长按关闭容器",
                        v -> {
                            p.dismiss();
                            showUserPicker(c, anchorX);
                        });
                row.setOnLongClickListener(v -> {
                    showStopContainerDialog(c, true);
                    return true;
                });
                p.addRow(row);
            }
            if (error != null)
                p.addRow(p.menuRow("!", "部分容器读取异常", error, v -> { }));
        }));
    }

    private void showUserPicker(ContainerInfo container, int anchorX) {
        OverlayPanel p = new OverlayPanel(this, Gravity.BOTTOM | Gravity.START,
                300, menuBottomInset(), 8, anchorX, true, true);
        boolean wasRunning = container.running;
        p.setHeader("选择用户", wasRunning
                ? container.name : container.name + " · 正在自动启动");
        p.setHeaderCloseAction(() -> {
            p.dismiss();
            showStartMenu(anchorX);
        });
        p.addRow(p.menuRow("…",
                wasRunning ? "正在查找用户" : "正在启动容器",
                wasRunning ? "users" : "容器未启动，正在自动启动…", v -> { }));
        showPanel(p);

        io.execute(() -> {
            boolean startedNow = wasRunning;
            if (!startedNow) startedNow = Droidspaces.startContainer(container);
            final boolean started = startedNow;
            ContainerInfo active = started
                    ? new ContainerInfo(container.name, container.configPath, true)
                    : container;
            java.util.List<String> users = started
                    ? DesktopApps.users(active)
                    : java.util.Collections.emptyList();
            main.post(() -> {
                if (!p.isShown()) return;
                p.clearBody();
                if (!started) {
                    p.setHeader("选择用户", container.name + " · 启动失败");
                    p.addRow(p.menuRow("!", "启动容器失败",
                            "无法自动启动 " + container.name + "，请检查 Droidspaces",
                            v -> { }));
                    p.addRow(p.menuRow("↻", "重试", "重新自动启动容器", v -> {
                        p.dismiss();
                        showUserPicker(container, anchorX);
                    }));
                    return;
                }
                p.setHeader("选择用户", container.name);
                if (users.isEmpty()) {
                    p.addRow(p.menuRow("!", "没有可启动用户",
                            "容器 /etc/passwd 与 users 均为空", v -> { }));
                    return;
                }
                for (String user : users) {
                    p.addRow(p.menuRow("◉", user,
                            "以 " + user + " 打开应用",
                            v -> {
                                p.dismiss();
                                showAppsMenu(active, user, anchorX);
                            }));
                }
            });
        });
    }

    private void showAppsMenu(ContainerInfo container, String user, int anchorX) {
        OverlayPanel p = new OverlayPanel(this, Gravity.BOTTOM | Gravity.START,
                340, menuBottomInset(), 8, anchorX, true, true);
        p.setHeader("应用", container.name + " · " + user);
        p.setHeaderCloseAction(() -> {
            p.dismiss();
            showStartMenu(anchorX);
        });
        p.addRow(p.menuRow("…", "正在读取应用", "解析容器内的 .desktop", v -> { }));
        showPanel(p);

        io.execute(() -> {
            // Entering a container from the start menu used to dead-end here
            // with "请先在终端启动容器".  Start it automatically instead;
            // showUserPicker normally already did this, so this is a fallback
            // for a container that stopped while the menus were open.
            boolean started = container.running;
            ContainerInfo active = container;
            if (!started) {
                started = Droidspaces.startContainer(container);
                if (started)
                    active = new ContainerInfo(container.name, container.configPath, true);
            }
            String root = started ? Droidspaces.containerRoot(active) : null;
            java.util.List<DesktopApp> apps = root == null
                    ? java.util.Collections.emptyList()
                    : DesktopApps.load(active, user, root);
            final ContainerInfo shown = active;
            final boolean running = started;
            main.post(() -> {
                if (!p.isShown()) return;
                p.clearBody();
                if (root == null) {
                    p.addRow(p.menuRow("!", "无法读取容器文件系统",
                            running ? "镜像 rootfs 未挂载"
                                    : "容器自动启动失败，请检查 Droidspaces", v -> { }));
                    return;
                }
                if (apps.isEmpty()) {
                    p.addRow(p.menuRow("▢", "没有应用",
                            "容器内未找到 .desktop 应用", v -> { }));
                    return;
                }
                p.addRow(p.menuRow("▦", apps.size() + " 个应用",
                        shown.name, v -> { }));
                addAppGrid(p, shown, apps, user, root);
            });
        });
    }

    /**
     * Long-press confirmation for a container row in the start menu or the
     * terminal picker.  The start menu closes as the dialog appears; the
     * terminal picker stays open underneath and is visible again after the
     * dialog closes, whichever button was pressed.
     */
    private void showStopContainerDialog(ContainerInfo c, boolean fromStartMenu) {
        if (c == null) return;
        if (fromStartMenu) dismissPanel();
        else dismissStopDialog();
        OverlayPanel p = new OverlayPanel(this, Gravity.CENTER, 340, 0, 8);
        p.setHeader("关闭容器", c.name);
        TextView msg = Ui.text(this,
                "确定要关闭容器 “" + c.name + "” 吗？\n\n"
                        + "将执行：" + Droidspaces.stopCommand(c.name),
                13, Ui.TEXT, false);
        msg.setLineSpacing(Ui.dpf(this, 3), 1f);
        msg.setPadding(Ui.dp(this, 4), Ui.dp(this, 8), Ui.dp(this, 4), Ui.dp(this, 4));
        p.addRow(msg);
        p.addRow(buttonRow("确定", "取消",
                v -> {
                    p.dismiss();
                    if (stopDialog == p) stopDialog = null;
                    stopContainer(c);
                },
                v -> {
                    p.dismiss();
                    if (stopDialog == p) stopDialog = null;
                }));
        stopDialog = p;
        p.show();
    }

    /** Run {@code droidspaces --name=<name> stop} and refresh an open picker. */
    private void stopContainer(ContainerInfo c) {
        if (c == null) return;
        Toast.makeText(this, "正在关闭容器 " + c.name + "…", Toast.LENGTH_SHORT).show();
        io.execute(() -> {
            boolean ok = Droidspaces.stopContainer(c);
            main.post(() -> {
                Toast.makeText(this, ok ? "已关闭容器 " + c.name : "关闭容器失败：" + c.name,
                        Toast.LENGTH_SHORT).show();
                if (panel instanceof ContainerPickerPanel && panel.isShown()) {
                    ((ContainerPickerPanel) panel).load();
                }
            });
        });
    }

    private void addAppGrid(OverlayPanel p, ContainerInfo container,
                            java.util.List<DesktopApp> apps, String user, String root) {
        int columns = 4;
        LinearLayout row = null;
        for (int i = 0; i < apps.size(); i++) {
            if (i % columns == 0) {
                row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                p.addRow(row);
            }
            DesktopApp app = apps.get(i);
            LinearLayout cell = new LinearLayout(this);
            cell.setOrientation(LinearLayout.VERTICAL);
            cell.setGravity(Gravity.CENTER_HORIZONTAL);
            cell.setPadding(Ui.dp(this, 4), Ui.dp(this, 8),
                    Ui.dp(this, 4), Ui.dp(this, 8));

            CircleImageView icon = new CircleImageView(this);
            android.graphics.drawable.GradientDrawable circle =
                    new android.graphics.drawable.GradientDrawable();
            circle.setShape(android.graphics.drawable.GradientDrawable.OVAL);
            circle.setColor(0xff26313b);
            icon.setBackground(circle);
            icon.setPadding(Ui.dp(this, 3), Ui.dp(this, 3),
                    Ui.dp(this, 3), Ui.dp(this, 3));
            cell.addView(icon, new LinearLayout.LayoutParams(
                    Ui.dp(this, 52), Ui.dp(this, 52)));

            TextView name = Ui.text(this, app.name, 11, Ui.TEXT, false);
            name.setGravity(Gravity.CENTER);
            name.setMaxLines(2);
            name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            nlp.topMargin = Ui.dp(this, 5);
            cell.addView(name, nlp);

            icon.setTag(app.iconKey());
            iconLoader.load(app, root, (key, bitmap) -> {
                if (key.equals(icon.getTag())) icon.setImageBitmap(bitmap);
            });
            cell.setOnClickListener(v -> {
                p.dismiss();
                Toast.makeText(this, "正在启动 " + app.name, Toast.LENGTH_SHORT).show();
                Droidspaces.launchAppAsync(container, app, user);
            });
            row.addView(cell, new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        }
        // Fill the last row so its cells keep the same width.
        if (row != null) {
            int rest = columns - (apps.size() % columns);
            for (int i = 0; i < rest && rest < columns; i++) {
                row.addView(new View(this), new LinearLayout.LayoutParams(
                        0, 1, 1f));
            }
        }
    }

    private void addEnvButton(OverlayPanel p) {
        TextView b = Ui.text(this, "env", 13, Ui.ACCENT, true);
        b.setGravity(Gravity.CENTER);
        b.setPadding(0, Ui.dp(this, 9), 0, Ui.dp(this, 9));
        android.graphics.drawable.GradientDrawable border =
                new android.graphics.drawable.GradientDrawable();
        border.setColor(0x00000000);
        border.setStroke(1, 0xff3daee9);
        border.setCornerRadius(Ui.dp(this, 5));
        b.setBackground(border);
        b.setOnClickListener(v -> showEnvEditor());
        LinearLayout holder = new LinearLayout(this);
        holder.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 6));
        holder.addView(b, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        p.addRow(holder);
    }

    private TerminalEditText envField(String text) {
        TerminalEditText e = new TerminalEditText(this);
        e.setHint("# XDG_RUNTIME_DIR=/run/anland");
        e.setText(text);
        return e;
    }

    private void showEnvEditor() {
        OverlayPanel p = new OverlayPanel(this, Gravity.CENTER, 700, 0, 8);
        p.setInputFocusable();
        p.setHeader("环境变量", "droidspaces -E · 终端与 GUI 应用共用");

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);

        TextView path = Ui.text(this, EnvConfig.path(), 10, Ui.GREEN, false);
        path.setTypeface(android.graphics.Typeface.MONOSPACE);
        path.setTextIsSelectable(true);
        col.addView(path);

        TextView hint = Ui.text(this,
                "# 每行一个 KEY=VALUE；空行和 # 注释由 droidspaces 忽略",
                10, Ui.MUTED, false);
        hint.setTypeface(android.graphics.Typeface.MONOSPACE);
        hint.setPadding(0, Ui.dp(this, 3), 0, Ui.dp(this, 7));
        col.addView(hint);

        TerminalEditText edit = envField(EnvConfig.raw());
        FrameLayout box = new FrameLayout(this);
        box.setBackground(Ui.rounded(0xff06090d, 6, 0xff34404b, 1, this));
        box.setPadding(Ui.dp(this, 1), Ui.dp(this, 1),
                Ui.dp(this, 1), Ui.dp(this, 1));
        box.addView(edit, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT));
        int h = Math.min(Ui.dp(this, 380),
                Math.max(Ui.dp(this, 220), Ui.screenSize(this)[1] / 3));
        col.addView(box, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, h));
        p.addRow(col);

        p.addRow(buttonRow("保存", "取消", v -> {
            if (EnvConfig.save(edit.getText().toString())) {
                Toast.makeText(this,
                        "已写入 env.conf（终端及新启动的应用生效）",
                        Toast.LENGTH_SHORT).show();
                p.dismiss();
            } else {
                Toast.makeText(this, "保存失败", Toast.LENGTH_SHORT).show();
            }
        }, v -> p.dismiss()));
        showPanel(p);
        main.postDelayed(() -> {
            edit.requestFocus();
            edit.requestFocusFromTouch();
            android.view.inputmethod.InputMethodManager imm =
                    (android.view.inputmethod.InputMethodManager) getSystemService(
                            android.content.Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.showSoftInput(edit, 0);
        }, 140);
    }

    private void showSettingsMenu(int anchorX) {
        OverlayPanel p = new OverlayPanel(this, Gravity.BOTTOM | Gravity.START,
                300, menuBottomInset(), 8, anchorX, true, true);
        p.setHeader("设置菜单", "Anland 设置与任务栏选项");
        p.addRow(p.menuRow("⚙", "Anland 设置", "IME、显示缩放、XWayland",
                v -> {
                    p.dismiss();
                    try {
                        showAnlandSettings();
                    } catch (Throwable t) {
                        Toast.makeText(this, "打开设置失败：" + t, Toast.LENGTH_LONG).show();
                    }
                }));
        p.addRow(p.menuRow("▤", "任务栏与终端", "透明度、标题栏高度、终端字号",
                v -> { p.dismiss(); showTaskbarSettings(); }));
        p.addRow(p.menuRow(">_", "容器与终端", "扫描 Droidspaces 容器并新建终端会话",
                v -> { p.dismiss(); showContainerPicker(); }));
        p.addRow(p.menuRow("⟳", "刷新 Linux 活动", "重新读取 anland.host 窗口列表",
                v -> { p.dismiss(); refreshWindows(); Toast.makeText(this, "正在刷新活动…", Toast.LENGTH_SHORT).show(); }));
        p.addRow(p.menuRow("ⓘ", "关于", "Anland 悬浮任务栏",
                v -> { p.dismiss(); Toast.makeText(this,
                        "Anland 悬浮任务栏\n沉浸式全屏 · 多窗口 · Droidspaces 终端",
                        Toast.LENGTH_LONG).show(); }));
        p.addRow(p.menuRow("⏻", "退出悬浮任务栏", "关闭任务栏、终端和所有宿主窗口",
                v -> { p.dismiss(); shutdownTaskbar(); }));
        showPanel(p);
    }

    /**
     * Settings are rendered inside the overlay service rather than launching
     * WlSettingsActivity.  A foreground overlay service can be denied a
     * background Activity start by some Android 10–16 OEMs; doing it in-window
     * makes the start-menu entry deterministic and keeps the taskbar visible.
     */
    private void showAnlandSettings() {
        OverlayPanel p = new OverlayPanel(this, Gravity.CENTER, 360, 0, 8);
        p.setHeader("Anland 设置", "软键盘、显示缩放、XWayland");

        LinearLayout form = Ui.column(this);
        form.addView(sectionTitle("软键盘模式"));
        int ime = getSharedPreferences("awl", MODE_PRIVATE).getInt("ime_mode", 0) != 0 ? 1 : 0;
        RadioGroup imeRg = radioGroup(
                new String[]{"让位（surface 缩到键盘上方，客户端 reflow）",
                        "覆盖（键盘悬浮在窗口上方，surface 不变）"},
                ime, which -> getSharedPreferences("awl", MODE_PRIVATE).edit()
                        .putInt("ime_mode", which).apply());
        form.addView(imeRg);
        p.addRow(form);

        addConfigSeek(p, "显示缩放", "zoom", 50, 300, 100, "%");

        LinearLayout scaleBox = Ui.column(this);
        scaleBox.addView(sectionTitle("窗口缩放方式"));
        int mode = WlBinder.configGet("scale_mode");
        if (mode < 0 || mode > 2) mode = 0;
        scaleBox.addView(radioGroup(
                new String[]{"拉伸（填满窗口，比例可能失真）",
                        "等比缩放（完整显示，居中留黑边）",
                        "原始大小（1:1 居中）"},
                mode, which -> WlBinder.configSet("scale_mode", which)));
        p.addRow(scaleBox);

        LinearLayout switches = Ui.column(this);
        switches.addView(sectionTitle("兼容性"));
        Switch x11 = switchRow("启用 XWayland 缩放",
                WlBinder.configGet("xwayland_scale") != 0,
                on -> WlBinder.configSet("xwayland_scale", on));
        switches.addView(x11);
        p.addRow(switches);

        p.addRow(buttonRow("关闭", null, v -> p.dismiss(), null));
        showPanel(p);
    }

    private TextView sectionTitle(String text) {
        TextView t = Ui.text(this, text, 13, Ui.ACCENT, true);
        t.setPadding(0, Ui.dp(this, 12), 0, Ui.dp(this, 4));
        return t;
    }

    private RadioGroup radioGroup(String[] labels, int selected, IntConsumer cb) {
        RadioGroup group = new RadioGroup(this);
        group.setOrientation(RadioGroup.VERTICAL);
        int[] ids = new int[labels.length];
        for (int i = 0; i < labels.length; i++) {
            RadioButton rb = new RadioButton(this);
            rb.setId(ids[i] = View.generateViewId());
            rb.setText(labels[i]);
            rb.setTextSize(12);
            rb.setTextColor(Ui.TEXT);
            group.addView(rb);
        }
        group.setOnCheckedChangeListener((g, id) -> {
            for (int i = 0; i < ids.length; i++) {
                if (ids[i] == id) {
                    cb.accept(i);
                    return;
                }
            }
        });
        if (selected >= 0 && selected < ids.length) group.check(ids[selected]);
        return group;
    }

    private Switch switchRow(String text, boolean checked, IntConsumer cb) {
        Switch sw = new Switch(this);
        sw.setText(text);
        sw.setTextSize(12);
        sw.setTextColor(Ui.TEXT);
        sw.setChecked(checked);
        sw.setOnCheckedChangeListener((b, on) -> cb.accept(on ? 1 : 0));
        return sw;
    }

    private void addConfigSeek(OverlayPanel p, String label, String key,
                               int min, int max, int def, String unit) {
        int got = WlBinder.configGet(key);
        int cur = (got < min || got > max) ? def : got;
        LinearLayout box = Ui.column(this);
        box.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 2));
        TextView title = Ui.text(this, label + "  " + cur + unit, 13, Ui.TEXT, true);
        SeekBar bar = new SeekBar(this);
        bar.setMax(max - min);
        bar.setProgress(Math.max(0, Math.min(max - min, cur - min)));
        final int[] value = {cur};
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                value[0] = min + progress;
                title.setText(label + "  " + value[0] + unit);
            }
            @Override public void onStartTrackingTouch(SeekBar sb) { }
            @Override public void onStopTrackingTouch(SeekBar sb) {
                WlBinder.configSet(key, value[0]);
            }
        });
        box.addView(title);
        box.addView(bar, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(this, 38)));
        p.addRow(box);
    }

    private void showTaskbarSettings() {
        OverlayPanel p = new OverlayPanel(this, Gravity.CENTER, 346, 0, 8);
        p.setHeader("任务栏与终端", "即时生效，保存在本机");
        addSeek(p, "任务栏不透明度", 25, 100, Math.round(prefs.taskbarAlpha() * 100f / 255f), "%",
                pct -> {
                    prefs.setTaskbarAlpha(Math.round(pct * 255f / 100f));
                    if (taskbar != null) taskbar.applyTaskbarAlpha();
                });
        addSeek(p, "浮窗不透明度", 30, 100, Math.round(prefs.windowAlpha() * 100f / 255f), "%",
                pct -> {
                    int a = Math.round(pct * 255f / 100f);
                    prefs.setWindowAlpha(a);
                    for (FloatingGuiWindow w : guiWindows) w.setWindowAlpha(a);
                    for (TerminalWindow w : terminalWindows) w.setWindowAlpha(a);
                });
        addSeek(p, "终端字号", 9, 26, prefs.terminalTextSizeSp(), "sp",
                value -> {
                    prefs.setTerminalTextSizeSp(value);
                    for (TerminalWindow w : terminalWindows) w.setFontSize(value);
                });
        p.addRow(buttonRow("关闭", null, v -> p.dismiss(), null));
        showPanel(p);
    }

    private interface IntConsumer { void accept(int value); }

    private void addSeek(OverlayPanel p, String label, int min, int max, int value,
                         String unit, IntConsumer cb) {
        LinearLayout box = Ui.column(this);
        box.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 4));
        TextView title = Ui.text(this, label + "  " + value + unit, 13, Ui.TEXT, true);
        SeekBar bar = new SeekBar(this);
        bar.setMax(max - min);
        bar.setProgress(Math.max(0, Math.min(max - min, value - min)));
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                int v = min + progress;
                title.setText(label + "  " + v + unit);
                if (fromUser) cb.accept(v);
            }
            @Override public void onStartTrackingTouch(SeekBar sb) { }
            @Override public void onStopTrackingTouch(SeekBar sb) { }
        });
        box.addView(title);
        box.addView(bar, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(this, 40)));
        p.addRow(box);
    }

    private View buttonRow(String left, String right, View.OnClickListener leftClick,
                           View.OnClickListener rightClick) {
        LinearLayout row = Ui.row(this);
        row.setPadding(0, Ui.dp(this, 12), 0, 0);
        TextView l = Ui.text(this, left, 14, Ui.ACCENT, true);
        l.setGravity(Gravity.CENTER);
        l.setPadding(0, Ui.dp(this, 10), 0, Ui.dp(this, 10));
        l.setOnClickListener(leftClick);
        row.addView(l, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        if (right != null) {
            TextView r = Ui.text(this, right, 14, Ui.MUTED, false);
            r.setGravity(Gravity.CENTER);
            r.setPadding(0, Ui.dp(this, 10), 0, Ui.dp(this, 10));
            r.setOnClickListener(rightClick);
            row.addView(r, new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        }
        return row;
    }

    private float density() {
        return getResources().getDisplayMetrics().density;
    }

    /** Taskbar height in dp (OverlayPanel expects dp). */
    private int taskbarHeight() {
        int px = taskbar != null ? taskbar.taskbarHeight() : Ui.dp(this, 58);
        return Math.max(1, Math.round(px / density()));
    }

    /** Exact screen-bottom inset of the taskbar top, converted to dp. */
    private int menuBottomInset() {
        if (taskbar != null) {
            int[] screen = Ui.screenSize(this);
            int top = taskbar.topOnScreen();
            if (top > 0 && top < screen[1]) {
                return Math.max(0, Math.round((screen[1] - top) / density()));
            }
        }
        return taskbarHeight();
    }

    /** The taskbar must always be the topmost overlay, even after a window raises. */
    private void bringTaskbarToFront() {
        if (taskbarRaisePending) return;
        taskbarRaisePending = true;
        main.post(() -> {
            taskbarRaisePending = false;
            bringTaskbarToFrontNow();
        });
    }

    /** Ordered activation: active window first, then the taskbar above it. */
    private void bringTaskbarToFrontNow() {
        if (taskbar != null) taskbar.bringToFrontOnScreen();
        if (panel != null && panel.isShown()) panel.bringToFrontOnScreen();
    }

    /**
     * v25_2 fullscreen semantics: a full-display window shrinks the taskbar to
     * the translucent strip, but expanding the strip never resizes/minimizes
     * that window — the bar simply overlays the bottom as the topmost layer.
     */
    private void updateTaskbarForFullscreen() {
        if (taskbar == null) return;
        if (!fullscreenFrames.isEmpty() || !fullscreenGuiFrames.isEmpty()) {
            if (!taskbar.isCollapsed()) {
                taskbar.setCollapsed(true);
                autoCollapsedForFullscreen = true;
            }
        } else if (autoCollapsedForFullscreen) {
            autoCollapsedForFullscreen = false;
            taskbar.setCollapsed(false);
        }
        bringTaskbarToFront();
    }

    private static String titleOf(Awl.WlWindow w) {
        return w.title == null || w.title.trim().isEmpty() ? "Linux 窗口 " + w.id : w.title.trim();
    }

    private static String titleOf(FloatingGuiWindow w) {
        String t = w.daemonTitle();
        return t == null || t.trim().isEmpty() ? "Linux 窗口 " + w.daemonId : t.trim();
    }

    /* ---------------- inner panels ---------------- */

    private final class ContainerPickerPanel extends OverlayPanel {
        private final LinearLayout list;
        private final TextView status;
        private final TextView refresh;

        ContainerPickerPanel() {
            super(TaskbarService.this, Gravity.CENTER, 360, 0, 8);
            setHeader("终端模拟器", "Droidspaces 容器 · 已启动优先，再按名称排序");
            status = Ui.text(TaskbarService.this, "正在扫描 " + Droidspaces.CONTAINERS_DIR + " …",
                    12, Ui.MUTED, false);
            status.setPadding(0, Ui.dp(TaskbarService.this, 8), 0, Ui.dp(TaskbarService.this, 8));
            addRow(status);
            list = Ui.column(TaskbarService.this);
            ScrollView sc = new ScrollView(TaskbarService.this);
            sc.setFillViewport(false);
            sc.addView(list);
            addRow(sc);
            sc.setLayoutParams(new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(TaskbarService.this, 360)));
            LinearLayout footer = Ui.row(TaskbarService.this);
            footer.setPadding(0, Ui.dp(TaskbarService.this, 8), 0, 0);
            refresh = Ui.text(TaskbarService.this, "刷新", 14, Ui.ACCENT, true);
            refresh.setGravity(Gravity.CENTER);
            refresh.setPadding(0, Ui.dp(TaskbarService.this, 10), 0, Ui.dp(TaskbarService.this, 10));
            refresh.setOnClickListener(v -> load());
            footer.addView(refresh, new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            TextView close = Ui.text(TaskbarService.this, "关闭", 14, Ui.MUTED, false);
            close.setGravity(Gravity.CENTER);
            close.setPadding(0, Ui.dp(TaskbarService.this, 10), 0, Ui.dp(TaskbarService.this, 10));
            close.setOnClickListener(v -> dismiss());
            footer.addView(close, new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            addRow(footer);
            load();
        }

        private void load() {
            status.setText("正在扫描容器配置…");
            list.removeAllViews();
            Droidspaces.loadAsync((containers, error) -> main.post(() -> {
                if (!isShown()) return;
                if (error != null && containers.isEmpty()) {
                    status.setText("读取失败：" + error);
                    return;
                }
                status.setText(containers.isEmpty()
                        ? "未找到容器。请确认 " + Droidspaces.CONTAINERS_DIR + "/*/container.config 可读（需要 root）。"
                        : "共 " + containers.size() + " 个容器 · 点击打开终端 · 长按关闭容器");
                for (ContainerInfo c : containers) list.addView(containerRow(c));
            }));
        }

        private View containerRow(ContainerInfo c) {
            LinearLayout row = Ui.row(TaskbarService.this);
            row.setPadding(Ui.dp(TaskbarService.this, 10), Ui.dp(TaskbarService.this, 12),
                    Ui.dp(TaskbarService.this, 10), Ui.dp(TaskbarService.this, 12));
            row.setBackground(Ui.ripple(TaskbarService.this, 0x22ffffff, Ui.dp(TaskbarService.this, 8)));
            TextView dot = Ui.text(TaskbarService.this, "●", 14,
                    c.running ? Ui.GREEN : 0xff6b7784, false);
            dot.setMinWidth(Ui.dp(TaskbarService.this, 28));
            row.addView(dot);
            LinearLayout texts = Ui.column(TaskbarService.this);
            texts.addView(Ui.text(TaskbarService.this, c.name, 15, Ui.TEXT, true));
            TextView st = Ui.text(TaskbarService.this, c.statusLabel(), 11,
                    c.running ? 0xff9fe6b4 : Ui.MUTED, false);
            st.setPadding(0, Ui.dp(TaskbarService.this, 2), 0, 0);
            texts.addView(st);
            row.addView(texts, new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            TextView go = Ui.text(TaskbarService.this, "›", 20, Ui.ACCENT, false);
            row.addView(go);
            row.setOnClickListener(v -> {
                dismiss();
                openTerminal(c);
            });
            row.setOnLongClickListener(v -> {
                // The picker stays open while the confirmation is shown and
                // is restored after either button press.
                showStopContainerDialog(c, false);
                return true;
            });
            return row;
        }
    }

    private final class SessionListPanel extends OverlayPanel {
        SessionListPanel() {
            super(TaskbarService.this, Gravity.CENTER, 360, 0, 8);
            setHeader("终端会话", sessions.isEmpty()
                    ? "还没有终端会话" : "共 " + sessions.size() + " 个会话 · 点击恢复");
            ScrollView sc = new ScrollView(TaskbarService.this);
            LinearLayout list = Ui.column(TaskbarService.this);
            for (TermuxSession s : new ArrayList<>(sessions)) {
                list.addView(sessionRow(s));
            }
            sc.addView(list);
            addRow(sc);
            sc.setLayoutParams(new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(TaskbarService.this, 300)));
            LinearLayout footer = Ui.row(TaskbarService.this);
            footer.setPadding(0, Ui.dp(TaskbarService.this, 8), 0, 0);
            TextView add = Ui.text(TaskbarService.this, "＋ 新建会话", 14, Ui.ACCENT, true);
            add.setGravity(Gravity.CENTER);
            add.setPadding(0, Ui.dp(TaskbarService.this, 10), 0, Ui.dp(TaskbarService.this, 10));
            add.setOnClickListener(v -> { dismiss(); showContainerPicker(); });
            footer.addView(add, new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            TextView close = Ui.text(TaskbarService.this, "关闭", 14, Ui.MUTED, false);
            close.setGravity(Gravity.CENTER);
            close.setPadding(0, Ui.dp(TaskbarService.this, 10), 0, Ui.dp(TaskbarService.this, 10));
            close.setOnClickListener(v -> dismiss());
            footer.addView(close, new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            addRow(footer);
        }

        private View sessionRow(TermuxSession s) {
            LinearLayout row = Ui.row(TaskbarService.this);
            row.setPadding(Ui.dp(TaskbarService.this, 10), Ui.dp(TaskbarService.this, 10),
                    Ui.dp(TaskbarService.this, 10), Ui.dp(TaskbarService.this, 10));
            row.setBackground(Ui.ripple(TaskbarService.this, 0x22ffffff, Ui.dp(TaskbarService.this, 8)));
            LinearLayout texts = Ui.column(TaskbarService.this);
            texts.addView(Ui.text(TaskbarService.this, s.container + " " + s.sequence,
                    15, Ui.TEXT, true));
            texts.addView(Ui.text(TaskbarService.this,
                    s.isRunning() ? "运行中" : "已退出", 11,
                    s.isRunning() ? 0xff9fe6b4 : Ui.MUTED, false));
            row.addView(texts, new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            TextView close = Ui.text(TaskbarService.this, "✕", 16, Ui.MUTED, false);
            close.setPadding(Ui.dp(TaskbarService.this, 12), Ui.dp(TaskbarService.this, 4),
                    Ui.dp(TaskbarService.this, 4), Ui.dp(TaskbarService.this, 4));
            close.setOnClickListener(v -> {
                dismiss();
                TerminalWindow win = findTerminal(s);
                if (win != null) closeTerminal(win);
                else { s.close(); sessions.remove(s); refreshTaskbar(); }
            });
            row.addView(close);
            row.setOnClickListener(v -> {
                dismiss();
                TerminalWindow win = findTerminal(s);
                if (win != null) {
                    topFrame = win;
                    win.showWindow();
                    bringTaskbarToFront();
                    if (topFrame != win && win.isWindowShown()) {
                        topFrame = win;
                        win.raiseOverlay();
                    }
                } else {
                    openTerminalForExisting(s);
                }
            });
            return row;
        }
    }

    private TerminalWindow findTerminal(TermuxSession s) {
        for (TerminalWindow w : terminalWindows) if (w.session == s) return w;
        return null;
    }

    private void openTerminalForExisting(TermuxSession s) {
        int[] screen = Ui.screenSize(this);
        int sw = screen[0], sh = screen[1];
        int w = Math.max(Ui.dp(this, 320), sw * 9 / 10);
        int h = Math.max(Ui.dp(this, 240), sh * 55 / 100);
        int x = Math.max(0, (sw - w) / 2);
        int y = Ui.dp(this, 40);
        TerminalWindow win = new TerminalWindow(this, s, this, x, y, w, h);
        terminalWindows.add(win);
        topFrame = win;
        win.showWindow();
        bringTaskbarToFront();
        refreshTaskbar();
    }

    @Override public void onTaskbarCollapsed(boolean collapsed) {
        // The taskbar is an overlay, not a layout boundary: collapsing or
        // expanding it never resizes the floating windows.
    }

    @Override public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        for (FloatingGuiWindow w : guiWindows) w.refreshScreenSize();
        for (TerminalWindow w : terminalWindows) w.refreshScreenSize();
        // WindowManager overlay geometry is not recalculated for orientation
        // changes on all OEMs; rebuild the taskbar window explicitly.
        if (taskbar != null) main.post(this::reloadTaskbar);
    }

    private void reloadTaskbar() {
        if (taskbar == null) return;
        boolean wasCollapsed = taskbar.isCollapsed();
        dismissPanel();
        taskbar.hideTaskbar();
        taskbar = null;
        TaskbarView fresh = new TaskbarView(this, this);
        if (!fresh.showTaskbar()) {
            Toast.makeText(this, "旋转屏幕后无法重建任务栏", Toast.LENGTH_LONG).show();
            return;
        }
        taskbar = fresh;
        if (wasCollapsed) taskbar.setCollapsed(true);
        updateTaskbarForFullscreen();
        bringTaskbarToFrontNow();
        refreshWindows();
    }

    @Override public void stopTaskbar() { shutdownTaskbar(); }

    private Notification buildNotification() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = getSystemService(NotificationManager.class);
            NotificationChannel ch = new NotificationChannel(CHANNEL, "Anland 悬浮任务栏",
                    NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("保持悬浮任务栏、终端和 Linux 窗口运行");
            ch.setShowBadge(false);
            if (nm != null) nm.createNotificationChannel(ch);
        }
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop = PendingIntent.getService(this, 1,
                new Intent(this, TaskbarService.class).setAction(ACTION_STOP),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL)
                : new Notification.Builder(this);
        b.setContentTitle("Anland 悬浮任务栏")
                .setContentText("任务栏、终端与 Linux GUI 活动正在运行")
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setOngoing(true)
                .setShowWhen(false)
                .setContentIntent(open)
                .addAction(android.R.drawable.ic_delete, "退出", stop);
        return b.build();
    }
}
