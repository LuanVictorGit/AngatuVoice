package br.com.angatusistemas.voice.desktop;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.stream.Stream;
import java.util.ArrayList;
import java.util.List;
import br.com.angatusistemas.voice.utils.Version;

import br.com.angatusistemas.lib.console.Console;
import br.com.angatusistemas.voice.services.LiveHub;
import br.com.angatusistemas.voice.services.SessionService;
import br.com.angatusistemas.voice.services.SettingsService;
import br.com.angatusistemas.voice.updater.UpdateService;
import br.com.angatusistemas.voice.utils.AppDirs;
import com.sun.jna.platform.win32.Kernel32;
import com.sun.jna.platform.win32.WinBase;
import com.sun.jna.platform.win32.User32;
import com.sun.jna.platform.win32.WinUser;
import java.awt.Dimension;
import java.awt.Frame;
import java.awt.Image;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.IOException;
import java.io.InputStream;
import java.util.Map;
import java.util.Set;
import javax.imageio.ImageIO;
import javax.swing.JFrame;
import javax.swing.SwingUtilities;
import me.friwi.jcefmaven.CefAppBuilder;
import me.friwi.jcefmaven.CefInitializationException;
import me.friwi.jcefmaven.UnsupportedPlatformException;
import org.cef.CefApp;
import org.cef.CefClient;
import org.cef.browser.CefBrowser;
import org.cef.browser.CefFrame;
import org.cef.callback.CefContextMenuParams;
import org.cef.callback.CefMenuModel;
import org.cef.handler.CefContextMenuHandlerAdapter;
import org.cef.handler.CefLifeSpanHandlerAdapter;
import org.cef.handler.CefLoadHandler;
import org.cef.handler.CefLoadHandlerAdapter;
import org.cef.handler.CefRequestHandler;
import org.cef.handler.CefRequestHandlerAdapter;
import org.cef.network.CefRequest;

/**
 * The host window: a JFrame whose whole surface is one embedded Chromium showing the local interface.
 *
 * @author Angatu Sistemas
 */
final class BrowserWindow {

    private static final String JCEF_VERSION = "152.0.6";
    private static final int RELOAD_LIMIT = 3;
    private static final Set<Integer> EDIT_COMMANDS = Set.of(CefMenuModel.MenuId.MENU_ID_UNDO, CefMenuModel.MenuId.MENU_ID_REDO,
            CefMenuModel.MenuId.MENU_ID_CUT, CefMenuModel.MenuId.MENU_ID_COPY, CefMenuModel.MenuId.MENU_ID_PASTE,
            CefMenuModel.MenuId.MENU_ID_DELETE, CefMenuModel.MenuId.MENU_ID_SELECT_ALL,
            CefMenuModel.MenuId.MENU_ID_SPELLCHECK_SUGGESTION_0, CefMenuModel.MenuId.MENU_ID_SPELLCHECK_SUGGESTION_1,
            CefMenuModel.MenuId.MENU_ID_SPELLCHECK_SUGGESTION_2, CefMenuModel.MenuId.MENU_ID_SPELLCHECK_SUGGESTION_3,
            CefMenuModel.MenuId.MENU_ID_SPELLCHECK_SUGGESTION_4, CefMenuModel.MenuId.MENU_ID_NO_SPELLING_SUGGESTIONS);
    // Woken this often for as long as the app runs, so it is one frame at 60 Hz and not faster.
    private static final int PUMP_MS = 16;
    private static final int STRONG_CPU_THREADS = 6;
    private static final long LOW_MEMORY_BYTES = 4L * 1024 * 1024 * 1024;
    private static final int PM_REMOVE = 1;
    private static final String[] CHROMIUM_FLAGS = {
            "--enable-media-stream",
            "--autoplay-policy=no-user-gesture-required",
            "--disable-extensions",
            "--disable-background-timer-throttling",
            "--disable-backgrounding-occluded-windows",
            "--disable-renderer-backgrounding",
            "--enable-gpu-rasterization",
            "--enable-zero-copy",
            "--ignore-gpu-blocklist",
            "--disable-features=WebRtcHideLocalIpsWithMdns,CalculateNativeWinOcclusion,IntensiveWakeUpThrottling",
    };

    public static final String APP_TITLE = "Angatu Voice v" + Version.current();
    private final JFrame frame = new JFrame(APP_TITLE);
    private final FullScreen fullScreen = new FullScreen(frame);
    private final String origin;
    private CefApp cefApp;
    private CefClient client;
    private CefBrowser browser;
    private final SplashPanel splash = new SplashPanel();
    private int reloads;
    private int restoreState = Frame.MAXIMIZED_BOTH;

