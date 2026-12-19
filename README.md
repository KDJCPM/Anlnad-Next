# Anland — a Wayland host for Android

**English** | [简体中文](README_CN.md)

Anland runs the graphical Linux apps of a container on a **rooted Android** device and shows each of them as a **native Android window** — its own entry in the app switcher, its own Surface, its own soft-keyboard focus. There is no virtual screen and no mirroring: every app gets a real window, and Android's own compositor keeps drawing the screen.

It ships as a SukiSU/KernelSU module (`anland-awl`): a root daemon, a host APK, and the session inside the container. The companion launcher [anland-shell](https://github.com/SuperTurtleDev/anland-shell) manages the containers and starts the apps.

> [!IMPORTANT]
> **Branch status.** `main` is the active development branch — the refactored 6.x
> architecture. As a consequence of the rewrite it does not yet reach the feature
> completeness of 5.x: if you want stability and the full desktop experience, use
> the [`legacy`](https://github.com/SuperTurtleDev/anland/tree/legacy) branch
> (5.x) instead. 5.x stays in maintenance until 6.x catches up with the 5.x
> feature set (complete desktop, virtual keyboard, accessibility, …).
> Maintenance is bug fixes only — and only functional bugs that affect usage;
> intermittent glitches that a restart of the consumer app clears are out of
> scope.

**Why the rewrite?** 5.x exchanged frames over a private display protocol (the
"Anland Display Protocol"): every compositor — KWin, Weston, … — needed its own
adaptation backend written against that protocol, and each of those had to be
maintained separately. The 6.x refactor makes Wayland itself the frame-exchange
protocol, so stock compositors work unmodified and only the host side needs
maintaining.

## Why it is not a standard compositor

A standard Wayland compositor — Weston, Sway, a desktop session — takes over a machine's display: it owns the whole screen, composites every client into one output, reads input from evdev, and clients reach it through the `wayland-0` socket. On a phone that model degrades into "one fullscreen remote-desktop window". Anland keeps the protocol half of a compositor and replaces the display half with Android itself:

| | Standard compositor | Anland |
|---|---|---|
| Screen | Owns the display, composites everything into one output | Owns no display — Android's SurfaceFlinger keeps compositing |
| Windows | Internal window management inside a single output | Every `xdg_toplevel` becomes one real Android window (its own Activity and Surface) |
| Connection | A `wayland-0` unix socket file | No socket file — connections are fds passed over Android binder |
| Client identity | All clients are the same session user | Every client connects with its own uid; windows are owned per app |
| Input | evdev/libinput from DRM devices | Each window's Android touch/key/IME events, translated to Wayland |
| Lifecycle | A user session process | A root daemon in its own SELinux domain — not an app uid, so OEM "battery optimization" cannot freeze it |

What that design buys you:

- **Linux windows are first-class Android windows.** They appear in the app switcher, split-screen and behave like ordinary app windows — each with its own focus and its own IME state, candidates following the cursor.
- **Hidden windows park their clients.** With no Android surface attached, the daemon stops draining that window's buffers, so a minimized Linux app neither spins nor burns GPU frames.
- **Foreground apps are scheduled like foreground apps.** While a window is attached, its client's whole process tree is moved into Android's top-app cgroups — the Linux app in front of you is scheduled like any foreground Android app, not like a background daemon.
- **X11 apps included.** The in-container session runs a patched rootless Xwayland, so X11 apps show up as windows the same way Wayland apps do.
- **Real-device fixes the stock stack lacks.** A bubblewrap that survives KernelSU+SuSFS fake mount ids, and an Xwayland that does accelerated GL on Adreno GPUs (kgsl/turnip) — see `patches/`.
- **Any Android app can join in.** The `libawl` client library lets a third-party app connect over binder and host its own Wayland windows, scoped to that app's uid.

## Floating taskbar (Android host)

The host APK also has a **floating taskbar** mode. A foreground service creates a
bottom `TYPE_APPLICATION_OVERLAY` taskbar and hosts each Linux GUI toplevel in a
movable/resizable overlay window; the Activity remains as an immersive
full-screen base and hides the status/navigation bars on Android 10–16 (legacy
`SYSTEM_UI_FLAG_*` on API 29, `WindowInsetsController` on API 30+).

- Start menu: a "Start menu" titlebar with close, settings and exit buttons
  (right to left). The scrollable body lists Droidspaces containers; picking
  one asks which container user to run as (the `users` command plus the
  container's `/etc/passwd`), then opens that user's "Apps" menu. It reads
  `~/.local/share/applications` and `/usr/share/applications` `.desktop` files
  from the container rootfs, shows icons clipped to circles (fetched from the
  container's icon themes) and falls back to a first-letter tile. The app
  menu's close button returns to the container list; the gear opens the old
  settings menu, renamed "Settings", whose titlebar close button dismisses it.
  Clicking a stopped container starts it automatically before the user list is
  read. Long-pressing a container asks whether to stop it with
  `droidspaces --name=… stop`; the start menu closes as the confirmation
  appears, and Cancel only dismisses the dialog. Clicking the start button
  while the start menu is open collapses it. Long-press the start button to
  collapse the taskbar to a translucent black strip; drag the strip right to
  expand.
- Linux GUI processes that connect AFTER the taskbar starts are automatically
  assigned a v25_2 Termux:Float window. Windows already connected when the
  taskbar starts remain taskbar entries until opened manually. The exact
  KWin/Konsole titlebar layout and drawables from the `konsole-float-v25_2.patch`
  (gradient bar, accent line, rounded border, edge resize, drag, double-tap
  maximize). A tap re-adds that window at the top of WindowManager, preserving
  its state/IME like v25_2's `raiseToFrontPreservingState()`. The titlebar shows
  the Linux activity name; its buttons are window decoration, keyboard,
  minimize, maximize and close.
- Window movement follows v25_2 `WindowGeometry.move()`: only display bounds clamp
  the window, so it can be dragged down behind the taskbar. The taskbar is a
  topmost overlay, not a layout boundary.
- Activity z-order: the taskbar is always topmost. A held touch (~180ms)
  raises a floating window without lifting the finger; taps and drags are
  raised after the gesture so their touch stream is not interrupted. Only the
  current topmost window's taskbar button is highlighted. When no floating
  window is on top, only the foreground fullscreen window is highlighted.
  Clicking the taskbar option of the topmost shown window minimizes it; a lower
  shown window is raised instead of being minimized.
- Floating windows are `FLAG_NOT_FOCUSABLE` by default, so they do not steal
  input focus/IME from normal Android apps underneath. The flag is removed only
  when a terminal or the keyboard button actually requests input, and restored
  on outside touch, focus loss, hide, or when another float window/panel is
  raised. The taskbar and its panels are always non-focusable.
- Android Recents Tasks are created only for fullscreen GUI windows: the stock
  `AwlWindowActivity` gets one task per fullscreen window, and the task is
  removed when the window leaves fullscreen. Floating windows and terminals do
  not get their own Recents cards. Multiple fullscreen windows keep separate
  tasks; only the currently foreground fullscreen window's taskbar button is
  highlighted. Restoring a fullscreen window first looks for its existing
  fullscreen task and moves it to the front; a new task is created only when
  none exists.
  Back is intercepted by `AwlWindowActivity.onBackPressed()`: it sets
  `backRequested`, calls `finishAndRemoveTask()`, and the service returns the
  window to floating (FSCREEN=0). Any other task exit (including swiping the
  card from Recents) means minimize: the window stays hidden, FSCREEN remains 1,
  and restoring it later recreates the fullscreen task.
- If the fullscreen Activity is not on top, tapping it hides every
  floating/terminal overlay above it via the minimize action, recording them in
  `hiddenForFullscreen` without a persistent minimized state. Taskbar restore
  removes a window from that list when bringing it back above. Remaining listed
  windows are restored whenever the app is not in a fullscreen Task window.
- Per-window state is persisted at
  `/data/user/<user>/com.anlandnext/files/windowc/<id>.window` (`#window`,
  `OPACITY`, `WINDOWG`, `TITLE_BAR`, `BORDER`, `FSCREEN`, `WIDTH`, `HEIGHT`).
  Files are read when a window opens and again whenever a hidden window is
  restored from the taskbar/menu/fullscreen task card; the file defines opacity, scale,
  titlebar, border, fullscreen state, width and height; values are clamped to
  the documented ranges. Files are deleted when
  the Linux GUI process closes, and stale files absent from the daemon's
  window list are pruned at taskbar startup. Entering
  the stock fullscreen Activity hides the other floating windows (the taskbar
  stays), so the fullscreen Activity is below only the taskbar; exiting or
  minimizing restores the previously open windows.
  Windows joining while fullscreen are shown above the existing windows. A
  taskbar click on another floating window raises it above the fullscreen
  Activity without taking the Activity out of fullscreen; invoking a window
  that was collapsed while fullscreen switches the fullscreen Activity to it.
- Fullscreen returns to the original Anland display path: the Linux GUI is
  hosted by the stock `AwlWindowActivity` as a fullscreen-exclusive Activity
  (full Surface, no titlebar, immersive system bars, cutout extended). The
  taskbar auto-collapses to a translucent strip; expanding it overlays the
  bottom and never resizes or minimizes the fullscreen Activity.
- The activity long-press menu has maximize/windowize above minimize.
  Maximize uses the stock fullscreen `AwlWindowActivity`; windowize returns to
  the v25_2 floating window. The titlebar maximize button triggers the same
  action when the window is floating.
- The terminal button scans
  `/data/local/Droidspaces/Containers/*/container.config` (`name=`), marks running
  containers from `droidspaces show --json`, sorts running-first then by name, and
  opens the real Termux `TerminalView`/terminal-emulator from the v25_2 patch in
  the same KWin floating window. Long-pressing a container in that picker asks
  whether to stop it with `droidspaces --name=… stop`; the picker stays open
  behind the dialog and returns to the picker after either choice. A stopped
  container is started from its config first; the environment is loaded with
  droidspaces' own `-E` option from
  `/data/user/0/com.anlandnext/files/env.conf` (one `KEY=VALUE` per line) and
  the run command is
  `droidspaces --name=… [-u <user>] -E <env.conf> run -- bash -lc 'exec bash'`.
  The env button opens a Termux-style multiline editor that writes that file
  directly.  `-u` is omitted for root because droidspaces runs it through
  `su -`, which clears the `-E` environment.  For a non-root user the app
  refreshes the container's `/run/droidspaces.env` from the same file and the
  launch command sources it after `su -`, so the env file still applies.
  Droidspaces' own options must all precede `run`.
- Terminal sessions are grouped under the terminal button with a Termux:Float-style
  session list (`<container> <sequence>`).

See [Build](#build) for the full build; the host APK additionally pulls Termux
`terminal-view`/`terminal-emulator` from JitPack. See
[README_CN.md](README_CN.md) for the full Chinese usage notes.

## How it fits together

```mermaid
flowchart LR
    subgraph LC["Linux container (Droidspaces)"]
        APP["GUI apps — Wayland & X11"]
        SESS["anlandx session<br/>Xwayland + session D-Bus"]
    end
    subgraph AND["Android"]
        D["waylandbridge root daemon<br/>Wayland protocol + GPU"]
        H["host APK<br/>one Activity per window"]
        SF["SurfaceFlinger"]
    end
    APP --> SESS
    SESS -- "wayland socket" --> D
    D -- "binder: attach / control / input" --> H
    H -- "per-window Surfaces" --> SF
```

The pieces:

- **`waylandbridge`** — the daemon: a single statically-linked ELF holding both the Wayland protocol side and the GPU renderer. It renders each window's frames directly into the Surface of that window's Android Activity.
- **Host APK (`com.anlandnext`)** — spawns one Activity per window, feeds it input, and provides the window list/settings UI, plus the optional floating taskbar host.
- **`libawl`** — the client library (AAR) that third-party apps embed to host their own windows.
- **anlandx** — the session inside the container: links the daemon's socket, runs rootless Xwayland with a small X window manager, and publishes the app environment.
- **module** — the SukiSU/KernelSU packaging: boot service and SELinux domain. Each boot regenerates service contexts from the current system, bind-mounts them through `nsenter -t 1 -m`, and refreshes the service label cache. No metamodule is required; system entries follow OTA updates. Mount log: `/data/local/tmp/awl_service.log`.

## Rendering backend: EGL

The daemon uses a per-window GL renderer. It composites the window's Wayland
layers into one buffer and presents it to the Android Surface through
`eglSwapBuffers`. DMA buffers are imported as textures through AHardwareBuffer /
EGLImage; wl_shm content is uploaded by damage region.

[awl_audio_protocol_v1](docs/awl_audio_protocol_v1.md) binds audio to the window Activity.
Clients enumerate device IDs and PCM specifications, then receive a stream socket through
Binder and Wayland. Microphones start only after `start_stream`; window closure or Android
audio interruption closes the socket. PulseAudio is no longer bundled. After upgrading,
rerun container setup to remove the old managed audio redirect; user settings are preserved.

See the [Bionic audio test instructions and device results](docs/awl_audio_testing.md) (Chinese).

[awl_camera_protcol_v1](docs/awl_camera_protcol_v1.md) binds NDK Camera2 streams to
root windows. Activity-owned AHardwareBuffers are wrapped as reusable wl_buffers;
clients explicitly return frame ownership and receive a terminal `ended` event.
The camera service does not copy pixels or wait for consumer GPU work. Clients must
return outstanding frames and explicitly clean up camera surfaces and objects after end.
See the [Bionic camera test and device results](docs/awl_camera_testing.md).

[awl-screen-protocol-v1](docs/awl_screen_protocol_v1.md) subscribes to Android
display hotplug and reports display dimensions and rotation. Clients, including
nested compositors, can choose the next root window's display and initial size.

## Requirements

- A rooted arm64 device (SukiSU or KernelSU)
- A Droidspaces Linux container
- The host APK installed — windows attach through it

## Install

1. Get the three artifacts: `build/module/anland-awl.zip`, `build/anland-wayland.apk`, `build/anlandx.tar.gz` — build them (below) or take them from CI.
2. Flash the zip in your root manager and reboot. The daemon starts at boot (log: `/data/local/tmp/awl_daemon.log`).
3. Install `anland-wayland.apk`.
4. Inside the container, set up the session:

   ```sh
   tar xzf anlandx.tar.gz && bash anlandx/setupanlandx.sh
   ```

5. Manage containers and launch apps with [anland-shell](https://github.com/SuperTurtleDev/anland-shell).

## Build

Linux host with JDK 17, an Android SDK (`ANDROID_HOME` and `JAVA_HOME` set; missing pieces are auto-installed).

```sh
git submodule update --init --recursive
make        # waylandbridge + host APK + module zip + anlandx tarball
```

CI builds every push/PR and uploads the artifacts.

## Related projects

- [anland-shell](https://github.com/SuperTurtleDev/anland-shell) — the launcher: container management and the app grid that drives all of this.

## License

GPL-3.0. Bundled third-party components (libwayland, bubblewrap, Xwayland, …) keep their own licenses.

Named keys and Activity services are available through [awl-feature-protocol-v1](docs/awl_feature_protocol_v1.md): keys are routed by the longest matching plugin id, including windowless version queries, root-window Toast requests and plugin fds.

[awl-activity-protocol-v1](docs/awl_activity_protocol_v1.md) reports actual Activity readiness for roots on the same connection and controls each root’s AWL EGL renderer independently of ANW and Activity services.
