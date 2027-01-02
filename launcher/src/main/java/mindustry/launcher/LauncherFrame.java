package mindustry.launcher;

import mindustry.launcher.LauncherTheme.*;

import javax.imageio.*;
import javax.swing.*;
import javax.swing.border.*;
import javax.swing.event.*;
import java.awt.*;
import java.awt.event.*;
import java.awt.geom.*;
import java.awt.image.*;
import java.io.*;
import java.nio.file.*;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.*;

/**
 * Modern dark-industrial Swing launcher window for MindustryS.
 * Frameless custom chrome with a focused Launch Home view and a separate Settings view.
 */
public final class LauncherFrame extends JFrame{
    private static final String VIEW_HOME = "home";
    private static final String VIEW_SETTINGS = "settings";
    private static final int WINDOW_WIDTH = 596;

    private final LauncherConfig config;
    private final Path dataDir;
    private final Path configFile;
    private final Path launcherDir;
    private final boolean localTestMode;

    private BufferedImage brandIcon;
    private BufferedImage heroIconMip;
    private boolean showingSettings = false;

    private final CardLayout viewCards = new CardLayout();
    private final JPanel viewHost = new JPanel(viewCards);

    // Header controls
    private final ModernButton langToggleBtn = new ModernButton(LauncherI18n.shortBadge(LauncherI18n.getLanguage()), ModernButton.Style.SECONDARY);
    private final ModernButton settingsToggleBtn = new ModernButton(LauncherI18n.tr("header.settings"), ModernButton.Style.SECONDARY);
    private JLabel headerSubtitleLabel;
    private JLabel homeModeSectionLabel;
    private JLabel settingsPathsSectionLabel;
    private JLabel settingsBehaviorSectionLabel;
    private JLabel steamFieldLabel;
    private JLabel localJarFieldLabel;
    private JLabel githubFieldLabel;
    private ModernButton browseSteamBtn;
    private ModernButton browseJarBtn;
    private String versionBadgeText = "";

    // Home view controls
    private final ModeCard steamModeCard = new ModeCard(LauncherI18n.tr("mode.steam.title"), LauncherI18n.tr("mode.steam.subtitle"), true);
    private final ModeCard standaloneModeCard = new ModeCard(LauncherI18n.tr("mode.standalone.title"), LauncherI18n.tr("mode.standalone.subtitle"), false);
    private final TelemetryPill buildPill = new TelemetryPill(LauncherI18n.tr("pill.build"));
    private final TelemetryPill cpuPill = new TelemetryPill(LauncherI18n.tr("pill.cpu"));
    private final TelemetryPill runtimePill = new TelemetryPill(LauncherI18n.tr("pill.runtime"));
    private final JComponent statusDot = new JComponent(){
        {
            setPreferredSize(new Dimension(14, 16));
        }

        @Override
        protected void paintComponent(Graphics g){
            Graphics2D g2 = (Graphics2D)g.create();
            LauncherTheme.applyHints(g2);
            g2.setColor(statusDotColor);
            g2.fill(new Ellipse2D.Float(1f, (getHeight() - 6.5f) / 2f, 6.5f, 6.5f));
            g2.dispose();
        }
    };
    private Color statusDotColor = LauncherTheme.GOLD;
    private final JLabel statusLabel = new JLabel(LauncherI18n.tr("status.init"));
    private final JLabel progressPctLabel = new JLabel("");
    private final ModernProgressBar progressBar = new ModernProgressBar();
    private final ModernButton checkUpdateBtn = new ModernButton(LauncherI18n.tr("btn.checkupdates"), ModernButton.Style.SECONDARY);
    private volatile boolean updateAvailable = false;
    private volatile String availableUpdateTag = "";
    private final ModernButton cancelHandoffBtn = new ModernButton(LauncherI18n.tr("btn.cancelhandoff"), ModernButton.Style.DANGER);
    private final ModernButton launchBtn = new ModernButton(LauncherI18n.tr("btn.launch"), ModernButton.Style.PRIMARY);

    // Settings view controls
    private final ModernTextField steamDirField = new ModernTextField();
    private final ModernTextField localJarField = new ModernTextField();
    private final ModernTextField githubRepoField = new ModernTextField();
    private final JLabel steamInfoLabel = new JLabel(" ");
    private final JLabel localJarInfoLabel = new JLabel(" ");
    private final ToggleRow pCoreToggle = new ToggleRow(
        LauncherI18n.tr("toggle.pcore.title"),
        LauncherI18n.tr("toggle.pcore.sub.default"),
        LauncherTheme.MUTED
    );
    private final ToggleRow autoLaunchToggle = new ToggleRow(
        LauncherI18n.tr("toggle.autolaunch.title"),
        LauncherI18n.tr("toggle.autolaunch.sub"),
        LauncherTheme.MUTED
    );
    private final ToggleRow useSteamSavesToggle = new ToggleRow(
        LauncherI18n.tr("toggle.steamsaves.title"),
        LauncherI18n.tr("toggle.steamsaves.sub"),
        LauncherTheme.AMBER
    );
    private final ModernButton settingsBackBtn = new ModernButton(LauncherI18n.tr("header.back"), ModernButton.Style.GHOST);
    private final ModernButton saveBtn = new ModernButton(LauncherI18n.tr("btn.save"), ModernButton.Style.SECONDARY);
    private final ModernButton saveAndLaunchBtn = new ModernButton(LauncherI18n.tr("btn.saveandlaunch"), ModernButton.Style.PRIMARY);

    private final AtomicBoolean cancelAutoLaunch = new AtomicBoolean(false);
    private final AtomicBoolean handoffCancelled = new AtomicBoolean(false);
    private volatile SteamHandoffManager.HandoffSession activeHandoff;
    private volatile boolean busy = false;
    private volatile boolean skipSelfUpdateOnce = false;

    public void setSkipSelfUpdateOnce(boolean skip){
        this.skipSelfUpdateOnce = skip;
    }

    public LauncherFrame(LauncherConfig config, Path dataDir, Path configFile, Path launcherDir, boolean showSettingsImmediately){
        this(config, dataDir, configFile, launcherDir, showSettingsImmediately, false);
    }

    public LauncherFrame(LauncherConfig config, Path dataDir, Path configFile, Path launcherDir, boolean showSettingsImmediately, boolean localTestMode){
        super(localTestMode ? LauncherI18n.tr("window.title.local") : LauncherI18n.tr("window.title"));
        this.config = config;
        this.dataDir = dataDir;
        this.configFile = configFile;
        this.launcherDir = launcherDir;
        this.localTestMode = localTestMode;
        LauncherI18n.applyConfigLanguage(config != null ? config.language : "");

        setUndecorated(true);
        setDefaultCloseOperation(WindowConstants.EXIT_ON_CLOSE);
        setResizable(false);
        setBackground(LauncherTheme.BG);
        applyWindowIcon();

        addWindowListener(new WindowAdapter(){
            @Override
            public void windowClosing(WindowEvent e){
                cleanupOnExit();
            }
        });

        buildUi();
        populateFromConfig();
        // Always open on the clean Launch Home view unless explicitly toggled to Settings;
        // on firstRun / --config we stay on Home (showing mode cards & Launch button) rather than
        // dropping the user into a wall of raw path fields, while still letting them click Settings anytime.
        showSettingsView(false);
        if(showSettingsImmediately){
            progressBar.setIndeterminate(false);
            progressBar.setValue(0);
        }
        pack();
        setLocationRelativeTo(null);
    }

    private void cleanupOnExit(){
        progressBar.stopAnimation();
        handoffCancelled.set(true);
        SteamHandoffManager.HandoffSession session = activeHandoff;
        if(session != null){
            session.restoreVanillaNow();
        }
    }

    private void applyWindowIcon(){
        try(InputStream in = LauncherFrame.class.getResourceAsStream("/icon.png")){
            if(in == null) return;
            BufferedImage base = ImageIO.read(in);
            if(base == null) return;
            this.brandIcon = base;
            this.heroIconMip = progressiveDownscale(base, 92);
            int[] sizes = {16, 32, 48, 64, 128, 256};
            List<Image> icons = new ArrayList<Image>(sizes.length);
            for(int s : sizes){
                if(s == base.getWidth() && s == base.getHeight()){
                    icons.add(base);
                }else{
                    icons.add(progressiveDownscale(base, s));
                }
            }
            setIconImages(icons);
        }catch(Throwable ignored){
        }
    }

