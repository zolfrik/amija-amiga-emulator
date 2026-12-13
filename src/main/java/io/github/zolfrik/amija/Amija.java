/*
 * AmiJa - a cycle-exact Amiga emulator in Java.
 * Copyright (C) 2026 zolfrik
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 *
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package io.github.zolfrik.amija;

import com.formdev.flatlaf.FlatDarkLaf;

import io.github.zolfrik.amija.config.AmigaConfig;
import io.github.zolfrik.amija.config.CommandLine;
import io.github.zolfrik.amija.config.HardwareRules;
import io.github.zolfrik.amija.display.AmigaWindowMode;
import io.github.zolfrik.amija.common.AppHome;
import io.github.zolfrik.amija.hardware.common.cpu.BusRequest;
import io.github.zolfrik.amija.hardware.custom.Chipset;
import io.github.zolfrik.amija.hardware.common.cpu.BusResponse;
import io.github.zolfrik.amija.hardware.common.CIAPinSet;
import io.github.zolfrik.amija.hardware.common.MOS8520;
import io.github.zolfrik.amija.common.MasterClock;
import io.github.zolfrik.amija.hardware.common.VirtualCRT;
import io.github.zolfrik.amija.hardware.custom.VideoMode;
import io.github.zolfrik.amija.common.WindowsDpiAwareness;
import io.github.zolfrik.amija.hardware.common.cpu.AbstractMotorola;
import io.github.zolfrik.amija.hardware.custom.AbstractAgnus;
import io.github.zolfrik.amija.hardware.custom.OcsAgnus;
import io.github.zolfrik.amija.hardware.custom.EcsAgnus;
import io.github.zolfrik.amija.input.AmigaJoystickKeyAdapter;
import io.github.zolfrik.amija.input.AmigaKeyAdapter;
import io.github.zolfrik.amija.input.AmigaMouseAdapter;
import io.github.zolfrik.amija.hardware.custom.Keyboard;
import io.github.zolfrik.amija.hardware.custom.AbstractDenise;
import io.github.zolfrik.amija.hardware.custom.OcsDenise;
import io.github.zolfrik.amija.hardware.custom.EcsDenise;
import io.github.zolfrik.amija.hardware.custom.AgaAgnus;
import io.github.zolfrik.amija.hardware.custom.AgaDenise;
import io.github.zolfrik.amija.media.DiskImage;
import io.github.zolfrik.amija.hardware.custom.FastRam;
import io.github.zolfrik.amija.hardware.custom.FloppyDrive;
import io.github.zolfrik.amija.hardware.custom.HdController;
import io.github.zolfrik.amija.memory.BuiltinRom;
import io.github.zolfrik.amija.memory.HardFile;
import io.github.zolfrik.amija.net.AudioBlockHeader;
import io.github.zolfrik.amija.net.CandidateDialer;
import io.github.zolfrik.amija.net.Handshake;
import io.github.zolfrik.amija.net.InviteCode;
import io.github.zolfrik.amija.net.JoinCode;
import io.github.zolfrik.amija.net.NetImpairment;
import io.github.zolfrik.amija.net.RemotePlayControl;
import io.github.zolfrik.amija.net.RemotePlayGuest;
import io.github.zolfrik.amija.net.RemotePlayHost;
import io.github.zolfrik.amija.net.RemotePlayProtocol;
import io.github.zolfrik.amija.net.RemotePlaySettings;
import io.github.zolfrik.amija.net.VideoReceiver;
import io.github.zolfrik.amija.audio.AudioOutput;
import io.github.zolfrik.amija.audio.JavaSoundPlayer;
import io.github.zolfrik.amija.net.mister.GroovyModeline;
import io.github.zolfrik.amija.net.mister.MisterControl;
import io.github.zolfrik.amija.net.mister.MisterOutput;
import io.github.zolfrik.amija.net.mister.MisterSettings;
import io.github.zolfrik.amija.net.nat.HostExposure;
import io.github.zolfrik.amija.whdload.WhdLoadManager;
import io.github.zolfrik.amija.audio.FloppySound;
import io.github.zolfrik.amija.hardware.custom.Gary;
import io.github.zolfrik.amija.hardware.custom.Paula;
import io.github.zolfrik.amija.display.AmigaDisplay;
import io.github.zolfrik.amija.display.ConfigDialog;
import io.github.zolfrik.amija.display.render.RendererType;
import io.github.zolfrik.amija.i18n.Messages;
import io.github.zolfrik.amija.input.AmigaKeyTarget;
import io.github.zolfrik.amija.memory.KickstartFolder;
import io.github.zolfrik.amija.input.GamePort;
import io.github.zolfrik.amija.input.GamePortDevice;
import io.github.zolfrik.amija.input.GatedKeyTarget;
import io.github.zolfrik.amija.input.GlfwJoystickService;
import io.github.zolfrik.amija.input.MisterInputApplier;
import io.github.zolfrik.amija.input.PortDevice;
import io.github.zolfrik.amija.input.RemoteInputApplier;
import io.github.zolfrik.amija.input.RemoteInputSender;
import io.github.zolfrik.amija.memory.KickstartImage;
import io.github.zolfrik.amija.hardware.common.memory.RAM;
import io.github.zolfrik.amija.hardware.common.memory.ROM;
import io.github.zolfrik.amija.state.MachineSnapshot;
import io.github.zolfrik.amija.state.RewindHistory;
import io.github.zolfrik.amija.state.SaveStateManager;

import java.io.File;
import java.io.IOException;
import java.nio.file.Paths;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Properties;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import javax.swing.JFrame;
import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import javax.swing.UnsupportedLookAndFeelException;

/**
 * Main class of AmiJa, the Amiga emulator. Creates and wires all the internal
 * components and starts the cycle-exact simulation.
 *
 * <p>It is also the controller of the machine's life cycle: the configuration is read from
 * {@link AmigaConfig} and can be changed at run time through the popup opened with
 * <b>F12</b> ({@link ConfigDialog}). While the popup is open the emulation is paused and the
 * host mouse released; when it closes the machine restarts (cold, or resuming) and the
 * mouse is captured again.
 */