    BrowserWindow(int port) {
        this.origin = "http://127.0.0.1:" + port;
    }

    void open(boolean startHidden) {
        frame.setIconImage(icon());
        frame.setDefaultCloseOperation(JFrame.DO_NOTHING_ON_CLOSE);
        // The page adapts from 360 px wide, so the window can sit in a corner beside a game or a document.
        frame.setMinimumSize(new Dimension(420, 560));
        frame.setSize(1280, 800);
        frame.setLocationRelativeTo(null);
        frame.setExtendedState(restoreState);
        frame.getContentPane().setBackground(SplashPanel.BACKGROUND);
        frame.getContentPane().add(splash);
        frame.addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                closeRequested();
            }

            @Override
            public void windowIconified(WindowEvent e) {
                if (SettingsService.flag("minimizeToTray") && Tray.available()) {
                    frame.setVisible(false);
                }
            }
        });
        frame.addWindowStateListener(e -> {
            if ((e.getNewState() & Frame.ICONIFIED) == 0) {
                restoreState = e.getNewState();
            }
            reportVisibility();
        });
        frame.addComponentListener(new ComponentAdapter() {
            @Override
            public void componentShown(ComponentEvent e) {
                reportVisibility();
            }

            @Override
            public void componentHidden(ComponentEvent e) {
                reportVisibility();
            }
        });
        frame.addWindowFocusListener(new java.awt.event.WindowAdapter() {
            @Override
            public void windowGainedFocus(WindowEvent e) {
                focusBrowser();
            }
        });
        if (startHidden && Tray.available()) {
            // Calls and notifications live in the page, so Chromium needs a real window to run in even before it is shown.
            frame.addNotify();
        } else {
            show();
        }
        // A window started hidden raises no event, and the page has to know from its first connection.
        SwingUtilities.invokeLater(this::reportVisibility);
        Thread starter = new Thread(this::startBrowser, "av-chromium-start");
        starter.setDaemon(true);
        starter.start();
    }

    void show() {
        SwingUtilities.invokeLater(() -> {
            frame.setVisible(true);
            frame.setExtendedState(restoreState);
            frame.toFront();
            Foreground.raise(frame);
            focusBrowser();
        });
    }

    // Chromium is told not to notice that it is covered or minimised, so the page learns it from here.
    private void reportVisibility() {
        LiveHub.windowHidden(!frame.isVisible() || (frame.getExtendedState() & Frame.ICONIFIED) != 0);
    }

    private void closeRequested() {
        if (!SettingsService.flag("closeToTray")) {
            AppShell.quit();
        } else if (Tray.available()) {
            frame.setVisible(false);
            showTrayHintOnce();
        } else {
            frame.setExtendedState(frame.getExtendedState() | Frame.ICONIFIED);
        }
    }

    private static void showTrayHintOnce() {
        if (!SettingsService.flag("ui.trayHintShown")) {
            SettingsService.update(Map.of("ui.trayHintShown", "true"));
            Tray.notify("Angatu Voice", "O aplicativo continua aberto na bandeja para receber chamadas. Para encerrar, clique com o botão direito no ícone e escolha Sair.");
        }
    }

    private void focusBrowser() {
        if (browser != null) {
            browser.getUIComponent().requestFocusInWindow();
            browser.setFocus(true);
        }
    }

    private void startBrowser() {
        try {
            CefAppBuilder builder = new CefAppBuilder();
            builder.setInstallDir(AppDirs.ensure(AppDirs.local().resolve("jcef-" + JCEF_VERSION)).toFile());
            builder.setProgressHandler((state, percent) -> splash.status(switch (state) {
                case LOCATING, EXTRACTING, INSTALL -> "Preparando o aplicativo pela primeira vez…";
                default -> "Iniciando a interface…";
            }));
            clearCacheOfOlderVersion();
            builder.getCefSettings().root_cache_path = AppDirs.ensure(AppDirs.chromiumProfile()).toString();
            builder.getCefSettings().log_severity = org.cef.CefSettings.LogSeverity.LOGSEVERITY_ERROR;
            builder.getCefSettings().log_file = AppDirs.ensure(AppDirs.logs()).resolve("chromium.log").toString();
            builder.getCefSettings().background_color = builder.getCefSettings().new ColorType(255, 15, 14, 13);
            builder.addJcefArgs(CHROMIUM_FLAGS);
            builder.addJcefArgs(flagsForThisComputer());
            String extraFlags = System.getProperty("angatu.debug.chromium");
            if (extraFlags != null && !extraFlags.isBlank()) {
                builder.addJcefArgs(extraFlags.trim().split("\s+"));
            }
            String debugPort = System.getProperty("angatu.debug.port");
            if (debugPort != null && debugPort.matches("\\d{4,5}")) {
                builder.addJcefArgs("--remote-debugging-port=" + debugPort, "--remote-allow-origins=*");
            }
            cefApp = builder.build();
            SwingUtilities.invokeLater(this::startMessagePump);
            client = cefApp.createClient();
            installHandlers();
            browser = client.createBrowser(bootUrl(), false, false);
            SwingUtilities.invokeLater(this::attachBrowser);
        } catch (IOException | UnsupportedPlatformException | CefInitializationException | RuntimeException | LinkageError e) {
            // Anything left uncaught here ends this thread in silence, with the window stuck on the splash forever.
            Console.error("Chromium could not start", e);
            splash.failed("Não foi possível iniciar a interface. Feche e abra o Angatu Voice de novo.");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /* Screens, scripts and sounds come from inside the jar: anything Chromium kept from another version is simply wrong. */
    private static void clearCacheOfOlderVersion() {
        Path profile = AppDirs.chromiumProfile();
        Path marker = profile.resolve("app-version");
        String current = Version.current().toString();
        try {
            if (Files.exists(marker) && current.equals(Files.readString(marker).strip())) {
                return;
            }
            for (String folder : List.of("Default/Cache", "Default/Code Cache", "Default/DawnGraphiteCache", "Default/GPUCache")) {
                Path root = profile.resolve(folder);
                if (Files.isDirectory(root)) {
                    try (Stream<Path> walk = Files.walk(root)) {
                        for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
                            Files.deleteIfExists(p);
                        }
                    }
                }
            }
            Files.createDirectories(profile);
            Files.writeString(marker, current);
        } catch (IOException e) {
            Console.warn("Could not clear the old interface cache: %s", e.getMessage());
        }
    }

    /* What the machine can spare decides this: capture may take a whole core only where one is free, and little RAM asks Chromium to save it. */
    private static String[] flagsForThisComputer() {
        List<String> flags = new ArrayList<>();
        if (Runtime.getRuntime().availableProcessors() >= STRONG_CPU_THREADS) {
            flags.add("--webrtc-max-cpu-consumption-percentage=100");
        }
        // Asked of Windows directly: the bundled runtime has no jdk.management module, so com.sun.management does not exist there.
        WinBase.MEMORYSTATUSEX memory = new WinBase.MEMORYSTATUSEX();
        if (Kernel32.INSTANCE.GlobalMemoryStatusEx(memory) && memory.ullTotalPhys.longValue() <= LOW_MEMORY_BYTES) {
            flags.add("--enable-low-end-device-mode");
        }
        return flags.toArray(String[]::new);
    }

    // Chromium's windows belong to the Swing event thread, which never reads Windows messages by itself: without this
    // loop the page renders but ignores every click and key.
    private void startMessagePump() {
        WinUser.MSG msg = new WinUser.MSG();
        new javax.swing.Timer(PUMP_MS, e -> {
            cefApp.doMessageLoopWork(0);
            User32 user32 = User32.INSTANCE;
            while (user32.PeekMessage(msg, null, 0, 0, PM_REMOVE)) {
                user32.TranslateMessage(msg);
                user32.DispatchMessage(msg);
            }
        }).start();
    }

    private void attachBrowser() {
        frame.getContentPane().remove(splash);
        frame.getContentPane().add(browser.getUIComponent());
        frame.revalidate();
        frame.repaint();
        if (!frame.isVisible()) {
            browser.createImmediately();
        }
        nudgeLayout();
        if (frame.isVisible()) {
            Foreground.raise(frame);
        }
        focusBrowser();
    }

    /* The native child window only takes a new size after a real size change of the frame: attaching it, or leaving full
       screen, would otherwise leave Chromium at its old size and the bottom of the page hidden behind the taskbar. */
    private void nudgeLayout() {
        frame.getContentPane().revalidate();
        Dimension size = frame.getSize();
        if (frame.getExtendedState() != JFrame.MAXIMIZED_BOTH) {
            frame.setSize(size.width + 1, size.height);
            frame.setSize(size);
        } else {
            frame.setExtendedState(JFrame.NORMAL);
            frame.setExtendedState(JFrame.MAXIMIZED_BOTH);
        }
    }

    void hide() {
        SwingUtilities.invokeLater(() -> frame.setVisible(false));
    }

    private String bootUrl() {
        return origin + "/boot?t=" + SessionService.newBootToken();
    }

    private void installHandlers() {
        client.addDisplayHandler(new org.cef.handler.CefDisplayHandlerAdapter() {
            @Override
            public void onFullscreenModeChange(CefBrowser b, boolean fullscreen) {
                SwingUtilities.invokeLater(() -> {
                    fullScreen.set(fullscreen);
                    if (!fullscreen) {
                        // The restored placement reaches Swing through window messages; relayout once they have arrived.
                        SwingUtilities.invokeLater(BrowserWindow.this::nudgeLayout);
                    }
                });
            }

            @Override
            public boolean onConsoleMessage(CefBrowser b, org.cef.CefSettings.LogSeverity level, String message, String source, int line) {
                // What goes wrong in calls and shares only shows up here: without this, the app log says nothing about them.
                if (level == org.cef.CefSettings.LogSeverity.LOGSEVERITY_WARNING || level == org.cef.CefSettings.LogSeverity.LOGSEVERITY_ERROR) {
                    Console.warn("page: %s", message.length() > 400 ? message.substring(0, 400) : message);
                }
                return false;
            }
        });
        client.addLifeSpanHandler(new CefLifeSpanHandlerAdapter() {
            @Override
            public boolean onBeforePopup(CefBrowser b, CefFrame f, String url, String name) {
                return true;
            }
        });
        client.addRequestHandler(new CefRequestHandlerAdapter() {
            @Override
            public boolean onBeforeBrowse(CefBrowser b, CefFrame f, CefRequest request, boolean gesture, boolean redirect) {
                // Back and forward (mouse side buttons, Alt+arrows) would land on a used /boot token and an error page.
                if (request.getTransitionType() != null && request.getTransitionType().isSet(CefRequest.TransitionFlags.TT_FORWARD_BACK_FLAG)) {
                    return true;
                }
                return !request.getURL().startsWith(origin + "/");
            }

            @Override
            public void onRenderProcessTerminated(CefBrowser b, CefRequestHandler.TerminationStatus status, int code,
                                                  String message) {
                Console.warn("Chromium render process ended (%s); reloading the interface.", status);
                reload();
            }
        });
        client.addLoadHandler(new CefLoadHandlerAdapter() {
            @Override
            public void onLoadEnd(CefBrowser b, CefFrame f, int httpStatusCode) {
                if (f.isMain() && httpStatusCode == 200 && f.getURL().startsWith(origin + "/app")) {
                    reloads = 0;
                    // Chromium remembers zoom per origin; an accidental zoom from an earlier version must not stick.
                    b.setZoomLevel(0);
                    UpdateService.confirmStartup();
                }
            }

            @Override
            public void onLoadError(CefBrowser b, CefFrame f, CefLoadHandler.ErrorCode code, String text, String url) {
                if (f.isMain() && code != CefLoadHandler.ErrorCode.ERR_ABORTED) {
                    Console.warn("Interface failed to load (%s %s).", code, text);
                    reload();
                }
            }
        });
        client.addContextMenuHandler(new CefContextMenuHandlerAdapter() {
            @Override
            public void onBeforeContextMenu(CefBrowser b, CefFrame f, CefContextMenuParams params, CefMenuModel model) {
                if (!params.isEditable()) {
                    model.clear();
                    return;
                }
                // In a text field, keep what a text field needs: spelling suggestions, undo, cut, copy, paste, select all.
                for (int i = model.getCount() - 1; i >= 0; i--) {
                    if (model.getTypeAt(i) != CefMenuModel.MenuItemType.MENUITEMTYPE_SEPARATOR && !EDIT_COMMANDS.contains(model.getCommandIdAt(i))) {
                        model.removeAt(i);
                    }
                }
                while (model.getCount() > 0 && model.getTypeAt(0) == CefMenuModel.MenuItemType.MENUITEMTYPE_SEPARATOR) {
                    model.removeAt(0);
                }
                while (model.getCount() > 0 && model.getTypeAt(model.getCount() - 1) == CefMenuModel.MenuItemType.MENUITEMTYPE_SEPARATOR) {
                    model.removeAt(model.getCount() - 1);
                }
                for (int i = model.getCount() - 1; i > 0; i--) {
                    if (model.getTypeAt(i) == CefMenuModel.MenuItemType.MENUITEMTYPE_SEPARATOR
                            && model.getTypeAt(i - 1) == CefMenuModel.MenuItemType.MENUITEMTYPE_SEPARATOR) {
                        model.removeAt(i);
                    }
                }
            }
        });
    }

    private void reload() {
        if (++reloads <= RELOAD_LIMIT) {
            browser.loadURL(bootUrl());
        }
    }

    private static Image icon() {
        try (InputStream in = BrowserWindow.class.getResourceAsStream("/public/assets/icon-256.png")) {
            return in == null ? null : ImageIO.read(in);
        } catch (IOException e) {
            return null;
        }
    }
}