    private static BufferedImage progressiveDownscale(BufferedImage src, int targetSize){
        BufferedImage current = src;
        int curW = current.getWidth();
        int curH = current.getHeight();
        while(curW / 2 >= targetSize && curH / 2 >= targetSize){
            int nextW = Math.max(targetSize, curW / 2);
            int nextH = Math.max(targetSize, curH / 2);
            BufferedImage step = new BufferedImage(nextW, nextH, BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = step.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.drawImage(current, 0, 0, nextW, nextH, null);
            g.dispose();
            current = step;
            curW = nextW;
            curH = nextH;
        }
        if(curW == targetSize && curH == targetSize){
            return current;
        }
        BufferedImage out = new BufferedImage(targetSize, targetSize, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = out.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.drawImage(current, 0, 0, targetSize, targetSize, null);
        g.dispose();
        return out;
    }

    private void buildUi(){
        JPanel frameRoot = new JPanel(new BorderLayout()){
            @Override
            protected void paintComponent(Graphics g){
                Graphics2D g2 = (Graphics2D)g.create();
                g2.setColor(LauncherTheme.BG);
                g2.fillRect(0, 0, getWidth(), getHeight());
                g2.dispose();
            }

            @Override
            protected void paintBorder(Graphics g){
                Graphics2D g2 = (Graphics2D)g.create();
                g2.setColor(LauncherTheme.WINDOW_BORDER);
                g2.drawRect(0, 0, getWidth() - 1, getHeight() - 1);
                g2.dispose();
            }
        };
        frameRoot.setOpaque(false);

        JPanel heroHeader = buildHeroHeader();
        viewHost.setOpaque(false);
        viewHost.add(buildHomeView(), VIEW_HOME);
        viewHost.add(buildSettingsView(), VIEW_SETTINGS);

        frameRoot.add(heroHeader, BorderLayout.NORTH);
        frameRoot.add(viewHost, BorderLayout.CENTER);
        setContentPane(frameRoot);
    }

    private JPanel buildHeroHeader(){
        JPanel header = new JPanel(new BorderLayout()){
            @Override
            protected void paintComponent(Graphics g){
                Graphics2D g2 = (Graphics2D)g.create();
                LauncherTheme.applyHints(g2);
                int w = getWidth();
                int h = getHeight();

                // Gradient obsidian backdrop
                g2.setPaint(new GradientPaint(0, 0, LauncherTheme.HEADER_TOP, 0, h, LauncherTheme.HEADER_BOTTOM));
                g2.fillRect(0, 0, w, h);

                // Subtle diagonal machined blueprint lines
                g2.setColor(new Color(255, 255, 255, 6));
                g2.setStroke(new BasicStroke(1f));
                for(int x = -h; x < w + h; x += 22){
                    g2.drawLine(x, h, x + h, 0);
                }

                // Soft Surge Gold radial glow behind emblem
                g2.setPaint(new RadialGradientPaint(
                    new Point2D.Float(42f, h * 0.52f),
                    135f,
                    new float[]{0f, 1f},
                    new Color[]{new Color(255, 211, 127, 42), new Color(255, 211, 127, 0)}
                ));
                g2.fillRect(0, 0, w, h);

                // Crisp 2px top Surge Gold highlight hairline + bottom divider
                g2.setPaint(new GradientPaint(0, 0, LauncherTheme.GOLD, w * 0.65f, 0, new Color(255, 211, 127, 24)));
                g2.fillRect(0, 0, w, 2);

                g2.setColor(LauncherTheme.BORDER);
                g2.drawLine(0, h - 1, w, h - 1);
                g2.dispose();
            }
        };
        header.setOpaque(false);
        header.setPreferredSize(new Dimension(WINDOW_WIDTH, 84));
        header.setBorder(new EmptyBorder(12, 18, 12, 12));

        // Drag window from anywhere in the hero header
        final Point dragOffset = new Point();
        header.addMouseListener(new MouseAdapter(){
            @Override
            public void mousePressed(MouseEvent e){
                dragOffset.setLocation(e.getX(), e.getY());
            }
        });
        header.addMouseMotionListener(new MouseMotionAdapter(){
            @Override
            public void mouseDragged(MouseEvent e){
                Point loc = getLocation();
                setLocation(loc.x + e.getX() - dragOffset.x, loc.y + e.getY() - dragOffset.y);
            }
        });

        // Left: Icon + MindustryS wordmark + subtitle
        JPanel brandPanel = new JPanel(new BorderLayout(12, 0));
        brandPanel.setOpaque(false);

        JComponent iconCanvas = new JComponent(){
            @Override
            protected void paintComponent(Graphics g){
                Graphics2D g2 = (Graphics2D)g.create();
                LauncherTheme.applyHints(g2);
                int s = 46;
                BufferedImage iconToDraw = heroIconMip != null ? heroIconMip : brandIcon;
                if(iconToDraw != null){
                    g2.drawImage(iconToDraw, 0, 2, s, s, null);
                }else{
                    g2.setColor(LauncherTheme.GOLD);
                    g2.fill(new RoundRectangle2D.Float(2, 4, s - 4, s - 4, 12, 12));
                    g2.setColor(LauncherTheme.GOLD_TEXT_DARK);
                    g2.setFont(LauncherTheme.font(Font.BOLD, 24f));
                    g2.drawString("S", 16, 35);
                }
                g2.dispose();
            }
        };
        iconCanvas.setPreferredSize(new Dimension(48, 52));
        brandPanel.add(iconCanvas, BorderLayout.WEST);

        JPanel titleStack = new JPanel();
        titleStack.setOpaque(false);
        titleStack.setLayout(new BoxLayout(titleStack, BoxLayout.Y_AXIS));

        JPanel wordmarkRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        wordmarkRow.setOpaque(false);
        wordmarkRow.setAlignmentX(Component.LEFT_ALIGNMENT);

        JLabel wordMain = new JLabel("Mindustry");
        wordMain.setFont(LauncherTheme.font(Font.BOLD, 21f));
        wordMain.setForeground(LauncherTheme.FG);
        wordmarkRow.add(wordMain);

        JLabel wordS = new JLabel("S");
        wordS.setFont(LauncherTheme.font(Font.BOLD, 21f));
        wordS.setForeground(LauncherTheme.GOLD);
        wordmarkRow.add(wordS);

        wordmarkRow.add(Box.createHorizontalStrut(9));
        versionBadgeText = localTestMode ? LauncherI18n.tr("header.badge.local") : LauncherI18n.tr("header.badge.release");
        wordmarkRow.add(createVersionBadge());

        headerSubtitleLabel = new JLabel(localTestMode
            ? LauncherI18n.tr("header.subtitle.local")
            : LauncherI18n.tr("header.subtitle.release"));
        headerSubtitleLabel.setFont(LauncherTheme.font(Font.PLAIN, 11f));
        headerSubtitleLabel.setForeground(LauncherTheme.MUTED);
        headerSubtitleLabel.setAlignmentX(Component.LEFT_ALIGNMENT);
        headerSubtitleLabel.setMaximumSize(new Dimension(Integer.MAX_VALUE, 22));
        headerSubtitleLabel.setBorder(new EmptyBorder(3, 1, 0, 0));

        titleStack.add(Box.createVerticalStrut(3));
        titleStack.add(wordmarkRow);
        titleStack.add(headerSubtitleLabel);
        brandPanel.add(titleStack, BorderLayout.CENTER);

        // Right: Language toggle + Settings toggle + Minimize + Close
        JPanel rightControls = new JPanel(new FlowLayout(FlowLayout.RIGHT, 5, 0));
        rightControls.setOpaque(false);

        langToggleBtn.setBorder(new EmptyBorder(6, 9, 6, 9));
        langToggleBtn.setRadius(8);
        langToggleBtn.setToolTipText(LauncherI18n.tr("header.lang.tip"));
        langToggleBtn.addActionListener(e -> cycleLanguage());

        settingsToggleBtn.setBorder(new EmptyBorder(6, 11, 6, 11));
        settingsToggleBtn.setRadius(8);
        settingsToggleBtn.addActionListener(e -> {
            cancelAutoLaunch.set(true);
            if(showingSettings){
                saveUiToConfig(false);
                refreshAllStatus();
                showSettingsView(false);
            }else{
                showSettingsView(true);
                setStatus(LauncherI18n.tr("status.settings.hint"), LauncherTheme.GOLD);
            }
        });

        WindowControlButton minBtn = new WindowControlButton(false);
        minBtn.addActionListener(e -> setState(Frame.ICONIFIED));

        WindowControlButton closeBtn = new WindowControlButton(true);
        closeBtn.addActionListener(e -> {
            cleanupOnExit();
            dispose();
            System.exit(0);
        });

        rightControls.add(langToggleBtn);
        rightControls.add(settingsToggleBtn);
        rightControls.add(Box.createHorizontalStrut(3));
        rightControls.add(minBtn);
        rightControls.add(closeBtn);

        JPanel rightAlignTop = new JPanel(new BorderLayout());
        rightAlignTop.setOpaque(false);
        rightAlignTop.add(rightControls, BorderLayout.NORTH);

        header.add(brandPanel, BorderLayout.CENTER);
        header.add(rightAlignTop, BorderLayout.EAST);
        return header;
    }

    private JComponent createVersionBadge(){
        JComponent pill = new JComponent(){
            @Override
            public Dimension getPreferredSize(){
                Font f = LauncherTheme.font(Font.BOLD, 9.8f);
                FontMetrics fm = getFontMetrics(f);
                return new Dimension(fm.stringWidth(versionBadgeText) + 14, 19);
            }

            @Override
            protected void paintComponent(Graphics g){
                Graphics2D g2 = (Graphics2D)g.create();
                LauncherTheme.applyHints(g2);
                int w = getWidth();
                int h = getHeight();
                Shape rr = new RoundRectangle2D.Float(0.5f, 0.5f, w - 1f, h - 1f, 9, 9);
                g2.setColor(new Color(255, 211, 127, 26));
                g2.fill(rr);
                g2.setColor(new Color(255, 211, 127, 105));
                g2.draw(rr);
                g2.setFont(LauncherTheme.font(Font.BOLD, 9.8f));
                g2.setColor(LauncherTheme.GOLD);
                FontMetrics fm = g2.getFontMetrics();
                int tx = (w - fm.stringWidth(versionBadgeText)) / 2;
                int ty = (h - fm.getHeight()) / 2 + fm.getAscent();
                g2.drawString(versionBadgeText, tx, ty);
                g2.dispose();
            }
        };
        pill.setOpaque(false);
        return pill;
    }

    private void cycleLanguage(){
        if(busy) return;
        cancelAutoLaunch.set(true);
        String next = LauncherI18n.nextLanguage(LauncherI18n.getLanguage());
        LauncherI18n.setLanguage(next);
        config.language = next;
        try{
            config.save(configFile);
        }catch(IOException ignored){
        }
        applyLocalizedTexts();
    }

    private void applyLocalizedTexts(){
        setTitle(localTestMode ? LauncherI18n.tr("window.title.local") : LauncherI18n.tr("window.title"));
        versionBadgeText = localTestMode ? LauncherI18n.tr("header.badge.local") : LauncherI18n.tr("header.badge.release");
        if(headerSubtitleLabel != null){
            headerSubtitleLabel.setFont(LauncherTheme.font(Font.PLAIN, 11f));
            headerSubtitleLabel.setText(localTestMode ? LauncherI18n.tr("header.subtitle.local") : LauncherI18n.tr("header.subtitle.release"));
        }
        langToggleBtn.setText(LauncherI18n.shortBadge(LauncherI18n.getLanguage()));
        langToggleBtn.setToolTipText(LauncherI18n.tr("header.lang.tip"));
        langToggleBtn.refreshFont();

        settingsToggleBtn.setText(showingSettings ? LauncherI18n.tr("header.back") : LauncherI18n.tr("header.settings"));
        settingsToggleBtn.refreshFont();

        if(homeModeSectionLabel != null){
            homeModeSectionLabel.setFont(LauncherTheme.font(Font.BOLD, 10.2f));
            homeModeSectionLabel.setText(LauncherI18n.tr("home.section.mode"));
        }
        steamModeCard.setTexts(LauncherI18n.tr("mode.steam.title"), LauncherI18n.tr("mode.steam.subtitle"));
        standaloneModeCard.setTexts(LauncherI18n.tr("mode.standalone.title"), LauncherI18n.tr("mode.standalone.subtitle"));
        buildPill.setLabel(LauncherI18n.tr("pill.build"));
        cpuPill.setLabel(LauncherI18n.tr("pill.cpu"));
        runtimePill.setLabel(LauncherI18n.tr("pill.runtime"));

        statusLabel.setFont(LauncherTheme.font(Font.PLAIN, 12f));
        if(!busy){
            setStatus(showingSettings
                ? LauncherI18n.tr("status.settings.hint")
                : (localTestMode ? LauncherI18n.tr("status.ready.local") : LauncherI18n.tr("status.ready.home")),
                LauncherTheme.GOLD);
        }

        if(updateAvailable){
            checkUpdateBtn.setText(availableUpdateTag.isEmpty()
                ? LauncherI18n.tr("btn.installupdate")
                : LauncherI18n.trf("btn.updateto", availableUpdateTag));
        }else{
            checkUpdateBtn.setText(LauncherI18n.tr("btn.checkupdates"));
        }
        checkUpdateBtn.refreshFont();

        cancelHandoffBtn.setText(LauncherI18n.tr("btn.cancelhandoff"));
        cancelHandoffBtn.refreshFont();
        launchBtn.setText(localTestMode ? LauncherI18n.tr("btn.launch.local") : LauncherI18n.tr("btn.launch"));
        launchBtn.refreshFont();

        if(settingsPathsSectionLabel != null){
            settingsPathsSectionLabel.setFont(LauncherTheme.font(Font.BOLD, 10.2f));
            settingsPathsSectionLabel.setText(LauncherI18n.tr("settings.section.paths"));
        }
        if(settingsBehaviorSectionLabel != null){
            settingsBehaviorSectionLabel.setFont(LauncherTheme.font(Font.BOLD, 10.2f));
            settingsBehaviorSectionLabel.setText(LauncherI18n.tr("settings.section.behavior"));
        }
        if(steamFieldLabel != null){
            steamFieldLabel.setFont(LauncherTheme.font(Font.BOLD, 11.8f));
            steamFieldLabel.setText(LauncherI18n.tr("settings.field.steam"));
        }
        if(localJarFieldLabel != null){
            localJarFieldLabel.setFont(LauncherTheme.font(Font.BOLD, 11.8f));
            localJarFieldLabel.setText(localTestMode ? LauncherI18n.tr("settings.field.localjar.auto") : LauncherI18n.tr("settings.field.localjar"));
        }
        if(githubFieldLabel != null){
            githubFieldLabel.setFont(LauncherTheme.font(Font.BOLD, 11.8f));
            githubFieldLabel.setText(LauncherI18n.tr("settings.field.github"));
        }
        if(browseSteamBtn != null){
            browseSteamBtn.setText(LauncherI18n.tr("btn.browse"));
            browseSteamBtn.refreshFont();
        }
        if(browseJarBtn != null){
            browseJarBtn.setText(LauncherI18n.tr("btn.browse"));
            browseJarBtn.refreshFont();
        }
        steamInfoLabel.setFont(LauncherTheme.font(Font.PLAIN, 10.8f));
        localJarInfoLabel.setFont(LauncherTheme.font(Font.PLAIN, 10.8f));

        pCoreToggle.setTitleText(LauncherI18n.tr("toggle.pcore.title"));
        autoLaunchToggle.setTitleText(localTestMode ? LauncherI18n.tr("toggle.autolaunch.title.local") : LauncherI18n.tr("toggle.autolaunch.title"));
        autoLaunchToggle.setSubtitleText(LauncherI18n.tr("toggle.autolaunch.sub"), LauncherTheme.MUTED);
        useSteamSavesToggle.setTitleText(LauncherI18n.tr("toggle.steamsaves.title"));
        useSteamSavesToggle.setSubtitleText(LauncherI18n.tr("toggle.steamsaves.sub"), LauncherTheme.AMBER);

        settingsBackBtn.setText(LauncherI18n.tr("header.back"));
        settingsBackBtn.refreshFont();
        saveBtn.setText(LauncherI18n.tr("btn.save"));
        saveBtn.refreshFont();
        saveAndLaunchBtn.setText(LauncherI18n.tr("btn.saveandlaunch"));
        saveAndLaunchBtn.refreshFont();

        refreshAllStatus();
        revalidate();
        repaint();
    }

    private JPanel buildHomeView(){
        JPanel home = new JPanel();
        home.setOpaque(false);
        home.setLayout(new BoxLayout(home, BoxLayout.Y_AXIS));
        home.setBorder(new EmptyBorder(16, 18, 18, 18));

        // Section label
        homeModeSectionLabel = sectionLabel(LauncherI18n.tr("home.section.mode"));
        home.add(homeModeSectionLabel);
        home.add(Box.createVerticalStrut(8));

        // Mode cards row
        JPanel modesRow = new JPanel(new GridLayout(1, 2, 12, 0));
        modesRow.setOpaque(false);
        modesRow.setMaximumSize(new Dimension(WINDOW_WIDTH - 36, 94));
        modesRow.setAlignmentX(Component.LEFT_ALIGNMENT);

        steamModeCard.setOnSelect(() -> selectMode(true));
        standaloneModeCard.setOnSelect(() -> selectMode(false));

        modesRow.add(steamModeCard);
        modesRow.add(standaloneModeCard);
        home.add(modesRow);
        home.add(Box.createVerticalStrut(14));

        // Telemetry row
        JPanel telemetryRow = new JPanel(new GridLayout(1, 3, 10, 0));
        telemetryRow.setOpaque(false);
        telemetryRow.setMaximumSize(new Dimension(WINDOW_WIDTH - 36, 46));
        telemetryRow.setAlignmentX(Component.LEFT_ALIGNMENT);
        telemetryRow.add(buildPill);
        telemetryRow.add(cpuPill);
        telemetryRow.add(runtimePill);
        home.add(telemetryRow);
        home.add(Box.createVerticalStrut(16));

        // Status + progress card
        CardPanel statusCard = new CardPanel(new BorderLayout(0, 8), 11);
        statusCard.setBorder(new EmptyBorder(11, 13, 12, 13));
        statusCard.setMaximumSize(new Dimension(WINDOW_WIDTH - 36, 56));
        statusCard.setAlignmentX(Component.LEFT_ALIGNMENT);

        JPanel statusTop = new JPanel(new BorderLayout(8, 0));
        statusTop.setOpaque(false);

        JPanel statusLeft = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        statusLeft.setOpaque(false);

        statusLabel.setFont(LauncherTheme.font(Font.PLAIN, 12f));
        statusLabel.setForeground(LauncherTheme.FG);
        statusLeft.add(statusDot);
        statusLeft.add(statusLabel);

        progressPctLabel.setFont(LauncherTheme.font(Font.BOLD, 11f));
        progressPctLabel.setForeground(LauncherTheme.GOLD);

        statusTop.add(statusLeft, BorderLayout.CENTER);
        statusTop.add(progressPctLabel, BorderLayout.EAST);

        statusCard.add(statusTop, BorderLayout.NORTH);
        statusCard.add(progressBar, BorderLayout.SOUTH);
        home.add(statusCard);
        home.add(Box.createVerticalStrut(16));

        // Action footer
        JPanel footer = new JPanel(new BorderLayout());
        footer.setOpaque(false);
        footer.setMaximumSize(new Dimension(WINDOW_WIDTH - 36, 44));
        footer.setAlignmentX(Component.LEFT_ALIGNMENT);

        JPanel leftActions = new JPanel();
        leftActions.setOpaque(false);
        leftActions.setLayout(new BoxLayout(leftActions, BoxLayout.X_AXIS));

        checkUpdateBtn.addActionListener(e -> {
            if(updateAvailable){
                runAction(false);
            }else{
                startBackgroundUpdateCheck(true);
            }
        });
        cancelHandoffBtn.addActionListener(e -> {
            handoffCancelled.set(true);
            cancelHandoffBtn.setEnabled(false);
            setStatus(LauncherI18n.tr("status.cancelling.steam"), LauncherTheme.AMBER);
        });
        cancelHandoffBtn.setVisible(false);

        if(!localTestMode){
            leftActions.add(checkUpdateBtn);
            leftActions.add(Box.createHorizontalStrut(8));
        }
        leftActions.add(cancelHandoffBtn);

        if(localTestMode){
            launchBtn.setText(LauncherI18n.tr("btn.launch.local"));
        }
        launchBtn.setShowPlayGlyph(true);
        launchBtn.addActionListener(e -> runAction(true));

        footer.add(leftActions, BorderLayout.WEST);
        footer.add(launchBtn, BorderLayout.EAST);
        home.add(footer);

        return home;
    }

    private JPanel buildSettingsView(){
        JPanel settings = new JPanel();
        settings.setOpaque(false);
        settings.setLayout(new BoxLayout(settings, BoxLayout.Y_AXIS));
        settings.setBorder(new EmptyBorder(14, 18, 16, 18));

        // Card 1: Paths & Updates
        settingsPathsSectionLabel = sectionLabel(LauncherI18n.tr("settings.section.paths"));
        settings.add(settingsPathsSectionLabel);
        settings.add(Box.createVerticalStrut(7));

        CardPanel pathsCard = new CardPanel(new GridBagLayout(), 11);
        pathsCard.setBorder(new EmptyBorder(12, 14, 12, 14));
        pathsCard.setAlignmentX(Component.LEFT_ALIGNMENT);

        GridBagConstraints gbc = new GridBagConstraints();
        gbc.insets = new Insets(3, 0, 3, 6);
        gbc.fill = GridBagConstraints.HORIZONTAL;
        gbc.anchor = GridBagConstraints.WEST;

        int row = 0;

        browseSteamBtn = new ModernButton(LauncherI18n.tr("btn.browse"), ModernButton.Style.SECONDARY);
        browseSteamBtn.setBorder(new EmptyBorder(7, 12, 7, 12));
        browseSteamBtn.addActionListener(e -> {
            chooseDirectory(steamDirField, LauncherI18n.tr("settings.choose.steam"));
            refreshAllStatus();
        });
        steamFieldLabel = addSettingsFieldRow(pathsCard, gbc, row++, LauncherI18n.tr("settings.field.steam"), steamDirField, browseSteamBtn);

        steamInfoLabel.setFont(LauncherTheme.font(Font.PLAIN, 10.8f));
        gbc.gridx = 1;
        gbc.gridy = row++;
        gbc.gridwidth = 2;
        gbc.weightx = 1.0;
        gbc.insets = new Insets(0, 2, 6, 0);
        pathsCard.add(steamInfoLabel, gbc);

        gbc.insets = new Insets(3, 0, 3, 6);
        browseJarBtn = new ModernButton(LauncherI18n.tr("btn.browse"), ModernButton.Style.SECONDARY);
        browseJarBtn.setBorder(new EmptyBorder(7, 12, 7, 12));
        browseJarBtn.addActionListener(e -> {
            chooseJarFile(localJarField);
            refreshAllStatus();
        });
        localJarFieldLabel = addSettingsFieldRow(pathsCard, gbc, row++, localTestMode ? LauncherI18n.tr("settings.field.localjar.auto") : LauncherI18n.tr("settings.field.localjar"), localJarField, browseJarBtn);

        localJarInfoLabel.setFont(LauncherTheme.font(Font.PLAIN, 10.8f));
        gbc.gridx = 1;
        gbc.gridy = row++;
        gbc.gridwidth = 2;
        gbc.weightx = 1.0;
        gbc.insets = new Insets(0, 2, localTestMode ? 2 : 6, 0);
        pathsCard.add(localJarInfoLabel, gbc);

        if(!localTestMode){
            gbc.insets = new Insets(3, 0, 3, 6);
            githubFieldLabel = addSettingsFieldRow(pathsCard, gbc, row++, LauncherI18n.tr("settings.field.github"), githubRepoField, null);
        }

        // Live hint refresh while typing paths
        DocumentListener pathWatcher = new DocumentListener(){
            @Override public void insertUpdate(DocumentEvent e){ refreshPathHints(); }
            @Override public void removeUpdate(DocumentEvent e){ refreshPathHints(); }
            @Override public void changedUpdate(DocumentEvent e){ refreshPathHints(); }
        };
        steamDirField.getDocument().addDocumentListener(pathWatcher);
        localJarField.getDocument().addDocumentListener(pathWatcher);

        settings.add(pathsCard);
        settings.add(Box.createVerticalStrut(12));

        // Card 2: Performance & Behavior
        settingsBehaviorSectionLabel = sectionLabel(LauncherI18n.tr("settings.section.behavior"));
        settings.add(settingsBehaviorSectionLabel);
        settings.add(Box.createVerticalStrut(7));

        CardPanel behaviorCard = new CardPanel(new BorderLayout(), 11);
        behaviorCard.setBorder(new EmptyBorder(10, 14, 10, 14));
        behaviorCard.setAlignmentX(Component.LEFT_ALIGNMENT);

        JPanel togglesStack = new JPanel();
        togglesStack.setOpaque(false);
        togglesStack.setLayout(new BoxLayout(togglesStack, BoxLayout.Y_AXIS));

        if(localTestMode){
            autoLaunchToggle.setTitleText(LauncherI18n.tr("toggle.autolaunch.title.local"));
            saveAndLaunchBtn.setText(LauncherI18n.tr("btn.saveandlaunch"));
        }

        togglesStack.add(pCoreToggle);
        togglesStack.add(dividerLine());
        togglesStack.add(autoLaunchToggle);
        togglesStack.add(dividerLine());
        togglesStack.add(useSteamSavesToggle);

        behaviorCard.add(togglesStack, BorderLayout.CENTER);
        settings.add(behaviorCard);
        settings.add(Box.createVerticalStrut(14));

        // Footer
        JPanel footer = new JPanel(new BorderLayout());
        footer.setOpaque(false);
        footer.setAlignmentX(Component.LEFT_ALIGNMENT);

        settingsBackBtn.setButtonStyle(ModernButton.Style.SECONDARY);
        settingsBackBtn.setText(LauncherI18n.tr("header.back"));
        settingsBackBtn.addActionListener(e -> {
            populateFromConfig();
            showSettingsView(false);
        });

        saveBtn.addActionListener(e -> {
            saveUiToConfig(false);
            refreshAllStatus();
            showSettingsView(false);
            setStatus(LauncherI18n.tr("status.settings.saved"), LauncherTheme.GREEN);
            if(!localTestMode){
                startBackgroundUpdateCheck(false);
            }
        });

        saveAndLaunchBtn.setShowPlayGlyph(true);
        saveAndLaunchBtn.addActionListener(e -> {
            saveUiToConfig(true);
            refreshAllStatus();
            showSettingsView(false);
            runAction(true);
        });

        JPanel rightBtns = new JPanel();
        rightBtns.setOpaque(false);
        rightBtns.setLayout(new BoxLayout(rightBtns, BoxLayout.X_AXIS));
        rightBtns.add(saveBtn);
        rightBtns.add(Box.createHorizontalStrut(8));
        rightBtns.add(saveAndLaunchBtn);

        footer.add(settingsBackBtn, BorderLayout.WEST);
        footer.add(rightBtns, BorderLayout.EAST);
        settings.add(footer);

        return settings;
    }

    private static JLabel sectionLabel(String text){
        JLabel label = new JLabel(text);
        label.setFont(LauncherTheme.font(Font.BOLD, 10.2f));
        label.setForeground(LauncherTheme.SUBTLE);
        label.setAlignmentX(Component.LEFT_ALIGNMENT);
        return label;
    }

    private static JComponent dividerLine(){
        JComponent line = new JComponent(){
            @Override
            public Dimension getPreferredSize(){
                return new Dimension(10, 9);
            }

            @Override
            public Dimension getMaximumSize(){
                return new Dimension(Integer.MAX_VALUE, 9);
            }

            @Override
            protected void paintComponent(Graphics g){
                g.setColor(new Color(34, 42, 58));
                g.drawLine(0, 4, getWidth(), 4);
            }
        };
        line.setOpaque(false);
        return line;
    }

    private static JLabel addSettingsFieldRow(JPanel panel, GridBagConstraints gbc, int row, String labelText, JComponent field, JButton extraBtn){
        JLabel label = new JLabel(labelText);
        label.setFont(LauncherTheme.font(Font.BOLD, 11.8f));
        label.setForeground(LauncherTheme.MUTED);
        label.setPreferredSize(new Dimension(112, 30));

        gbc.gridy = row;
        gbc.gridwidth = 1;
        gbc.gridx = 0;
        gbc.weightx = 0.0;
        panel.add(label, gbc);

        gbc.gridx = 1;
        gbc.weightx = 1.0;
        gbc.gridwidth = extraBtn == null ? 2 : 1;
        panel.add(field, gbc);

        if(extraBtn != null){
            gbc.gridx = 2;
            gbc.weightx = 0.0;
            gbc.gridwidth = 1;
            gbc.insets = new Insets(3, 2, 3, 0);
            panel.add(extraBtn, gbc);
            gbc.insets = new Insets(3, 0, 3, 6);
        }
        return label;
    }

    private void selectMode(boolean steam){
        if(busy) return;
        cancelAutoLaunch.set(true);
        config.mode = steam ? "steam" : "standalone";
        steamModeCard.setSelected(steam);
        standaloneModeCard.setSelected(!steam);
        try{
            config.save(configFile);
        }catch(IOException ignored){
        }
        refreshAllStatus();
    }

    void showSettingsView(boolean showSettings){
        this.showingSettings = showSettings;
        viewCards.show(viewHost, showSettings ? VIEW_SETTINGS : VIEW_HOME);
        settingsToggleBtn.setText(showSettings ? LauncherI18n.tr("header.back") : LauncherI18n.tr("header.settings"));
        // Size viewHost cleanly to the active card so Home stays compact and Settings has breathing room
        Component active = showSettings ? viewHost.getComponent(1) : viewHost.getComponent(0);
        Dimension pref = active.getPreferredSize();
        viewHost.setPreferredSize(new Dimension(WINDOW_WIDTH, pref.height));
        pack();
        setLocationRelativeTo(null);
    }

    private void populateFromConfig(){
        boolean steam = config.isSteamMode();
        steamModeCard.setSelected(steam);
        standaloneModeCard.setSelected(!steam);
        steamDirField.setText(config.steamDir == null ? "" : config.steamDir);
        githubRepoField.setText(config.githubRepo == null ? "" : config.githubRepo);
        localJarField.setText(config.localJarPath == null ? "" : config.localJarPath);
        pCoreToggle.setSelected(config.preferPCores);
        autoLaunchToggle.setSelected(config.autoLaunch);
        useSteamSavesToggle.setSelected(config.useSteamSavesWithoutSteam);
        refreshAllStatus();
    }

    private void refreshAllStatus(){
        refreshPathHints();
        refreshPCoreInfo();
        refreshTelemetryPills();
    }

    private void refreshPathHints(){
        String steamText = steamDirField.getText().trim();
        Path steamPath = SteamLocator.safePath(steamText);
        boolean steamOk = SteamLocator.hasSteamMindustryJson(steamPath);
        if(steamOk){
            steamInfoLabel.setForeground(LauncherTheme.GREEN);
            steamInfoLabel.setText(LauncherI18n.tr("hint.steam.found"));
            steamModeCard.setBadge(LauncherI18n.tr("mode.steam.ready"), LauncherTheme.GREEN);
        }else{
            steamInfoLabel.setForeground(LauncherTheme.AMBER);
            steamInfoLabel.setText(LauncherI18n.tr("hint.steam.missing"));
            steamModeCard.setBadge(LauncherI18n.tr("mode.steam.missing"), LauncherTheme.AMBER);
        }

        if(useSteamSavesToggle.isSelected()){
            standaloneModeCard.setBadge(LauncherI18n.tr("mode.standalone.steamsaves"), LauncherTheme.AMBER);
        }else{
            standaloneModeCard.setBadge(LauncherI18n.tr("mode.standalone.isolated"), LauncherTheme.GREEN);
        }

        LauncherConfig probeCfg = new LauncherConfig();
        probeCfg.localJarPath = localJarField.getText().trim();
        if(localTestMode){
            try{
                Path resolved = UpdateManager.resolveLocalTestJar(probeCfg, launcherDir);
                String ts = UpdateManager.formatJarTimestamp(resolved);
                localJarInfoLabel.setForeground(LauncherTheme.GREEN);
                localJarInfoLabel.setText(LauncherI18n.trf("hint.local.detected", resolved.getFileName() + (ts.isEmpty() ? "" : " (" + ts + ")")));
                localJarInfoLabel.setToolTipText(resolved.toAbsolutePath().normalize().toString());
            }catch(IOException ex){
                localJarInfoLabel.setForeground(LauncherTheme.AMBER);
                localJarInfoLabel.setText(LauncherI18n.tr("hint.local.missing"));
                localJarInfoLabel.setToolTipText(null);
            }
        }else{
            if(!probeCfg.localJarPath.isEmpty()){
                Path p = SteamLocator.safePath(probeCfg.localJarPath);
                if(p != null && Files.isRegularFile(p)){
                    localJarInfoLabel.setForeground(LauncherTheme.GREEN);
                    localJarInfoLabel.setText(LauncherI18n.trf("hint.jar.override", p.getFileName()));
                }else{
                    localJarInfoLabel.setForeground(LauncherTheme.RED);
                    localJarInfoLabel.setText(LauncherI18n.tr("hint.jar.notfound"));
                }
            }else if(launcherDir != null && UpdateManager.isMindustrySJar(launcherDir.resolve("Mindustry.jar"))){
                localJarInfoLabel.setForeground(LauncherTheme.MUTED);
                localJarInfoLabel.setText(LauncherI18n.tr("hint.jar.adjacent"));
            }else{
                localJarInfoLabel.setForeground(LauncherTheme.MUTED);
                localJarInfoLabel.setText(LauncherI18n.tr("hint.jar.optional"));
            }
        }
    }

    private int resolveTargetGameJavaMajor(){
        LauncherConfig probe = new LauncherConfig();
        probe.mode = steamModeCard.isSelected() ? "steam" : "standalone";
        probe.steamDir = steamDirField.getText().trim();
        return GameProcessLauncher.resolveExpectedGameJavaMajor(probe);
    }

    private void refreshPCoreInfo(){
        int targetJava = resolveTargetGameJavaMajor();
        if(!SteamLocator.isWindows()){
            pCoreToggle.setSubtitleText(LauncherI18n.tr("toggle.pcore.sub.winonly"), LauncherTheme.MUTED);
        }else if(targetJava > 0 && targetJava < 22){
            pCoreToggle.setSubtitleText(LauncherI18n.trf("toggle.pcore.sub.needsjava22", targetJava), LauncherTheme.AMBER);
        }else if(config.cachedPCoreMask != null){
            String text = config.cachedPCoreMask.isEmpty()
                ? LauncherI18n.tr("toggle.pcore.sub.symmetric")
                : LauncherI18n.trf("toggle.pcore.sub.mask", config.cachedPCoreMask);
            pCoreToggle.setSubtitleText(text, LauncherTheme.MUTED);
        }else{
            pCoreToggle.setSubtitleText(LauncherI18n.tr("toggle.pcore.sub.auto"), LauncherTheme.MUTED);
        }
    }

    private void refreshTelemetryPills(){
        // 1. Build pill
        LauncherConfig probeCfg = new LauncherConfig();
        probeCfg.localJarPath = localJarField.getText().trim();
        if(localTestMode){
            try{
                Path resolved = UpdateManager.resolveLocalTestJar(probeCfg, launcherDir);
                String ts = UpdateManager.formatJarTimestamp(resolved);
                buildPill.setValue(resolved.getFileName().toString(), LauncherTheme.GREEN,
                    resolved.toAbsolutePath().normalize() + (ts.isEmpty() ? "" : " (" + ts + ")"));
            }catch(IOException ex){
                buildPill.setValue(LauncherI18n.tr("pill.build.notfound"), LauncherTheme.AMBER, LauncherI18n.tr("pill.build.notfound.tip"));
            }
        }else{
            String tag = config.installedTag == null ? "" : config.installedTag.trim();
            Path localOverride = SteamLocator.safePath(probeCfg.localJarPath);
            if(localOverride != null && Files.isRegularFile(localOverride)){
                buildPill.setValue(localOverride.getFileName().toString(), LauncherTheme.GREEN, localOverride.toAbsolutePath().toString());
            }else if(launcherDir != null && UpdateManager.isMindustrySJar(launcherDir.resolve("Mindustry.jar"))){
                buildPill.setValue("Mindustry.jar", LauncherTheme.GREEN, launcherDir.resolve("Mindustry.jar").toAbsolutePath().toString());
            }else if(!tag.isEmpty()){
                buildPill.setValue(tag, LauncherTheme.GREEN, LauncherI18n.trf("pill.build.installed.tip", tag));
            }else{
                buildPill.setValue(LauncherI18n.tr("pill.build.auto"), LauncherTheme.GOLD, LauncherI18n.tr("pill.build.auto.tip"));
            }
        }

        // 2. CPU Affinity pill
        int targetJava = resolveTargetGameJavaMajor();
        if(!SteamLocator.isWindows()){
            cpuPill.setValue(LauncherI18n.tr("pill.cpu.osdefault"), LauncherTheme.MUTED, LauncherI18n.tr("pill.cpu.osdefault.tip"));
        }else if(!pCoreToggle.isSelected()){
            cpuPill.setValue(LauncherI18n.tr("pill.cpu.disabled"), LauncherTheme.MUTED, LauncherI18n.tr("pill.cpu.disabled.tip"));
        }else if(targetJava > 0 && targetJava < 22){
            cpuPill.setValue(LauncherI18n.tr("pill.cpu.needsjava22"), LauncherTheme.AMBER, LauncherI18n.tr("pill.cpu.needsjava22.tip"));
        }else if(config.cachedPCoreMask != null){
            if(config.cachedPCoreMask.isEmpty()){
                cpuPill.setValue(LauncherI18n.tr("pill.cpu.symmetric"), LauncherTheme.GREEN, LauncherI18n.tr("pill.cpu.symmetric.tip"));
            }else{
                cpuPill.setValue(LauncherI18n.trf("pill.cpu.pcore", config.cachedPCoreMask), LauncherTheme.GOLD, LauncherI18n.trf("pill.cpu.pcore.tip", config.cachedPCoreMask));
            }
        }else if(!PCoreAffinity.isFfmSupported() && targetJava >= 22){
            cpuPill.setValue(LauncherI18n.trf("pill.cpu.autosteam", targetJava), LauncherTheme.GOLD, LauncherI18n.trf("pill.cpu.autosteam.tip", targetJava));
        }else{
            cpuPill.setValue(LauncherI18n.tr("pill.cpu.autodetect"), LauncherTheme.GOLD, LauncherI18n.tr("pill.cpu.autodetect.tip"));
        }

        // 3. Java Runtime pill
        int major = GameProcessLauncher.parseJavaMajorVersion(System.getProperty("java.version"));
        if(targetJava >= 22){
            runtimePill.setValue(LauncherI18n.trf("pill.runtime.java", targetJava), LauncherTheme.GREEN, LauncherI18n.trf("pill.runtime.java.tip", targetJava));
        }else if(major >= 17){
            runtimePill.setValue(LauncherI18n.trf("pill.runtime.java", major), LauncherTheme.AMBER, LauncherI18n.trf("pill.runtime.java.limited.tip", System.getProperty("java.version")));
        }else if(major > 0){
            runtimePill.setValue(LauncherI18n.trf("pill.runtime.upgrade", major), LauncherTheme.GOLD,
                LauncherI18n.trf("pill.runtime.upgrade.tip", major));
        }else{
            runtimePill.setValue(LauncherI18n.tr("pill.runtime.auto"), LauncherTheme.GOLD, LauncherI18n.tr("pill.runtime.auto.tip"));
        }
    }

    private void saveUiToConfig(boolean clearFirstRun){
        config.mode = steamModeCard.isSelected() ? "steam" : "standalone";
        config.steamDir = steamDirField.getText().trim();
        config.githubRepo = localTestMode ? "" : githubRepoField.getText().trim();
        config.localJarPath = localJarField.getText().trim();
        config.preferPCores = pCoreToggle.isSelected();
        config.autoLaunch = autoLaunchToggle.isSelected();
        config.useSteamSavesWithoutSteam = useSteamSavesToggle.isSelected();
        if(clearFirstRun){
            config.firstRun = false;
        }
        try{
            config.save(configFile);
        }catch(IOException ex){
            setStatus(LauncherI18n.trf("status.config.saveerr", ex.getMessage()), LauncherTheme.AMBER);
        }
    }

    public void startBackgroundPCoreProbe(){
        if(!SteamLocator.isWindows() || !config.preferPCores) return;
        String cpuKey = PCoreAffinity.currentCpuKey();
        if(cpuKey.equals(config.cachedCpuId) && config.cachedPCoreMask != null) return;
        Thread probe = new Thread(() -> {
            PCoreAffinity.resolveMask(config, dataDir, configFile);
            SwingUtilities.invokeLater(this::refreshAllStatus);
        }, "Launcher-PCoreProbe");
        probe.setDaemon(true);
        probe.start();
    }

    public void startBackgroundUpdateCheck(final boolean userInitiated){
        if(localTestMode || busy) return;
        String repo = config.githubRepo == null ? "" : config.githubRepo.trim();
        if(repo.isEmpty()){
            SwingUtilities.invokeLater(() -> {
                updateAvailable = false;
                availableUpdateTag = "";
                checkUpdateBtn.setButtonStyle(ModernButton.Style.SECONDARY);
                checkUpdateBtn.setText(LauncherI18n.tr("btn.checkupdates"));
                checkUpdateBtn.setToolTipText(LauncherI18n.tr("status.check.norepo.tip"));
            });
            return;
        }

        SwingUtilities.invokeLater(() -> {
            checkUpdateBtn.setEnabled(false);
            checkUpdateBtn.setButtonStyle(ModernButton.Style.SECONDARY);
            checkUpdateBtn.setText(LauncherI18n.tr("btn.checkingupdates"));
            checkUpdateBtn.setToolTipText(LauncherI18n.trf("status.check.checking.tip", repo));
            if(userInitiated){
                setStatus(LauncherI18n.trf("status.check.checking", repo), LauncherTheme.GOLD);
            }
        });

        Thread checker = new Thread(() -> {
            Path selfJar = skipSelfUpdateOnce ? null : MultiCoreLauncher.resolveSelfJar();
            UpdateManager.UpdateCheckResult res = UpdateManager.checkForUpdate(config, dataDir, selfJar);
            SwingUtilities.invokeLater(() -> {
                if(!busy){
                    checkUpdateBtn.setEnabled(true);
                }
                if(res.state() == UpdateManager.UpdateCheckResult.State.UPDATE_AVAILABLE){
                    updateAvailable = true;
                    availableUpdateTag = res.latestTag();
                    String btnLabel = availableUpdateTag.isEmpty() ? LauncherI18n.tr("btn.installupdate") : LauncherI18n.trf("btn.updateto", availableUpdateTag);
                    checkUpdateBtn.setButtonStyle(ModernButton.Style.UPDATE);
                    checkUpdateBtn.setText(btnLabel);
                    checkUpdateBtn.setToolTipText(LauncherI18n.trf("status.check.available.tip", res.assetName(), availableUpdateTag));
                    if(!busy){
                        setStatus(LauncherI18n.trf("status.check.available", availableUpdateTag.isEmpty() ? res.assetName() : availableUpdateTag), LauncherTheme.GREEN);
                    }
                }else if(res.state() == UpdateManager.UpdateCheckResult.State.UP_TO_DATE){
                    updateAvailable = false;
                    availableUpdateTag = "";
                    checkUpdateBtn.setButtonStyle(ModernButton.Style.SECONDARY);
                    checkUpdateBtn.setText(LauncherI18n.tr("btn.uptodate"));
                    checkUpdateBtn.setToolTipText(LauncherI18n.trf("status.check.uptodate.tip", res.latestTag()));
                    if(userInitiated && !busy){
                        setStatus(LauncherI18n.trf("status.check.uptodate", res.latestTag()), LauncherTheme.GREEN);
                    }
                }else{
                    updateAvailable = false;
                    availableUpdateTag = "";
                    checkUpdateBtn.setButtonStyle(ModernButton.Style.SECONDARY);
                    checkUpdateBtn.setText(LauncherI18n.tr("btn.checkupdates"));
                    checkUpdateBtn.setToolTipText(res.detail());
                    if(userInitiated && !busy){
                        setStatus(res.detail(), LauncherTheme.MUTED);
                    }
                }
                revalidate();
                repaint();
            });
        }, "Launcher-UpdateCheck");
        checker.setDaemon(true);
        checker.start();
    }

    public void startAutoLaunchSequence(){
        runActionInternal(true, true);
    }

    private void runAction(boolean launchAfter){
        if(busy) return;
        saveUiToConfig(launchAfter);
        runActionInternal(launchAfter, false);
    }

    private void runActionInternal(final boolean launchAfter, final boolean allowCancel){
        if(busy) return;
        busy = true;
        setButtonsEnabled(false);
        progressBar.setIndeterminate(true);
        progressPctLabel.setText("");

        Thread worker = new Thread(() -> {
            try{
                updateProgress(LauncherI18n.tr("status.pcore.checking"), -1, -1);
                int targetJavaMajor = GameProcessLauncher.resolveExpectedGameJavaMajor(config);
                String mask = PCoreAffinity.resolveLaunchAffinityArg(config, dataDir, configFile, targetJavaMajor);
                SwingUtilities.invokeLater(this::refreshAllStatus);

                Path gameJar;
                if(localTestMode){
                    gameJar = UpdateManager.resolveLocalTestJar(config, launcherDir);
                    String ts = UpdateManager.formatJarTimestamp(gameJar);
                    updateProgress(LauncherI18n.trf("status.local.using", gameJar.getFileName() + (ts.isEmpty() ? "" : " (" + ts + ")")), 1, 1);
                }else{
                    List<UpdateManager.ReleaseInfo> recentReleases = null;
                    UpdateManager.ReleaseInfo sharedRelease = null;
                    String repo = config.githubRepo == null ? "" : config.githubRepo.trim();
                    if(!repo.isEmpty()){
                        try{
                            updateProgress(LauncherI18n.trf("status.check.checking", repo), -1, -1);
                            recentReleases = UpdateManager.fetchRecentReleasesForConfig(config);
                            if(!recentReleases.isEmpty()){
                                sharedRelease = recentReleases.get(0);
                            }
                        }catch(IOException ignored){
                            // Offline or rate-limited; resolveOrUpdateJar will handle local fallback cleanly
                        }
                    }

                    if(!skipSelfUpdateOnce && sharedRelease != null){
                        Path selfJar = MultiCoreLauncher.resolveSelfJar();
                        if(selfJar != null){
                            UpdateManager.LauncherSelfUpdateInfo selfUpdate = UpdateManager.checkLauncherSelfUpdate(sharedRelease, selfJar);
                            if(selfUpdate != null){
                                try{
                                    Path stagedLauncher = UpdateManager.downloadVerifiedLauncherUpdate(selfUpdate, dataDir, new UpdateManager.ProgressListener(){
                                        @Override
                                        public void onProgress(String status, long bytesRead, long totalBytes){
                                            updateProgress(status, bytesRead, totalBytes);
                                        }
                                    });
                                    updateProgress(LauncherI18n.trf("update.launcher.restarting", selfUpdate.tagName()), 1, 1);
                                    if(MultiCoreLauncher.launchSelfUpdateSwap(stagedLauncher, selfJar, selfUpdate.tagName(), launchAfter)){
                                        SwingUtilities.invokeLater(() -> {
                                            progressBar.stopAnimation();
                                            dispose();
                                            System.exit(0);
                                        });
                                        return;
                                    }
                                }catch(IOException ignored){
                                    // Non-fatal: continue with game update/launch if launcher self-update cannot complete
                                }
                            }
                        }
                    }
                    skipSelfUpdateOnce = false;

                    gameJar = UpdateManager.resolveOrUpdateJar(config, dataDir, configFile, launcherDir, recentReleases, new UpdateManager.ProgressListener(){
                        @Override
                        public void onProgress(String status, long bytesRead, long totalBytes){
                            updateProgress(status, bytesRead, totalBytes);
                        }
                    });
                }

                if(allowCancel && cancelAutoLaunch.get()){
                    SwingUtilities.invokeLater(() -> {
                        busy = false;
                        setButtonsEnabled(true);
                        progressBar.setIndeterminate(false);
                        progressBar.setValue(100);
                        progressPctLabel.setText("");
                        refreshAllStatus();
                    });
                    return;
                }

                if(launchAfter){
                    config.firstRun = false;
                    config.save(configFile);
                    if(!config.isSteamMode()){
                        updateProgress(LauncherI18n.trf("status.launching.standalone", gameJar.getFileName()), 1, 1);
                        GameProcessLauncher.launchWithoutSteam(gameJar, config, dataDir, mask, config.useSteamSavesWithoutSteam);
                        SwingUtilities.invokeLater(() -> {
                            progressBar.stopAnimation();
                            dispose();
                            System.exit(0);
                        });
                    }else{
                        launchViaSteamHandoff(gameJar, mask);
                    }
                }else{
                    final Path resolvedJar = gameJar;
                    SwingUtilities.invokeLater(() -> {
                        busy = false;
                        setButtonsEnabled(true);
                        progressBar.setIndeterminate(false);
                        progressBar.setValue(100);
                        progressPctLabel.setText("100%");
                        if(config.installedTag != null && !config.installedTag.trim().isEmpty()){
                            updateAvailable = false;
                            availableUpdateTag = "";
                            checkUpdateBtn.setButtonStyle(ModernButton.Style.SECONDARY);
                            checkUpdateBtn.setText(LauncherI18n.tr("btn.uptodate"));
                            checkUpdateBtn.setToolTipText(LauncherI18n.trf("status.check.uptodate.tip", config.installedTag));
                        }
                        refreshAllStatus();
                        setStatus(LauncherI18n.trf("status.ready.jar", resolvedJar.getFileName()
                            + (config.installedTag != null && !config.installedTag.trim().isEmpty() ? " (" + config.installedTag + ")" : "")),
                            LauncherTheme.GREEN);
                    });
                }
            }catch(Throwable ex){
                SwingUtilities.invokeLater(() -> {
                    busy = false;
                    setButtonsEnabled(true);
                    progressBar.setIndeterminate(false);
                    progressBar.setValue(0);
                    progressPctLabel.setText("");
                    showSettingsView(false);
                    setStatus(LauncherI18n.trf("status.error", ex.getMessage()), LauncherTheme.RED);
                });
            }
        }, "Launcher-Worker");
        worker.setDaemon(true);
        worker.start();
    }

    private void launchViaSteamHandoff(Path gameJar, String mask){
        String steamDirText = config.steamDir == null ? "" : config.steamDir.trim();
        if(steamDirText.isEmpty()){
            SwingUtilities.invokeLater(() -> showNoSteamFallbackPrompt(LauncherI18n.tr("status.steam.notconfigured"), gameJar, mask));
            return;
        }

        Path steamPath = SteamLocator.safePath(steamDirText);
        if(steamPath == null){
            SwingUtilities.invokeLater(() -> showNoSteamFallbackPrompt(LauncherI18n.tr("status.steam.notconfigured"), gameJar, mask));
            return;
        }
        String affinityForHandoff = (SteamLocator.isWindows() && config.preferPCores && mask != null) ? mask : "";
        handoffCancelled.set(false);
        SteamHandoffManager.HandoffSession session = null;

        try{
            updateProgress(LauncherI18n.tr("status.steam.preparing"), -1, -1);
            Path handoffDir = SteamHandoffManager.resolveHandoffDir(dataDir);
            Path runtimeJar = GameProcessLauncher.stageRuntimeJar(gameJar, handoffDir);
            session = SteamHandoffManager.prepareHandoff(steamPath, runtimeJar, dataDir, affinityForHandoff);
            activeHandoff = session;

            SwingUtilities.invokeLater(() -> {
                showSettingsView(false);
                settingsToggleBtn.setEnabled(false);
                langToggleBtn.setEnabled(false);
                cancelHandoffBtn.setEnabled(true);
                cancelHandoffBtn.setVisible(true);
                revalidate();
                repaint();
            });

            updateProgress(LauncherI18n.tr("status.steam.waiting"), -1, -1);
            SteamLocator.openSteamGameUri("1127400");

            while(!handoffCancelled.get()){
                if(session.isAcknowledged()){
                    session.cleanupAfterAck();
                    activeHandoff = null;
                    SwingUtilities.invokeLater(() -> {
                        progressBar.stopAnimation();
                        dispose();
                        System.exit(0);
                    });
                    return;
                }
                Thread.sleep(150L);
            }

            session.restoreVanillaNow();
            activeHandoff = null;
            SwingUtilities.invokeLater(() -> showNoSteamFallbackPrompt(LauncherI18n.tr("status.steam.cancelled"), gameJar, mask));
        }catch(Throwable ex){
            if(session != null){
                session.restoreVanillaNow();
            }
            activeHandoff = null;
            String msg = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
            SwingUtilities.invokeLater(() -> showNoSteamFallbackPrompt(LauncherI18n.trf("status.steam.failed", msg), gameJar, mask));
        }
    }

    private void showNoSteamFallbackPrompt(String reason, Path gameJar, String mask){
        cancelHandoffBtn.setVisible(false);
        settingsToggleBtn.setEnabled(true);
        langToggleBtn.setEnabled(true);
        busy = false;
        setButtonsEnabled(true);
        progressBar.setIndeterminate(false);
        progressBar.setValue(0);
        progressPctLabel.setText("");
        setStatus(reason, LauncherTheme.AMBER);

        String saveDetail = config.useSteamSavesWithoutSteam
            ? LauncherI18n.tr("dialog.steamfail.steamsaves")
            : LauncherI18n.tr("dialog.steamfail.isolated");

        if(showDarkConfirmDialog(LauncherI18n.tr("dialog.steamfail.title"), reason + "\n\n" + saveDetail, LauncherI18n.tr("btn.launchwithoutsteam"), LauncherI18n.tr("btn.cancel"))){
            try{
                setStatus(LauncherI18n.tr("status.launching.nosteam"), LauncherTheme.GOLD);
                GameProcessLauncher.launchWithoutSteam(gameJar, config, dataDir, mask, config.useSteamSavesWithoutSteam);
                progressBar.stopAnimation();
                dispose();
                System.exit(0);
            }catch(IOException ioe){
                setStatus(LauncherI18n.trf("status.error.nosteam", ioe.getMessage()), LauncherTheme.RED);
            }
        }
    }

    private boolean showDarkConfirmDialog(String title, String message, String confirmText, String cancelText){
        final AtomicBoolean accepted = new AtomicBoolean(false);
        final JDialog dialog = new JDialog(this, title, true);
        dialog.setUndecorated(true);
        dialog.setBackground(LauncherTheme.BG);

        JPanel root = new JPanel(new BorderLayout(0, 14)){
            @Override
            protected void paintComponent(Graphics g){
                g.setColor(LauncherTheme.CARD_BG);
                g.fillRect(0, 0, getWidth(), getHeight());
            }

            @Override
            protected void paintBorder(Graphics g){
                g.setColor(LauncherTheme.GOLD);
                g.drawRect(0, 0, getWidth() - 1, getHeight() - 1);
            }
        };
        root.setBorder(new EmptyBorder(18, 20, 16, 20));

        JLabel titleLbl = new JLabel(title);
        titleLbl.setFont(LauncherTheme.font(Font.BOLD, 15f));
        titleLbl.setForeground(LauncherTheme.GOLD);

        JTextArea body = new JTextArea(message);
        body.setEditable(false);
        body.setFocusable(false);
        body.setLineWrap(true);
        body.setWrapStyleWord(true);
        body.setOpaque(false);
        body.setFont(LauncherTheme.font(Font.PLAIN, 12f));
        body.setForeground(LauncherTheme.FG);
        body.setPreferredSize(new Dimension(380, 96));

        JPanel btns = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        btns.setOpaque(false);
        ModernButton cancelBtn = new ModernButton(cancelText, ModernButton.Style.PRIMARY);
        ModernButton okBtn = new ModernButton(confirmText, ModernButton.Style.SECONDARY);
        cancelBtn.addActionListener(e -> dialog.dispose());
        okBtn.addActionListener(e -> {
            accepted.set(true);
            dialog.dispose();
        });
        btns.add(cancelBtn);
        btns.add(okBtn);

        root.add(titleLbl, BorderLayout.NORTH);
        root.add(body, BorderLayout.CENTER);
        root.add(btns, BorderLayout.SOUTH);

        dialog.setContentPane(root);
        dialog.pack();
        dialog.setLocationRelativeTo(this);
        dialog.setVisible(true);
        return accepted.get();
    }

    private void setButtonsEnabled(boolean enabled){
        langToggleBtn.setEnabled(enabled);
        checkUpdateBtn.setEnabled(enabled);
        saveBtn.setEnabled(enabled);
        saveAndLaunchBtn.setEnabled(enabled);
        launchBtn.setEnabled(enabled);
        steamModeCard.setEnabled(enabled);
        standaloneModeCard.setEnabled(enabled);
    }

    public void setStatus(String text){
        setStatus(text, LauncherTheme.GOLD);
    }

    private void setStatus(final String text, final Color dotColor){
        Runnable r = () -> {
            statusDotColor = dotColor == null ? LauncherTheme.GOLD : dotColor;
            statusDot.repaint();
            statusLabel.setText(text == null ? "" : text);
        };
        if(SwingUtilities.isEventDispatchThread()){
            r.run();
        }else{
            SwingUtilities.invokeLater(r);
        }
    }

    public void updateProgress(final String status, final long read, final long total){
        SwingUtilities.invokeLater(() -> {
            statusDotColor = LauncherTheme.GOLD;
            statusDot.repaint();
            statusLabel.setText(status == null ? "" : status);
            if(total > 0){
                progressBar.setIndeterminate(false);
                int pct = (int)Math.min(100L, Math.max(0L, (read * 100L) / total));
                progressBar.setValue(pct);
                progressPctLabel.setText(pct + "%");
            }else if(read >= 0 && total == 1){
                progressBar.setIndeterminate(false);
                progressBar.setValue(100);
                progressPctLabel.setText("100%");
            }else{
                progressBar.setIndeterminate(true);
                progressPctLabel.setText("");
            }
        });
    }

    private void chooseDirectory(JTextField target, String dialogTitle){
        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle(dialogTitle);
        chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        String current = target.getText().trim();
        Path p = SteamLocator.safePath(current);
        if(p != null && Files.isDirectory(p)){
            chooser.setCurrentDirectory(p.toFile());
        }
        if(chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION){
            target.setText(chooser.getSelectedFile().getAbsolutePath());
        }
    }

    private void chooseJarFile(JTextField target){
        FileDialog fd = new FileDialog(this, LauncherI18n.tr("settings.choose.jar"), FileDialog.LOAD);
        fd.setFilenameFilter((dir, name) -> name.toLowerCase().endsWith(".jar"));
        String current = target.getText().trim();
        Path curPath = SteamLocator.safePath(current);
        if(curPath != null){
            Path p = curPath.getParent();
            if(p != null && Files.isDirectory(p)) fd.setDirectory(p.toAbsolutePath().toString());
        }else if(launcherDir != null && Files.isDirectory(launcherDir)){
            fd.setDirectory(launcherDir.toAbsolutePath().toString());
        }
        fd.setVisible(true);
        if(fd.getFile() != null && fd.getDirectory() != null){
            target.setText(Paths.get(fd.getDirectory(), fd.getFile()).toAbsolutePath().normalize().toString());
        }
    }
}