public class Amija implements RemotePlayControl, MisterControl,
        io.github.zolfrik.amija.display.crt.CrtControl {

    private static final boolean VERBOSE = false;

    // Current video mode (PAL/NTSC): read from the config at every cold start
    // (bootMachine). Changing it in the F12 popup takes effect only after a cold restart.
    private VideoMode videoMode = VideoMode.PAL;
    // The explanation about the missing Kickstart is given once per run: if the user closes
    // the popup without setting it, the second time a reminder of what is missing is enough.
    private boolean welcomeShown;

    // --- State kept across restarts (window/display + configuration) ---
    private AmigaConfig config;
    private AmigaDisplay display;
    private JFrame frame;
    // Component the input listeners are attached to: the frame in software, the GL canvas
    // (heavyweight) in OpenGL. Set at every (re)creation of the display.
    private java.awt.Component inputComponent;

    // --- Components of the current machine (recreated at every cold start) ---
    // The media mounted on the running machine, taken when it was built; null when there
    // is no machine. They are the hardware in force: the popup compares its media list with
    // them to know what the user is adding, which then waits for the next start instead of
    // changing the machine under the game.
    private ConfigDialog.DriveHardware activeHardware;
    private MasterClock clock;
    private Paula paula;
    private VirtualCRT virtualCRT;
    /** The clocked processor; null when the processor is event-driven. */
    private AbstractMotorola cpu;
    /** The processor, whatever drives it. */
    private io.github.zolfrik.amija.hardware.common.cpu.Processor processor;
    /** The rewind history of the running machine; {@code null} without a machine. */
    private RewindHistory rewindHistory;
    /** What the open F12 popup shows of the rewind history; {@code null} outside it. */
    private RewindSession rewindSession;
    /** The bus of an event-driven processor; null when the processor is clocked. */
    private io.github.zolfrik.amija.hardware.custom.EventCpuBus eventBus;
    private AbstractAgnus agnus;
    private Keyboard keyboard;
    private AmigaMouseAdapter mouseAdapter;
    private AmigaKeyAdapter keyAdapter;
    /** The PC's keyboard on its way to the Amiga: closed while the MiSTer's drives it. */
    private GatedKeyTarget pcKeyboard;
    /** The paste in progress (Ctrl+Shift+V or the popup's "Paste Text"), or null. */
    private io.github.zolfrik.amija.input.TextTyper textTyper;
    /** The MiSTer's controls on the current machine, or null without a MiSTer output. */
    private MisterInputApplier misterApplier;
    private AmigaJoystickKeyAdapter joystickAdapter;
    // Current game ports (recreated at every boot): Port 0 = mouse/JOY0DAT, Port 1 = joystick/JOY1DAT.
    private GamePort gamePort1;
    private GamePort gamePort2;
    // Real joystick service (GLFW): singleton, started lazily only if selected.
    private final GlfwJoystickService joystickService = GlfwJoystickService.getInstance();

    // --- Remote play (docs/remote-play-plan.md). One of the two, never both: either this
    // machine emulates and serves a guest, or it does not emulate at all and is the guest.
    private RemotePlayHost remotePlayHost;
    /** Output to a MiSTer running the Groovy core, or {@code null}. Survives machine rebuilds. */
    private volatile MisterOutput misterOutput;
    private volatile io.github.zolfrik.amija.display.crt.CrtOutput crtOutput;
    /** Port forwarding on the router while hosting (section 7.1); null if not requested. */
    /** What makes the stream host reachable; null while not hosting. */
    private volatile HostExposure hostExposure;
    /** The last exposure withdrawn, for the shutdown hook to wait on. */
    private volatile HostExposure closingExposure;
    private volatile RemotePlayGuest remotePlayGuest;
    private RemotePlaySettings remotePlaySettings = RemotePlaySettings.off();
    /** The serial port of the machine and what is plugged into it. */
    private final io.github.zolfrik.amija.net.serial.SerialPortService serialPort =
            new io.github.zolfrik.amija.net.serial.SerialPortService(
                    () -> misterOutput != null || crtOutput != null);
    /** Guest side: gathers the local gestures into the packet to send. */
    private RemoteInputSender remoteInputSender;
    // --- Connecting to a host: the session opens with the popup STILL OPEN ---------------
    // The actual connection happens on its own thread (the handshake can take seconds and
    // the EDT cannot wait for it), while the local machine stays mounted: so the popup can
    // report how it is going, and a failure still has a window in which to be told.
    // Unmounting the machine, which cannot be done from inside a modal dialog, happens only
    // if the user confirms with OK (applyPendingRemotePlayTransition).
    private volatile boolean joining;
    private String joiningAddress;
    /** Close requested while the attempt was in flight. Guarded by {@code this}. */
    private boolean joinCancelled;
    /** True when the machine has really been unmounted to act as a guest. */
    private volatile boolean guestMode;
    /** Last negative outcome of remote play, kept in the status line. */
    private volatile String remotePlayLastError;
    private boolean pendingLeave;
    private final FloppySound[] floppySounds = new FloppySound[4];
    private final java.util.List<HardFile> hardFiles = new java.util.ArrayList<>();
    // Activity sources for the display's HD LED, one per unit (WHDLoad, master, slave), in
    // the order they appear from left to right.
    private final java.util.List<java.util.function.BooleanSupplier> hdLedSources =
            new java.util.ArrayList<>();

    public static void main(String[] args) {
        // The command line first: --home must reach AppHome before anything resolves a path,
        // and a malformed argument must stop the launch before a window appears.
        launch = parseCommandLine(args);
        // BEFORE anything else (in particular before AWT initialises): declare the process
        // per-monitor DPI aware. The jpackage native launcher has no manifest and would start
        // DPI-unaware, making AWT take the system fonts at 96 DPI; at the first JFileChooser
        // those desktop properties would be re-read at the real DPI and the fonts of the
        // whole Look and Feel would grow. Under java.exe (manifest dpiAware=true/PM) it is a
        // no-op.
        WindowsDpiAwareness.ensurePerMonitorAware();
        // Java2D HiDPI scaling is ALWAYS off, and must be turned off HERE, before the
        // AWT/Swing toolkit initialises (the first init happens in
        // applyWindowsLookAndFeel): the toolkit fixes it once, at start-up.
        //
        // From here on 1 Java pixel = 1 physical pixel, and the two scales are independent:
        //  - the emulated window is enlarged by AmiJa, by an INTEGER factor
        //    (video.integerScaling), in AmigaDisplay/DisplayPanel for the software renderer
        //    and on the GPU for the OpenGL one;
        //  - the interface is enlarged by the Look and Feel, by a factor that may be
        //    fractional, without touching the emulated window.
        // Letting Java decide, a desktop at 150% would scale EVERYTHING by 1.5, emulated
        // window included, with interpolation: the opposite of integer scaling.
        // The two properties together are not redundant: the first turns system scaling
        // off, the second is the safety belt.
        // See docs/gui-scaling-flatlaf-plan.md.
        System.setProperty("sun.java2d.uiScale.enabled", "false");
        System.setProperty("sun.java2d.uiScale", "1");
        applyUiScale(loadConfig());
        applyLookAndFeel();
        new Amija().start();
    }

    /** The command line of this process; see {@link CommandLine}. */
    private static CommandLine launch = CommandLine.EMPTY;

    /** The configuration file with the command-line values on top of it. */
    private static AmigaConfig loadConfig() {
        return AmigaConfig.load(launch.configFile(), launch.settings());
    }

    /**
     * Parses and checks the command line (keys known, media files present), and serves {@code --help} and
     * {@code --print-config}, which exit. A bad argument or an unknown key ends the process
     * with status 2 and the reason on standard error: a frontend gets a clear failure
     * instead of an emulator started with a setting silently ignored.
     */
    private static CommandLine parseCommandLine(String[] args) {
        CommandLine cl;
        try {
            cl = CommandLine.parse(args);
        } catch (IllegalArgumentException e) {
            System.err.println("AmiJa: " + e.getMessage());
            System.err.print(CommandLine.usage());
            System.exit(2);
            return CommandLine.EMPTY;
        }
        if (cl.help()) {
            System.out.print(CommandLine.usage());
            System.exit(0);
        }
        if (cl.home() != null) {
            System.setProperty(AppHome.PROPERTY, cl.home());
        }
        java.util.List<String> unknown = AmigaConfig.unknownKeys(cl.overrides());
        if (!unknown.isEmpty()) {
            System.err.println("AmiJa: unknown configuration key(s): " + String.join(", ", unknown));
            System.err.println("Every key: AmiJa --print-config");
            System.exit(2);
        }
        java.util.List<String> missing = cl.missingMediaFiles();
        if (!missing.isEmpty()) {
            System.err.println("AmiJa: file not found: " + String.join(", ", missing));
            System.exit(2);
        }
        if (cl.printConfig()) {
            // Only the configuration on standard output, so it can be parsed as a
            // properties file; the loading log goes to standard error.
            java.io.PrintStream out = System.out;
            System.setOut(System.err);
            AmigaConfig cfg;
            try {
                cfg = AmigaConfig.load(cl.configFile(), cl.settings());
            } finally {
                System.setOut(out);
            }
            out.print(cfg.toPropertiesText());
            out.flush();
            System.exit(0);
        }
        return cl;
    }

    /**
     * Passes the interface scale factor ({@code ui.scale}) to FlatLaf. It must be done
     * BEFORE installing the Look and Feel: {@code flatlaf.uiScale} is read when
     * {@code UIScale} initialises, i.e. once, and cannot be changed live; that is why
     * changing it in the F12 popup relaunches the process.
     *
     * <p><b>The property is always set, even when it is 1.</b> With system scaling off (the
     * two lines above) and no explicit value, FlatLaf would derive the factor from the size
     * of the system font. Under the jpackage launcher there is a known state in which AWT
     * re-reads the fonts at the real DPI and a 12 becomes 18 (see WindowsDpiAwareness), and
     * there the derivation would give 1.5. An explicit value makes the behaviour
     * independent of which font AWT took, and when.
     */
    private static void applyUiScale(AmigaConfig cfg) {
        System.setProperty("flatlaf.uiScale", cfg.uiScaleValue());
    }

    /**
     * Installs FlatLaf (dark theme) on the whole Swing interface.
     *
     * <p>Dark because AmiJa's dialogs already paint their own dark palette by hand
     * (ConfigDialog, JoystickKeysDialog, AssetDownloadDialog, ShaderParamsDialog): with the
     * system Look and Feel only the components it drew stayed light (combo boxes, spinners,
     * checkboxes, scroll bars, tooltips, JOptionPane) inside dark windows.
     *
     * <p>The reason it is FlatLaf and not any theme is its <em>user scaling</em>: it scales
     * the interface by a factor that may be fractional, independently of Java's HiDPI
     * scaling, which is off here because the emulated window must get exact physical pixels.
     * See {@link #applyUiScale}.
     *
     * <p>If it cannot be installed for any reason, the system Look and Feel is used: the
     * interface stays usable, only not scaled.
     */
    private static void applyLookAndFeel() {
        try {
            UIManager.setLookAndFeel(new FlatDarkLaf());
            return;
        } catch (UnsupportedLookAndFeelException e) {
            System.err.println("[UI] FlatLaf unavailable, falling back to the system Look and Feel "
                    + "(the interface will not be scaled): " + e.getMessage());
        }
        try {
            UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
        } catch (ReflectiveOperationException | UnsupportedLookAndFeelException e) {
            System.err.println("[UI] System Look and Feel unavailable: " + e.getMessage());
        }
    }

    // =========================================================================
    // Life cycle
    // =========================================================================

    public void start() {
        if (VERBOSE) {
            System.out.println("========================================");
            System.out.println("      AmiJa Emulator - Boot             ");
            System.out.println("========================================");
        }

        config = loadConfig();
        Messages.setLanguage(config.language()); // before creating any UI
        // The state saved when there was a single slot goes to Slot 1: once, here.
        SaveStateManager.migrateLegacySlot();
        boolean overscan = config.overscanEnabled();
        int fw = config.videoMode().displayWidth(overscan);
        int fh = config.videoMode().displayHeight(overscan);
        display = new AmigaDisplay(fw, fh, config.windowMode(), config.renderer(),
                config.integerScaling(), config.monitorIndex());
        frame = display.getFrame();
        inputComponent = display.getInputComponent();
        // A disk dropped on a drive updates the config in memory, so the F12 popup shows the
        // path in that drive (and saves it if the user confirms with OK).
        display.setDiskDropListener(this::rememberDroppedDisk);
        applyShaders();
        installConfigHotkey();

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            shutdownRemotePlay();
            serialPort.close();
            MisterOutput mister = misterOutput;
            if (mister != null) {
                mister.stop();
            }
            // The router port must really be withdrawn, not just ordered to: the thread that
            // withdraws it is a daemon and would be killed halfway at JVM exit (section 7.1).
            awaitRouterPortClosed();
            shutdownMachine();
            joystickService.shutdown(); // terminate GLFW (only when the process exits)
        }, "amiga-shutdown"));

        RemotePlaySettings remotePlay = readRemotePlaySettings();
        if (remotePlay.mode() == RemotePlaySettings.Mode.GUEST) {
            // The guest does NOT emulate: no Kickstart, no ROM, no MasterClock (section 3).
            // The window already exists; from here on the network fills it instead of Denise.
            joinRemoteHost(remotePlay);
            return;
        }

        if (validateRom(config)) {
            bootMachine();
            startHosting(remotePlay);
            startMisterAtBoot();
        } else {
            // ROM missing or wrong at the first start: open the popup so the user can set
            // the Kickstart path and the other parameters.
            SwingUtilities.invokeLater(this::openConfig);
        }
    }

    // =========================================================================
    // Remote play (docs/remote-play-plan.md section 12)
    // =========================================================================

    private RemotePlaySettings readRemotePlaySettings() {
        try {
            return RemotePlaySettings.fromSystemProperties();
        } catch (IllegalArgumentException e) {
            System.err.println("[NET] invalid remote play configuration: "
                    + e.getMessage());
            return RemotePlaySettings.off();
        }
    }

    /**
     * Opens the host-side session and attaches the video to {@code VirtualCRT}.
     *
     * <p>A failure here is <b>not</b> fatal: the machine is already running and must stay
     * playable locally. What went wrong is reported and the run goes on without a guest.
     */
    private void startHosting(RemotePlaySettings settings) {
        if (settings.mode() != RemotePlaySettings.Mode.HOST || virtualCRT == null) {
            return;
        }
        try {
            boolean internet = RemotePlaySettings.internetAccess(config.remotePlayInternet());
            remotePlayHost = RemotePlayHost.openPreferred(settings.port(),
                    port -> new RemotePlayHost(port, settings.bindAddress(),
                            settings.joinCode(), VirtualCRT.RAW_WIDTH, VirtualCRT.RAW_HEIGHT,
                            NetImpairment.fromSystemProperties(),
                            settings.guestGamePort(), settings.guestKeyboard(),
                            settings.audioFormat(), !internet,
                            settings.maxSpectators(), settings.spectatorCode()));
            hostingInternet = internet;
            remotePlaySettings = settings;
            remotePlayHost.start();
            attachRemoteInput();
            attachRemotePlayLed();
            openRouterPort(remotePlayHost.port());
            sayInvite();
            virtualCRT.setRemotePlayHost(remotePlayHost);
        } catch (IOException e) {
            System.err.println("[NET] cannot host on port " + settings.port()
                    + ": " + e.getMessage());
            remotePlayHost = null;
        }
    }

    // =========================================================================
    // MiSTer output (docs/groovy-mister-plan.md)
    // =========================================================================

    /**
     * Starts sending frames to a MiSTer at start-up only when the {@code amija.mister.*}
     * system properties ask for it ({@code amija.mister.host} set). Otherwise the output
     * starts from the F12 popup, every time. A MiSTer that does not answer is not an error
     * here: the output keeps retrying while the machine runs locally.
     */
    private void startMisterAtBoot() {
        MisterSettings settings;
        try {
            settings = MisterSettings.fromSystemProperties();
        } catch (IllegalArgumentException e) {
            System.err.println("[MISTER] invalid configuration: " + e.getMessage());
            return;
        }
        if (settings == null) {
            return;
        }
        String refusal = launchMister(settings);
        if (refusal != null) {
            System.err.println("[MISTER] MiSTer output not started: " + refusal);
        }
    }

    /**
     * Remote play and the MiSTer output exclude each other: whichever is already running
     * wins, and the other is refused with the reason.
     *
     * @return {@code null} if started, otherwise why not
     */
    private String launchMister(MisterSettings settings) {
        if (virtualCRT == null) {
            return Messages.t("msg.mister.nomachine");
        }
        if (remotePlayHost != null || isGuest() || joining) {
            return Messages.t("msg.mister.remotebusy");
        }
        if (crtOutput != null) {
            return Messages.t("msg.mister.crtbusy");
        }
        MisterOutput out = new MisterOutput(settings);
        out.setAga(config.chipset() == Chipset.AGA);
        misterOutput = out;
        attachMisterAudio();
        attachMisterInput();
        out.start();
        virtualCRT.setMisterOutput(out);
        if (clock != null) {
            clock.setPacer(out);
        }
        attachMisterLed();
        return null;
    }

    /**
     * Connects the controls plugged into the MiSTer to the current machine. Whether they or
     * the PC's drive it, and which device each port takes, is decided by
     * {@link #applyPortAssignments()}.
     */
    private void attachMisterInput() {
        MisterOutput out = misterOutput;
        if (out == null) return;
        if (gamePort1 == null || gamePort2 == null) {
            misterApplier = null;
            out.setInputTarget(null);
            return;
        }
        misterApplier = new MisterInputApplier(gamePort1, gamePort2, keyboard);
        out.setInputTarget(misterApplier);
        applyPortAssignments();
    }

    /** Whether the MiSTer's controls drive the machine instead of the PC's. */
    private boolean misterControls() {
        MisterOutput out = misterOutput;
        return out != null && misterApplier != null
                && out.settings().inputs() == MisterSettings.Inputs.MISTER;
    }

    private void attachMisterLed() {
        if (display == null) return;
        display.setMisterLedSource(
                () -> misterOutput != null,
                () -> {
                    MisterOutput out = misterOutput;
                    return out != null && out.isConnected();
                });
    }

    @Override
    public boolean isMisterRunning() {
        return misterOutput != null;
    }

    @Override
    public String startMister() {
        if (misterOutput != null) {
            return null;
        }
        MisterSettings settings;
        try {
            settings = MisterSettings.from(config::misterValue, "mister.");
        } catch (IllegalArgumentException e) {
            return Messages.t("msg.mister.badconfig", e.getMessage());
        }
        return launchMister(settings);
    }

    @Override
    public void stopMister() {
        MisterOutput out = misterOutput;
        if (out == null) {
            return;
        }
        misterOutput = null;
        if (clock != null) {
            clock.setPacer(null);
        }
        if (virtualCRT != null) {
            virtualCRT.setMisterOutput(null);
        }
        if (paula != null) {
            AudioOutput sound = paula.getAudioOutput();
            sound.setExternalConsumer(null);
            sound.setOutputRate(AudioOutput.OUTPUT_RATE);
        }
        out.setAudioSource(null);
        out.stop();
        misterApplier = null;
        // The PC's controls take the machine back.
        applyPortAssignments();
    }

    // =====================================================================
    // CRT on a second output (docs/real-crt-native-plan.md)

    @Override
    public boolean isCrtRunning() {
        return crtOutput != null;
    }

    @Override
    public String startCrt() {
        if (crtOutput != null) {
            return null;
        }
        if (virtualCRT == null) {
            return Messages.t("msg.mister.nomachine");
        }
        if (misterOutput != null) {
            return Messages.t("msg.crt.misterbusy");
        }
        String instance = config.crtValue("display");
        if (instance == null) {
            return Messages.t("msg.crt.nomonitor");
        }
        int k;
        try {
            k = Integer.parseInt(String.valueOf(config.crtValue("superres")));
        } catch (NumberFormatException e) {
            k = io.github.zolfrik.amija.display.crt.AmigaRaster.DEFAULT_SUPER_RESOLUTION;
        }
        boolean lace = !"false".equalsIgnoreCase(String.valueOf(config.crtValue("interlace")));
        io.github.zolfrik.amija.display.crt.CrtOutput out =
                new io.github.zolfrik.amija.display.crt.CrtOutput(
                        new io.github.zolfrik.amija.display.crt.CrtOutput.Settings(
                                instance, k, lace));
        io.github.zolfrik.amija.display.crt.CrtOutput.Problem problem = out.start();
        if (problem != null) {
            String key = "msg.crt.problem." + problem.name().toLowerCase(java.util.Locale.ROOT);
            // Where the modes are made for the session, the remedy is not to install them.
            String session = io.github.zolfrik.amija.display.crt.CrtDisplays.system()
                    .installsModes() ? null : Messages.tOrNull(key + ".session");
            return session != null ? session : Messages.t(key);
        }
        out.setGeometry(intCrtValue("hshift"), intCrtValue("vshift"));
        crtOutput = out;
        virtualCRT.setCrtOutput(out);
        if (clock != null) {
            clock.setPacer(out.pacer());
        }
        return null;
    }

    private int intCrtValue(String key) {
        try {
            return Integer.parseInt(String.valueOf(config.crtValue(key)));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    @Override
    public void setCrtGeometry(int hShift, int vShift) {
        io.github.zolfrik.amija.display.crt.CrtOutput out = crtOutput;
        if (out != null) {
            out.setGeometry(hShift, vShift);
        }
    }

    @Override
    public void stopCrt() {
        io.github.zolfrik.amija.display.crt.CrtOutput out = crtOutput;
        if (out == null) {
            return;
        }
        crtOutput = null;
        if (clock != null) {
            clock.setPacer(null);
        }
        if (virtualCRT != null) {
            virtualCRT.setCrtOutput(null);
        }
        out.stop();
    }

    @Override
    public String crtStatus() {
        io.github.zolfrik.amija.display.crt.CrtOutput out = crtOutput;
        if (out == null) {
            return Messages.t("msg.crt.off");
        }
        String s = out.status();
        return s.isEmpty() ? Messages.t("msg.crt.starting") : Messages.t("msg.crt.running", s);
    }

    @Override
    public void setMisterGeometry(GroovyModeline.Geometry geometry) {
        MisterOutput out = misterOutput;
        if (out != null) {
            out.setGeometry(geometry);
        }
    }

    @Override
    public String misterStatus() {
        MisterOutput out = misterOutput;
        if (out == null) {
            return Messages.t("msg.mister.off");
        }
        java.net.InetAddress found = out.host();
        MisterOutput.Fault fault = out.fault();
        if (fault != null && fault.problem() == MisterOutput.Problem.NOT_FOUND) {
            return Messages.t("msg.mister.fault.not_found");
        }
        if (found == null) {
            return Messages.t("msg.mister.searching");
        }
        String host = found.getHostAddress();
        if (out.isConnected()) {
            return Messages.t(out.audioActive() ? "msg.mister.connected.audio"
                    : "msg.mister.connected", host);
        }
        if (fault == null) {
            return Messages.t("msg.mister.connecting", host);
        }
        String key = "msg.mister.fault."
                + fault.problem().name().toLowerCase(java.util.Locale.ROOT);
        return fault.detail() == null ? Messages.t(key, host)
                : Messages.t(key, host, fault.detail());
    }

    /**
     * Hands the audio of the current machine to the MiSTer, when its settings want it there:
     * the chain runs at the MiSTer's rate, and the local sound card falls silent while the
     * MiSTer plays (and takes over again when it does not).
     */
    private void attachMisterAudio() {
        MisterOutput mister = misterOutput;
        if (mister == null || paula == null || !mister.audioRequested()) {
            return;
        }
        AudioOutput out = paula.getAudioOutput();
        out.setOutputRate(MisterOutput.AUDIO_RATE.hz);
        // The drive sounds ride on the same stream, so they are heard on the MiSTer too.
        mister.setAudioSource((pcm, frames) -> {
            int real = out.render(pcm, frames);
            mixFloppySounds(pcm, frames, MisterOutput.AUDIO_RATE.hz);
            return real;
        });
        out.setExternalConsumer(mister::audioActive);
    }

    /** Adds the drive sounds to a block of the stream that reaches the speakers. */
    private void mixFloppySounds(byte[] pcm, int frames, int rate) {
        FloppySound[] sounds = floppySounds.clone();
        for (FloppySound sound : sounds) {
            if (sound != null) {
                sound.mixInto(pcm, frames, rate);
            }
        }
    }

    /**
     * Makes the host's port reachable as the user chose: from the local network only, or from
     * the Internet too, which asks the router, STUN and the firewall (section 7.1, R1 plan).
     *
     * <p>Not with <b>local network only</b>, and not as a formality: that choice says
     * "nobody gets in from outside", and whoever came in through a newly opened port would be
     * refused by the host an instant later.
     */
    private void openRouterPort(int port) {
        closeRouterPort();
        HostExposure exposure = new HostExposure(port, exposureOptions(hostingInternet, true));
        hostExposure = exposure;
        exposure.start();
    }

    /** The exposure settings of the configuration, for the stream or the null modem. */
    private HostExposure.Options exposureOptions(boolean internet, boolean udp) {
        return new HostExposure.Options(internet, udp, config.remotePlayBind(),
                config.remotePlayIpv6(),
                config.remotePlayStun() ? config.remotePlayStunServers() : java.util.List.of(),
                rememberedUpnpGateway(), this::rememberUpnpGateway);
    }

    /**
     * Prints the invitation on the console, as the host already prints the join code it
     * contains. The public address joins it only once the router has answered, so this one
     * is for the local network; the popup shows the current one.
     */
    private void sayInvite() {
        String invite = invite();
        if (invite != null) {
            RemotePlaySettings.say("invitation %s", invite);
        }
        String watch = spectatorInvite();
        if (watch != null) {
            RemotePlaySettings.say("spectator invitation %s", watch);
        }
    }

    @Override
    public boolean firewallFixOffered() {
        HostExposure e = hostExposure;
        return remotePlayHost != null && e != null && e.firewallFixOffered();
    }

    @Override
    public String firewallCommand() {
        return HostExposure.firewallCommand();
    }

    @Override
    public void allowInFirewall() {
        HostExposure e = hostExposure;
        if (e != null) {
            e.allowInFirewall();
        }
    }

    /** The UPnP router found in an earlier session, tried before any search; or null. */
    private java.net.URI rememberedUpnpGateway() {
        String url = config.remotePlayUpnpGateway();
        if (url.isEmpty()) {
            return null;
        }
        try {
            return new java.net.URI(url);
        } catch (java.net.URISyntaxException e) {
            return null;
        }
    }

    /**
     * Remembers the UPnP router that mapped the port, so the next session reaches it at once
     * even if it answers no search. Not a secret: the address of a device on the home network.
     */
    private void rememberUpnpGateway(java.net.URI found) {
        if (found == null || found.toString().equals(config.remotePlayUpnpGateway())) {
            return;
        }
        SwingUtilities.invokeLater(() -> {
            config.setRemotePlayUpnpGateway(found.toString());
            saveConfig();
        });
    }

    /** Withdraws the mapping. Called by every path that stops hosting. */
    private void closeRouterPort() {
        HostExposure e = hostExposure;
        if (e == null) {
            return;
        }
        hostExposure = null;
        e.close();
        closingExposure = e;
    }

    /**
     * Waits until the mappings have really been withdrawn, of the stream host and of the null
     * modem. <b>Only for the shutdown hook.</b> Not long: if the router does not answer, a
     * clean exit is better than one that looks stuck, and the lease closes the port anyway.
     */
    private void awaitRouterPortClosed() {
        HostExposure e = closingExposure;
        if (e != null) {
            e.awaitClosed(3000);
        }
        serialPort.awaitExposureClosed(3000);
    }

    /**
     * Connects to a host and draws what arrives.
     *
     * <p>The frame that arrives is the <b>raw</b> 912x312 raster, exactly what
     * {@code AmigaDisplay.renderFrame} receives from the emulation: crop, integer scaling,
     * overscan, shaders and fullscreen stay choices of this machine and work without
     * knowing anything about it.
     */
    private void joinRemoteHost(RemotePlaySettings settings) {
        try {
            remotePlayGuest = settings.invite() != null
                    ? RemotePlayGuest.connect(settings.invite(),
                            NetImpairment.fromSystemProperties(), guestFrameSink())
                    : RemotePlayGuest.connect(settings.address(), settings.port(),
                            settings.joinCode(), settings.spectator()
                                    ? RemotePlayProtocol.ROLE_SPECTATOR
                                    : RemotePlayProtocol.ROLE_PLAYER,
                            NetImpairment.fromSystemProperties(), guestFrameSink());
        } catch (IOException e) {
            String message = Messages.t("msg.remoteplay.joinfailed",
                    settings.invite() != null ? Messages.t("msg.remoteplay.invite.target")
                            : settings.address() + ":" + settings.port(),
                    joinFailureCause(e));
            remotePlayLastError = message;
            reportRemotePlayProblem(message);
            // Our own machine is better than an empty window: from there the user can retry
            // from the popup, which is also where what went wrong can now be read.
            if (validateRom(config)) {
                bootMachine();
            }
            return;
        }
        remotePlaySettings = settings;
        guestMode = true;
        installGuestInput();
        attachRemotePlayLed();
        startGuestWatchdog(remotePlayGuest);
    }

    /**
     * Where the frames from the host go: into the <b>same</b> {@code renderFrame} that
     * receives the raster from the emulation.
     *
     * <p>That is all it takes for crop, integer scaling, overscan, shaders, LEDs, fullscreen
     * and screenshots to work on the guest without one line of that code knowing about the
     * network.
     */
    private VideoReceiver.FrameSink guestFrameSink() {
        return (pixels, w, h, info, frameId) -> display.renderFrame(pixels, w, h, info);
    }

    /**
     * Watches the session and, if it ends by itself, tells the user.
     *
     * <p>A light going off does not warn someone watching the game, and the last frozen image
     * looks too much like a hung emulator: when the connection drops a message must appear,
     * with the reason. If we closed the session ourselves
     * ({@link RemotePlayGuest.EndCause#LOCAL}) there is nothing to announce: the user has
     * just pressed the button that closes it.
     */
    private void startGuestWatchdog(RemotePlayGuest guest) {
        Thread watchdog = new Thread(() -> {
            while (guest.isAlive()) {
                try {
                    Thread.sleep(200);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
            if (guest.endCause() == RemotePlayGuest.EndCause.LOCAL) {
                return;
            }
            SwingUtilities.invokeLater(() -> onRemoteSessionLost(guest));
        }, "amija-remoteplay-watchdog");
        watchdog.setDaemon(true);
        watchdog.start();
    }

    /** On the EDT: the session dropped by itself. Say why, and bring the machine back up. */
    private void onRemoteSessionLost(RemotePlayGuest guest) {
        if (remotePlayGuest != guest) {
            return;   // already replaced or closed meanwhile: nothing to announce
        }
        String message = Messages.t("msg.remoteplay.lost", lostCause(guest));
        boolean wasGuestMode = guestMode;
        // Must be read BEFORE opening our own message, which is modal too.
        boolean popupOpen = modalDialogShowing();
        shutdownGuestSession();
        remotePlayLastError = message;
        reportRemotePlayProblem(message);
        if (wasGuestMode && !popupOpen) {
            // Without a machine the window would be dead. With the popup open nothing is
            // rebuilt from here: settleRemotePlayAfterConfig does it when it closes, outside
            // the modal dialog, which is the rule throughout.
            leaveGuestMode();
        }
    }

    /** The reason for the drop, in the user's language. */
    private String lostCause(RemotePlayGuest guest) {
        String detail = guest.endDetail();
        return switch (guest.endCause()) {
            case HOST_CLOSED -> Messages.t("msg.remoteplay.lost.hostclosed");
            case TIMEOUT -> Messages.t("msg.remoteplay.lost.timeout");
            default -> detail == null || detail.isBlank()
                    ? Messages.t("msg.remoteplay.lost.link")
                    : Messages.t("msg.remoteplay.lost.error", detail);
        };
    }

    /**
     * Why a connection failed, in the user's language.
     *
     * <p>"Unable to connect" alone sends to check the router even someone who merely
     * mistyped the code. The four REJECT reasons are known to the host, which sends them on
     * purpose (section 3): throwing them away here would waste the one piece of information
     * that tells a network problem from a typo.
     */
    private String joinFailureCause(IOException e) {
        if (e instanceof Handshake.RejectedException rejected) {
            return switch (rejected.reason()) {
                case RemotePlayProtocol.REJECT_AUTH -> Messages.t("msg.remoteplay.reject.auth");
                case RemotePlayProtocol.REJECT_BUSY -> Messages.t("msg.remoteplay.reject.busy");
                case RemotePlayProtocol.REJECT_PROTOCOL ->
                        Messages.t("msg.remoteplay.reject.protocol");
                case RemotePlayProtocol.REJECT_SHUTDOWN ->
                        Messages.t("msg.remoteplay.reject.shutdown");
                case RemotePlayProtocol.REJECT_LAN_ONLY ->
                        Messages.t("msg.remoteplay.reject.lanonly");
                case RemotePlayProtocol.REJECT_SPECTATORS_FULL ->
                        Messages.t("msg.remoteplay.reject.spectatorsfull");
                case RemotePlayProtocol.REJECT_NO_SPECTATORS ->
                        Messages.t("msg.remoteplay.reject.nospectators");
                default -> String.valueOf(rejected.getMessage());
            };
        }
        if (e instanceof CandidateDialer.AllFailedException all) {
            StringBuilder sb = new StringBuilder();
            for (CandidateDialer.Attempt a : all.attempts()) {
                sb.append("\n  ").append(a.candidate().endpoint()).append(" (")
                        .append(Messages.t("msg.remoteplay.scope."
                                + a.candidate().scope().name().toLowerCase(java.util.Locale.ROOT)))
                        .append("): ").append(joinFailureCause(a.failure()));
            }
            if (all.publicUnreachable()) {
                sb.append('\n')
                        .append(Messages.t("msg.remoteplay.cause.publicunreachable"));
            }
            return sb.toString();
        }
        if (e instanceof java.net.UnknownHostException) {
            return Messages.t("msg.remoteplay.cause.unknownhost");
        }
        if (e instanceof java.net.SocketTimeoutException) {
            return Messages.t("msg.remoteplay.cause.timeout");
        }
        if (e instanceof java.net.ConnectException) {
            return Messages.t("msg.remoteplay.cause.refused");
        }
        return String.valueOf(e.getMessage());
    }

    /**
     * Shows a remote play failure, from whatever thread it was found on.
     *
     * <p>The parent window is not always the same, and getting it wrong is costly: the F12
     * popup is <b>modal</b>, so a message parented to the game window while it is open would
     * be blocked by Swing (it would appear and could not be closed). It is therefore
     * parented to the active window, which is the popup when there is one and the game
     * window otherwise.
     */
    private void reportRemotePlayProblem(String message) {
        System.err.println("[NET] " + message);
        Runnable show = () -> JOptionPane.showMessageDialog(activeWindow(), message,
                Messages.t("error.title"), JOptionPane.ERROR_MESSAGE);
        if (SwingUtilities.isEventDispatchThread()) {
            show.run();
        } else {
            SwingUtilities.invokeLater(show);
        }
    }

    /** The window to parent a message to so it is not blocked by a modal dialog. */
    private java.awt.Window activeWindow() {
        java.awt.Window active = java.awt.KeyboardFocusManager
                .getCurrentKeyboardFocusManager().getActiveWindow();
        if (active != null && active.isShowing()) {
            return active;
        }
        // Application in the background: no window is active, but if a modal dialog is open
        // the message must still attach to it.
        java.awt.Window modal = modalDialog();
        return modal != null ? modal : frame;
    }

    private boolean modalDialogShowing() {
        return modalDialog() != null;
    }

    private java.awt.Window modalDialog() {
        java.awt.Window found = null;
        for (java.awt.Window w : java.awt.Window.getWindows()) {
            if (w instanceof java.awt.Dialog d && d.isModal() && d.isShowing()) {
                found = d;   // the last one opened is the one that blocks the others
            }
        }
        return found;
    }

    /**
     * Guest side: attaches the real input adapters to a {@link RemoteInputSender} instead of
     * a machine.
     *
     * <p>They are the <b>same</b> adapters that drive the emulation (with the key
     * translation, the pointer capture, the keyboard joystick map inside) and notice
     * nothing: they write to {@code GamePortControls} and {@code AmigaKeyTarget}, and behind
     * those there is the network instead of the registers. Play is exactly as local, mouse
     * capture included.
     *
     * <p><b>Which port, and what is plugged into it, are two different decisions.</b> The
     * host assigns the port (it is its machine, and it must be able to keep the one it plays
     * on), but the guest chooses the device, in the drop-down of <i>that</i> port of its own
     * F12 popup. That is what makes the normal case sensible: whoever connects plays with
     * their own joystick, or with their own keys if the joystick is emulated on the
     * keyboard. The keys are theirs, read from their {@code amiga.properties}; the host's
     * have nothing to do with it and never cross the network. The actual wiring is in
     * {@link #applyGuestPortAssignment()}, which every confirmation of the popup calls too,
     * so changing device in the middle of a game works.
     *
     * <p>F12 does not get this far: {@code installConfigHotkey} consumes it first, so it
     * opens the popup of <b>this</b> machine and does not touch the host's.
     */
    private void installGuestInput() {
        if (remotePlayGuest != null && remotePlayGuest.isSpectator()) {
            // A spectator drives nothing: no adapters, no pointer capture.
            remoteInputSender = null;
            return;
        }
        remoteInputSender = new RemoteInputSender();
        attachGuestInput();
    }

    /**
     * Attaches the guest's adapters to the current input component <b>without</b> touching
     * the {@link RemoteInputSender}.
     *
     * <p>Separate from {@link #installGuestInput()} for a precise reason: recreating the
     * sender resets the <b>cumulative mouse counters</b>, and the host applies their
     * difference. Since the session generation does not change, the host cannot notice that
     * the origin changed and would compute a delta as large as all the movement made so far:
     * the pointer on the Amiga would jump. When only the window changes, which is why this
     * method exists, the counters must carry on.
     */
    private void attachGuestInput() {
        if (remoteInputSender == null) {
            return;   // spectator
        }
        remotePlayGuest.setInputSource(remoteInputSender::snapshot);

        joystickAdapter = new AmigaJoystickKeyAdapter(frame);
        keyAdapter = new AmigaKeyAdapter(remoteInputSender, frame);
        mouseAdapter = new AmigaMouseAdapter(remoteInputSender, frame);
        applyGuestPortAssignment();

        if (inputComponent != null) {
            // Same order as the emulation: the joystick first, because it consumes the keys
            // mapped to directions and fire, which must not also reach the Amiga keyboard.
            inputComponent.addKeyListener(joystickAdapter);
            inputComponent.addKeyListener(keyAdapter);
            inputComponent.addMouseListener(mouseAdapter);
            inputComponent.addMouseMotionListener(mouseAdapter);
            inputComponent.setFocusTraversalKeysEnabled(false);
            inputComponent.requestFocusInWindow();
        }
    }

    /**
     * The "cold restart" of a guest: the window is rebuilt, and that is all.
     *
     * <p>{@link #coldRestart()} does not fit here: it ends in {@code bootMachine()}, which
     * would build a local Amiga under the video arriving from the host. Of the settings that
     * require it, only the window's concern a guest (overscan, zoom, window mode, monitor,
     * renderer), and for those this is exactly what is needed: a new display, the adapters
     * reattached to the new component (the old one was thrown away with the window), the
     * network light reconnected because its sources live on the display.
     */
    private void recreateGuestDisplay() {
        // Before throwing the window away: the adapters must be stopped, not just forgotten;
        // they contain a keyboard poller and a focus listener.
        detachInputAdapters();
        recreateDisplay();
        attachGuestInput();
        attachRemotePlayLed();
    }

    /**
     * Connects the guest's controls to the machine: the game port the host assigned to it
     * and, if granted, the keyboard.
     *
     * <p>Must be redone at every cold restart, because the previous game port and keyboard
     * no longer exist. If there is no machine yet, it only detaches: the guest keeps seeing
     * the video without touching anything.
     */
    private void attachRemoteInput() {
        if (remotePlayHost == null) return;
        // Port 0 dell'utente = gamePort1 (mouse/JOY0DAT), Port 1 = gamePort2 (joystick).
        GamePort target = remotePlaySettings.guestGamePort() == 0 ? gamePort1 : gamePort2;
        if (target == null) {
            remotePlayHost.setInputTarget(null);
            return;
        }
        remotePlayHost.setInputTarget(new RemoteInputApplier(target,
                remotePlaySettings.guestKeyboard() ? keyboard : null,
                remotePlaySettings.guestAllowReset()));
        // That port now belongs to the guest: the local adapters pointing at it must be
        // removed, or the host's mouse and joystick would keep writing to it.
        applyPortAssignments();

        // The audio must be taken from the new Paula: the old one no longer exists.
        if (paula != null) {
            RemotePlayHost host = remotePlayHost;
            paula.setPcmTap(remotePlaySettings.audioFormat() == 0
                    ? null : host::submitAudio);
        }
    }

    // =========================================================================
    // RemotePlayControl: what the F12 popup controls (section 9)
    // =========================================================================

    @Override
    public boolean isHosting() {
        return remotePlayHost != null;
    }

    @Override
    public boolean hasGuest() {
        return remotePlayHost != null && remotePlayHost.hasGuest();
    }

    @Override
    public boolean isGuest() {
        RemotePlayGuest guest = remotePlayGuest;
        return guest != null && guest.isAlive();
    }

    @Override
    public int remoteGamePort() {
        RemotePlayGuest guest = remotePlayGuest;
        if (guest != null) {
            // As a guest what counts is what the host said in the WELCOME, not the own
            // configuration: that tells a host which port it would give away, which does
            // not apply here. Mixing them would show the user the wrong drop-down.
            return guest.gamePort();
        }
        return hostedGuestPort();
    }

    @Override
    public boolean keyboardShared() {
        RemotePlayGuest guest = remotePlayGuest;
        if (guest != null) {
            return guest.isAlive() && guest.keyboardShared();
        }
        return remotePlayHost != null && remotePlaySettings.guestKeyboard();
    }

    @Override
    public boolean isJoining() {
        return joining;
    }

    @Override
    public String joinCode() {
        return remotePlayHost == null ? null : remotePlayHost.joinCode();
    }

    @Override
    public String invite() {
        RemotePlayHost host = remotePlayHost;
        return host == null ? null : buildInvite(host, InviteCode.ROLE_PLAYER, host.joinCode());
    }

    @Override
    public String spectatorInvite() {
        RemotePlayHost host = remotePlayHost;
        return host == null || host.spectatorCode() == null ? null
                : buildInvite(host, InviteCode.ROLE_SPECTATOR, host.spectatorCode());
    }

    /**
     * The invitation for a role: the local address, and the public one once the router has
     * confirmed the mapping. {@code null} if no address can be stated.
     */
    private String buildInvite(RemotePlayHost host, int role, String code) {
        HostExposure e = hostExposure;
        java.util.List<InviteCode.Candidate> candidates = e != null ? e.candidates()
                : new HostExposure(host.port(), exposureOptions(false, true)).candidates();
        return candidates.isEmpty() ? null
                : new InviteCode(role, code, candidates).format();
    }

    @Override
    public String lanAddress() {
        if (remotePlayHost == null) return null;
        HostExposure e = hostExposure;
        return (e != null ? e.lanAddress() : localAddress()) + ":" + remotePlayHost.port();
    }

    @Override
    public String internetAddress() {
        // The router says it, it is not guessed: until it has answered, say nothing.
        HostExposure e = hostExposure;
        return e == null ? null : e.internetAddress();
    }

    /** How far the port opening on the router has got, in full; {@code null} if not hosting. */
    @Override
    public String routerStatus() {
        HostExposure e = hostExposure;
        return remotePlayHost == null || e == null ? null : e.routerDetail();
    }

    @Override
    public String reachability() {
        HostExposure e = hostExposure;
        return remotePlayHost == null || e == null ? null : e.reachability();
    }

    @Override
    public boolean invitePending() {
        HostExposure e = hostExposure;
        return remotePlayHost != null && e != null && e.portPending();
    }

    @Override
    public String openedPort() {
        HostExposure e = hostExposure;
        return remotePlayHost == null || e == null ? null : e.openedPort();
    }

    @Override
    public String status() {
        if (joining) {
            return Messages.t("msg.remoteplay.connecting", joiningAddress);
        }
        RemotePlayGuest guest = remotePlayGuest;
        if (guest != null) {
            if (!guest.isAlive()) return Messages.t("msg.remoteplay.disconnected");
            if (guest.hostPaused()) return Messages.t("msg.remoteplay.paused");
            var receiver = guest.receiver();
            return Messages.t(guest.isSpectator() ? "msg.remoteplay.spectating"
                            : "msg.remoteplay.guestconnected",
                    receiver.framesDelivered(), receiver.droppedIncomplete());
        }
        if (remotePlayHost != null) {
            String line;
            if (!remotePlayHost.hasGuest()) {
                line = Messages.t("msg.remoteplay.waiting");
            } else {
                var sender = remotePlayHost.videoSender();
                long frames = sender == null ? 0 : sender.framesSent();
                line = Messages.t("msg.remoteplay.hostconnected",
                        frames, remotePlayHost.framesDroppedBusy());
            }
            int spectators = remotePlayHost.spectatorCount();
            return spectators == 0 ? line : line + " - "
                    + Messages.t("msg.remoteplay.spectators", spectators,
                            remotePlayHost.maxSpectators());
        }
        // The negative outcome stays written here even after the user has closed the
        // message: the popup is the only place where it can be read again.
        String error = remotePlayLastError;
        return error != null ? error : Messages.t("msg.remoteplay.off");
    }

    @Override
    public String startHosting() {
        if (remotePlayHost != null) return null;
        if (misterOutput != null) return Messages.t("msg.remoteplay.misterbusy");
        try {
            remotePlaySettings = new RemotePlaySettings(RemotePlaySettings.Mode.HOST, null,
                    config.remotePlayPort(), null, config.remotePlayBind(),
                    config.remotePlayGuestPort(), config.remotePlayGuestKeyboard(),
                    config.remotePlayGuestAllowReset(), audioFormatFromConfig(),
                    config.remotePlaySpectatorsMax(), null, false, null);
            boolean internet = config.remotePlayInternet();
            RemotePlaySettings rs = remotePlaySettings;
            remotePlayHost = RemotePlayHost.openPreferred(rs.port(),
                    port -> new RemotePlayHost(port, rs.bindAddress(), null,
                            VirtualCRT.RAW_WIDTH, VirtualCRT.RAW_HEIGHT,
                            NetImpairment.fromSystemProperties(),
                            rs.guestGamePort(), rs.guestKeyboard(), rs.audioFormat(), !internet,
                            rs.maxSpectators(), null));
            hostingInternet = internet;
            remotePlayHost.start();
            attachRemoteInput();
            openRouterPort(remotePlayHost.port());
            sayInvite();
            if (virtualCRT != null) virtualCRT.setRemotePlayHost(remotePlayHost);
            return null;
        } catch (IOException e) {
            remotePlayHost = null;
            return Messages.t("msg.remoteplay.hostfailed", config.remotePlayPort(),
                    e.getMessage());
        }
    }

    @Override
    public void stopHosting() {
        shutdownHostSession();
    }

    @Override
    public boolean isSpectator() {
        RemotePlayGuest guest = remotePlayGuest;
        return guest != null && guest.isAlive() && guest.isSpectator();
    }

    @Override
    public String spectatorCode() {
        return remotePlayHost == null ? null : remotePlayHost.spectatorCode();
    }

    @Override
    public int spectatorCount() {
        return remotePlayHost == null ? 0 : remotePlayHost.spectatorCount();
    }

    /** Whether the running host accepts guests from the Internet; fixed when it starts. */
    private volatile boolean hostingInternet;

    /** Role of the join in flight; read by the connecting thread. */
    private volatile boolean joinAsSpectator;

    @Override
    public String requestJoin(String address, String code, boolean spectator) {
        if (joining || isGuest()) {
            return null;   // already in progress or already connected: the popup realigns by itself
        }
        if (misterOutput != null) {
            return Messages.t("msg.remoteplay.misterbusy");
        }
        if (address == null || address.isBlank()) {
            return Messages.t("msg.remoteplay.noaddress");
        }
        InviteCode invite = null;
        if (InviteCode.looksLikeInvite(address)) {
            // Checked here, before any network: a damaged invitation is a copying problem,
            // and sending the user to look at the router for it would be wrong.
            try {
                invite = InviteCode.parse(address);
            } catch (InviteCode.InvalidInviteException e) {
                return Messages.t(switch (e.problem()) {
                    case CORRUPTED -> "msg.remoteplay.invite.corrupted";
                    case VERSION -> "msg.remoteplay.invite.version";
                    case MALFORMED -> "msg.remoteplay.invite.malformed";
                });
            }
            if (invite.role() == InviteCode.ROLE_NULL_MODEM) {
                return Messages.t("msg.remoteplay.invite.nullmodem");
            }
            spectator = invite.role() == InviteCode.ROLE_SPECTATOR;
        } else if (!JoinCode.isWellFormed(code)) {
            return Messages.t("msg.remoteplay.badcode");
        }
        final InviteCode chosen = invite;
        final String host = invite != null ? Messages.t("msg.remoteplay.invite.target")
                                           : address.trim();
        final String joinCode = invite != null ? invite.displayJoinCode() : code.trim();
        synchronized (this) {
            joinCancelled = false;
        }
        joiningAddress = host;
        joinAsSpectator = spectator;
        remotePlayLastError = null;
        joining = true;
        Thread connect = new Thread(() -> connectToHost(host, joinCode, chosen),
                "amija-remoteplay-connect");
        connect.setDaemon(true);
        connect.start();
        return null;
    }

    /**
     * The connection attempt, on its own thread.
     *
     * <p>Off the EDT because the handshake can take seconds (TCP connection, PBKDF2 with 120k
     * iterations, up to ten seconds of waiting on each read), and the EDT is exactly the
     * thread that during those seconds must keep drawing the popup and saying "connecting".
     *
     * <p><b>The local machine is not touched.</b> It stays mounted and paused: if the
     * connection fails there is nothing to rebuild, and if it succeeds the video arrives
     * while the popup is still open, the most direct way to show that it works. Unmounting
     * it happens only with the user's OK.
     */
    private void connectToHost(String address, String joinCode, InviteCode invite) {
        int colon = address.lastIndexOf(':');
        String hostPart = invite != null ? null
                : colon > 0 ? address.substring(0, colon) : address;
        int port = invite != null ? 0
                : colon > 0 ? parsePortOrDefault(address.substring(colon + 1))
                            : config.remotePlayPort();
        RemotePlaySettings settings = new RemotePlaySettings(
                RemotePlaySettings.Mode.GUEST, hostPart, port, joinCode,
                config.remotePlayBind(), config.remotePlayGuestPort(),
                config.remotePlayGuestKeyboard(), config.remotePlayGuestAllowReset(),
                audioFormatFromConfig(), 0, null, joinAsSpectator, invite);

        RemotePlayGuest guest = null;
        String failure = null;
        try {
            guest = invite != null
                    ? RemotePlayGuest.connect(invite, NetImpairment.fromSystemProperties(),
                            guestFrameSink())
                    : RemotePlayGuest.connect(hostPart, port, joinCode,
                            settings.spectator() ? RemotePlayProtocol.ROLE_SPECTATOR
                                    : RemotePlayProtocol.ROLE_PLAYER,
                            NetImpairment.fromSystemProperties(), guestFrameSink());
        } catch (IOException e) {
            failure = Messages.t("msg.remoteplay.joinfailed", address, joinFailureCause(e));
        }

        synchronized (this) {
            if (guest != null && joinCancelled) {
                // The user cancelled while we were in flight (popup closed without OK, or
                // "Disconnect" pressed at once): the session just opened is closed and that is
                // the end of it. Otherwise a session would stay alive that nobody can see or
                // stop any more.
                guest.close();
                guest = null;
                failure = null;
            }
            if (guest != null) {
                // The session is published LAST: it is the volatile field the EDT
                // synchronises on, so everything it will read after seeing it set, starting
                // with the session parameters, must already be written.
                remotePlaySettings = settings;
                if (invite == null) {
                    // The invitation holds the code: it is never written to disk.
                    config.setRemotePlayLastHost(address);
                }
                remotePlayGuest = guest;
            }
            remotePlayLastError = failure;
            joining = false;
        }

        if (guest != null) {
            attachRemotePlayLed();
            startGuestWatchdog(guest);
        } else if (failure != null) {
            reportRemotePlayProblem(failure);
        }
    }

    @Override
    public boolean requestLeave() {
        if (!guestMode) {
            // The local machine was never unmounted: closing the session is enough, and the
            // popup can stay open as it was.
            cancelGuestSession();
            return false;
        }
        pendingLeave = true;
        return true;
    }

    /** Closes the session to the host, including one still being opened. */
    private void cancelGuestSession() {
        synchronized (this) {
            joinCancelled = true;
        }
        shutdownGuestSession();
        remotePlayLastError = null;
    }

    /**
     * Hooks the "NET" light of the overscan to the state of the session.
     *
     * <p>Must be redone at every re-creation of the display, because the sources live on the
     * display and the previous one was thrown away.
     */
    private void attachRemotePlayLed() {
        if (display == null) return;
        display.setRemotePlayLedSource(
                () -> isHosting() || isGuest() || joining,
                () -> {
                    if (hasGuest()) return true;
                    // A single read of the field: between "there is a session" and "it is
                    // paused" it may have been closed, and a second read would be null.
                    RemotePlayGuest guest = remotePlayGuest;
                    return guest != null && guest.isAlive() && !guest.hostPaused();
                });
    }

    /** Audio format from the configuration, in the form the protocol uses. */
    private int audioFormatFromConfig() {
        return switch (config.remotePlayAudioMode()) {
            case "pcm16", "pcm" -> AudioBlockHeader.FORMAT_PCM16;
            case "off" -> 0;
            default -> AudioBlockHeader.FORMAT_ADPCM;
        };
    }

    /**
     * The address of this machine on the local network: the interface chosen with
     * {@code remoteplay.bind}, or the one of the default route.
     */
    private String localAddress() {
        String bind = config.remotePlayBind();
        return bind.isEmpty() ? io.github.zolfrik.amija.net.nat.LocalAddresses.primaryIpv4Text()
                              : bind;
    }

    /**
     * Performs the transition to guest (or the return to machine) decided in the popup.
     *
     * <p>Outside the dialog, and not out of pedantry: a guest emulates nothing, so joining
     * means <b>unmounting the machine</b>, and doing that on the EDT inside a modal window
     * while the emulation thread runs is a way to collect intermittent failures.
     */
    private boolean applyPendingRemotePlayTransition() {
        if (pendingLeave) {
            pendingLeave = false;
            leaveGuestMode();
            return true;
        }
        if (guestMode || !isGuest()) {
            // Nothing to unmount: either it already is, or the session dropped between the OK
            // and now, and then the local machine, never unmounted, must restart.
            return false;
        }
        // The session is already open and already drawing (connectToHost). What is left is
        // the one thing that could not be done from inside the popup: unmounting the machine.
        shutdownMachine();
        guestMode = true;
        installGuestInput();
        attachRemotePlayLed();
        return true;
    }

    /**
     * Becomes a normal machine again after having been a guest.
     *
     * <p>{@link #shutdownMachine()} must be called even if there is no machine: the input
     * adapter fields hold the guest's adapters, which are attached to the input component
     * and must be detached. Otherwise the boot would add a second set on top of the first
     * and every key would be delivered twice.
     */
    private void leaveGuestMode() {
        shutdownGuestSession();
        shutdownMachine();
        guestMode = false;
        if (validateRom(config)) {
            bootMachine();
        }
    }

    /**
     * Realigns machine and session after the popup closes, for every case that is not the
     * confirmed transition.
     *
     * @return {@code true} if it has already brought the machine back up and the caller has
     *         nothing more to do
     */
    private boolean settleRemotePlayAfterConfig(ConfigDialog.Result result) {
        if (result == ConfigDialog.Result.REMOTE_PLAY_TRANSITION) {
            return false;   // handled by the dedicated branch of the switch
        }
        if (guestMode) {
            if (!isGuest()) {
                // The session dropped while the popup was open: the user has already seen the
                // warning (onRemoteSessionLost), but the machine must be rebuilt here,
                // outside the modal dialog.
                leaveGuestMode();
                return true;
            }
            return false;
        }
        if (joining || isGuest()) {
            // Connected from the popup but not confirmed with OK. Confirming is the act that
            // unmounts the local machine: without it the session must be closed, or local
            // emulation and the host's video would share the same screen.
            cancelGuestSession();
        }
        return false;
    }

    private int parsePortOrDefault(String text) {
        try {
            int p = Integer.parseInt(text.trim());
            return p > 0 && p <= 65535 ? p : config.remotePlayPort();
        } catch (NumberFormatException e) {
            return config.remotePlayPort();
        }
    }

    /** Closes the remote play session, whichever side it is held from. */
    private void shutdownRemotePlay() {
        shutdownHostSession();
        shutdownGuestSession();
    }

    /** Stops hosting and detaches video and audio from the network. */
    private void shutdownHostSession() {
        closeRouterPort();
        if (remotePlayHost == null) return;
        if (virtualCRT != null) {
            virtualCRT.setRemotePlayHost(null);
        }
        if (paula != null) {
            paula.setPcmTap(null);
        }
        remotePlayHost.close();
        remotePlayHost = null;
        // The port given to the guest goes back to the machine's owner, with the device its
        // configuration assigns: otherwise it would stay empty, and whoever has just stopped
        // hosting would find a dead game port.
        applyPortAssignments();
    }

    /**
     * Closes the session to the host, and <b>only</b> that: the two roles are switched off
     * separately because cancelling a connection must not stop hosting.
     */
    private void shutdownGuestSession() {
        RemotePlayGuest guest = remotePlayGuest;
        if (guest == null) return;
        // The field is cleared BEFORE closing: the watcher compares the session it saw die
        // with the current one, and must find it already replaced to know that we closed it
        // and there is nothing to announce.
        remotePlayGuest = null;
        guest.close();
    }

    /** Registers the global F12 hotkey (opens the configuration popup). */
    private void installConfigHotkey() {
        if (inputComponent == null) return;
        // Added BEFORE the machine's adapters: it consumes F12 before it reaches the Amiga
        // keyboard (where it would be HELP). It goes on the input component (the GL canvas
        // in OpenGL): the heavyweight canvas's key events do not bubble up to the frame.
        inputComponent.addKeyListener(new KeyAdapter() {
            /** True between the press of Ctrl+Shift+V and the release of its V. */
            private boolean pasteKeyDown;

            @Override
            public void keyPressed(KeyEvent e) {
                if (e.getKeyCode() == KeyEvent.VK_F12) {
                    e.consume();
                    openConfig();
                } else if (isPasteShortcut(e)) {
                    e.consume();
                    if (!pasteKeyDown) pasteHostClipboard();
                    pasteKeyDown = true;
                }
            }

            @Override
            public void keyReleased(KeyEvent e) {
                // The release must be consumed too: otherwise the Amiga keyboard would get
                // only the key-up of HELP (F12 is mapped there) without the press.
                if (e.getKeyCode() == KeyEvent.VK_F12) {
                    e.consume();
                } else if (pasteKeyDown && e.getKeyCode() == KeyEvent.VK_V) {
                    pasteKeyDown = false;
                    e.consume();
                }
            }
        });
    }

    /** Ctrl+Shift+V: the shortcut that pastes the host's clipboard as typing. */
    private static boolean isPasteShortcut(KeyEvent e) {
        return e.getKeyCode() == KeyEvent.VK_V && e.isControlDown() && e.isShiftDown()
                && !e.isAltDown() && !e.isAltGraphDown() && !e.isMetaDown();
    }

    /**
     * Types the text on the host's clipboard on the Amiga keyboard. A paste still in progress
     * is stopped first. Without a keyboard on the machine (a CD32 without one, a remote play
     * guest) there is nothing to type on and nothing happens.
     */
    private void pasteHostClipboard() {
        Keyboard kb = keyboard;
        if (kb == null) return;
        String text;
        try {
            Object data = java.awt.Toolkit.getDefaultToolkit().getSystemClipboard()
                    .getData(java.awt.datatransfer.DataFlavor.stringFlavor);
            text = data instanceof String str ? str : null;
        } catch (java.awt.datatransfer.UnsupportedFlavorException | java.io.IOException
                | IllegalStateException ex) {
            text = null;
        }
        if (text == null || text.isEmpty()) return;
        stopTextTyper();
        AmigaKeyAdapter adapter = keyAdapter;
        textTyper = new io.github.zolfrik.amija.input.TextTyper(kb, kb::getPendingKeyCount,
                () -> adapter != null && adapter.holdsKeys(), text);
        textTyper.start();
    }

    /** Stops the paste in progress, if any. */
    private void stopTextTyper() {
        if (textTyper != null) {
            textTyper.stop();
            textTyper = null;
        }
    }

    // =========================================================================
    // Configuration popup (F12)
    // =========================================================================

    /**
     * Pauses the emulation, releases the mouse and shows the popup. Depending on the user's
     * choice it saves/restarts, cold restarts, performs a soft reset or resumes; finally it
     * captures the mouse again.
     */
    private void openConfig() {
        boolean wasRunning = clock != null && clock.isRunning();
        if (clock != null) clock.pause();
        // The popup is modal and pauses: without being told, the guest would see a frozen
        // screen and think the connection was lost (section 9).
        if (remotePlayHost != null) remotePlayHost.notifyPaused(true);
        serialPort.notifyPaused(true);
        if (mouseAdapter != null) mouseAdapter.release();
        boolean exclusiveFullScreenSuspended = display != null && display.suspendExclusiveFullScreen();

        // State of the floppies before the change: used to compute the diff to apply live
        // (insert/replace/eject) when the user confirms with OK.
        String[] oldDisks = new String[4];
        boolean[] oldEnabled = new boolean[4];
        boolean[] oldReadOnly = new boolean[4];
        for (int i = 0; i < 4; i++) {
            oldDisks[i] = config.driveDisk(i);
            oldEnabled[i] = config.driveEnabled(i);
            oldReadOnly[i] = config.driveReadOnly(i);
        }
        boolean oldOverscan = config.overscanEnabled();
        int oldIntegerScaling = config.integerScaling();
        // Interface scale: the only setting left that requires relaunching the process,
        // because flatlaf.uiScale is read when the LAF initialises.
        String oldUiScale = config.uiScaleValue();
        AmigaWindowMode oldWindowMode = config.windowMode();
        int oldMonitorIndex = config.monitorIndex();
        VideoMode oldVideoMode = config.videoMode();
        Chipset oldChipset = config.chipset();
        io.github.zolfrik.amija.hardware.common.cpu.CpuModel oldCpuModel = config.cpuModel();
        RendererType oldRenderer = config.renderer();
        String oldShader = config.shader();
        String oldRtgShader = config.rtgShader();
        // Machine parameters that take effect only at construction: if they change, the
        // emulator cold restarts by itself. It matters above all in Auto mode, where they are
        // changed not by the user but by ticking a hard disk or WHDLoad: expecting the user
        // to press "Restart" would be a trap.
        String oldKickstart = config.kickstartPath();
        int oldChipRam = config.chipRamKb();
        int oldSlowRam = config.slowRamKb();
        int oldFastRam = config.fastRamKb();

        boolean oldAuto = config.autoEnabled();
        String oldCdImage = String.valueOf(config.cdImage());
        String oldCdRoms = cdMachineRoms();
        boolean oldCdrom = config.cdromEnabled();
        int oldRtg = config.rtgVramKb();
        String oldCdromImage = config.cdromImage();

        rewindSession = openRewindSession();
        ConfigDialog.Result result = ConfigDialog.show(frame, config,
                this::takeScreenshotFile, this::updateShaderParam,
                this::saveState, this::loadState, this, this, this, activeHardware,
                rewindSession,
                serialPort);
        RewindSession rewind = rewindSession;
        rewindSession = null;

        // While the popup was open a remote play session may have opened (the "Connect"
        // button acts at once) or dropped. Mounting and unmounting machines belongs here,
        // not inside a modal dialog.
        if (settleRemotePlayAfterConfig(result)) {
            if (exclusiveFullScreenSuspended && display != null) {
                display.resumeExclusiveFullScreen();
            }
            recaptureMouse();
            return;
        }
        boolean displayRecreated = false;
        switch (result) {
            case OK -> {
                // OK applies input/floppies live; the display and machine settings require
                // re-creating the window and components, hence a cold restart.
                saveConfig();
                if (!oldUiScale.equals(config.uiScaleValue())) {
                    relaunchApplication(); // does not return if the relaunch succeeds
                }
                applyRuntimeInputConfig();
                if (display != null) display.setStatusLedsEnabled(config.ledsVisible());
                boolean windowChanged =
                        displayConfigChanged(oldOverscan, oldIntegerScaling, oldWindowMode,
                                oldMonitorIndex)
                        || oldVideoMode != config.videoMode()
                        || oldRenderer != config.renderer();
                // Outside Expert the machine parameters are not chosen by the user: the
                // emulator derives them from the media list. Changing them at once would mean
                // switching the Amiga off and on because a drive was added, i.e. throwing
                // away the game in progress for a change the user thought harmless. They are
                // therefore written to the configuration and take effect at the next start;
                // the list marks them with an asterisk so it is clear they are waiting. This
                // holds while the mode stays the same: switching Expert on or off redefines
                // the machine from scratch, and there the restart is the point.
                boolean deferHardware = oldAuto && config.autoEnabled();
                // A disc in or out of the CD drive changes the machine itself (CD32, CDTV or
                // neither); so do the ROMs and the keyboard of a CD32 or a CDTV.
                boolean cdChanged = !oldCdImage.equals(String.valueOf(config.cdImage()))
                        || (config.cdMachine() && !oldCdRoms.equals(cdMachineRoms()))
                        || oldCdrom != config.cdromEnabled()
                        || oldRtg != config.rtgVramKb();
                // The disc of a floppy machine's CD-ROM drive changes with the machine running.
                boolean cdromDiscChanged = hasCdromDrive() && config.cdromEnabled()
                        && !java.util.Objects.equals(oldCdromImage, config.cdromImage());
                boolean needsColdRestart = windowChanged || cdChanged
                        || (!deferHardware
                            && (oldChipset != config.chipset()
                                || oldCpuModel != config.cpuModel()
                                || !oldKickstart.equals(config.kickstartPath())
                                || oldChipRam != config.chipRamKb()
                                || oldSlowRam != config.slowRamKb()
                                || oldFastRam != config.fastRamKb()));
                // A moment chosen on the rewind bar and a change that rebuilds the machine
                // cannot both happen: the user picks one. The settings are saved either way.
                boolean rewindPending = !guestMode && rewind != null && rewind.pending();
                if (rewindPending && needsColdRestart) {
                    String[] options = { Messages.t("rewind.conflict.rewind"),
                            Messages.t("rewind.conflict.restart") };
                    int choice = JOptionPane.showOptionDialog(frame,
                            Messages.t("rewind.conflict"), Messages.t("app.title"),
                            JOptionPane.DEFAULT_OPTION, JOptionPane.QUESTION_MESSAGE, null,
                            options, options[0]);
                    if (choice == 0) {
                        needsColdRestart = false;
                    } else {
                        rewindPending = false;
                    }
                }
                if (guestMode) {
                    // A guest has no machine to restart: of the parameters above only the
                    // window's concern it, and that is the only thing to redo. The rest
                    // (Kickstart, memory, chipset) describes a machine that does not exist
                    // here, and restarting it to apply them would mean building one while
                    // watching someone else's.
                    if (windowChanged) {
                        recreateGuestDisplay();
                        displayRecreated = true;
                    } else if (config.renderer() == RendererType.OPENGL
                            && (!oldShader.equals(config.shader())
                                || !oldRtgShader.equals(config.rtgShader()))) {
                        applyShaders();
                    }
                } else if (needsColdRestart) {
                    // No JVM relaunch: scaling is applied by AmigaDisplay, not by
                    // sun.java2d.uiScale, so integer scaling and renderer are applied by
                    // re-creating window and machine, which stay in the same process (faster).
                    coldRestart();
                    displayRecreated = true;
                } else {
                    // No cold restart: if only the shader changed (OpenGL renderer), apply it
                    // live to the GL surface.
                    if (config.renderer() == RendererType.OPENGL
                            && (!oldShader.equals(config.shader())
                                || !oldRtgShader.equals(config.rtgShader()))) {
                        applyShaders();
                    }
                    if (rewindPending) applyRewind(rewind);
                    if (rewindHistory != null) rewindHistory.setSeconds(config.rewindSeconds());
                    if (cdromDiscChanged && !changeCdromDisc(config.cdromImage())) {
                        config.setCdromImage(oldCdromImage);
                        saveConfig();
                    }
                    if (wasRunning) {
                        clock.resume();
                        applyFloppyChanges(oldDisks, oldEnabled, oldReadOnly, -1, deferHardware);
                    } else {
                        resumeOrStart();
                    }
                }
            }
            case RESTART -> {
                saveConfig();
                // The interface scale is the only setting that requires relaunching the
                // process: flatlaf.uiScale is read when the Look and Feel initialises and
                // cannot be changed live. Integer scaling instead is applied by AmigaDisplay
                // at presentation, so a cold restart is enough: same process, much faster.
                if (!oldUiScale.equals(config.uiScaleValue())) {
                    relaunchApplication(); // does not return if the relaunch succeeds
                }
                // As a guest the "Restart" button does not even exist (there is no machine to
                // restart); should we get here anyway, only the window is redone: building an
                // Amiga here would put it under the host's video.
                if (guestMode) {
                    recreateGuestDisplay();
                } else {
                    coldRestart();
                }
                displayRecreated = true;
            }
            case SOFT_RESET -> {
                saveConfig();
                applyRuntimeInputConfig();
                if (display != null) display.setStatusLedsEnabled(config.ledsVisible());
                if (processor != null) processor.reset();
                resumeOrStart();
            }
            case STATE_RESTORE -> {
                // "Load State" on a state taken with another machine: it is rebuilt as it was
                // and the load retried. The popup closed without applying its own changes,
                // so there is no applyConfig to do here.
                String msg = restoreStateAfterRebuild();
                displayRecreated = true; // coldRestart has already redone window and display
                resumeOrStart();
                JOptionPane.showMessageDialog(frame, msg, Messages.t("app.title"),
                        JOptionPane.INFORMATION_MESSAGE);
            }
            case REMOTE_PLAY_TRANSITION -> {
                // Confirming a connection unmounts the machine; leaving the session mounts it
                // again. The popup does neither: this is the right place, outside the modal
                // dialog and on the same path as the cold restart.
                saveConfig();
                if (!applyPendingRemotePlayTransition()) {
                    // Nothing left to apply (the session dropped between the OK and now): the
                    // local machine is still there, paused, and must resume.
                    resumeOrStart();
                }
                if (exclusiveFullScreenSuspended && display != null) {
                    display.resumeExclusiveFullScreen();
                }
                recaptureMouse();
                return;   // nothing else: the machine is either absent or just started
            }
            case CANCEL -> resumeOrStart();
            case PASTE_TEXT -> {
                resumeOrStart();
                pasteHostClipboard();
            }
            case QUIT -> { System.exit(0); return; } // the shutdown hook switches the machine off
        }
        if (remotePlayHost != null) remotePlayHost.notifyPaused(false);
        serialPort.notifyPaused(false);
        if (exclusiveFullScreenSuspended && !displayRecreated && display != null) {
            display.resumeExclusiveFullScreen();
        }
        recaptureMouse();
    }

    /**
     * Applies live the floppy changes decided in the popup, comparing the state saved in
     * {@link #config} with the one before the popup opened. For each drive: connects or
     * disconnects it, ejects the disk removed and inserts the one added. On a replacement it
     * ejects, waits 1500 ms (as drag-and-drop does, so the Kickstart notices the eject) and
     * then inserts the new disk. All on a daemon thread so the EDT is not blocked, while the
     * machine is already running.
     */
    private void applyFloppyChanges(String[] oldDisks, boolean[] oldEnabled, boolean[] oldReadOnly) {
        applyFloppyChanges(oldDisks, oldEnabled, oldReadOnly, -1, false);
    }

    /**
     * @param skipIndex drive already aligned by the caller (e.g. the one that just received
     *                  a drag-and-drop), to be left out of the diff; -1 = none
     */
    private void applyFloppyChanges(String[] oldDisks, boolean[] oldEnabled,
                                    boolean[] oldReadOnly, int skipIndex) {
        applyFloppyChanges(oldDisks, oldEnabled, oldReadOnly, skipIndex, false);
    }

    /**
     * @param deferHardware connecting and disconnecting a drive is a hardware change: with
     *                      {@code true} it is left alone, and the drives stay those the
     *                      machine was started with until the next start. The disk inside a
     *                      connected drive still changes live, including the drive the
     *                      configuration now considers detached: there the disk is ejected
     *                      and the drive stays, empty, ready for another.
     */
    private void applyFloppyChanges(String[] oldDisks, boolean[] oldEnabled,
                                    boolean[] oldReadOnly, int skipIndex,
                                    boolean deferHardware) {
        if (agnus == null) return;
        // Before the diff: spread to the other drives the disks of a multi-disk zip that may
        // have been inserted in DF0 (or remove those of the previous zip).
        //
        // In Auto mode the redistribution is forced (oldDf0 = null). There the media list is
        // rebuilt from scratch at every confirmation, so the disks extracted from the zip are
        // gone and there is no "the user ejected disk 2 by hand" state to respect: without
        // forcing, a multi-disk zip left as it was would lose every disk but the first.
        syncZipDiskSet(config.autoEnabled() ? null : oldDisks[0]);
        final FloppyDrive[] dfs = {
                agnus.getDf0(), agnus.getDf1(), agnus.getDf2(), agnus.getDf3() };
        final String[] newDisks = new String[4];
        final boolean[] newEnabled = new boolean[4];
        final boolean[] newReadOnly = new boolean[4];
        for (int i = 0; i < 4; i++) {
            newDisks[i] = config.driveDisk(i);
            newEnabled[i] = config.driveEnabled(i);
            newReadOnly[i] = config.driveReadOnly(i);
        }

        Thread t = new Thread(() -> {
            for (int i = 0; i < 4; i++) {
                FloppyDrive drive = dfs[i];
                if (drive == null || i == skipIndex) continue;
                if (!deferHardware && newEnabled[i] != oldEnabled[i]) {
                    drive.setConnected(newEnabled[i]);
                }
                applyFloppySound(drive, i);
                // When the hardware is deferred, what counts is the drive that is there, not
                // the one the configuration describes: it is still there and its disk changes.
                if (!(deferHardware ? drive.isConnected() : newEnabled[i])) {
                    // Drive disconnected: no disk inside.
                    if (drive.isDiskInserted()) {
                        System.out.println("[CONFIG] DF" + i + ": ejected (drive disconnected)");
                        drive.ejectDisk();
                    }
                    continue;
                }
                String oldPath = norm(oldDisks[i]);
                String newPath = norm(newDisks[i]);
                boolean readOnlyChanged = oldReadOnly != null && oldReadOnly[i] != newReadOnly[i];
                if (oldPath.equals(newPath) && !readOnlyChanged) continue; // no change for this drive
                try {
                    if (drive.isDiskInserted()) {
                        System.out.println("[CONFIG] DF" + i + ": ejecting the current disk...");
                        drive.ejectDisk();
                        Thread.sleep(1500);
                    }
                    if (!newPath.isEmpty()) {
                        System.out.println("[CONFIG] DF" + i + ": inserting " + newPath);
                        drive.loadAdf(newPath, newReadOnly[i]);
                    }
                } catch (Exception e) {
                    System.err.println("[CONFIG] DF" + i
                            + ": error applying the disk: " + e.getMessage());
                }
            }
        }, "config-floppy-apply");
        t.setDaemon(true);
        t.start();
    }

    /** Normalises a disk path: null/blank -> empty string. */
    private static String norm(String s) {
        return s == null ? "" : s.trim();
    }

    /**
     * Spreads over DF1..DF3 the disks of a multi-disk zip inserted in DF0.
     *
     * <p>A zip containing several .adf/.ipf is a disk set: the <b>boot</b> disk goes in DF0
     * and the others, in the order they appear in the archive, in the following drives, but
     * only if connected and empty. The order is the one {@link DiskImage#zipDiskOrder} gives:
     * inside archives the names often put the data disks before the program disk, and
     * starting from the first would leave the Kickstart asking for a disk forever. The disks
     * mounted this way are identified by the path {@code <zip>!<n>}: when the zip in DF0 is
     * replaced or ejected they are removed automatically, while they can still be changed or
     * ejected one by one in the normal way.
     *
     * <p>It acts only if DF0 has <i>changed</i>: while the zip stays the same, DF1..DF3 are
     * left exactly as the user set them (a disk ejected by hand is not mounted again). It
     * updates the configuration, the source of both the live diff and the F12 popup.
     *
     * @param oldDf0 path in DF0 before the change; {@code null} to force the
     *               resynchronisation (machine start)
     */
    private void syncZipDiskSet(String oldDf0) {
        String df0 = norm(config.driveDisk(0));
        if (oldDf0 != null && norm(oldDf0).equals(df0)) return; // DF0 invariato
        String previous = norm(oldDf0);

        java.util.List<String> entries = java.util.List.of();
        int[] order = new int[0];
        if (DiskImage.isZipDisk(df0)) {
            try {
                entries = DiskImage.listZipDiskEntries(DiskImage.pathOf(df0));
                order   = DiskImage.zipDiskOrder(DiskImage.pathOf(df0));
            } catch (IOException e) {
                System.err.println("[CONFIG] ZIP not readable (" + df0 + "): " + e.getMessage());
            }
        }

        for (int i = 1; i < 4; i++) {
            String disk = norm(config.driveDisk(i));
            // 1. free the drives holding a disk of the zip (old or new: the reassignment below
            //    is idempotent).
            if (isEntryOf(disk, previous) || isEntryOf(disk, df0)) {
                disk = "";
                config.setDriveDisk(i, "");
            }
            // 2. the i-th disk in insertion order (DF0 took the first) goes into the i-th
            //    drive, if free and connected.
            if (i < order.length && disk.isEmpty() && config.driveEnabled(i)) {
                int entry = order[i];
                config.setDriveDisk(i, DiskImage.zipEntrySpec(df0, entry));
                config.setDriveReadOnly(i, true);
                System.out.println("[CONFIG] DF" + i + ": disk " + entry + " of the zip -> "
                        + entries.get(entry));
            }
        }
    }

    /** {@code true} if {@code disk} is a disk extracted from the zip {@code zipPath}. */
    private static boolean isEntryOf(String disk, String zipPath) {
        return !zipPath.isEmpty() && DiskImage.isZipDisk(zipPath)
                && disk.regionMatches(true, 0, zipPath, 0, zipPath.length())
                && disk.length() > zipPath.length()
                && disk.charAt(zipPath.length()) == DiskImage.ZIP_ENTRY_SEPARATOR;
    }

    private void rememberDroppedDisk(String path, int index) {
        String[] oldDisks = new String[4];
        boolean[] oldEnabled = new boolean[4];
        boolean[] oldReadOnly = new boolean[4];
        for (int i = 0; i < 4; i++) {
            oldDisks[i] = config.driveDisk(i);
            oldEnabled[i] = config.driveEnabled(i);
            oldReadOnly[i] = config.driveReadOnly(i);
        }
        config.setDriveDisk(index, path);
        config.setDriveReadOnly(index, isZipPath(path));
        // The drive that received the drop is already set: apply only the knock-on effect on
        // the others (multi-disk set mounted or removed).
        applyFloppyChanges(oldDisks, oldEnabled, oldReadOnly, index);
    }

    private static boolean isZipPath(String path) {
        return DiskImage.isZipDisk(path);
    }

    private void saveConfig() {
        try {
            config.save();
        } catch (IOException e) {
            error(Messages.t("error.save", e.getMessage()));
        }
    }

    private void applyRuntimeInputConfig() {
        if (guestMode) {
            applyGuestPortAssignment();
        } else {
            applyPortAssignments();
        }
    }

    /**
     * Applies (live too) the host devices chosen for the two game ports. For each port the
     * property {@code input.portN.device} says whether it is driven by the mouse, by a real
     * joystick (GLFW), by the keyboard joystick, or is empty. "Port 0" is game port 1
     * (mouse/JOY0DAT), "Port 1" game port 2 (joystick/JOY1DAT).
     *
     * <p>Idempotent and safe live: it redirects the mouse/keyboard adapters to the right port
     * (enabling or disabling them) and tells the GLFW service which ports use a real
     * joystick. While the picture goes to a MiSTer whose controls were chosen, the same
     * choices are read from the devices plugged into the MiSTer instead, and the PC's
     * mouse, keyboard and joysticks reach neither the ports nor the Amiga keyboard.
     *
     * <p><b>The guest's port is not the host's.</b> While hosting, the game port assigned to
     * the guest is outside this function: what is plugged into it is decided by the guest
     * from <i>its</i> popup, and arrives in the feedback packet ({@code RemoteInputApplier}).
     * The host assigns it no device, points no mouse at it and sends no joystick to it;
     * otherwise the first confirmation of the local F12 would override the guest's choice,
     * and the two would fight over the same port through configuration. The port stays
     * reserved even while the guest is absent: it is about to arrive, or has just dropped.
     */
    private void applyPortAssignments() {
        if (gamePort1 == null || gamePort2 == null) return;

        PortDevice d0 = config.portDevice(0); // "Port 0" -> game port 1 (mouse/JOY0DAT)
        PortDevice d1 = config.portDevice(1); // "Port 1" -> game port 2 (joystick/JOY1DAT)

        // The port given to the guest leaves the scene here: for the host it does not exist.
        int guestPort = hostedGuestPort();
        if (guestPort == 0) d0 = null;
        if (guestPort == 1) d1 = null;

        // With the MiSTer's controls in charge the same choices apply to its devices, and the
        // PC's own reach no port and no key.
        boolean fromMister = misterControls();
        PortDevice pc0 = fromMister ? PortDevice.NONE : d0;
        PortDevice pc1 = fromMister ? PortDevice.NONE : d1;
        if (pcKeyboard != null) {
            pcKeyboard.setOpen(!fromMister);
        }
        MisterInputApplier mister = misterApplier;
        if (mister != null) {
            mister.configure(fromMister && d0 != null ? d0 : PortDevice.NONE,
                    config.joystickKeyMap(0),
                    fromMister && d1 != null ? d1 : PortDevice.NONE,
                    config.joystickKeyMap(1));
        }

        // Host mouse -> the port set to MOUSE ("Port 0" first if both are).
        GamePort mousePort = (pc0 == PortDevice.MOUSE) ? gamePort1
                           : (pc1 == PortDevice.MOUSE) ? gamePort2 : null;
        if (mouseAdapter != null) {
            mouseAdapter.setPort(mousePort);
            mouseAdapter.setEnabled(mousePort != null);
        }

        // Keyboard joystick: each port has its own keys (input.portN.joystick.*), so both
        // can be driven together from the same keyboard.
        if (joystickAdapter != null) {
            joystickAdapter.configure(0,
                    pc0 == PortDevice.JOYSTICK_KEYBOARD ? gamePort1 : null,
                    config.joystickKeyMap(0));
            joystickAdapter.configure(1,
                    pc1 == PortDevice.JOYSTICK_KEYBOARD ? gamePort2 : null,
                    config.joystickKeyMap(1));
        }

        // Real joystick (GLFW) -> every port set to it, in order.
        java.util.List<GamePort> realPorts = new java.util.ArrayList<>(2);
        if (pc0 == PortDevice.JOYSTICK_REAL) realPorts.add(gamePort1);
        if (pc1 == PortDevice.JOYSTICK_REAL) realPorts.add(gamePort2);
        joystickService.setJoypadMap(config.joypadMap());
        joystickService.setPorts(realPorts);

        // Hardware device reported by each port (for the JOYxDAT/POTINP reads), declared
        // after the adapters above have been redirected: an adapter leaving a port releases
        // what it held on it, and every release makes the GamePort infer its own device.
        // Declared first, a switch to "Empty" would leave a stationary joystick or a mouse
        // on the port, and a switch from joystick to mouse a joystick.
        if (d0 != null) gamePort1.setDevice(d0.hardwareDevice());
        if (d1 != null) gamePort2.setDevice(d1.hardwareDevice());
        // The CD32's controller is its pad: a joystick in its joystick port is one.
        if (agnus != null && agnus.isCd32Board()
                && gamePort2.getDevice() == GamePortDevice.JOYSTICK) {
            gamePort2.setDevice(GamePortDevice.CD32_PAD);
        }

        // The port given away is declared empty, and LAST. Detaching the host's adapters from
        // it makes them release what they held pressed (right and necessary), but every
        // release makes the GamePort infer a device, and a stationary joystick would remain
        // on a port with nothing plugged in.
        //
        // Only if the guest is NOT connected, though. If it is playing, that port is already
        // its own and what is in it is stated in every packet: clearing it here, because the
        // host confirmed its own popup for some other reason, would pull the joystick from
        // under the guest for one frame, in the middle of a game.
        if (!hasGuest()) {
            if (guestPort == 0) gamePort1.setDevice(GamePortDevice.NONE);
            if (guestPort == 1) gamePort2.setDevice(GamePortDevice.NONE);
        }
    }

    /**
     * Guest side: wires its own adapters to the port the host assigned to it, according to
     * the device <b>it</b> chose in that port's drop-down.
     *
     * <p>The twin of {@link #applyPortAssignments()} for a machine that emulates nothing:
     * instead of the {@code GamePort} there is {@link RemoteInputSender}, and the gestures go
     * into a packet instead of a register. Everything else is identical on purpose: the
     * keyboard joystick reads the <b>local</b> key map ({@code input.portN.joystick.*} of
     * this machine), which is the point: the keys one plays with are one's own, not the
     * host's.
     *
     * <p>The other port is unconfigured: it is the host's port, and there is no sensible way
     * to drive it from here.
     */
    private void applyGuestPortAssignment() {
        RemotePlayGuest guest = remotePlayGuest;
        if (remoteInputSender == null || guest == null) return;

        int mine = guest.gamePort();
        PortDevice device = config.portDevice(mine);

        if (mouseAdapter != null) {
            mouseAdapter.setEnabled(device == PortDevice.MOUSE);
        }
        if (joystickAdapter != null) {
            // The other port exists on the host's machine and cannot be reached from here:
            // configuring it would consume the user's keys for nothing.
            joystickAdapter.configure(1 - mine, null, config.joystickKeyMap(1 - mine));
            joystickAdapter.configure(mine,
                    device == PortDevice.JOYSTICK_KEYBOARD ? remoteInputSender : null,
                    config.joystickKeyMap(mine));
        }
        joystickService.setPorts(device == PortDevice.JOYSTICK_REAL
                ? java.util.List.of(remoteInputSender) : java.util.List.of());

        // LAST: unconfiguring the adapters above makes them release what they held pressed,
        // and every release makes the sender infer a device. If the choice were declared
        // before, a switch to "Empty" would rewrite itself as "Joystick".
        remoteInputSender.setDevice(device.hardwareDevice());
    }

    /**
     * The game port this machine has given to a guest, or {@code -1} if it is not hosting.
     *
     * <p>Deliberately independent of whether a guest is there <i>now</i>: the port is
     * assigned from the moment listening starts, and handing it back to the host between one
     * guest and the next would mean having it pulled away in the middle of a game.
     */
    private int hostedGuestPort() {
        return remotePlayHost == null ? -1 : remotePlaySettings.guestGamePort();
    }

    private void applyFloppySounds(FloppyDrive[] drives) {
        for (int i = 0; i < drives.length && i < floppySounds.length; i++) {
            applyFloppySound(drives[i], i);
        }
    }

    private void applyFloppySound(FloppyDrive drive, int index) {
        if (drive == null || index < 0 || index >= floppySounds.length) return;

        // What counts is the drive that is there, not the one the configuration describes: a
        // drive left empty survives until the next start, and while it is there it makes noise.
        boolean enabled = config.floppySoundEnabled()
                && (drive.isConnected() || config.driveEnabled(index));
        float gainDb = config.floppySoundGainDb();
        synchronized (floppySounds) {
            FloppySound sound = floppySounds[index];
            if (!enabled) {
                if (sound != null) {
                    sound.close();
                    floppySounds[index] = null;
                }
                drive.setFloppySound(null);
                return;
            }

            if (sound == null) {
                sound = new FloppySound(true, gainDb);
                floppySounds[index] = sound;
            } else if (sound.getGainDb() != gainDb) {
                sound.setGainDb(gainDb);
            }
            drive.setFloppySound(sound);
        }
    }

    private void closeFloppySounds() {
        synchronized (floppySounds) {
            for (int i = 0; i < floppySounds.length; i++) {
                if (floppySounds[i] != null) {
                    floppySounds[i].close();
                    floppySounds[i] = null;
                }
            }
        }
    }

    private boolean displayConfigChanged(boolean oldOverscan, int oldIntegerScaling,
            AmigaWindowMode oldWindowMode, int oldMonitorIndex) {
        return oldOverscan != config.overscanEnabled()
                || oldIntegerScaling != config.integerScaling()
                || oldWindowMode != config.windowMode()
                || oldMonitorIndex != config.monitorIndex();
    }

    /**
     * Restarts the whole JVM process (not just the machine's power cycle): launches a new
     * java process with the same class path and working dir, then exits. Needed for the
     * settings the toolkit fixes once at start-up and that cannot be changed live. If the
     * relaunch fails it does not exit: the caller goes on with a cold restart of the machine
     * alone.
     *
     * <p>The only client is a change of {@code ui.scale}: {@code flatlaf.uiScale} is read
     * when the Look and Feel initialises, once. The integer scaling of the emulated window
     * does not go through here: {@code AmigaDisplay} applies it at presentation, and
     * re-creating the window is enough.
     */
    private void relaunchApplication() {
        try {
            String javaBin = System.getProperty("java.home")
                    + File.separator + "bin" + File.separator + "java";
            List<String> command = new ArrayList<>();
            command.add(javaBin);
            // The home must be passed AGAIN explicitly: this relaunches "java -cp ...", not the
            // native launcher, so the --java-options set by jpackage (among them
            // -Damija.home=$ROOTDIR) would be lost and the new process would fall back on the
            // jar's folder, which inside an app-image is <root>/app.
            // inheritIO: the new process reuses the current console/stdio. The working dir is
            // inherited, so amiga.properties (already saved) is the same.
            command.add("-D" + AppHome.PROPERTY + "=" + AppHome.home());
            command.add("--enable-native-access=ALL-UNNAMED");
            command.add("-cp");
            command.add(System.getProperty("java.class.path"));
            command.add(Amija.class.getName());
            // The same command line: its values hold for the whole session, relaunch included.
            command.addAll(launch.args());
            new ProcessBuilder(command)
                    .inheritIO()
                    .start();
            System.exit(0); // the shutdown hook switches the current machine off
        } catch (IOException ex) {
            System.err.println("[UI] Process relaunch failed, doing a cold "
                    + "restart (the new integer scaling takes effect at the next "
                    + "manual relaunch): " + ex.getMessage());
        }
    }

    /**
     * What a restart of a CD32, a CDTV or an A570 depends on beyond the disc: its ROMs, its
     * keyboard, and whether the CDTV ROM builds an A570.
     */
    private String cdMachineRoms() {
        return config.cd32KickstartPath() + "|" + config.cd32ExtRomPath() + "|" + config.cd32Keyboard()
                + "|" + config.cdtvExtRomPath() + "|" + config.cdtvKeyboard() + "|" + config.cdtvMachine()
                + "|" + config.a570Machine();
    }

    /**
     * A CD image dropped on the window of a CD machine, already checked by the display to be
     * one this machine takes ({@link #cdDriveTakes}). The machine restarts from power-on with
     * the new disc and nothing else changed, as when the disc is changed in the F12 popup.
     */
    private void insertCdDisc(String path) {
        if (agnus == null || (!agnus.isCd32Board() && agnus.cdtvDmac() == null)) return;
        config.setCdImage(path);
        saveConfig();
        coldRestart();
    }

    /**
     * True when the CD machine running takes the disc in {@code path} without becoming another
     * machine. In Expert the ROMs decide the machine: any disc made for it
     * ({@link io.github.zolfrik.amija.media.CdImage#madeFor}). In Auto the disc decides it, so
     * only a disc Auto builds this same machine for
     * ({@link io.github.zolfrik.amija.media.CdImage#console}).
     */
    private boolean cdDriveTakes(java.nio.file.Path path,
                                 io.github.zolfrik.amija.media.CdImage.Console running) {
        return config.autoEnabled()
                ? io.github.zolfrik.amija.media.CdImage.console(path) == running
                : io.github.zolfrik.amija.media.CdImage.madeFor(path, running);
    }

    /** Switches the machine off and on from scratch (power cycle) with the current config. */
    private void coldRestart() {
        shutdownMachine();
        recreateDisplay();
        if (validateRom(config)) {
            bootMachine();
        }
    }

    /** Recreates window and display, needed for the settings applied only at restart. */
    private void recreateDisplay() {
        if (display != null) {
            display.dispose();
        } else if (frame != null) {
            frame.dispose();
        }
        // Video mode read from the config (not from the videoMode field, still at the
        // previous boot: in coldRestart recreateDisplay precedes bootMachine).
        boolean overscan = config.overscanEnabled();
        int fw = config.videoMode().displayWidth(overscan);
        int fh = config.videoMode().displayHeight(overscan);
        display = new AmigaDisplay(fw, fh, config.windowMode(), config.renderer(),
                config.integerScaling(), config.monitorIndex());
        frame = display.getFrame();
        inputComponent = display.getInputComponent();
        display.setDiskDropListener(this::rememberDroppedDisk);
        applyShaders();
        installConfigHotkey();
    }

    /**
     * Resolves the configured shader name to the path of the preset ({@code .slangp} or
     * {@code .glslp}) under {@code shaders/}, subfolders included.
     * {@code "none"}/empty or missing file -&gt; {@code null} (passthrough).
     */
    private static java.nio.file.Path resolveShaderPath(String name) {
        return io.github.zolfrik.amija.display.render.gl.ShaderCatalog.resolve(name);
    }

    /**
     * Hands the display the shader of the chipset's picture and the graphics board's. A
     * board preset that does not resolve counts as {@code same}, like an unknown value.
     */
    private void applyShaders() {
        display.setShaderPreset(resolveShaderPath(config.shader()));
        String rtg = config.rtgShader();
        if (AmigaConfig.RTG_SHADER_SAME.equals(rtg)) {
            display.setRtgShaderPreset(true, null);
        } else if (io.github.zolfrik.amija.display.render.gl.ShaderCatalog.NONE.equals(rtg)) {
            display.setRtgShaderPreset(false, null);
        } else {
            java.nio.file.Path p = resolveShaderPath(rtg);
            display.setRtgShaderPreset(p == null, p);
        }
    }

    /**
     * Saves a screenshot of the game window in {@code screenshots/} (software: Java2D
     * composition; OpenGL: {@code glReadPixels}). Returns the file saved or {@code null} on
     * error. Used by the F12 "Take Screenshot" button.
     */
    private File takeScreenshotFile() {
        if (display == null) return null;
        try {
            File dir = AppHome.file("screenshots");
            String ts = new SimpleDateFormat("yyyyMMdd_HHmmss").format(new Date());
            File file = new File(dir, "screenshot_" + ts + ".png");
            display.saveScreenshot(file);
            System.out.println("[SHOT] " + file.getAbsolutePath());
            return file;
        } catch (IOException e) {
            System.err.println("[SHOT] Screenshot save failed: " + e.getMessage());
            return null;
        }
    }

    /** Applies an OpenGL shader parameter live (from the "..." popup). */
    private void updateShaderParam(String name, Float value) {
        if (display != null && value != null) {
            display.setShaderParam(name, value);
        }
    }

    /**
     * Saves the whole machine state in the active slot
     * ({@code savestate/Slot<N>/state.a5s}, N from {@code savestate.slot}). Called by the F12
     * "Save State" button with the machine paused (the popup is open). Returns the localised
     * outcome message to show the user.
     */
    private String saveState() {
        int slot = config.saveStateSlot();
        if (processor == null || agnus == null) {
            return Messages.t("savestate.save.fail", Messages.t("savestate.nomachine"));
        }
        try {
            File file = SaveStateManager.slotFile(slot);
            SaveStateManager.save(file, processor, eventBus, agnus, gamePort1, gamePort2, config,
                    serialPort);
            System.out.println("[STATE] saved " + file.getAbsolutePath());
            saveStateScreenshot(slot);
            return Messages.t("savestate.save.ok", slot, file.getAbsolutePath());
        } catch (Exception e) {
            System.err.println("[STATE] save failed: " + e.getMessage());
            return Messages.t("savestate.save.fail", String.valueOf(e.getMessage()));
        }
    }

    /**
     * Saves a screenshot of the screen next to the state
     * ({@code savestate/Slot<N>/state.png}), under a fixed name: every save overwrites that
     * slot's previous image. An error here does not invalidate the state already written, so
     * it is only reported on the console.
     */
    private void saveStateScreenshot(int slot) {
        if (display == null) return;
        try {
            File shot = SaveStateManager.slotScreenshot(slot);
            display.saveScreenshot(shot);
            System.out.println("[STATE] screenshot " + shot.getAbsolutePath());
        } catch (Exception e) {
            System.err.println("[STATE] slot screenshot failed: " + e.getMessage());
        }
    }

    // =========================================================================
    // Rewind
    // =========================================================================

    /**
     * Builds the rewind history of the machine just built and hands it to the clock, which
     * samples it once per emulated second.
     */
    private void startRewindHistory(boolean eventDriven) {
        if (rewindHistory != null) rewindHistory.close();
        MachineSnapshot snapshot = MachineSnapshot.of(processor, eventBus, agnus,
                gamePort1, gamePort2);
        snapshot.setLimiter(serialPort);
        final VirtualCRT crt = virtualCRT;
        rewindHistory = new RewindHistory(snapshot, agnus, processor, eventDriven,
                crt::getFrameBuffer, videoMode == VideoMode.NTSC ? 60 : 50,
                config.rewindSeconds());
        clock.setSampler(rewindHistory);
    }

    /**
     * The history as the popup shows it, frozen at the moment the popup stopped the machine.
     * {@code null} when there is nothing to offer: no machine, or a remote play session.
     */
    private RewindSession openRewindSession() {
        if (guestMode || remotePlayHost != null || rewindHistory == null || clock == null
                || agnus == null) {
            return null;
        }
        // A host folder the Amiga writes to: rewinding the machine cannot take back what it
        // wrote on the host, so there is no rewind while one is mounted.
        if (bridge != null && bridge.hasWritableVolume()) {
            return null;
        }
        // The history is read and the machine possibly restored: nobody may be emulating.
        if (!clock.pauseAndWait(500)) return null;
        try {
            return new RewindSession(rewindHistory, rewindHistory.entries(),
                    agnus.getFrameCount(), rewindHistory.currentThumbnail());
        } catch (RuntimeException e) {
            System.err.println("[REWIND] history unavailable: " + e.getMessage());
            return null;
        }
    }

    /** Empties the history: a loaded state has no past in it. */
    private void forgetRewindHistory() {
        if (rewindSession != null) rewindSession.invalidate();
        if (rewindHistory != null) rewindHistory.clear();
    }

    /** Puts the machine back in the moment chosen on the bar; the moments after it are lost. */
    private void applyRewind(RewindSession session) {
        try {
            rewindHistory.restore(session.selectedEntry(), true);
            serialPort.stateReplaced();
            // The audio queued so far belongs to the future just thrown away.
            if (paula != null) paula.getAudioRingBuffer().clear();
            System.out.println("[REWIND] went back by "
                    + formatAgo(session.secondsBefore(session.selected())));
        } catch (RuntimeException e) {
            System.err.println("[REWIND] rewind failed: " + e.getMessage());
            JOptionPane.showMessageDialog(frame,
                    Messages.t("rewind.fail", String.valueOf(e.getMessage())),
                    Messages.t("app.title"), JOptionPane.ERROR_MESSAGE);
        }
    }


    private static String formatAgo(double seconds) {
        long s = Math.round(seconds);
        return String.format("-%d:%02d", s / 60, s % 60);
    }

    /** The {@link io.github.zolfrik.amija.display.RewindControl} of one opening of the popup. */
    private final class RewindSession implements io.github.zolfrik.amija.display.RewindControl {
        private final RewindHistory history;
        private final java.util.List<RewindHistory.Entry> entries;
        private final int nowFrame;
        private final java.awt.image.BufferedImage nowImage;
        private int selected;
        private boolean valid = true;

        RewindSession(RewindHistory history, java.util.List<RewindHistory.Entry> entries,
                int nowFrame, java.awt.image.BufferedImage nowImage) {
            this.history = history;
            this.entries = entries;
            this.nowFrame = nowFrame;
            this.nowImage = nowImage;
            this.selected = entries.size();
        }

        void invalidate() {
            valid = false;
            selected = positions() - 1;
        }

        boolean pending() {
            return valid && selected < positions() - 1;
        }


        RewindHistory.Entry selectedEntry() {
            return entries.get(selected);
        }

        @Override
        public int positions() {
            return entries.size() + 1;
        }

        @Override
        public double secondsBefore(int p) {
            if (p >= entries.size()) return 0;
            return entries.get(p).secondsBefore(nowFrame, history.framesPerSecond());
        }

        @Override
        public java.awt.image.BufferedImage image(int p) {
            return p >= entries.size() ? nowImage : entries.get(p).thumbnail();
        }

        @Override
        public int seconds() {
            return history.seconds();
        }

        @Override
        public long maxSeconds() {
            return history.maxSeconds();
        }

        @Override
        public void select(int p) {
            selected = Math.max(0, Math.min(p, positions() - 1));
        }

        @Override
        public int selected() {
            return selected;
        }

    }

    /**
     * Restores the machine state from the active slot, overwriting the current components
     * (machine paused). Called by the F12 "Load State" button.
     *
     * <p>If the state was taken on a machine different from the running one (other memory,
     * other Kickstart, other disks) it does not simply say no: the slot also holds the
     * configuration of the time, so the right machine can be rebuilt. That means switching
     * it off and on, which cannot be done from here: the popup is open and is a child of the
     * window the restart destroys. So {@link ConfigDialog.LoadStateOutcome#restart()} is
     * returned, the popup closes, and the rest is in {@link #restoreStateAfterRebuild()}.
     */
    private ConfigDialog.LoadStateOutcome loadState() {
        int slot = config.saveStateSlot();
        if (processor == null || agnus == null) {
            return ConfigDialog.LoadStateOutcome.done(
                    Messages.t("savestate.load.fail", Messages.t("savestate.nomachine")));
        }
        File file = SaveStateManager.slotFile(slot);
        if (!file.isFile()) {
            return ConfigDialog.LoadStateOutcome.done(Messages.t("savestate.load.none"));
        }
        try {
            SaveStateManager.load(file, processor, eventBus, agnus, gamePort1, gamePort2, config);
            System.out.println("[STATE] loaded " + file.getAbsolutePath());
            forgetRewindHistory();
            serialPort.stateReplaced();
            return ConfigDialog.LoadStateOutcome.done(
                    Messages.t("savestate.load.ok", slot));
        } catch (SaveStateManager.IncompatibleStateException e) {
            if (canRebuildMachineFor(file)) {
                // The rebuilt machine must mount the very files of the save: if one is gone,
                // the state cannot be resumed and the running machine is left untouched.
                java.util.List<String> missing = missingFilesFor(file);
                if (!missing.isEmpty()) {
                    return ConfigDialog.LoadStateOutcome.done(
                            Messages.t("savestate.load.incompatible",
                                    Messages.t("savestate.err.missing",
                                            String.join("\n", missing))));
                }
                System.out.println("[STATE] machine differs from the slot's ("
                        + e.getMessage() + "): rebuilding it and retrying");
                return ConfigDialog.LoadStateOutcome.restart();
            }
            return ConfigDialog.LoadStateOutcome.done(
                    Messages.t("savestate.load.incompatible", e.getMessage()));
        } catch (Exception e) {
            System.err.println("[STATE] load failed: " + e.getMessage());
            return ConfigDialog.LoadStateOutcome.done(
                    Messages.t("savestate.load.fail", String.valueOf(e.getMessage())));
        }
    }

    /**
     * {@code true} if the slot describes a machine different from the running one, and so
     * rebuildable. False when the saved configuration is already the current one: then the
     * refusal comes from something else (format, structure) and restarting would only throw
     * away the session in progress.
     */
    private boolean canRebuildMachineFor(File slot) {
        try {
            return config.machineDiffers(SaveStateManager.readInfo(slot).config());
        } catch (IOException e) {
            return false;
        }
    }

    /** Files the slot's machine needs that are not on the file system now. */
    private static java.util.List<String> missingFilesFor(File slot) {
        try {
            return AmigaConfig.missingMachineFiles(SaveStateManager.readInfo(slot).config());
        } catch (IOException e) {
            return java.util.List.of();
        }
    }

    /**
     * Second half of "Load State" when the state requires another machine: puts back in
     * force the configuration kept in the slot, rebuilds the machine and retries the load.
     * Returns the message to show the user.
     *
     * <p>The settings restored are only those that describe the machine (Kickstart, memory,
     * chipset, video mode, media): language, window, monitor, renderer and shader stay as
     * the user chose; see {@link AmigaConfig#restoreMachineSettings}.
     */
    private String restoreStateAfterRebuild() {
        // The slot is the one chosen in the popup: the choice takes effect at once, so it is
        // still in the configuration even if the popup closed without applying the rest. It
        // is read BEFORE restoreMachineSettings, which puts back only the machine keys, and
        // savestate.slot is not one of them.
        int slot = config.saveStateSlot();
        File file = SaveStateManager.slotFile(slot);
        try {
            Properties saved = SaveStateManager.readInfo(file).config();
            config.restoreMachineSettings(saved);
            saveConfig();
            System.out.println("[STATE] slot configuration restored, restarting the machine");
            coldRestart();
            if (processor == null || agnus == null) {
                return Messages.t("savestate.load.fail", Messages.t("savestate.nomachine"));
            }
            // The machine has just started and is emulating: it must really be stopped (not
            // just marked as paused) before the components are overwritten under it.
            if (clock != null) clock.pauseAndWait(500);
            SaveStateManager.load(file, processor, eventBus, agnus, gamePort1, gamePort2, config);
            System.out.println("[STATE] loaded " + file.getAbsolutePath());
            forgetRewindHistory();
            serialPort.stateReplaced();
            return Messages.t("savestate.load.reconfigured");
        } catch (SaveStateManager.IncompatibleStateException e) {
            return Messages.t("savestate.load.incompatible", e.getMessage());
        } catch (Exception e) {
            System.err.println("[STATE] load after the restart failed: " + e.getMessage());
            return Messages.t("savestate.load.fail", String.valueOf(e.getMessage()));
        }
    }

    /**
     * Resumes the emulation after the popup, or starts it if it never started.
     *
     * <p><b>As a guest it does nothing, and that is the part that matters.</b> A guest does
     * not emulate (section 3): it has no {@code MasterClock} to resume, and the "then start
     * it" branch would build a local machine <i>under</i> the video still arriving from the
     * host, two Amigas drawing on the same window. Every close of the popup, OK and Cancel
     * included, gets here, because for a guest {@code clock} is always {@code null}.
     */
    private void resumeOrStart() {
        if (guestMode) {
            return;
        }
        if (clock != null && clock.isRunning()) {
            clock.resume();
        } else if (validateRom(config)) {
            bootMachine();
        }
    }

    private void recaptureMouse() {
        if (mouseAdapter == null || frame == null) return;
        final AmigaMouseAdapter target = mouseAdapter;
        // Right after a modal dialog closes, the window is not yet the "active window":
        // requestFocusInWindow() is a no-op and robot.mouseMove is discarded during the focus
        // transition (the cursor ends up hidden but not centred). The capture is briefly
        // deferred, bringing the window to the front and forcing the focus first.
        javax.swing.Timer timer = new javax.swing.Timer(150, e -> {
            frame.toFront();
            frame.requestFocus();
            // In OpenGL the keyboard focus must go back to the canvas (the input is there).
            if (inputComponent != null) inputComponent.requestFocusInWindow();
            target.captureMouse();
        });
        timer.setRepeats(false);
        timer.start();
    }

    // =========================================================================
    // Building / tearing down the machine
    // =========================================================================

    /** Builds and starts a whole Amiga machine from {@link #config}. */
    private void bootMachine() {
        // A boot always starts from nothing, as a fresh process would: whatever a previous
        // machine left behind (including one whose boot failed half way) is torn down first.
        // Without a machine this only detaches nothing.
        shutdownMachine();
        try {
            // Apply the current language: rebuilding the display (setDrives) regenerates the
            // drag-and-drop overlay with the updated localised strings.
            Messages.setLanguage(config.language());
            // Video mode (PAL/NTSC): decides the clock, lines per frame and Agnus ID. Read
            // here so a cold restart after a change in the F12 popup applies it.
            videoMode = config.videoMode();
            final String kickstartPath = config.kickstartPath();

            // 1. Address decoding (Gary) and memory.
            Gary gary = Gary.defaultA500();
            RAM chipRam = new RAM(config.chipRamKb() * 1024);
            // The CHIP_RAM Region of defaultA500() has physicalSize fixed at 512 KB: align it
            // with the configuration, or the addresses above $07FFFF wrap onto the first
            // 512 KB and the Kickstart finds only 512 KB of chip (e.g. WHDLoad needs
            // contiguous chip up to $A0000 / 640 KB).
            gary.setChipRamSize(config.chipRamKb() * 1024);
            RAM slowRam = config.slowRamKb() > 0 ? new RAM(config.slowRamKb() * 1024) : null;

            // The image is normalised (headers dropped, tails truncated, overdumps collapsed)
            // before it reaches the socket: Gary maps by bit masks and needs a power of two.
            // See KickstartImage.
            // Without a usable Kickstart the AmiJa ROM bundled in the jar is mounted: it is
            // original firmware of this project, hence redistributable, and boots floppy
            // games without owning a Commodore ROM. See BuiltinRom for what it does NOT cover.
            ROM kickstart;
            if (usingBuiltinRom(kickstartPath)) {
                byte[] builtin = BuiltinRom.load();
                System.out.println("[ROM] " + BuiltinRom.version() + " built in ("
                        + builtin.length + " bytes)");
                kickstart = new ROM(builtin);
            } else {
                KickstartImage romImage = KickstartImage.load(Paths.get(kickstartPath));
                System.out.println("[ROM] " + romImage.describe());
                kickstart = new ROM(romImage.data());
            }

            // 2. CPU and bus.
            io.github.zolfrik.amija.hardware.common.cpu.CpuModel cpuModel = config.cpuModel();
            System.out.println("[CONFIG] CPU: " + cpuModel);
            io.github.zolfrik.amija.hardware.common.cpu.event.EventCpu eventCpu = null;
            if (cpuModel.isEventDriven()) {
                eventCpu = cpuModel.createEventCpu();
                cpu = null;
                processor = eventCpu;
            } else {
                cpu = cpuModel.create(new BusRequest(), new BusResponse());
                processor = cpu;
            }

            // 3. Custom chips. The chipset (OCS/ECS/AGA) selects the Agnus/Denise variant. The
            // user's choice is ALWAYS respected: AbstractAgnus's DMA address counter derives
            // the pointer mask from the Chip RAM size (on OCS the DMA space follows a Chip RAM
            // beyond 512 KB), so OcsAgnus addresses Chip RAM up to 2 MB. ECS is NOT forced
            // when Chip RAM exceeds 512 KB: besides being unnecessary, it would send an OCS
            // selection down the ECS + Kickstart 3.1 path (not validated yet), with a guru at
            // start-up (e.g. Agony through WHDLoad with 1 MB of Chip RAM).
            Chipset chipset = config.chipset();
            final boolean ecs = chipset.isEcs();
            System.out.println("[CONFIG] Chipset: " + chipset);
            final boolean aga = chipset.isAga();
            // The CDTV pairs the ECS Agnus with the OCS Denise; so does the A500 an A570 needs.
            final boolean cdtv = config.cdtvMachine();
            final boolean a570 = config.a570Machine();
            AbstractDenise denise = aga ? new AgaDenise() : ecs && !cdtv ? new EcsDenise() : new OcsDenise();
            paula = new Paula();
            paula.getAudioOutput().setPlayer(new JavaSoundPlayer(paula.getAudioOutput()));
            paula.getAudioOutput().setHostMix(this::mixFloppySounds);
            attachMisterAudio();
            paula.startAudioOutput();

            CIAPinSet ciaAPins = new CIAPinSet();
            MOS8520 ciaA = new MOS8520(ciaAPins, true);
            MOS8520 ciaB = new MOS8520(new CIAPinSet(), false);

            // Game port 1 (JOY0DAT, "Port 0") and port 2 (JOY1DAT, "Port 1"). The host device
            // of each (mouse / real joystick / keyboard joystick / empty) is decided by
            // applyPortAssignments from the configuration (input.port0.device /
            // input.port1.device, the F12 popup's drop-downs).
            GamePort port1 = new GamePort(1);
            GamePort port2 = new GamePort(2);
            gamePort1 = port1;
            gamePort2 = port2;
            port1.setCIAAPins(ciaAPins);
            port2.setCIAAPins(ciaAPins);
            denise.setGamePort1(port1);
            denise.setGamePort2(port2);
            paula.setGamePort1(port1);
            paula.setGamePort2(port2);

            agnus = aga
                    ? new AgaAgnus(processor, gary, chipRam, slowRam, kickstart, paula, denise, ciaA, ciaB, videoMode)
                    : ecs
                    ? new EcsAgnus(processor, gary, chipRam, slowRam, kickstart, paula, denise, ciaA, ciaB, videoMode)
                    : new OcsAgnus(processor, gary, chipRam, slowRam, kickstart, paula, denise, ciaA, ciaB, videoMode);

            // CD32: Akiko, the extended ROM, the NVRAM and the disc. It has no floppy drive and
            // no hard disk; its only expansion is the Fast RAM chosen in Expert, or named for the
            // disc by the game database in Auto.
            final boolean cd32 = config.cd32Machine();
            if (cd32) installCd32(agnus);
            // CDTV: the DMAC, the extended ROM, the battery-backed RAM and the disc. No floppy
            // drive and no hard disk. The A570 brings the same to an A500, which keeps its
            // floppy drives.
            if (cdtv) installCdtv(agnus, a570);

            // Fast RAM (Zorro II expansion with AutoConfig). Absent by default (0): the first
            // Zorro II RAM board is usually mapped by the Kickstart at $200000 and added to the
            // system memory, available to programs and WHDLoad. Must be connected BEFORE the
            // CPU reset.
            agnus.setFastRam(new FastRam(config.fastRamKb() * 1024));

            // RTG graphics board: video memory and registers, two more Zorro II boards. It
            // fits next to the Fast RAM: a configuration where it does not is refused before
            // the machine is built (HardwareRules.Conflict.ZORRO_SPACE).
            int vramKb = config.rtgVramKb();
            if (vramKb > 0) {
                agnus.setRtgBoard(new io.github.zolfrik.amija.hardware.custom.RtgBoard(vramKb));
            }

            // Immediate blit: completes every blit at once (not cycle-exact). Only from
            // amiga.properties (blitter.immediate), default false, not from F12.
            agnus.getBlitter().setImmediateMode(config.blitterImmediate());

            // Hard disks (master/slave): every enabled unit with a valid .hdf becomes a Zorro
            // II controller with a boot ROM. The DH partitions are numbered across the units.
            // Must be connected BEFORE the CPU reset.
            if (!cd32 && !cdtv) setupHardDisks(agnus);

            // With the graphics board, the monitor file Picasso96 needs is put on the volumes
            // that have Picasso96 and lack it: now and at every reset of the Amiga, so a
            // reboot after installing Picasso96 already finds the board.
            io.github.zolfrik.amija.hardware.custom.RtgBoard rtgBoard = agnus.getRtgBoard();
            if (rtgBoard != null && !cd32 && !cdtv && config.rtgMonitorInstall()) {
                installRtgMonitors();
                rtgBoard.setResetHook(this::installRtgMonitors);
            }

            virtualCRT = new VirtualCRT(agnus, denise, display);
            // The remote play session survives the machine's restarts: the guest just sees
            // the reboot instead of losing the connection. Its controls must be reattached,
            // though: game ports and keyboard are new.
            if (remotePlayHost != null) {
                virtualCRT.setRemotePlayHost(remotePlayHost);
            }
            if (misterOutput != null) {
                misterOutput.setAga(chipset == Chipset.AGA);
                virtualCRT.setMisterOutput(misterOutput);
            }
            if (crtOutput != null) {
                virtualCRT.setCrtOutput(crtOutput);
            }

            // A CD32 may have no keyboard: then nothing talks to CIA-A's serial port and the
            // PC's keys are lost.
            Keyboard keyboard = config.keyboardConnected() ? new Keyboard(ciaA) : null;
            agnus.setKeyboard(keyboard);
            this.keyboard = keyboard;

            // Input adapters (recreated at every start: they bind the new ports/keyboard).
            // The target port and the enabled state of mouse/keyboard joystick are set right
            // after by applyPortAssignments (likewise for the real joystick).
            joystickAdapter = new AmigaJoystickKeyAdapter(frame);
            // The CDTV's front panel buttons travel as key codes, keyboard or not. The A570
            // has no such buttons: its only one ejects the caddy.
            final boolean cdtvPanel = cdtv && !a570;
            AmigaKeyTarget keys = keyboard != null ? keyboard : AmigaKeyTarget.UNPLUGGED;
            if (cdtvPanel) keys = new io.github.zolfrik.amija.input.CdtvPanelKeyTarget(keys, agnus.cdtvDmac());
            pcKeyboard = new GatedKeyTarget(keys);
            keyAdapter = new AmigaKeyAdapter(pcKeyboard, frame);
            keyAdapter.setCdtvPanelKeys(cdtvPanel);
            mouseAdapter = new AmigaMouseAdapter(port1, frame);
            // The listeners go on the input component (the frame in software, the
            // heavyweight GL canvas in OpenGL: its events do not bubble up to the frame). The
            // adapters still receive the frame for focus/cursor/mouse recentring.
            if (inputComponent != null) {
                // The joystick adapter must come first: it consumes the keys mapped to the
                // directions and fire, which must not be forwarded to the Amiga keyboard.
                inputComponent.addKeyListener(joystickAdapter);
                inputComponent.addKeyListener(keyAdapter);
                inputComponent.addMouseListener(mouseAdapter);
                inputComponent.addMouseMotionListener(mouseAdapter);
                inputComponent.setFocusTraversalKeysEnabled(false);
                inputComponent.requestFocusInWindow();
            }

            // Assign the host devices to the two game ports (mouse / real joystick / keyboard
            // joystick / empty) according to the configuration.
            applyPortAssignments();

            // The guest's controls must be reattached to the new game ports and keyboard:
            // those of the previous machine no longer exist. Likewise the MiSTer's.
            attachRemoteInput();
            attachMisterInput();

            // Drives (DF0..DF3): connection and disk to insert at start-up. If DF0 holds a
            // multi-disk zip, the following disks fill the free drives.
            syncZipDiskSet(null);
            FloppyDrive df0 = agnus.getDf0();
            FloppyDrive[] dfs = { df0, agnus.getDf1(), agnus.getDf2(), agnus.getDf3() };
            for (int i = 0; i < dfs.length && !cd32 && (!cdtv || a570); i++) {
                dfs[i].setConnected(config.driveEnabled(i));
                String diskPath = config.driveDisk(i);
                if (config.driveEnabled(i) && diskPath != null) {
                    try {
                        dfs[i].loadAdf(diskPath, config.driveReadOnly(i));
                    } catch (IOException ioe) {
                        System.err.println("[CONFIG] Cannot load the disk in DF" + i
                                + " (" + diskPath + "): " + ioe.getMessage());
                    }
                }
            }
            display.setDrives(dfs[0], dfs[1], dfs[2], dfs[3]);
            // A drop changes removable media only: floppies on a floppy machine, discs made for
            // it on a CD machine; an A500 with an A570 takes both.
            if (cd32 || cdtv) {
                final io.github.zolfrik.amija.media.CdImage.Console console = cd32
                        ? io.github.zolfrik.amija.media.CdImage.Console.CD32
                        : io.github.zolfrik.amija.media.CdImage.Console.CDTV;
                display.setCdDrive(p -> cdDriveTakes(p, console), this::insertCdDisc);
            } else if (hasCdromDrive()) {
                display.setCdDrive(io.github.zolfrik.amija.media.CdImage::isDisc,
                        this::insertCdromDisc);
            } else {
                display.setCdDrive(null, null);
            }
            // From here on this is the hardware in force: what the popup can no longer change
            // without a restart.
            activeHardware = captureDriveHardware();

            // Status LEDs + cosmetic floppy sounds (both from the configuration). The HD LED
            // reflects the hard disks present (WHDLoad and/or master/slave, in order).
            display.setStatusLedSource(ciaA::isPowerLedOn);
            display.setHdLedSources(hdLedSources.toArray(new java.util.function.BooleanSupplier[0]));
            final io.github.zolfrik.amija.hardware.custom.Akiko akiko = cd32 ? agnus.akiko() : null;
            final io.github.zolfrik.amija.hardware.custom.CdtvDmac dmac = cdtv ? agnus.cdtvDmac() : null;
            final io.github.zolfrik.amija.hardware.custom.AmijaBridge cdrom =
                    hasCdromDrive() ? bridge : null;
            display.setCdLedSource(akiko != null ? akiko::ledLit : dmac != null ? dmac::ledLit
                    : cdrom != null ? cdrom::cdLedLit : null);
            attachRemotePlayLed();
            attachMisterLed();
            display.setStatusLedsEnabled(config.ledsVisible());

            // Optional diagnostic overlays (only from amiga.properties, not in the F12 popup).
            display.setFpsOverlayEnabled(config.fpsOverlayEnabled());
            display.setFrameCounterOverlayEnabled(config.frameCounterOverlayEnabled());
            applyFloppySounds(dfs);

            // 4. Master clock + reset + avvio.
            // An event-driven processor runs on its own bus, which advances the chipset.
            io.github.zolfrik.amija.common.ClockDriver driver = null;
            if (eventCpu != null) {
                eventBus = new io.github.zolfrik.amija.hardware.custom.EventCpuBus(agnus, cpuModel);
                eventBus.setVirtualCRT(virtualCRT);
                eventCpu.attach(eventBus);
                driver = eventBus.driver(eventCpu);
            }
            clock = new MasterClock(agnus, videoMode, virtualCRT, driver);
            clock.setPacer(misterOutput != null ? misterOutput
                    : crtOutput != null ? crtOutput.pacer() : null);
            // The serial port: a loopback plug goes in now. A null modem cable, at either end,
            // is only ever started by the user from the popup, never at boot.
            serialPort.configure(config.serialDelayMs(),
                    internet -> exposureOptions(internet, false));
            serialPort.bind(agnus, clock, videoMode.getFrequency(),
                    "loopback".equals(config.serialMode()));
            if (display != null) display.setSerialLedSource(serialPort::serialLedState);
            final MasterClock audioClock = clock;
            paula.setAudioActiveSupplier(() -> !audioClock.isPaused());
            // If the emulation thread dies of an exception, without this hook the display
            // would just freeze (or stay black, if the failure comes before the first frame)
            // without a word.
            clock.setFailureHandler(t -> SwingUtilities.invokeLater(
                    () -> error(Messages.t("error.boot", describeFailure(t)))));
            // Power-on: RESET cascades to CIAs and floppies; the CPU starts after a random delay.
            if (eventCpu != null) eventCpu.powerOnReset(AbstractMotorola.powerOnStartDelay());
            else cpu.powerOnReset(AbstractMotorola.powerOnStartDelay());
            startRewindHistory(eventCpu != null);
            clock.start();

            if (VERBOSE) {
                System.out.println("[INIT] Machine started.");
            }
        } catch (IOException e) {
            error(Messages.t("error.boot", e.getMessage()));
        } catch (RuntimeException | LinkageError e) {
            // Any other failure during the boot. Without this branch the exception would
            // reach the caller: when bootMachine() starts from openConfig() that caller is the
            // EDT, where AWT only prints to stderr and carries on. The window stays alive and
            // responsive (F12 still opens the popup) but clock.start() was never reached, so
            // no frame arrives: a permanent black screen, without even the power/drive LEDs,
            // which are drawn INSIDE the emulated frame and vanish with it. The symptom is
            // indistinguishable from a video failure, and in an app launched by double click
            // nobody sees the stack trace on stderr. Better to say it on screen.
            e.printStackTrace();
            error(Messages.t("error.boot", describeFailure(e)));
        }
    }

    /**
     * Compact description of a failure for the on-screen message: the exception type (often
     * the only information, e.g. for a NullPointerException) followed by the message, when
     * there is one. The full stack trace stays on stderr.
     */
    private static String describeFailure(Throwable t) {
        String msg = t.getMessage();
        return msg == null || msg.isBlank()
                ? t.getClass().getName()
                : t.getClass().getSimpleName() + ": " + msg;
    }

    /**
     * Builds the hard disk controllers from the configured units and connects them to
     * {@link AbstractAgnus}. Every valid {@code .hdf} file produces a controller; the units
     * holding a host folder go to the bridge board. DH numbers run across the units in order,
     * the partitions of an image and the folders alike (DH0, DH1, ...).
     */
    /** The graphics board's monitor file on every writable volume with Picasso96 and without it. */
    private void installRtgMonitors() {
        for (HardFile hf : hardFiles) {
            io.github.zolfrik.amija.memory.RtgMonitorInstaller.install(hf);
        }
        for (int unit = 0; unit < AmigaConfig.HD_SLOTS; unit++) {
            String folder = config.hostFolder(unit);
            if (folder == null || config.hdReadOnly(unit)) continue;
            java.nio.file.Path dir = java.nio.file.Paths.get(folder);
            if (java.nio.file.Files.isDirectory(dir)) {
                io.github.zolfrik.amija.memory.RtgMonitorInstaller.install(dir);
            }
        }
    }

    private void setupHardDisks(AbstractAgnus agnus) {
        java.util.List<HdController> controllers = new java.util.ArrayList<>();
        int partitionBase = 0;

        // WHDLoad: the .lha archive is extracted and packed into a bootable FFS hard disk
        // (see WhdLoadManager), mounted as the FIRST unit so it becomes the boot volume (DH0)
        // and runs the WHDLoad slave automatically.
        if (config.whdloadEnabled() && config.whdloadFile() != null) {
            try {
                WhdLoadManager whd = new WhdLoadManager();
                // WHDLoad.prefs generated from the whdload.prefs.* section of amiga.properties.
                whd.withPrefs(config.whdloadPrefsContent());
                whd.withPreload(config.whdloadPreload());
                // Give WHDLoad the Kickstart ROMs found next to the one in use (many OCS
                // slaves need e.g. KS 1.3): matched by CRC32.
                String ksPath = config.kickstartPath();
                if (!ksPath.isEmpty()) {
                    java.nio.file.Path ksParent = java.nio.file.Paths.get(ksPath).getParent();
                    if (ksParent != null) whd.addKickstartDirectory(ksParent);
                }
                java.nio.file.Path hdf = whd.prepare(config.whdloadFile());
                HardFile hf = HardFile.load(hdf.toString(), false);
                hardFiles.add(hf);
                HdController hd = new HdController(controllers.size(), hf, partitionBase,
                        () -> { FloppyDrive d = agnus.getDf0(); return d != null && d.isDiskInserted(); });
                controllers.add(hd);
                partitionBase += hf.numPartitions();
                System.out.println("[WHDLOAD] " + config.whdloadFile() + " -> " + hdf
                        + " (" + hf.cylinders() + "/" + hf.heads() + "/" + hf.sectors() + " C/H/S)");

                // Persistent volume for the WHDLoad saves (Saves: -> WHDSaves:), mounted as a
                // NON-bootable unit so it does not interfere with the boot.
                java.nio.file.Path savesHdf = whd.prepareSaves();
                HardFile shf = HardFile.load(savesHdf.toString(), false);
                shf.setBootable(false);
                hardFiles.add(shf);
                HdController savesHd = new HdController(controllers.size(), shf, partitionBase,
                        () -> { FloppyDrive d = agnus.getDf0(); return d != null && d.isDiskInserted(); });
                controllers.add(savesHd);
                partitionBase += shf.numPartitions();

                // A single HD LED for WHDLoad: boot and saves are the same logical unit.
                hdLedSources.add(() -> hd.ledActive() || savesHd.ledActive());
            } catch (IOException ioe) {
                System.err.println("[WHDLOAD] WHDLoad start failed (" + config.whdloadFile()
                        + "): " + ioe.getMessage());
            }
        }

        // The units in order, images and host folders alike: a folder without a device name of
        // its own takes the next DHn where it stands, so DH numbers follow the unit order.
        java.util.Map<Integer, String> folderDevices = new java.util.LinkedHashMap<>();
        int folderVolumes = 0;
        for (int unit = 0; unit < AmigaConfig.HD_SLOTS; unit++) {
            String folder = config.hostFolder(unit);
            if (folder != null) {
                if (!java.nio.file.Files.isDirectory(java.nio.file.Paths.get(folder))) {
                    System.err.println("[HOSTFS] Folder not found, not mounted: " + folder);
                    continue;
                }
                String device = config.hostFolderDevice(unit);
                folderDevices.put(unit, device.isEmpty() ? "DH" + (partitionBase++) : device);
                // The folders are the bridge's first volumes, in unit order.
                int volume = folderVolumes++;
                hdLedSources.add(() -> {
                    var b = bridge;
                    return b != null && b.volumeLedLit(volume);
                });
                continue;
            }
            String diskPath = config.hdDisk(unit);
            if (diskPath == null) continue;
            try {
                HardFile hf = HardFile.load(diskPath, config.hdReadOnly(unit));
                int bootPri = config.hdBootPriority(unit);
                if (bootPri == AmigaConfig.NO_BOOT) {
                    hf.setBootable(false);
                } else {
                    hf.setUnpartitionedBootPriority(bootPri);
                }
                hardFiles.add(hf);
                HdController hd = new HdController(controllers.size(), hf, partitionBase,
                        () -> { FloppyDrive d = agnus.getDf0(); return d != null && d.isDiskInserted(); });
                controllers.add(hd);
                hdLedSources.add(hd::ledActive); // in unit order
                partitionBase += hf.numPartitions();
                System.out.println("[HDF] unit " + unit + ": mounted " + diskPath
                        + " (" + hf.numPartitions() + " part., "
                        + hf.cylinders() + "/" + hf.heads() + "/" + hf.sectors() + " C/H/S"
                        + (hf.readOnly() ? ", read-only" : "") + ")");
            } catch (IOException ioe) {
                System.err.println("[HDF] Cannot mount hard disk unit " + unit
                        + " (" + diskPath + "): " + ioe.getMessage());
            }
        }
        // The second image of a package (Auto mode, game database), mounted as the master is.
        String companion = config.autoCompanionHardDisk();
        if (companion != null) {
            try {
                HardFile hf = HardFile.load(companion, config.hdReadOnly(0));
                hardFiles.add(hf);
                HdController hd = new HdController(controllers.size(), hf, partitionBase,
                        () -> { FloppyDrive d = agnus.getDf0(); return d != null && d.isDiskInserted(); });
                controllers.add(hd);
                hdLedSources.add(hd::ledActive);
                partitionBase += hf.numPartitions();
                System.out.println("[HDF] companion: mounted " + companion
                        + " (" + hf.numPartitions() + " part.)");
            } catch (IOException ioe) {
                System.err.println("[HDF] Cannot mount companion hard disk (" + companion + "): "
                        + ioe.getMessage());
            }
        }
        agnus.setHdControllers(controllers);
        setupBridge(agnus, folderDevices);
    }

    /**
     * Builds the AmiJa bridge board for the host folders and the CD-ROM drive, if any is
     * configured. {@code folderDevices} maps each folder unit to its device name, in unit
     * order; the CD-ROM drive is CD0:.
     */
    private void setupBridge(AbstractAgnus agnus, java.util.Map<Integer, String> folderDevices) {
        java.util.List<io.github.zolfrik.amija.hardware.custom.AmijaBridge.Volume> volumes =
                new java.util.ArrayList<>();
        for (var unitDevice : folderDevices.entrySet()) {
            int i = unitDevice.getKey();
            java.nio.file.Path dir = java.nio.file.Paths.get(config.hostFolder(i));
            String device = unitDevice.getValue();
            boolean ro = config.hdReadOnly(i);
            var src = new io.github.zolfrik.amija.hostfs.HostFolderSource(dir, ro,
                    config.hostFolderVolume(i));
            volumes.add(new io.github.zolfrik.amija.hardware.custom.AmijaBridge.Volume(src, device,
                    config.hdBootPriority(i)));
            System.out.println("[HOSTFS] " + device + ": " + dir + " as " + src.volumeName()
                    + (ro ? " (read-only)" : ""));
        }
        if (config.cdromEnabled()) {
            String cd = config.cdromImage();
            io.github.zolfrik.amija.hostfs.FsSource iso = null;
            if (cd != null) {
                try {
                    iso = openCdVolume(cd);
                    System.out.println("[CDROM] CD0: " + cd + " as " + iso.volumeName());
                } catch (IOException e) {
                    if (isAudioDisc(cd)) {
                        System.out.println("[CDROM] CD0: " + cd + " (audio CD)");
                    } else {
                        System.err.println("[CDROM] Cannot mount " + cd + ": " + e.getMessage());
                        cd = null;
                    }
                }
            }
            volumes.add(new io.github.zolfrik.amija.hardware.custom.AmijaBridge.Volume(iso, "CD0",
                    AmigaConfig.NO_BOOT, true, cd));
        }
        if (volumes.isEmpty()) {
            agnus.setBridge(null);
            return;
        }
        bridge = new io.github.zolfrik.amija.hardware.custom.AmijaBridge(volumes);
        bridge.setMediaOpener(this::openCdVolume);
        bridge.setDiscOpener(p -> io.github.zolfrik.amija.media.CdImage.open(java.nio.file.Paths.get(p)));
        agnus.setBridge(bridge);
    }

    /** True when the image at {@code path} is a CD holding at least one audio track. */
    private static boolean isAudioDisc(String path) {
        try (io.github.zolfrik.amija.media.CdImage image =
                     io.github.zolfrik.amija.media.CdImage.open(java.nio.file.Paths.get(path))) {
            return image.tracks().stream().anyMatch(t -> !t.isData());
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    /** A CD image as an AmigaDOS volume. */
    private io.github.zolfrik.amija.hostfs.FsSource openCdVolume(String path) throws IOException {
        try {
            return io.github.zolfrik.amija.hostfs.IsoSource.open(java.nio.file.Paths.get(path));
        } catch (io.github.zolfrik.amija.hostfs.FsException e) {
            throw new IOException("not an ISO 9660 disc (" + e.getMessage() + ")", e);
        }
    }

    /** True when the running floppy machine has a CD-ROM drive. */
    private boolean hasCdromDrive() {
        return bridge != null && bridge.removableIndex() >= 0;
    }

    /**
     * Changes the disc in the CD-ROM drive of a floppy machine while it runs ({@code path}
     * null: eject). Unlike a CD32 or a CDTV, nothing restarts: the Amiga sees the disc
     * change as on a real drive. Returns false, after telling the user, when the image
     * cannot be read.
     */
    private boolean changeCdromDisc(String path) {
        if (!hasCdromDrive()) return false;
        io.github.zolfrik.amija.hostfs.FsSource medium = null;
        if (path != null) {
            try {
                medium = openCdVolume(path);
            } catch (IOException e) {
                if (!isAudioDisc(path)) {
                    System.err.println("[CDROM] Cannot mount " + path + ": " + e.getMessage());
                    JOptionPane.showMessageDialog(frame, Messages.t("cdrom.unreadable", path,
                            e.getMessage()), Messages.t("app.title"), JOptionPane.WARNING_MESSAGE);
                    return false;
                }
            }
        }
        // The board's state belongs to the emulation thread: it must be standing still.
        boolean wasPaused = clock == null || clock.isPaused();
        if (clock != null) clock.pauseAndWait(500);
        try {
            bridge.changeMedia(bridge.removableIndex(), path, medium);
        } finally {
            if (!wasPaused) clock.resume();
        }
        System.out.println("[CDROM] CD0: " + (path == null ? "ejected" : path));
        return true;
    }

    /** A CD image dropped on the window of a floppy machine with a CD-ROM drive. */
    private void insertCdromDisc(String path) {
        if (changeCdromDisc(path)) {
            config.setCdromImage(path);
            saveConfig();
        }
    }

    /** The bridge board of the running machine, or null. */
    private io.github.zolfrik.amija.hardware.custom.AmijaBridge bridge;

    /** The disc in the CD32's drive, open while the machine runs. */
    private io.github.zolfrik.amija.media.CdImage cdImage;

    /**
     * Makes the machine just built a CD32: the extended ROM ({@code cd32.extrom.path}), the
     * 1 KB NVRAM kept in {@code nvram/cd32.nvr} of the app home (written back at every write
     * transfer), and the disc of {@code cd.image}, if any.
     */
    private void installCd32(io.github.zolfrik.amija.hardware.custom.AbstractAgnus agnus) throws IOException {
        KickstartImage ext = KickstartImage.load(Paths.get(config.cd32ExtRomPath()));
        System.out.println("[ROM] CD32 extended ROM: " + ext.describe());
        java.nio.file.Path nvramFile = AppHome.resolve("nvram/cd32.nvr");
        byte[] nvram = new byte[1024];
        if (java.nio.file.Files.isRegularFile(nvramFile)) {
            byte[] stored = java.nio.file.Files.readAllBytes(nvramFile);
            System.arraycopy(stored, 0, nvram, 0, Math.min(stored.length, nvram.length));
        }
        io.github.zolfrik.amija.hardware.common.I2cEeprom eeprom = new io.github.zolfrik.amija.hardware.common.I2cEeprom(nvram);
        eeprom.setWriteListener((offset, length) -> {
            try {
                java.nio.file.Files.createDirectories(nvramFile.getParent());
                java.nio.file.Files.write(nvramFile, nvram);
            } catch (IOException e) {
                System.err.println("[CD32] Cannot save the NVRAM: " + e.getMessage());
            }
        });
        agnus.installCd32(new io.github.zolfrik.amija.hardware.common.memory.ROM(ext.data()), eeprom);
        closeCdImage();
        if (config.cdImage() == null) {
            System.out.println("[CD32] No disc");
            return;
        }
        cdImage = io.github.zolfrik.amija.media.CdImage.open(Paths.get(config.cdImage()));
        agnus.akiko().insert(cdImage);
        System.out.println("[CD32] Disc: " + cdImage.name() + ", " + cdImage.tracks().size()
                + " tracks");
    }

    /**
     * Makes the machine just built a CDTV: the extended ROM ({@code cdtv.extrom.path}), the
     * battery-backed RAM kept in {@code nvram/cdtv.nvr} of the app home (32 KB, written back
     * at every byte that changes), and the disc of {@code cd.image}, if any. With {@code a570}
     * the machine is an A500 with an A570, whose bookmark memory is kept in
     * {@code nvram/a570.nvr}.
     */
    private void installCdtv(io.github.zolfrik.amija.hardware.custom.AbstractAgnus agnus, boolean a570)
            throws IOException {
        KickstartImage ext = KickstartImage.load(Paths.get(config.cdtvExtRomPath()));
        System.out.println("[ROM] CDTV extended ROM: " + ext.describe() + (a570 ? " (A570)" : ""));
        java.nio.file.Path nvramFile = AppHome.resolve(a570 ? "nvram/a570.nvr" : "nvram/cdtv.nvr");
        byte[] nvram = new byte[32768];
        if (java.nio.file.Files.isRegularFile(nvramFile)) {
            byte[] stored = java.nio.file.Files.readAllBytes(nvramFile);
            System.arraycopy(stored, 0, nvram, 0, Math.min(stored.length, nvram.length));
        }
        io.github.zolfrik.amija.hardware.custom.CdtvDmac dmac = new io.github.zolfrik.amija.hardware.custom.CdtvDmac();
        agnus.installCdtv(new io.github.zolfrik.amija.hardware.common.memory.ROM(ext.data()), dmac, nvram,
                offset -> {
                    try {
                        java.nio.file.Files.createDirectories(nvramFile.getParent());
                        java.nio.file.Files.write(nvramFile, nvram);
                    } catch (IOException e) {
                        System.err.println("[CDTV] Cannot save the battery-backed RAM: " + e.getMessage());
                    }
                });
        closeCdImage();
        if (config.cdImage() == null) {
            System.out.println("[CDTV] No disc");
            return;
        }
        cdImage = io.github.zolfrik.amija.media.CdImage.open(Paths.get(config.cdImage()));
        dmac.insert(cdImage);
        System.out.println("[CDTV] Disc: " + cdImage.name() + ", " + cdImage.tracks().size()
                + " tracks");
    }

    private void closeCdImage() {
        if (cdImage == null) return;
        try {
            cdImage.close();
        } catch (IOException e) {
            System.err.println("[CD32] " + e.getMessage());
        }
        cdImage = null;
    }

    /** Stops the current machine: clock, audio, render and input listeners. */
    private void shutdownMachine() {
        serialPort.unbind();
        closeCdImage();
        if (clock != null) {
            clock.stop();
            clock.setSampler(null);
            clock = null;
        }
        if (rewindHistory != null) {
            rewindHistory.close();
            rewindHistory = null;
        }
        if (virtualCRT != null) {
            virtualCRT.stop();
            virtualCRT = null;
        }
        if (paula != null) {
            paula.stopAudioOutput();
            paula = null;
        }
        if (agnus != null) {
            agnus.getDf0().setFloppySound(null);
            agnus.getDf1().setFloppySound(null);
            agnus.getDf2().setFloppySound(null);
            agnus.getDf3().setFloppySound(null);
            // The disks must be EJECTED, not just forgotten. ejectDisk() writes back the track
            // being written, does the final flush and closes the DiskImage, which is also the
            // only place where its shutdown hook is removed. Otherwise every machine unmounted
            // and rebuilt in the same process (ROM change, configuration change, loading an
            // incompatible state, and the game sweep that boots one instance per file) would
            // leave up to four hooks behind, each a GC root of the whole image.
            agnus.getDf0().ejectDisk();
            agnus.getDf1().ejectDisk();
            agnus.getDf2().ejectDisk();
            agnus.getDf3().ejectDisk();
        }
        closeFloppySounds();
        // Save to disk any writes to the mounted hard disks and release their files.
        for (HardFile hf : hardFiles) {
            hf.close();
        }
        hardFiles.clear();
        if (bridge != null) {
            bridge.close();
            bridge = null;
        }
        // The LED sources point at the controllers of this machine. A machine built without
        // hard disks (a CD32) never calls setupHardDisks, so they must go here, or the next
        // display keeps showing the activity of controllers that no longer exist.
        hdLedSources.clear();
        detachInputAdapters();
        stopTextTyper();
        gamePort1 = null;
        gamePort2 = null;
        keyboard = null;
        pcKeyboard = null;
        cpu = null;
        processor = null;
        eventBus = null;
        agnus = null;
        activeHardware = null;
    }

    /**
     * Takes the media just mounted on the machine: how many floppy drives are connected, the
     * hard disk images in unit order and the WHDLoad archive running. It is the yardstick
     * with which the popup tells an immediate change (the disk inside a drive that already
     * exists) from one that needs new hardware.
     */
    private ConfigDialog.DriveHardware captureDriveHardware() {
        int floppies = 0;
        for (int i = 0; i < 4; i++) {
            if (config.driveEnabled(i)) floppies++;
        }
        java.util.List<String> hds = new java.util.ArrayList<>();
        for (int u = 0; u < AmigaConfig.HD_SLOTS; u++) {
            if (config.hdDisk(u) != null) hds.add(norm(config.hdDisk(u)));
        }
        String whd = config.whdloadEnabled() ? norm(config.whdloadFile()) : "";
        String cd = config.cdMachine() && config.cdImage() != null ? norm(config.cdImage()) : "";
        return new ConfigDialog.DriveHardware(floppies, hds, whd, cd);
    }

    /**
     * Detaches the input adapters from the component and disposes of them.
     *
     * <p>Letting them go is not enough: {@code keyAdapter} holds a <b>physical poller</b> of
     * the keyboard and {@code mouseAdapter} a focus listener on the frame. Replacing them
     * without stopping them would leave a thread behind for every time they were remade,
     * and keys would be delivered twice.
     *
     * <p>Used by whoever unmounts the machine and by whoever redoes only the window
     * ({@code recreateGuestDisplay}): the guest has no machine to unmount, but has the same
     * adapters.
     */
    private void detachInputAdapters() {
        if (inputComponent != null) {
            if (mouseAdapter != null) {
                inputComponent.removeMouseListener(mouseAdapter);
                inputComponent.removeMouseMotionListener(mouseAdapter);
                mouseAdapter.dispose(); // also removes the window focus listener
            }
            if (keyAdapter != null) inputComponent.removeKeyListener(keyAdapter);
            if (joystickAdapter != null) inputComponent.removeKeyListener(joystickAdapter);
        }
        if (keyAdapter != null) keyAdapter.dispose(); // stops the shift poller
        if (joystickAdapter != null) joystickAdapter.dispose(); // removes its focus listener
        // The real joystick service (GLFW) stays alive between boots (idle): detaching the
        // ports is enough, they are reattached at the next boot.
        joystickService.setPorts(java.util.List.of());
        mouseAdapter = null;
        keyAdapter = null;
        joystickAdapter = null;
    }

    // =========================================================================
    // Validation / utilities
    // =========================================================================

    /**
     * Checks that the configured Kickstart exists and is usable on the Amiga; if not, tells
     * the user what is wrong. The check goes beyond the file's existence because the typical
     * ROM collection is full of images that are not socket Kickstarts (CDTV extended ROMs,
     * ReKick images, freezer cartridges): without this message the only symptom would be a
     * black screen. See {@link KickstartImage}.
     */
    /**
     * True if the AmiJa ROM must be mounted instead of a Kickstart: when none was chosen, or
     * when the file named is gone.
     */
    private static boolean usingBuiltinRom(String kickstartPath) {
        if (!BuiltinRom.isAvailable()) return false;
        return kickstartPath.isEmpty() || !new File(kickstartPath).isFile();
    }

    private boolean validateRom(AmigaConfig cfg) {
        // Auto mode takes its ROMs from the Kickstart folder, brought up to date first. Once a
        // folder is chosen, a ROM the machine needs and the folder lacks is an error that
        // names it: the built-in ROM is only for whoever has not chosen a folder yet.
        if (cfg.autoEnabled() && !cfg.autoKickstartDir().isEmpty()) {
            if (cfg.refreshKickstartFolder()) saveConfig();
            KickstartFolder.Role missing = cfg.autoMissingRole();
            if (missing != null) {
                error(Messages.t("error.rom.folder.missing", romName(missing),
                        cfg.autoKickstartDir()));
                return false;
            }
        }
        // A CD32 needs its extended ROM next to the Kickstart.
        if (cfg.cd32Machine() && !new File(cfg.cd32ExtRomPath()).isFile()) {
            error(Messages.t("error.rom.cd32ext.missing"));
            return false;
        }
        // A CDTV needs its extended ROM next to the Kickstart.
        if (cfg.cdtvMachine() && !new File(cfg.cdtvExtRomPath()).isFile()) {
            error(Messages.t("error.rom.cdtvext.missing"));
            return false;
        }
        String path = cfg.kickstartPath();

        // A machine whose Kickstart demands what the rest of it lacks is not built: the
        // user is told what clashes and how to resolve it.
        java.util.List<HardwareRules.Conflict> conflicts = cfg.hardwareConflicts();
        if (!conflicts.isEmpty() && (usingBuiltinRom(path) || new File(path).isFile())) {
            error(HardwareRules.describe(conflicts, cfg, true));
            return false;
        }

        // No Kickstart, or the file is gone: start anyway with the built-in ROM. The user is
        // told once, because it is not an error but a fallback they must know they are using.
        if ((path.isEmpty() || !new File(path).isFile()) && BuiltinRom.isAvailable()) {
            if (!welcomeShown) {
                welcomeShown = true;
                info(Messages.t("welcome.title"), Messages.t("welcome.builtinrom"));
            }
            System.out.println("[CONFIG] no usable Kickstart: using the built-in AmiJa ROM");
            return true;
        }

        if (path.isEmpty()) {
            // No Kickstart set: almost always the very first start. An error saying "set
            // kickstart.path" does not help someone who does not even know what a Kickstart
            // is or why the emulator has none: the first time the situation is explained in
            // full, after that a reminder of what is missing is enough.
            if (!welcomeShown) {
                welcomeShown = true;
                info(Messages.t("welcome.title"), Messages.t("welcome.rom"));
            } else if (cfg.autoEnabled()) {
                // In Auto mode the ROMs come from the Kickstart folder, still to be chosen.
                error(Messages.t("error.rom.folder.unset"));
            } else {
                error(Messages.t("error.rom.missing", AmigaConfig.FILE_NAME));
            }
            return false;
        }
        if (!new File(path).isFile()) {
            error(Messages.t("error.rom.notfound", path));
            return false;
        }
        try {
            KickstartImage image = KickstartImage.load(Paths.get(path));
            switch (image.compatibility()) {
                case EXTENDED_ROM:
                    error(Messages.t("error.rom.extended", path));
                    return false;
                case RELOCATED:
                    error(Messages.t("error.rom.relocated", path,
                            String.format("$%06X", image.resetPc())));
                    return false;
                case NOT_A_KICKSTART:
                    error(Messages.t("error.rom.invalid", path,
                            image.incompatibilityReason()));
                    return false;
                default:
                    break;
            }
        } catch (IOException e) {
            error(Messages.t("error.rom.invalid", path, String.valueOf(e.getMessage())));
            return false;
        }
        return true;
    }

    /** What a ROM role is, for the user ("Kickstart 1.3 (34.5)"). */
    static String romName(KickstartFolder.Role role) {
        return Messages.t("rom.role." + role.name().toLowerCase(java.util.Locale.ROOT));
    }

    private void error(String message) {
        System.err.println("[CONFIG] " + message.replace('\n', ' '));
        if (frame != null) {
            JOptionPane.showMessageDialog(frame, message, Messages.t("error.title"), JOptionPane.ERROR_MESSAGE);
        }
    }

    /**
     * On-screen information message. Unlike {@link #error} the text goes through HTML, which
     * wraps by itself within a fixed width: these messages are discursive and in a JLabel
     * would stay on a single line as wide as the screen.
     */
    private void info(String title, String message) {
        System.out.println("[CONFIG] " + message.replace('\n', ' '));
        if (frame != null) {
            String html = "<html><body style='width: 420px'>"
                    + message.replace("\n", "<br>") + "</body></html>";
            JOptionPane.showMessageDialog(frame, html, title, JOptionPane.INFORMATION_MESSAGE);
        }
    }
}
