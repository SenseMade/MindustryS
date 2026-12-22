package mindustry.launcher;

import javax.swing.*;
import javax.swing.border.*;
import javax.swing.plaf.basic.*;
import java.awt.*;
import java.awt.event.*;
import java.io.*;
import java.nio.file.*;
import java.util.concurrent.atomic.*;

/**
 * Compact dark-themed Swing window for status, update progress, and optional configuration.
 */
public final class LauncherFrame extends JFrame{
    private static final Color BG = new Color(28, 30, 36);
    private static final Color PANEL_BG = new Color(37, 40, 48);
    private static final Color FIELD_BG = new Color(22, 24, 29);
    private static final Color FG = new Color(236, 239, 244);
    private static final Color MUTED = new Color(170, 178, 192);
    private static final Color ACCENT = new Color(255, 211, 127);

    private final LauncherConfig config;
    private final Path dataDir;
    private final Path configFile;
    private final Path launcherDir;
    private final boolean localTestMode;

    private final JLabel statusLabel = new JLabel("Initializing...");
    private final JProgressBar progressBar = new JProgressBar(0, 100);
    private final JButton quickSettingsBtn = new JButton("Settings");
    private final JButton cancelHandoffBtn = new JButton("Cancel & Restore Vanilla");
    private final JPanel settingsPanel = new JPanel(new GridBagLayout());

    private final JComboBox<String> modeCombo = new JComboBox<>(new String[]{"Steam (Saves & Multiplayer)", "Standalone"});
    private final JTextField steamDirField = new JTextField();
    private final JTextField githubRepoField = new JTextField();
    private final JTextField localJarField = new JTextField();
    private final JCheckBox pCoreCheck = new JCheckBox("Prefer Performance Cores on Hybrid CPUs (detect once per PC)");
    private final JCheckBox autoLaunchCheck = new JCheckBox("Auto-launch immediately after update check");
    private final JCheckBox useSteamSavesNoSteamCheck = new JCheckBox("Use Steam saves when launching without Steam (may cause Cloud conflict later)");
    private final JLabel pCoreInfoLabel = new JLabel();
    private final JLabel steamInfoLabel = new JLabel();
    private final JLabel localJarInfoLabel = new JLabel();

    private final JButton checkUpdateBtn = new JButton("Check Updates");
    private final JButton saveBtn = new JButton("Save");
    private final JButton launchBtn = new JButton("Launch Mindustry");

    private final AtomicBoolean cancelAutoLaunch = new AtomicBoolean(false);
    private final AtomicBoolean handoffCancelled = new AtomicBoolean(false);
    private volatile SteamHandoffManager.HandoffSession activeHandoff;
    private volatile boolean busy = false;

    public LauncherFrame(LauncherConfig config, Path dataDir, Path configFile, Path launcherDir, boolean showSettingsImmediately){
        this(config, dataDir, configFile, launcherDir, showSettingsImmediately, false);
    }

    public LauncherFrame(LauncherConfig config, Path dataDir, Path configFile, Path launcherDir, boolean showSettingsImmediately, boolean localTestMode){
        super(localTestMode ? "Mindustry Local Test Launcher" : "Mindustry Multi-Core Launcher");
        this.config = config;
        this.dataDir = dataDir;
        this.configFile = configFile;
        this.launcherDir = launcherDir;
        this.localTestMode = localTestMode;

        setDefaultCloseOperation(WindowConstants.EXIT_ON_CLOSE);
        setResizable(false);
        addWindowListener(new WindowAdapter(){
            @Override
            public void windowClosing(WindowEvent e){
                handoffCancelled.set(true);
                SteamHandoffManager.HandoffSession session = activeHandoff;
                if(session != null){
                    session.restoreVanillaNow();
                }
            }
        });
        buildUi();
        populateFromConfig();
        setSettingsVisible(showSettingsImmediately);
        setLocationRelativeTo(null);
    }

