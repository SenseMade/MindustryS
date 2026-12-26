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
    private static final int WINDOW_WIDTH = 548;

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
    private final ModernButton settingsToggleBtn = new ModernButton("Settings", ModernButton.Style.SECONDARY);

    // Home view controls
    private final ModeCard steamModeCard = new ModeCard("Steam Mode", "Saves, Multiplayer & Cloud", true);
    private final ModeCard standaloneModeCard = new ModeCard("Standalone", "Direct launch · No Steam", false);
    private final TelemetryPill buildPill = new TelemetryPill("Build");
    private final TelemetryPill cpuPill = new TelemetryPill("CPU Affinity");
    private final TelemetryPill runtimePill = new TelemetryPill("Runtime");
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
    private final JLabel statusLabel = new JLabel("Initializing...");
    private final JLabel progressPctLabel = new JLabel("");
    private final ModernProgressBar progressBar = new ModernProgressBar();
    private final ModernButton checkUpdateBtn = new ModernButton("Check Updates", ModernButton.Style.SECONDARY);
    private volatile boolean updateAvailable = false;
    private volatile String availableUpdateTag = "";
    private final ModernButton cancelHandoffBtn = new ModernButton("Cancel & Restore Vanilla", ModernButton.Style.DANGER);
    private final ModernButton launchBtn = new ModernButton("LAUNCH MINDUSTRYS", ModernButton.Style.PRIMARY);

    // Settings view controls
    private final ModernTextField steamDirField = new ModernTextField();
    private final ModernTextField localJarField = new ModernTextField();
    private final ModernTextField githubRepoField = new ModernTextField();
    private final JLabel steamInfoLabel = new JLabel(" ");
    private final JLabel localJarInfoLabel = new JLabel(" ");
    private final ToggleRow pCoreToggle = new ToggleRow(
        "Prefer Performance Cores",
        "Pin MindustryS to P-cores on hybrid CPUs (detected once per PC)",
        LauncherTheme.MUTED
    );
    private final ToggleRow autoLaunchToggle = new ToggleRow(
        "Auto-launch on startup",
        "Skip this screen and launch immediately after checking updates",
        LauncherTheme.MUTED
    );
    private final ToggleRow useSteamSavesToggle = new ToggleRow(
        "Use Steam saves in Standalone",
        "Caution: editing Steam saves offline can trigger a Steam Cloud conflict later",
        LauncherTheme.AMBER
    );
    private final ModernButton settingsBackBtn = new ModernButton("Back", ModernButton.Style.GHOST);
    private final ModernButton saveBtn = new ModernButton("Save", ModernButton.Style.SECONDARY);
    private final ModernButton saveAndLaunchBtn = new ModernButton("SAVE & LAUNCH", ModernButton.Style.PRIMARY);

    private final AtomicBoolean cancelAutoLaunch = new AtomicBoolean(false);
    private final AtomicBoolean handoffCancelled = new AtomicBoolean(false);
    private volatile SteamHandoffManager.HandoffSession activeHandoff;
    private volatile boolean busy = false;

    public LauncherFrame(LauncherConfig config, Path dataDir, Path configFile, Path launcherDir, boolean showSettingsImmediately){
        this(config, dataDir, configFile, launcherDir, showSettingsImmediately, false);
    }

    public LauncherFrame(LauncherConfig config, Path dataDir, Path configFile, Path launcherDir, boolean showSettingsImmediately, boolean localTestMode){
        super(localTestMode ? "MindustryS Local Test Launcher" : "MindustryS Launcher");
        this.config = config;
        this.dataDir = dataDir;
        this.configFile = configFile;
        this.launcherDir = launcherDir;
        this.localTestMode = localTestMode;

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
        JPanel brandPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 12, 0));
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
        brandPanel.add(iconCanvas);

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
        wordmarkRow.add(createVersionBadge(localTestMode ? "LOCAL TEST" : "v8 \u00B7 160.9"));

        JLabel subtitle = new JLabel(localTestMode
            ? "Local Build Runner  \u00B7  Steam & Standalone"
            : "Multi-Core Engine  \u00B7  GPU Instancing  \u00B7  Active Watchers");
        subtitle.setFont(LauncherTheme.font(Font.PLAIN, 11.2f));
        subtitle.setForeground(LauncherTheme.MUTED);
        subtitle.setAlignmentX(Component.LEFT_ALIGNMENT);
        subtitle.setBorder(new EmptyBorder(3, 1, 0, 0));

        titleStack.add(Box.createVerticalStrut(3));
        titleStack.add(wordmarkRow);
        titleStack.add(subtitle);
        brandPanel.add(titleStack);

        // Right: Settings toggle + Minimize + Close
        JPanel rightControls = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        rightControls.setOpaque(false);

        settingsToggleBtn.setBorder(new EmptyBorder(6, 12, 6, 12));
        settingsToggleBtn.setRadius(8);
        settingsToggleBtn.addActionListener(e -> {
            cancelAutoLaunch.set(true);
            if(showingSettings){
                saveUiToConfig(false);
                refreshAllStatus();
                showSettingsView(false);
            }else{
                showSettingsView(true);
                setStatus("Adjust launcher settings and click Save or Launch.", LauncherTheme.GOLD);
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

        rightControls.add(settingsToggleBtn);
        rightControls.add(Box.createHorizontalStrut(4));
        rightControls.add(minBtn);
        rightControls.add(closeBtn);

        JPanel rightAlignTop = new JPanel(new BorderLayout());
        rightAlignTop.setOpaque(false);
        rightAlignTop.add(rightControls, BorderLayout.NORTH);

        header.add(brandPanel, BorderLayout.WEST);
        header.add(rightAlignTop, BorderLayout.EAST);
        return header;
    }

    private JComponent createVersionBadge(final String text){
        JComponent pill = new JComponent(){
            @Override
            public Dimension getPreferredSize(){
                Font f = LauncherTheme.font(Font.BOLD, 9.8f);
                FontMetrics fm = getFontMetrics(f);
                return new Dimension(fm.stringWidth(text) + 14, 19);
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
                int tx = (w - fm.stringWidth(text)) / 2;
                int ty = (h - fm.getHeight()) / 2 + fm.getAscent();
                g2.drawString(text, tx, ty);
                g2.dispose();
            }
        };
        pill.setOpaque(false);
        return pill;
    }

    private JPanel buildHomeView(){
        JPanel home = new JPanel();
        home.setOpaque(false);
        home.setLayout(new BoxLayout(home, BoxLayout.Y_AXIS));
        home.setBorder(new EmptyBorder(16, 18, 18, 18));

        // Section label
        home.add(sectionLabel("LAUNCH MODE"));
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
            setStatus("Cancelling Steam launch and restoring vanilla Mindustry.json...", LauncherTheme.AMBER);
        });
        cancelHandoffBtn.setVisible(false);

        if(!localTestMode){
            leftActions.add(checkUpdateBtn);
            leftActions.add(Box.createHorizontalStrut(8));
        }
        leftActions.add(cancelHandoffBtn);

        if(localTestMode){
            launchBtn.setText("LAUNCH LOCAL BUILD");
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
        settings.add(sectionLabel("PATHS & UPDATES"));
        settings.add(Box.createVerticalStrut(7));

        CardPanel pathsCard = new CardPanel(new GridBagLayout(), 11);
        pathsCard.setBorder(new EmptyBorder(12, 14, 12, 14));
        pathsCard.setAlignmentX(Component.LEFT_ALIGNMENT);

        GridBagConstraints gbc = new GridBagConstraints();
        gbc.insets = new Insets(3, 0, 3, 6);
        gbc.fill = GridBagConstraints.HORIZONTAL;
        gbc.anchor = GridBagConstraints.WEST;

        int row = 0;

        ModernButton browseSteamBtn = new ModernButton("Browse", ModernButton.Style.SECONDARY);
        browseSteamBtn.setBorder(new EmptyBorder(7, 12, 7, 12));
        browseSteamBtn.addActionListener(e -> {
            chooseDirectory(steamDirField, "Select Steam Mindustry Folder");
            refreshAllStatus();
        });
        addSettingsFieldRow(pathsCard, gbc, row++, "Steam Folder", steamDirField, browseSteamBtn);

        steamInfoLabel.setFont(LauncherTheme.font(Font.PLAIN, 10.8f));
        gbc.gridx = 1;
        gbc.gridy = row++;
        gbc.gridwidth = 2;
        gbc.weightx = 1.0;
        gbc.insets = new Insets(0, 2, 6, 0);
        pathsCard.add(steamInfoLabel, gbc);

        gbc.insets = new Insets(3, 0, 3, 6);
        ModernButton browseJarBtn = new ModernButton("Browse", ModernButton.Style.SECONDARY);
        browseJarBtn.setBorder(new EmptyBorder(7, 12, 7, 12));
        browseJarBtn.addActionListener(e -> {
            chooseJarFile(localJarField);
            refreshAllStatus();
        });
        addSettingsFieldRow(pathsCard, gbc, row++, localTestMode ? "Local JAR (auto)" : "Local JAR", localJarField, browseJarBtn);

        localJarInfoLabel.setFont(LauncherTheme.font(Font.PLAIN, 10.8f));
        gbc.gridx = 1;
        gbc.gridy = row++;
        gbc.gridwidth = 2;
        gbc.weightx = 1.0;
        gbc.insets = new Insets(0, 2, localTestMode ? 2 : 6, 0);
        pathsCard.add(localJarInfoLabel, gbc);

        if(!localTestMode){
            gbc.insets = new Insets(3, 0, 3, 6);
            addSettingsFieldRow(pathsCard, gbc, row++, "GitHub Repo", githubRepoField, null);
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
        settings.add(sectionLabel("PERFORMANCE & BEHAVIOR"));
        settings.add(Box.createVerticalStrut(7));

        CardPanel behaviorCard = new CardPanel(new BorderLayout(), 11);
        behaviorCard.setBorder(new EmptyBorder(10, 14, 10, 14));
        behaviorCard.setAlignmentX(Component.LEFT_ALIGNMENT);

        JPanel togglesStack = new JPanel();
        togglesStack.setOpaque(false);
        togglesStack.setLayout(new BoxLayout(togglesStack, BoxLayout.Y_AXIS));

        if(localTestMode){
            autoLaunchToggle.setTitleText("Auto-launch local build on startup");
            saveAndLaunchBtn.setText("SAVE & LAUNCH");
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
        settingsBackBtn.setText("\u2190 Back");
        settingsBackBtn.addActionListener(e -> {
            populateFromConfig();
            showSettingsView(false);
        });

        saveBtn.addActionListener(e -> {
            saveUiToConfig(false);
            refreshAllStatus();
            showSettingsView(false);
            setStatus("Settings saved.", LauncherTheme.GREEN);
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

    private static void addSettingsFieldRow(JPanel panel, GridBagConstraints gbc, int row, String labelText, JComponent field, JButton extraBtn){
        JLabel label = new JLabel(labelText);
        label.setFont(LauncherTheme.font(Font.BOLD, 11.8f));
        label.setForeground(LauncherTheme.MUTED);
        label.setPreferredSize(new Dimension(96, 30));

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
        settingsToggleBtn.setText(showSettings ? "\u2190 Back" : "Settings");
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
        Path steamPath = steamText.isEmpty() ? null : Paths.get(steamText);
        boolean steamOk = SteamLocator.hasSteamMindustryJson(steamPath);
        if(steamOk){
            steamInfoLabel.setForeground(LauncherTheme.GREEN);
            steamInfoLabel.setText("\u25CF Mindustry.json detected");
            steamModeCard.setBadge("Ready \u00B7 Mindustry.json found", LauncherTheme.GREEN);
        }else{
            steamInfoLabel.setForeground(LauncherTheme.AMBER);
            steamInfoLabel.setText("\u25CF Mindustry.json not found \u2014 click Browse to select Steam Mindustry");
            steamModeCard.setBadge("Select Steam folder in Settings", LauncherTheme.AMBER);
        }

        if(useSteamSavesToggle.isSelected()){
            standaloneModeCard.setBadge("Uses Steam saves (offline)", LauncherTheme.AMBER);
        }else{
            standaloneModeCard.setBadge("Isolated local saves", LauncherTheme.GREEN);
        }

        LauncherConfig probeCfg = new LauncherConfig();
        probeCfg.localJarPath = localJarField.getText().trim();
        if(localTestMode){
            try{
                Path resolved = UpdateManager.resolveLocalTestJar(probeCfg, launcherDir);
                String ts = UpdateManager.formatJarTimestamp(resolved);
                localJarInfoLabel.setForeground(LauncherTheme.GREEN);
                localJarInfoLabel.setText("\u25CF Detected: " + resolved.getFileName() + (ts.isEmpty() ? "" : " (" + ts + ")"));
                localJarInfoLabel.setToolTipText(resolved.toAbsolutePath().normalize().toString());
            }catch(IOException ex){
                localJarInfoLabel.setForeground(LauncherTheme.AMBER);
                localJarInfoLabel.setText("\u25CF No local Mindustry.jar detected \u2014 click Browse");
                localJarInfoLabel.setToolTipText(null);
            }
        }else{
            if(!probeCfg.localJarPath.isEmpty()){
                Path p = Paths.get(probeCfg.localJarPath);
                if(Files.isRegularFile(p)){
                    localJarInfoLabel.setForeground(LauncherTheme.GREEN);
                    localJarInfoLabel.setText("\u25CF Override active: " + p.getFileName());
                }else{
                    localJarInfoLabel.setForeground(LauncherTheme.RED);
                    localJarInfoLabel.setText("\u25CF File not found at override path");
                }
            }else if(launcherDir != null && Files.isRegularFile(launcherDir.resolve("Mindustry.jar"))){
                localJarInfoLabel.setForeground(LauncherTheme.MUTED);
                localJarInfoLabel.setText("\u25CF Auto-detected Mindustry.jar next to launcher");
            }else{
                localJarInfoLabel.setForeground(LauncherTheme.MUTED);
                localJarInfoLabel.setText("\u25CF Optional \u2014 leave blank to use cached or GitHub release JAR");
            }
        }
    }

    private void refreshPCoreInfo(){
        if(!SteamLocator.isWindows()){
            pCoreToggle.setSubtitleText("P-core affinity detection is only active on Windows.", LauncherTheme.MUTED);
        }else if(config.cachedPCoreMask != null){
            String text = config.cachedPCoreMask.isEmpty()
                ? "Detected CPU: Symmetric / < 8 P-threads (standard Windows scheduling)"
                : "Detected CPU P-Core mask: 0x" + config.cachedPCoreMask + " (cached)";
            pCoreToggle.setSubtitleText(text, LauncherTheme.MUTED);
        }else{
            pCoreToggle.setSubtitleText("P-core affinity will be detected automatically on first launch.", LauncherTheme.MUTED);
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
                buildPill.setValue("Not Found", LauncherTheme.AMBER, "Select a local Mindustry.jar in Settings");
            }
        }else{
            String tag = config.installedTag == null ? "" : config.installedTag.trim();
            if(!probeCfg.localJarPath.isEmpty() && Files.isRegularFile(Paths.get(probeCfg.localJarPath))){
                Path p = Paths.get(probeCfg.localJarPath);
                buildPill.setValue(p.getFileName().toString(), LauncherTheme.GREEN, p.toAbsolutePath().toString());
            }else if(launcherDir != null && Files.isRegularFile(launcherDir.resolve("Mindustry.jar"))){
                buildPill.setValue("Mindustry.jar", LauncherTheme.GREEN, launcherDir.resolve("Mindustry.jar").toAbsolutePath().toString());
            }else if(!tag.isEmpty()){
                buildPill.setValue(tag, LauncherTheme.GREEN, "Installed release tag: " + tag);
            }else{
                buildPill.setValue("Auto / GitHub", LauncherTheme.GOLD, "Will resolve from GitHub Releases or local folder");
            }
        }

        // 2. CPU Affinity pill
        if(!SteamLocator.isWindows()){
            cpuPill.setValue("OS Default", LauncherTheme.MUTED, "Windows-only P-core pinning");
        }else if(!pCoreToggle.isSelected()){
            cpuPill.setValue("Disabled", LauncherTheme.MUTED, "P-core pinning is turned off in Settings");
        }else if(config.cachedPCoreMask != null){
            if(config.cachedPCoreMask.isEmpty()){
                cpuPill.setValue("Symmetric", LauncherTheme.GREEN, "All CPU cores are symmetric");
            }else{
                cpuPill.setValue("P-Core 0x" + config.cachedPCoreMask, LauncherTheme.GOLD, "Pinned to Performance Cores (0x" + config.cachedPCoreMask + ")");
            }
        }else{
            cpuPill.setValue("Auto Detect", LauncherTheme.GOLD, "Will detect Performance Cores on first launch");
        }

        // 3. Java Runtime pill
        int major = GameProcessLauncher.parseJavaMajorVersion(System.getProperty("java.version"));
        if(major >= 17){
            runtimePill.setValue("Java " + major, LauncherTheme.GREEN, "Running directly on Java " + System.getProperty("java.version"));
        }else if(major > 0){
            runtimePill.setValue("Java " + major + " \u2192 17+", LauncherTheme.GOLD,
                "Launcher running on Java " + major + "; game will automatically launch on Java 17+ / Steam JRE");
        }else{
            runtimePill.setValue("Java 17+ Auto", LauncherTheme.GOLD, "Automatically resolves a Java 17+ runtime");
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
            setStatus("Warning: failed to save config: " + ex.getMessage(), LauncherTheme.AMBER);
        }
    }

    public void startBackgroundUpdateCheck(final boolean userInitiated){
        if(localTestMode || busy) return;
        String repo = config.githubRepo == null ? "" : config.githubRepo.trim();
        if(repo.isEmpty()){
            SwingUtilities.invokeLater(() -> {
                updateAvailable = false;
                availableUpdateTag = "";
                checkUpdateBtn.setButtonStyle(ModernButton.Style.SECONDARY);
                checkUpdateBtn.setText("Check Updates");
                checkUpdateBtn.setToolTipText("Configure a GitHub repo in Settings to enable update checks.");
            });
            return;
        }

        SwingUtilities.invokeLater(() -> {
            checkUpdateBtn.setEnabled(false);
            checkUpdateBtn.setButtonStyle(ModernButton.Style.SECONDARY);
            checkUpdateBtn.setText("Checking updates...");
            checkUpdateBtn.setToolTipText("Checking " + repo + " for newer releases...");
            if(userInitiated){
                setStatus("Checking " + repo + " for updates...", LauncherTheme.GOLD);
            }
        });

        Thread checker = new Thread(() -> {
            UpdateManager.UpdateCheckResult res = UpdateManager.checkForUpdate(config, dataDir);
            SwingUtilities.invokeLater(() -> {
                if(!busy){
                    checkUpdateBtn.setEnabled(true);
                }
                if(res.state() == UpdateManager.UpdateCheckResult.State.UPDATE_AVAILABLE){
                    updateAvailable = true;
                    availableUpdateTag = res.latestTag();
                    String btnLabel = availableUpdateTag.isEmpty() ? "\u2193 Install Update" : "\u2193 Update to " + availableUpdateTag;
                    checkUpdateBtn.setButtonStyle(ModernButton.Style.UPDATE);
                    checkUpdateBtn.setText(btnLabel);
                    checkUpdateBtn.setToolTipText("Click to download and SHA-256 verify " + res.assetName() + " (" + availableUpdateTag + ")");
                    if(!busy){
                        setStatus("Update available: " + (availableUpdateTag.isEmpty() ? res.assetName() : availableUpdateTag) + " \u2014 click to update.", LauncherTheme.GREEN);
                    }
                }else if(res.state() == UpdateManager.UpdateCheckResult.State.UP_TO_DATE){
                    updateAvailable = false;
                    availableUpdateTag = "";
                    checkUpdateBtn.setButtonStyle(ModernButton.Style.SECONDARY);
                    checkUpdateBtn.setText("\u2713 Up to date");
                    checkUpdateBtn.setToolTipText("Installed release " + res.latestTag() + " is current. Click to check again.");
                    if(userInitiated && !busy){
                        setStatus("Up to date (" + res.latestTag() + ").", LauncherTheme.GREEN);
                    }
                }else{
                    updateAvailable = false;
                    availableUpdateTag = "";
                    checkUpdateBtn.setButtonStyle(ModernButton.Style.SECONDARY);
                    checkUpdateBtn.setText("Check Updates");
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
                updateProgress("Checking CPU P-core affinity...", -1, -1);
                String mask = PCoreAffinity.resolveMask(config, dataDir, configFile);
                SwingUtilities.invokeLater(this::refreshAllStatus);

                Path gameJar;
                if(localTestMode){
                    gameJar = UpdateManager.resolveLocalTestJar(config, launcherDir);
                    String ts = UpdateManager.formatJarTimestamp(gameJar);
                    updateProgress("Using local build: " + gameJar.getFileName() + (ts.isEmpty() ? "" : " (" + ts + ")"), 1, 1);
                }else{
                    gameJar = UpdateManager.resolveOrUpdateJar(config, dataDir, configFile, launcherDir, new UpdateManager.ProgressListener(){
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
                        updateProgress("Launching MindustryS (" + gameJar.getFileName() + ", Standalone)...", 1, 1);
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
                            checkUpdateBtn.setText("\u2713 Up to date");
                            checkUpdateBtn.setToolTipText("Installed release " + config.installedTag + " is current. Click to check again.");
                        }
                        refreshAllStatus();
                        setStatus("Ready: " + resolvedJar.getFileName()
                            + (config.installedTag != null && !config.installedTag.trim().isEmpty() ? " (" + config.installedTag + ")" : ""),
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
                    setStatus("Error: " + ex.getMessage(), LauncherTheme.RED);
                });
            }
        }, "Launcher-Worker");
        worker.setDaemon(true);
        worker.start();
    }

    private void launchViaSteamHandoff(Path gameJar, String mask){
        String steamDirText = config.steamDir == null ? "" : config.steamDir.trim();
        if(steamDirText.isEmpty()){
            SwingUtilities.invokeLater(() -> showNoSteamFallbackPrompt("Steam Mindustry folder is not configured.", gameJar, mask));
            return;
        }

        Path steamPath = Paths.get(steamDirText);
        String affinityForHandoff = (SteamLocator.isWindows() && config.preferPCores && mask != null) ? mask : "";
        handoffCancelled.set(false);
        SteamHandoffManager.HandoffSession session = null;

        try{
            updateProgress("Preparing Steam handoff...", -1, -1);
            Path runtimeJar = GameProcessLauncher.stageRuntimeJar(gameJar, dataDir);
            session = SteamHandoffManager.prepareHandoff(steamPath, runtimeJar, dataDir, affinityForHandoff);
            activeHandoff = session;

            SwingUtilities.invokeLater(() -> {
                showSettingsView(false);
                settingsToggleBtn.setEnabled(false);
                cancelHandoffBtn.setEnabled(true);
                cancelHandoffBtn.setVisible(true);
                revalidate();
                repaint();
            });

            updateProgress("Waiting for Steam to launch MindustryS...", -1, -1);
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
            SwingUtilities.invokeLater(() -> showNoSteamFallbackPrompt("Steam launch cancelled. Vanilla Mindustry.json restored.", gameJar, mask));
        }catch(Throwable ex){
            if(session != null){
                session.restoreVanillaNow();
            }
            activeHandoff = null;
            String msg = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
            SwingUtilities.invokeLater(() -> showNoSteamFallbackPrompt("Steam launch failed: " + msg, gameJar, mask));
        }
    }

    private void showNoSteamFallbackPrompt(String reason, Path gameJar, String mask){
        cancelHandoffBtn.setVisible(false);
        settingsToggleBtn.setEnabled(true);
        busy = false;
        setButtonsEnabled(true);
        progressBar.setIndeterminate(false);
        progressBar.setValue(0);
        progressPctLabel.setText("");
        setStatus(reason, LauncherTheme.AMBER);

        String saveDetail = config.useSteamSavesWithoutSteam
            ? "Launch without Steam features using your Steam saves folder?\n\nWARNING: Modifying Steam saves without Steam running can trigger a Steam Cloud conflict the next time you launch through Steam."
            : "Launch without Steam features using an isolated local saves folder?\n(Steam Multiplayer, Workshop, and Steam Cloud will be disabled.)";

        if(showDarkConfirmDialog("Steam Launch Failed", reason + "\n\n" + saveDetail, "Launch Without Steam", "Cancel")){
            try{
                setStatus("Launching without Steam...", LauncherTheme.GOLD);
                GameProcessLauncher.launchWithoutSteam(gameJar, config, dataDir, mask, config.useSteamSavesWithoutSteam);
                progressBar.stopAnimation();
                dispose();
                System.exit(0);
            }catch(IOException ioe){
                setStatus("Error launching without Steam: " + ioe.getMessage(), LauncherTheme.RED);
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
        ModernButton cancelBtn = new ModernButton(cancelText, ModernButton.Style.SECONDARY);
        ModernButton okBtn = new ModernButton(confirmText, ModernButton.Style.PRIMARY);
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
        if(!current.isEmpty()){
            Path p = Paths.get(current);
            if(Files.isDirectory(p)) chooser.setCurrentDirectory(p.toFile());
        }
        if(chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION){
            target.setText(chooser.getSelectedFile().getAbsolutePath());
        }
    }

    private void chooseJarFile(JTextField target){
        FileDialog fd = new FileDialog(this, "Select Mindustry JAR", FileDialog.LOAD);
        fd.setFilenameFilter((dir, name) -> name.toLowerCase().endsWith(".jar"));
        String current = target.getText().trim();
        if(!current.isEmpty()){
            Path p = Paths.get(current).getParent();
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
