# Anland — Android 上的 Wayland 宿主

**简体中文** | [English](README.md)

Anland 在 **已 root 的 Android** 设备上运行 Linux 容器里的图形应用，并把每一个应用显示为一个**原生 Android 窗口**——在最近任务里有自己的卡片、有自己的 Surface、有自己的输入法焦点。没有虚拟屏幕，也没有画面镜像：每个应用拿到一个真正的窗口，屏幕仍由 Android 自己的合成器绘制。

它以 SukiSU/KernelSU 模块（`anland-awl`）的形式发布：一个 root 守护进程、一个宿主 APK、容器内的会话。配套启动器 [anland-shell](https://github.com/SuperTurtleDev/anland-shell) 负责管理容器和启动应用。

> [!IMPORTANT]
> **分支状态。** `main` 是活跃开发分支（重构后的 6.x 架构）。由于重构，功能尚不及
> 5.x 完整：追求稳定和完整桌面体验请使用
> [`legacy`](https://github.com/SuperTurtleDev/anland/tree/legacy) 分支（5.x）。
> 5.x 会持续维护，直到 6.x 补齐 5.x 的功能（完整桌面、虚拟键盘、无障碍等）。
> 维护仅限 bug 修复——且只接受影响使用的功能性 bug；重启 consumer app 即可解决的
> 概率性小问题不在维护范围内。

**为什么重构？** 5.x 用一套私有显示协议（"Anland Display Protocol"）交换帧：每个合成器
——KWin、Weston……——都要针对该协议单独维护一套适配后端，维护成本高。6.x 的重构把帧
交换协议标准化为 Wayland 本身，原生合成器无需改动即可接入，只有宿主一侧需要维护。

## 它和标准合成器有什么不同

标准的 Wayland 合成器——Weston、Sway、桌面会话——接管整台机器的显示：独占整个屏幕、把所有客户端合成到一个输出、从 evdev 读取输入，客户端通过 `wayland-0` socket 连接。这套模型放到手机上就会退化成"一个全屏的远程桌面窗口"。Anland 保留了合成器的协议那一半，把显示那一半交还给 Android：

| | 标准合成器 | Anland |
|---|---|---|
| 屏幕 | 独占显示，把一切合成到单一输出 | 不持有任何显示——SurfaceFlinger 继续负责合成 |
| 窗口 | 在单一输出内部做窗口管理 | 每个 `xdg_toplevel` 变成一个真正的 Android 窗口（独立的 Activity 和 Surface） |
| 连接 | `wayland-0` unix socket 文件 | 没有 socket 文件——连接通过 Android binder 传递 fd |
| 客户端身份 | 所有客户端都是同一个会话用户 | 每个客户端以自己的 uid 连接；窗口按应用归属 |
| 输入 | 来自 DRM 设备的 evdev/libinput | 每个窗口的 Android 触摸/按键/输入法事件，翻译成 Wayland 事件 |
| 生命周期 | 一个用户会话进程 | 自有 SELinux 域的 root 守护进程——不是 app uid，厂商"省电优化"冻结不了它 |

这套设计带来的东西：

- **Linux 窗口是一等公民的 Android 窗口。** 出现在最近任务里、支持分屏、表现和普通应用窗口一致——各自持有焦点和输入法状态，候选框跟随光标。
- **隐藏的窗口会让客户端挂起。** 没有 Android surface 挂载时，守护进程停止消费该窗口的缓冲区，最小化的 Linux 应用既不空转也不烧 GPU 帧。
- **前台应用按前台调度。** 窗口挂载期间，客户端的整个进程树会被移入 Android 的 top-app cgroup——眼前的 Linux 应用按前台 Android 应用调度，而不是像后台守护进程那样被限速。
- **自带 X11。** 容器内会话运行打过补丁的 rootless Xwayland，X11 应用和 Wayland 应用一样以窗口形式出现。
- **真机问题真修复。** 能在 KernelSU+SuSFS 伪挂载 id 下存活的 bubblewrap，以及在 Adreno GPU（kgsl/turnip）上做硬件加速 GL 的 Xwayland——见 `patches/`。
- **任何 Android 应用都能加入。** 第三方应用通过 `libawl` 客户端库经 binder 连接，托管自己的 Wayland 窗口，权限按该应用的 uid 隔离。

## 悬浮任务栏（Android 端）

宿主 APK（`com.anlandnext`）现在既可以继续用“一窗口一 Activity”的方式托管 Wayland
窗口，也可以作为 **Android 悬浮任务栏** 运行：一个前台服务用
`TYPE_APPLICATION_OVERLAY` 创建底部任务栏，并把每个 Linux GUI 活动放进可拖动、可缩放的
悬浮窗。Activity 仍作为沉浸式全屏底座，隐藏状态栏和导航栏。

- **Android 10–16 全屏**：API 30+ 使用 `WindowInsetsController`；Android 10（API 29）
  使用 `SYSTEM_UI_FLAG_IMMERSIVE_STICKY` 等旧版全屏标志。`AwlWindowActivity` 的旧路径
  也补上了同样的 API 29 分支，避免在 Android 10 上调用不存在的 `getInsetsController()`。
- **窗口移动**：按照 v25_2 的 `WindowGeometry.move()`，窗口只受屏幕边界约束，不再以任务栏
  顶边为下界；窗口可以一直向下移动到被任务栏遮盖。任务栏作为最上层悬浮层，不参与窗口
  布局。
- **活动层级**：任务栏永远是最顶层；新加入、被点击或被恢复的悬浮窗紧贴任务栏下方，
  并高于其他悬浮窗。原版全屏 Activity 启动时会先隐藏其他悬浮窗（任务栏仍保留）。
  全屏期间新加入的窗口会直接显示在这些隐藏窗口之上；从任务栏唤起其他悬浮窗时，当前
  全屏 Activity 保持全屏、不会被迫变成悬浮窗，目标悬浮窗覆盖在它上方。若唤起的是另一个
  收起前为全屏的窗口，则把当前全屏窗口收起到任务栏，再全屏显示目标窗口。
- **输入法隔离**：悬浮窗默认使用 `FLAG_NOT_FOCUSABLE`，不会抢走下层普通 Android 应用的
  输入焦点；只有点击终端/键盘按钮、真正需要输入时才临时移除该标志并请求 IME。触摸
  悬浮窗以外的区域、切换应用、窗口失焦、把窗口收起，或打开其他悬浮窗/任务栏面板时，
  都会重新设回 `FLAG_NOT_FOCUSABLE` 并释放输入法，因此开着悬浮窗时微信、浏览器、
  文本编辑器等仍能正常弹出键盘。任务栏和它的面板始终不可获得焦点。
- **仅全屏创建 Task**：悬浮窗和终端不会创建独立最近任务卡片。只有进入原版
  `AwlWindowActivity` 全屏时，才为这个全屏窗口创建一个独立 Android Task；退出全屏时
  移除该 Task。每个全屏窗口都有自己的 Task，多窗口同时全屏时各自保持任务；任务栏只把
  当前正在前台的那个全屏窗口按钮标为高亮，其他后台全屏窗口不高亮。恢复全屏窗口时先
  查找该编号已有的全屏 Task：存在就直接把 Task 带到前台，不存在才创建新的全屏 Task。
- **全屏返回键与 Task 退出**：返回键由 `AwlWindowActivity.onBackPressed()` 显式拦截，
  设置 `backRequested` 后主动 `finishAndRemoveTask()`，服务收到后恢复为悬浮窗并写
  `FSCREEN=0`。从最近任务划掉全屏 Task（或其他非返回键的 Task 退出）不再作为恢复
  悬浮窗的信号，而是视为“最小化窗口”：窗口保持隐藏、`FSCREEN=1` 不变，之后恢复时
  重新创建全屏 Task。
- **全屏层级与恢复**：全屏 Activity 不在最顶层时，点击全屏窗体（`ACTION_DOWN`）会把
  覆盖在它上方的悬浮窗/终端用最小化动作隐藏并记入 `hiddenForFullscreen`，不写入
  最小化持久状态；之后可通过任务栏把它们拉回上方，并会从该列表移除。只要当前不在
  Task 全屏窗口中（退出全屏、切到桌面/其他应用、或有悬浮窗盖在全屏上方），就恢复
  列表中仍未被拉回的窗口。
- **窗口信息持久化**：每个 Linux GUI 窗口的状态保存在
  `/data/user/<当前用户>/com.anlandnext/files/windowc/<编号>.window`，打开窗口时读取，
  调整透明度/窗口缩放/标题栏/边框、移动缩放窗口或切换全屏时写回。格式为
  `#window` + `OPACITY`/`WINDOWG`/`TITLE_BAR`/`BORDER`/`FSCREEN`/`WIDTH`/`HEIGHT`。
  恢复窗口、单击任务栏活动选项或点击全屏 Task 卡片唤起一个已收起的窗口时，会重新读取该
  文件并按其中的透明度、缩放、标题栏、边框、全屏状态和宽高创建/应用窗口参数。
  数值会按上面的范围收敛。当 Linux GUI 进程关闭时删除对应文件；任务栏服务首次拿到
  守护进程窗口列表时，会删除列表中没有对应编号的 `*.window` 陈旧文件。
- **全屏**：Linux GUI 的“最大化”/标题栏最大化会退出悬浮窗，改由原版 Anland 的
  `AwlWindowActivity` 全屏独占显示（与原 main 分支一致：完整 Surface、无标题栏、
  沉浸式隐藏状态栏/导航栏、延伸进 cutout）。任务栏自动缩成半透明黑条；展开任务栏不会
  改变全屏 Activity，也不会最小化它，任务栏只是覆盖在屏幕底部的最上层。
- **终端全屏**：终端窗口最大化只使用可用显示区域，不覆盖状态栏和导航栏；即使系统栏
  当前被隐藏，也保留其占用的区域。
- **任务栏**：最左是开始菜单，第二个是终端模拟器，之后每个 Linux GUI 活动一个按钮；
  “Anland 设置”直接在悬浮层内打开，不启动 Activity，避免 Android 10–16 OEM 将
  后台 Activity 启动拦截后导致点击闪退。
  超出屏幕后横向滑动。任务栏使用与 v25_2 窗口相同的 Breeze 渐变、描边和圆角，但固定
  位于屏幕最底部，并通过 WindowManager 重新添加保持在最上层。开始菜单顶部是“开始菜单”
  标题栏，右侧从右往左依次为关闭、设置菜单、退出任务栏；正文用可滚动列表显示 Droidspaces
  容器。点选容器后先用 `users` 命令并辅以容器 `/etc/passwd` 列出可启动用户，选择用户后
  进入“应用”菜单：读取该用户 `~/.local/share/applications` 与
  `/usr/share/applications` 下的 `.desktop`，应用图标从容器 rootfs 的图标主题读取并裁成
  圆形，没有可用图标时显示首字母图。应用菜单右上角的关闭按钮返回容器列表；齿轮按钮打开
  原设置菜单（更名为“设置菜单”），其右上角关闭按钮退出设置菜单。
  点选未启动的容器时会先自动启动容器，再读取用户列表。长按容器会弹窗询问是否关闭
  容器，确定时执行 `droidspaces --name=<容器命名> stop`，取消只关闭弹窗；在开始菜单
  中弹窗出现时会关闭开始菜单。开始菜单展开时再次单击开始菜单按钮会收起开始菜单。
- **收起**：长按开始菜单按钮，任务栏缩成底部左侧一块半透明黑色横条；按住横条向右拖动
  即可展开。
- **窗口**：任务栏启动后新连接的 Linux GUI 进程会自动分配一个悬浮窗；任务栏启动前
  已经连接的窗口只出现在任务栏，点击后才打开（之后可用任务栏按钮在打开/收入任务栏之间
  切换）。窗口布局与 drawable 直接复用 Termux:Float
  v25_2 补丁的窗口布局 / `bg_titlebar` / KWin 图标：Breeze 渐变标题栏、
  蓝色强调线、圆角描边、三边缩放、拖动标题栏移动、双击最大化。点击任意浮窗会像
  v25_2 的 `raiseToFrontPreservingState()` 一样把该窗口重新添加到 WindowManager 顶层。
  标题栏显示 Linux 活动名称；按钮顺序为“窗口装饰 / 键盘 / 最小化 / 最大化 / 关闭”，
  键盘按钮直接唤起软键盘；TerminalView 显式设置 focusable/focusableInTouchMode，
  避免直接 new 出来的终端视图无法取得 IME 焦点。每个窗口都有独立的
  **缩放 / 透明度 / 标题栏高度 / 边框宽度**，在各自的“窗口装饰”面板中调整，互不影响。
- **活动菜单**：长按任务栏活动按钮弹出“最大化/窗口化 / 最小化窗口 / 窗口信息 /
  删除窗口 / 取消”。“最大化”在悬浮窗时使用原版 Anland 全屏独占 Activity；“窗口化”在
  全屏时恢复 v25_2 悬浮窗。“窗口信息”按需求只弹 Android `Toast`；删除会请求 Wayland
  客户端正常退出。
- **活动选项单击**：只有当前最顶层窗口被单击时才直接收起；非最顶层的已显示窗口会
  先升为最顶层，不收起。已收起的窗口仍按收起前状态恢复（全屏收起恢复全屏，悬浮窗
  收起恢复悬浮窗）。从任务栏唤起其他悬浮窗不会把当前全屏 Activity 切成窗口模式。
- **置顶与高亮**：悬浮窗按住约 180ms 即重新添加到 WindowManager 顶层，不需要松手；
  轻点和拖动会在手势结束后再置顶，避免 remove/add 打断点击、拖动和 Linux 内容触摸。
  已经位于最顶层的窗口不会重复 remove/add，因此正常触控完全不受影响。任务栏活动按钮
  只高亮当前最顶层窗口：最顶层是悬浮窗时只高亮该悬浮窗，没有悬浮窗在最上层时才高亮
  当前前台全屏窗口，后台全屏窗口不高亮。
- **终端**：终端窗口直接复用 Termux:Float v25_2 使用的 `terminal-view` /
  `terminal-emulator`（真实 Termux `TerminalView` + PTY，不是自绘终端），
  外层仍是同一套 v25_2 KWin 悬浮窗。扫描
  `/data/local/Droidspaces/Containers/*/container.config` 中的 `name=`，用
  `droidspaces show --json` 判断运行状态；已启动的排在前面，其余按名称排序。列表项下用
  浅色小字显示“已启动/未启动”。长按列表中的容器会弹窗询问是否关闭容器，确定时执行
  `droidspaces --name=<容器命名> stop`；弹窗期间不会关闭“终端模拟器”选择界面，无论
  确定还是取消，弹窗关闭后都回到该选择界面。选择容器后打开 PTY 终端；未启动时先执行
  `droidspaces -C <config> -E <env.conf> start`，随后执行：

  ```sh
  /data/local/Droidspaces/bin/droidspaces --name=<容器命名> [-u <用户>] \
    -E /data/user/0/com.anlandnext/files/env.conf run -- \
    bash -lc 'exec bash'
  ```

  环境变量不再拼在 `run` 后面，而是统一由 `-E` 指向
  `/data/user/0/com.anlandnext/files/env.conf`（每行一个 `KEY=VALUE`，空行和
  `#` 注释由 Droidspaces 忽略）。任务栏“env”按钮打开终端样式的多行编辑器，
  保存时直接把文本写入该文件。

  终端默认以 `root` 用户连接，此时省略 `-u`：Droidspaces 的 `-u` 内部用
  `su - <用户> -c` 实现，登录 `su -` 会清空 `-E` 加载的环境。非 root 用户仍
  使用 `-u <用户>`；启动前应用会把同一份 env.conf 以 `export` 形式刷新到容器的
  `/run/droidspaces.env`，非 root 启动命令在 `su -` 之后显式 source 该文件，
  因此 `-E` 的环境仍然有效。Droidspaces 只在 `run` 子命令**之前**解析
  `-u`/`-E`，`run` 之后的参数会原样作为容器命令。

  终端会话按“容器名 序号”分组到任务栏的终端按钮；点击终端按钮打开会话列表，与
  Termux:Float 的多会话列表相同。

构建方式见下文[构建](#构建)一节；宿主 APK 额外通过 JitPack 引入 Termux
`terminal-view` / `terminal-emulator`。首次启动需要授予“显示在其他应用上层”和 root
（Droidspaces）权限；任务栏运行期间会把 daemon 的 `auto_attach` 临时设为 `0`，避免
Wayland 新窗口又拉起全屏 Activity，退出任务栏时恢复原值。

## 组合起来是什么样

```mermaid
flowchart LR
    subgraph LC["Linux 容器（Droidspaces）"]
        APP["GUI 应用 — Wayland 与 X11"]
        SESS["anlandx 会话<br/>Xwayland + 会话 D-Bus"]
    end
    subgraph AND["Android"]
        D["waylandbridge root 守护进程<br/>Wayland 协议 + GPU"]
        H["宿主 APK<br/>每窗口一个 Activity"]
        SF["SurfaceFlinger"]
    end
    APP --> SESS
    SESS -- "wayland socket" --> D
    D -- "binder：挂载 / 控制 / 输入" --> H
    H -- "每窗口 Surface" --> SF
```

各组成部分：

- **`waylandbridge`**——守护进程：单个静态链接的 ELF，同时容纳 Wayland 协议侧和 GPU 渲染器。它把每个窗口的帧直接渲染进该窗口 Android Activity 的 Surface。
- **宿主 APK（`com.anlandnext`）**——每个窗口启动一个 Activity、喂入输入事件，并提供窗口列表和设置界面；也提供可选的悬浮任务栏宿主（见下文）。
- **`libawl`**——客户端库（AAR），第三方应用嵌入后即可托管自己的窗口。
- **anlandx**——容器内的会话：链接守护进程的 socket、运行 rootless Xwayland 和一个小型 X 窗口管理器、发布应用环境。
- **module**——SukiSU/KernelSU 模块封装：开机服务、SELinux 域。每次开机从当前系统重新生成服务 contexts，通过 `nsenter -t 1 -m` 绑定挂载并刷新服务标签缓存，无需 metamodule；系统更新后自动采用新的系统条目。挂载日志：`/data/local/tmp/awl_service.log`。

## 渲染后端：EGL

守护进程统一使用逐窗口 GL 渲染器：把窗口的所有 Wayland 图层合成到一个缓冲区，
经 `eglSwapBuffers` 呈现到 Android Surface。dma-buf 通过 AHardwareBuffer / EGLImage
导入为纹理，wl_shm 内容按损坏区域上传。

音频通过 [awl_audio_protocol_v1](docs/awl_audio_protocol_v1.md) 绑定到窗口 Activity：
客户端按设备 ID 查询规格、创建播放或麦克风流，经 Binder / Wayland 取得原始 PCM socket。
麦克风收到 `start_stream` 后才启动，窗口关闭或系统中断音频时直接断开 socket。
项目不再内置 PulseAudio。升级后重跑容器安装脚本会清理旧版音频重定向，保留用户自行配置的设置。

Bionic 测试程序与真机结果见 [音频测试记录](docs/awl_audio_testing.md)。

## 环境要求

- 已 root 的 arm64 设备（SukiSU 或 KernelSU）
- 一个 Droidspaces Linux 容器
- 已安装宿主 APK——窗口经由它挂载

## 安装

1. 取得三个产物：`build/module/anland-awl.zip`、`build/anland-wayland.apk`、`build/anlandx.tar.gz`——自己构建（见下）或从 CI 取。
2. 在 root 管理器里刷入 zip 并重启。守护进程开机自启（日志：`/data/local/tmp/awl_daemon.log`）。
3. 安装 `anland-wayland.apk`。
4. 在容器内搭建会话：

   ```sh
   tar xzf anlandx.tar.gz && bash anlandx/setupanlandx.sh
   ```

5. 用 [anland-shell](https://github.com/SuperTurtleDev/anland-shell) 管理容器、启动应用。

## 构建

需要 Linux 主机、JDK 17、Android SDK（设置 `ANDROID_HOME` 与 `JAVA_HOME`；缺失组件自动安装）。

```sh
git submodule update --init --recursive
make        # waylandbridge + 宿主 APK + 模块 zip + anlandx 压缩包
```

CI 会在每次 push/PR 时构建并上传产物。

## 相关项目

- [anland-shell](https://github.com/SuperTurtleDev/anland-shell)——启动器：容器管理与启动这一切的应用格子。

## 许可证

GPL-3.0。随附的第三方组件（libwayland、bubblewrap、Xwayland 等）保留各自许可证。

[awl-feature-protocol-v1](docs/awl_feature_protocol_v1.md) 按最长的插件 ID 前缀路由字符串键，提供无窗口版本查询、绑定根窗口的 Toast 和插件 fd。

[awl-activity-protocol-v1](docs/awl_activity_protocol_v1.md) 支持无窗口监听本连接根窗口的实际就绪/离开事件，并按根窗口 ID 开关 AWL EGL 渲染器，保留 ANW 和 Activity 服务。