    private void buildUi(){
        JPanel root = new JPanel(new BorderLayout(0, 10));
        root.setBackground(BG);
        root.setBorder(new EmptyBorder(14, 16, 14, 16));

        JPanel header = new JPanel(new BorderLayout(8, 6));
        header.setOpaque(false);

        JLabel title = new JLabel(localTestMode ? "Mindustry Local Test" : "Mindustry Multi-Core");
        title.setForeground(ACCENT);
        title.setFont(title.getFont().deriveFont(Font.BOLD, 16f));

        quickSettingsBtn.addActionListener(e -> {
            cancelAutoLaunch.set(true);
            setSettingsVisible(true);
            setStatus("Auto-launch paused. Adjust settings and click Launch.");
        });
        styleButton(quickSettingsBtn, false);

        cancelHandoffBtn.addActionListener(e -> {
            handoffCancelled.set(true);
            cancelHandoffBtn.setEnabled(false);
            setStatus("Cancelling Steam launch and restoring vanilla Mindustry.json...");
        });
        styleButton(cancelHandoffBtn, false);
        cancelHandoffBtn.setVisible(false);

        JPanel topButtons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        topButtons.setOpaque(false);
        topButtons.add(cancelHandoffBtn);
        topButtons.add(quickSettingsBtn);

        JPanel topRow = new JPanel(new BorderLayout());
        topRow.setOpaque(false);
        topRow.add(title, BorderLayout.WEST);
        topRow.add(topButtons, BorderLayout.EAST);

        statusLabel.setForeground(FG);
        statusLabel.setPreferredSize(new Dimension(460, 20));

        progressBar.setUI(new BasicProgressBarUI());
        progressBar.setOpaque(true);
        progressBar.setIndeterminate(true);
        progressBar.setPreferredSize(new Dimension(460, 14));
        progressBar.setBackground(FIELD_BG);
        progressBar.setForeground(ACCENT);
        progressBar.setBorderPainted(false);

        header.add(topRow, BorderLayout.NORTH);
        header.add(statusLabel, BorderLayout.CENTER);
        header.add(progressBar, BorderLayout.SOUTH);

        settingsPanel.setBackground(PANEL_BG);
        settingsPanel.setBorder(new CompoundBorder(
            new LineBorder(new Color(55, 60, 72)),
            new EmptyBorder(12, 12, 12, 12)
        ));

        GridBagConstraints gbc = new GridBagConstraints();
        gbc.insets = new Insets(4, 4, 4, 4);
        gbc.fill = GridBagConstraints.HORIZONTAL;
        gbc.anchor = GridBagConstraints.WEST;

        int row = 0;
        addFieldRow(settingsPanel, gbc, row++, "Launch Mode:", modeCombo, null);

        JButton browseSteam = new JButton("Browse...");
        styleButton(browseSteam, false);
        browseSteam.addActionListener(e -> {
            chooseDirectory(steamDirField, "Select Steam Mindustry Folder");
            refreshLocalTestHints();
        });
        addFieldRow(settingsPanel, gbc, row++, "Steam Folder:", steamDirField, browseSteam);

        if(localTestMode){
            steamInfoLabel.setFont(steamInfoLabel.getFont().deriveFont(11f));
            gbc.gridx = 0;
            gbc.gridy = row++;
            gbc.gridwidth = 3;
            gbc.weightx = 1.0;
            settingsPanel.add(steamInfoLabel, gbc);
        }

        JButton browseJar = new JButton("Browse...");
        styleButton(browseJar, false);
        browseJar.addActionListener(e -> {
            chooseJarFile(localJarField);
            refreshLocalTestHints();
        });
        addFieldRow(settingsPanel, gbc, row++, localTestMode ? "Local JAR (auto if blank):" : "Local JAR (optional):", localJarField, browseJar);

        if(localTestMode){
            localJarInfoLabel.setFont(localJarInfoLabel.getFont().deriveFont(11f));
            gbc.gridx = 0;
            gbc.gridy = row++;
            gbc.gridwidth = 3;
            gbc.weightx = 1.0;
            settingsPanel.add(localJarInfoLabel, gbc);
        }

        if(!localTestMode){
            addFieldRow(settingsPanel, gbc, row++, "GitHub Repo:", githubRepoField, null);
        }

        styleCheckBox(pCoreCheck);
        gbc.gridx = 0;
        gbc.gridy = row++;
        gbc.gridwidth = 3;
        gbc.weightx = 1.0;
        settingsPanel.add(pCoreCheck, gbc);

        pCoreInfoLabel.setForeground(MUTED);
        pCoreInfoLabel.setFont(pCoreInfoLabel.getFont().deriveFont(11f));
        gbc.gridy = row++;
        settingsPanel.add(pCoreInfoLabel, gbc);

        if(localTestMode){
            autoLaunchCheck.setText("Auto-launch local build immediately");
            launchBtn.setText("Launch Local Build");
        }
        styleCheckBox(autoLaunchCheck);
        gbc.gridy = row++;
        settingsPanel.add(autoLaunchCheck, gbc);

        styleCheckBox(useSteamSavesNoSteamCheck);
        gbc.gridy = row++;
        settingsPanel.add(useSteamSavesNoSteamCheck, gbc);

        JPanel buttonBar = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        buttonBar.setOpaque(false);
        gbc.gridy = row;
        gbc.insets = new Insets(10, 4, 0, 4);

        styleButton(checkUpdateBtn, false);
        styleButton(saveBtn, false);
        styleButton(launchBtn, true);

        checkUpdateBtn.addActionListener(e -> runAction(false));
        saveBtn.addActionListener(e -> {
            saveUiToConfig(false);
            refreshLocalTestHints();
            setStatus("Settings saved.");
        });
        launchBtn.addActionListener(e -> runAction(true));

        if(!localTestMode){
            buttonBar.add(checkUpdateBtn);
        }
        buttonBar.add(saveBtn);
        buttonBar.add(launchBtn);
        settingsPanel.add(buttonBar, gbc);

        root.add(header, BorderLayout.NORTH);
        root.add(settingsPanel, BorderLayout.CENTER);
        setContentPane(root);
    }

    private void addFieldRow(JPanel panel, GridBagConstraints gbc, int row, String labelText, JComponent field, JButton extraBtn){
        JLabel label = new JLabel(labelText);
        label.setForeground(FG);

        if(field instanceof JTextField){
            JTextField tf = (JTextField)field;
            tf.setOpaque(true);
            tf.setBackground(FIELD_BG);
            tf.setForeground(FG);
            tf.setCaretColor(FG);
            tf.setBorder(new CompoundBorder(new LineBorder(new Color(66, 72, 86)), new EmptyBorder(4, 6, 4, 6)));
            tf.setPreferredSize(new Dimension(240, 26));
        }else if(field instanceof JComboBox<?>){
            JComboBox<?> cb = (JComboBox<?>)field;
            cb.setUI(new BasicComboBoxUI(){
                @Override
                protected JButton createArrowButton(){
                    JButton arrow = new BasicArrowButton(
                        BasicArrowButton.SOUTH,
                        new Color(56, 62, 74),
                        new Color(66, 72, 86),
                        FG,
                        new Color(66, 72, 86)
                    );
                    arrow.setBorder(new LineBorder(new Color(66, 72, 86)));
                    return arrow;
                }
            });
            cb.setOpaque(true);
            cb.setBackground(FIELD_BG);
            cb.setForeground(FG);
            cb.setBorder(new LineBorder(new Color(66, 72, 86)));
            cb.setFocusable(false);
            cb.setRenderer(new DefaultListCellRenderer(){
                @Override
                public Component getListCellRendererComponent(JList<?> list, Object value, int index, boolean isSelected, boolean cellHasFocus){
                    super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus);
                    setOpaque(true);
                    setBackground(isSelected ? new Color(70, 82, 102) : FIELD_BG);
                    setForeground(FG);
                    setBorder(new EmptyBorder(4, 6, 4, 6));
                    return this;
                }
            });
        }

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
            panel.add(extraBtn, gbc);
        }
    }

    private static void styleCheckBox(JCheckBox cb){
        cb.setOpaque(false);
        cb.setForeground(FG);
        cb.setFocusPainted(false);
    }

    private static void styleButton(JButton btn, boolean primary){
        Color bg = primary ? new Color(75, 118, 72) : new Color(56, 62, 74);
        Color border = primary ? new Color(102, 152, 98) : new Color(80, 88, 104);
        btn.setUI(new BasicButtonUI());
        btn.setOpaque(true);
        btn.setContentAreaFilled(true);
        btn.setBorderPainted(true);
        btn.setFocusPainted(false);
        btn.setBackground(bg);
        btn.setForeground(FG);
        btn.setBorder(new CompoundBorder(new LineBorder(border), new EmptyBorder(6, 12, 6, 12)));
    }

    private void populateFromConfig(){
        modeCombo.setSelectedIndex(config.isSteamMode() ? 0 : 1);
        steamDirField.setText(config.steamDir == null ? "" : config.steamDir);
        githubRepoField.setText(config.githubRepo == null ? "" : config.githubRepo);
        localJarField.setText(config.localJarPath == null ? "" : config.localJarPath);
        pCoreCheck.setSelected(config.preferPCores);
        autoLaunchCheck.setSelected(config.autoLaunch);
        useSteamSavesNoSteamCheck.setSelected(config.useSteamSavesWithoutSteam);
        refreshPCoreLabel();
        refreshLocalTestHints();
    }

    private void refreshLocalTestHints(){
        if(!localTestMode) return;
        String steamText = steamDirField.getText().trim();
        Path steamPath = steamText.isEmpty() ? null : Paths.get(steamText);
        if(SteamLocator.hasSteamMindustryJson(steamPath)){
            steamInfoLabel.setForeground(MUTED);
            steamInfoLabel.setText("Detected Mindustry.json");
        }else{
            steamInfoLabel.setForeground(ACCENT);
            steamInfoLabel.setText("Mindustry.json not found in this folder — click Browse to select Steam Mindustry");
        }

        LauncherConfig probeCfg = new LauncherConfig();
        probeCfg.localJarPath = localJarField.getText().trim();
        try{
            Path resolved = UpdateManager.resolveLocalTestJar(probeCfg, launcherDir);
            String ts = UpdateManager.formatJarTimestamp(resolved);
            localJarInfoLabel.setForeground(MUTED);
            localJarInfoLabel.setText("Detected JAR: " + resolved.toAbsolutePath().normalize() + (ts.isEmpty() ? "" : " (" + ts + ")"));
        }catch(IOException ex){
            localJarInfoLabel.setForeground(ACCENT);
            localJarInfoLabel.setText("No local Mindustry.jar detected — click Browse to select one");
        }
    }

    private void refreshPCoreLabel(){
        if(!SteamLocator.isWindows()){
            pCoreInfoLabel.setText("P-core affinity detection is only active on Windows.");
        }else if(config.cachedPCoreMask != null){
            String text = config.cachedPCoreMask.isEmpty()
                ? "Detected CPU: Symmetric / < 8 P-threads (default Windows scheduling)"
                : "Detected CPU P-Core mask: 0x" + config.cachedPCoreMask + " (cached)";
            pCoreInfoLabel.setText(text);
        }else{
            pCoreInfoLabel.setText("P-core affinity will be detected once on first launch.");
        }
    }

    private void saveUiToConfig(boolean clearFirstRun){
        config.mode = modeCombo.getSelectedIndex() == 0 ? "steam" : "standalone";
        config.steamDir = steamDirField.getText().trim();
        config.githubRepo = localTestMode ? "" : githubRepoField.getText().trim();
        config.localJarPath = localJarField.getText().trim();
        config.preferPCores = pCoreCheck.isSelected();
        config.autoLaunch = autoLaunchCheck.isSelected();
        config.useSteamSavesWithoutSteam = useSteamSavesNoSteamCheck.isSelected();
        if(clearFirstRun){
            config.firstRun = false;
        }
        try{
            config.save(configFile);
        }catch(IOException ex){
            setStatus("Warning: failed to save config: " + ex.getMessage());
        }
    }

    private void setSettingsVisible(boolean visible){
        settingsPanel.setVisible(visible);
        quickSettingsBtn.setVisible(!visible);
        pack();
        setLocationRelativeTo(null);
    }

    public void startAutoLaunchSequence(){
        runActionInternal(true, true);
    }

    private void runAction(boolean launchAfter){
        if(busy) return;
        saveUiToConfig(launchAfter);
        runActionInternal(launchAfter, false);
    }

    private void runActionInternal(boolean launchAfter, boolean allowCancel){
        if(busy) return;
        busy = true;
        setButtonsEnabled(false);
        progressBar.setIndeterminate(true);

        Thread worker = new Thread(() -> {
            try{
                updateProgress("Checking CPU P-core affinity...", -1, -1);
                String mask = PCoreAffinity.resolveMask(config, dataDir, configFile);
                    SwingUtilities.invokeLater(new Runnable(){
                        @Override
                        public void run(){
                            refreshPCoreLabel();
                        }
                    });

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
                    });
                    return;
                }

                if(launchAfter){
                    config.firstRun = false;
                    config.save(configFile);
                    if(!config.isSteamMode()){
                        updateProgress("Launching Mindustry (" + gameJar.getFileName() + ", Standalone)...", 1, 1);
                        GameProcessLauncher.launchWithoutSteam(gameJar, config, dataDir, mask, config.useSteamSavesWithoutSteam);
                        SwingUtilities.invokeLater(() -> {
                            dispose();
                            System.exit(0);
                        });
                    }else{
                        launchViaSteamHandoff(gameJar, mask);
                    }
                }else{
                    SwingUtilities.invokeLater(() -> {
                        busy = false;
                        setButtonsEnabled(true);
                        progressBar.setIndeterminate(false);
                        progressBar.setValue(100);
                        setStatus("Ready: " + gameJar.getFileName()
                            + (config.installedTag != null && !config.installedTag.trim().isEmpty() ? " (" + config.installedTag + ")" : ""));
                    });
                }
            }catch(Throwable ex){
                SwingUtilities.invokeLater(() -> {
                    busy = false;
                    setButtonsEnabled(true);
                    progressBar.setIndeterminate(false);
                    progressBar.setValue(0);
                    setSettingsVisible(true);
                    setStatus("Error: " + ex.getMessage());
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
            session = SteamHandoffManager.prepareHandoff(steamPath, gameJar, dataDir, affinityForHandoff);
            activeHandoff = session;

            SwingUtilities.invokeLater(() -> {
                quickSettingsBtn.setVisible(false);
                cancelHandoffBtn.setEnabled(true);
                cancelHandoffBtn.setVisible(true);
                pack();
                setLocationRelativeTo(null);
            });

            updateProgress("Waiting for Steam to start Mindustry...", -1, -1);
            SteamLocator.openSteamGameUri("1127400");

            while(!handoffCancelled.get()){
                if(session.isAcknowledged()){
                    session.cleanupAfterAck();
                    activeHandoff = null;
                    SwingUtilities.invokeLater(() -> {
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
        busy = false;
        setButtonsEnabled(true);
        progressBar.setIndeterminate(false);
        progressBar.setValue(0);
        setSettingsVisible(true);
        setStatus(reason);

        String saveDetail = config.useSteamSavesWithoutSteam
            ? "Launch without Steam features using your Steam saves folder?\n\nWARNING: Modifying Steam saves without Steam running can trigger a Steam Cloud conflict the next time you launch through Steam."
            : "Launch without Steam features using an isolated local saves folder?\n(Steam Multiplayer, Workshop, and Steam Cloud will be disabled.)";

        int msgType = config.useSteamSavesWithoutSteam ? JOptionPane.WARNING_MESSAGE : JOptionPane.QUESTION_MESSAGE;
        Object[] options = {"Launch Without Steam", "Cancel"};
        int choice = JOptionPane.showOptionDialog(
            this,
            reason + "\n\n" + saveDetail,
            "Steam Launch Unavailable",
            JOptionPane.YES_NO_OPTION,
            msgType,
            null,
            options,
            options[1]
        );

        if(choice == 0){
            try{
                setStatus("Launching without Steam...");
                GameProcessLauncher.launchWithoutSteam(gameJar, config, dataDir, mask, config.useSteamSavesWithoutSteam);
                dispose();
                System.exit(0);
            }catch(IOException ioe){
                setStatus("Error launching without Steam: " + ioe.getMessage());
            }
        }
    }

    private void setButtonsEnabled(boolean enabled){
        checkUpdateBtn.setEnabled(enabled);
        saveBtn.setEnabled(enabled);
        launchBtn.setEnabled(enabled);
    }

    public void setStatus(String text){
        if(SwingUtilities.isEventDispatchThread()){
            statusLabel.setText(text);
        }else{
            SwingUtilities.invokeLater(() -> statusLabel.setText(text));
        }
    }

    public void updateProgress(String status, long read, long total){
        SwingUtilities.invokeLater(() -> {
            statusLabel.setText(status);
            if(total > 0){
                progressBar.setIndeterminate(false);
                int pct = (int)Math.min(100L, Math.max(0L, (read * 100L) / total));
                progressBar.setValue(pct);
            }else if(read >= 0 && total == 1){
                progressBar.setIndeterminate(false);
                progressBar.setValue(100);
            }else{
                progressBar.setIndeterminate(true);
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
        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle("Select Mindustry JAR");
        chooser.setFileSelectionMode(JFileChooser.FILES_ONLY);
        String current = target.getText().trim();
        if(!current.isEmpty()){
            Path p = Paths.get(current).getParent();
            if(p != null && Files.isDirectory(p)) chooser.setCurrentDirectory(p.toFile());
        }else if(launcherDir != null && Files.isDirectory(launcherDir)){
            chooser.setCurrentDirectory(launcherDir.toFile());
        }
        if(chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION){
            target.setText(chooser.getSelectedFile().getAbsolutePath());
        }
    }
}
