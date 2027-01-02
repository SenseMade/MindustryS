package mindustry.launcher;

import javax.swing.*;
import javax.swing.border.*;
import java.awt.*;
import java.awt.event.*;
import java.awt.geom.*;

/**
 * Modern dark-industrial Java2D/Swing design system for the MindustryS Launcher.
 * Pure Java 8+ Swing/Java2D with zero external dependencies so double-clicking on Java 8 works out of the box.
 */
final class LauncherTheme{
    // Core Obsidian + Surge Gold palette (matches in-game MindustryS branding)
    static final Color BG = new Color(14, 17, 23);
    static final Color HEADER_TOP = new Color(21, 26, 36);
    static final Color HEADER_BOTTOM = new Color(15, 19, 27);
    static final Color CARD_BG = new Color(22, 27, 37);
    static final Color CARD_HOVER = new Color(29, 36, 49);
    static final Color CARD_SELECTED = new Color(26, 32, 44);
    static final Color FIELD_BG = new Color(12, 15, 20);
    static final Color BORDER = new Color(39, 48, 66);
    static final Color BORDER_STRONG = new Color(56, 68, 92);
    static final Color WINDOW_BORDER = new Color(48, 58, 78);

    static final Color FG = new Color(235, 240, 248);
    static final Color MUTED = new Color(142, 154, 176);
    static final Color SUBTLE = new Color(96, 108, 130);

    static final Color GOLD = new Color(255, 211, 127);
    static final Color GOLD_BRIGHT = new Color(255, 227, 163);
    static final Color GOLD_DEEP = new Color(224, 162, 62);
    static final Color GOLD_TEXT_DARK = new Color(18, 20, 26);

    static final Color GREEN = new Color(92, 224, 155);
    static final Color AMBER = new Color(245, 176, 65);
    static final Color RED = new Color(240, 100, 110);
    static final Color RED_BG = new Color(56, 26, 32);
    static final Color RED_BG_HOVER = new Color(78, 34, 42);

    private static final String FONT_FAMILY = pickFontFamily(new String[]{"Segoe UI", "SF Pro Display", "Inter", "Ubuntu", "SansSerif"});
    private static final String CJK_FONT_FAMILY = pickFontFamily(new String[]{"Microsoft YaHei UI", "Microsoft YaHei", "PingFang SC", "Noto Sans CJK SC", "WenQuanYi Micro Hei", "Dialog"});

    private LauncherTheme(){
    }

    private static String pickFontFamily(String[] preferred){
        String[] available = GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames();
        for(String pref : preferred){
            for(String avail : available){
                if(pref.equalsIgnoreCase(avail)){
                    return avail;
                }
            }
        }
        return Font.DIALOG;
    }

    static Font font(int style, float size){
        String fam = LauncherI18n.isChinese() ? CJK_FONT_FAMILY : FONT_FAMILY;
        return new Font(fam, style, Math.round(size)).deriveFont(size);
    }

    static void applyHints(Graphics2D g){
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_LCD_HRGB);
        g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
    }

    /** Rounded dark card panel with subtle border. */
    static class CardPanel extends JPanel{
        private final int radius;
        private Color fill = CARD_BG;
        private Color borderColor = BORDER;

        CardPanel(LayoutManager layout, int radius){
            super(layout);
            this.radius = radius;
            setOpaque(false);
        }

        void setColors(Color fill, Color borderColor){
            this.fill = fill;
            this.borderColor = borderColor;
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g){
            Graphics2D g2 = (Graphics2D)g.create();
            applyHints(g2);
            int w = getWidth();
            int h = getHeight();
            Shape rr = new RoundRectangle2D.Float(0.5f, 0.5f, w - 1f, h - 1f, radius, radius);
            g2.setColor(fill);
            g2.fill(rr);
            g2.setColor(borderColor);
            g2.setStroke(new BasicStroke(1f));
            g2.draw(rr);
            g2.dispose();
            super.paintComponent(g);
        }
    }

    /** Pill-shaped button supporting Primary (Surge Gold), Secondary (Dark Slate), Ghost, and Danger styles. */
    static final class ModernButton extends JButton{
        enum Style{
            PRIMARY,
            SECONDARY,
            UPDATE,
            GHOST,
            DANGER
        }

        private Style style;
        private boolean hovered = false;
        private boolean pressed = false;
        private int radius = 9;
        private boolean showPlayGlyph = false;

        ModernButton(String text, Style style){
            super(text);
            this.style = style;
            setOpaque(false);
            setContentAreaFilled(false);
            setBorderPainted(false);
            setFocusPainted(false);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            setFont(style == Style.PRIMARY ? font(Font.BOLD, 13f) : font(Font.BOLD, 12f));
            setBorder(style == Style.PRIMARY ? new EmptyBorder(10, 20, 10, 22) : new EmptyBorder(8, 14, 8, 14));

            addMouseListener(new MouseAdapter(){
                @Override
                public void mouseEntered(MouseEvent e){
                    hovered = true;
                    repaint();
                }

                @Override
                public void mouseExited(MouseEvent e){
                    hovered = false;
                    pressed = false;
                    repaint();
                }

                @Override
                public void mousePressed(MouseEvent e){
                    if(isEnabled()){
                        pressed = true;
                        repaint();
                    }
                }

                @Override
                public void mouseReleased(MouseEvent e){
                    pressed = false;
                    repaint();
                }
            });
        }

        void setShowPlayGlyph(boolean showPlayGlyph){
            this.showPlayGlyph = showPlayGlyph;
            repaint();
        }

        void setRadius(int radius){
            this.radius = radius;
            repaint();
        }

        void setButtonStyle(Style style){
            this.style = style;
            repaint();
        }

        void refreshFont(){
            setFont(style == Style.PRIMARY ? font(Font.BOLD, 13f) : font(Font.BOLD, 12f));
            revalidate();
            repaint();
        }

        @Override
        public Dimension getPreferredSize(){
            Dimension d = super.getPreferredSize();
            if(showPlayGlyph){
                d = new Dimension(d.width + 16, d.height);
            }
            return d;
        }

        @Override
        protected void paintComponent(Graphics g){
            Graphics2D g2 = (Graphics2D)g.create();
            applyHints(g2);

            int w = getWidth();
            int h = getHeight();
            boolean en = isEnabled();
            Shape rr = new RoundRectangle2D.Float(0.5f, 0.5f, w - 1f, h - 1f, radius, radius);

            if(style == Style.PRIMARY){
                if(!en){
                    g2.setColor(new Color(74, 68, 56));
                    g2.fill(rr);
                }else{
                    Color top = pressed ? GOLD_DEEP : (hovered ? GOLD_BRIGHT : new Color(255, 217, 138));
                    Color bot = pressed ? new Color(196, 138, 46) : (hovered ? GOLD : GOLD_DEEP);
                    g2.setPaint(new GradientPaint(0, 0, top, 0, h, bot));
                    g2.fill(rr);

                    // Subtle top specular highlight
                    g2.setColor(new Color(255, 255, 255, hovered ? 90 : 60));
                    g2.setStroke(new BasicStroke(1f));
                    g2.draw(new RoundRectangle2D.Float(1f, 1f, w - 2f, h - 2f, radius - 1, radius - 1));
                }
            }else if(style == Style.UPDATE){
                Color bg = !en ? new Color(24, 38, 34) : (pressed ? new Color(26, 68, 52) : (hovered ? new Color(34, 86, 66) : new Color(24, 62, 48)));
                g2.setColor(bg);
                g2.fill(rr);
                g2.setColor(en ? new Color(92, 224, 155, hovered ? 235 : 175) : new Color(56, 98, 78));
                g2.setStroke(new BasicStroke(1.25f));
                g2.draw(rr);
            }else if(style == Style.DANGER){
                Color bg = !en ? new Color(40, 26, 30) : (pressed ? new Color(92, 36, 46) : (hovered ? RED_BG_HOVER : RED_BG));
                g2.setColor(bg);
                g2.fill(rr);
                g2.setColor(en ? new Color(240, 100, 110, hovered ? 190 : 125) : new Color(96, 56, 62));
                g2.draw(rr);
            }else if(style == Style.GHOST){
                if(hovered && en){
                    g2.setColor(new Color(255, 255, 255, pressed ? 24 : 15));
                    g2.fill(rr);
                }
            }else{
                Color bg = !en ? new Color(24, 28, 36) : (pressed ? new Color(26, 32, 44) : (hovered ? new Color(39, 48, 66) : new Color(30, 37, 51)));
                g2.setColor(bg);
                g2.fill(rr);
                g2.setColor(en ? (hovered ? BORDER_STRONG : BORDER) : new Color(36, 42, 54));
                g2.draw(rr);
            }

            Color textCol;
            if(!en){
                textCol = SUBTLE;
            }else if(style == Style.PRIMARY){
                textCol = GOLD_TEXT_DARK;
            }else if(style == Style.UPDATE){
                textCol = new Color(172, 248, 208);
            }else if(style == Style.DANGER){
                textCol = new Color(255, 168, 174);
            }else if(style == Style.GHOST){
                textCol = hovered ? FG : MUTED;
            }else{
                textCol = FG;
            }

            g2.setFont(getFont());
            FontMetrics fm = g2.getFontMetrics();
            String label = getText() == null ? "" : getText();
            int textW = fm.stringWidth(label);
            int glyphW = showPlayGlyph ? 14 : 0;
            int totalW = textW + glyphW;
            int startX = (w - totalW) / 2;
            int baselineY = (h - fm.getHeight()) / 2 + fm.getAscent();

            g2.setColor(textCol);
            if(showPlayGlyph){
                float cy = h / 2f;
                Path2D tri = new Path2D.Float();
                tri.moveTo(startX, cy - 4.5f);
                tri.lineTo(startX + 7.5f, cy);
                tri.lineTo(startX, cy + 4.5f);
                tri.closePath();
                g2.fill(tri);
                startX += 14;
            }
            g2.drawString(label, startX, baselineY);
            g2.dispose();
        }
    }

    /** Crisp vector window control button (minimize or close) for frameless chrome. */
    static final class WindowControlButton extends JButton{
        private final boolean isClose;
        private boolean hovered = false;

        WindowControlButton(boolean isClose){
            this.isClose = isClose;
            setOpaque(false);
            setContentAreaFilled(false);
            setBorderPainted(false);
            setFocusPainted(false);
            setPreferredSize(new Dimension(32, 28));
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            setToolTipText(isClose ? "Close" : "Minimize");
            addMouseListener(new MouseAdapter(){
                @Override
                public void mouseEntered(MouseEvent e){ hovered = true; repaint(); }
                @Override
                public void mouseExited(MouseEvent e){ hovered = false; repaint(); }
            });
        }

        @Override
        protected void paintComponent(Graphics g){
            Graphics2D g2 = (Graphics2D)g.create();
            applyHints(g2);
            int w = getWidth();
            int h = getHeight();
            if(hovered){
                g2.setColor(isClose ? new Color(215, 66, 78, 220) : new Color(255, 255, 255, 20));
                g2.fill(new RoundRectangle2D.Float(2, 2, w - 4, h - 4, 7, 7));
            }
            g2.setColor(hovered ? Color.WHITE : MUTED);
            g2.setStroke(new BasicStroke(1.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            float cx = w / 2f;
            float cy = h / 2f;
            if(isClose){
                g2.draw(new Line2D.Float(cx - 4.2f, cy - 4.2f, cx + 4.2f, cy + 4.2f));
                g2.draw(new Line2D.Float(cx + 4.2f, cy - 4.2f, cx - 4.2f, cy + 4.2f));
            }else{
                g2.draw(new Line2D.Float(cx - 4.5f, cy + 1f, cx + 4.5f, cy + 1f));
            }
            g2.dispose();
        }
    }

    /** Modern clickable Launch Mode card (replaces old JComboBox). */
    static final class ModeCard extends JPanel{
        private String title;
        private String subtitle;
        private final boolean steamIcon;
        private boolean selected;
        private boolean hovered;
        private String badgeText = "";
        private Color badgeColor = GREEN;
        private Runnable onSelect;

        ModeCard(String title, String subtitle, boolean steamIcon){
            this.title = title;
            this.subtitle = subtitle;
            this.steamIcon = steamIcon;
            setOpaque(false);
            setPreferredSize(new Dimension(236, 92));
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            addMouseListener(new MouseAdapter(){
                @Override
                public void mouseEntered(MouseEvent e){ hovered = true; repaint(); }
                @Override
                public void mouseExited(MouseEvent e){ hovered = false; repaint(); }
                @Override
                public void mousePressed(MouseEvent e){
                    if(isEnabled() && onSelect != null){
                        onSelect.run();
                    }
                }
            });
        }

        void setOnSelect(Runnable onSelect){
            this.onSelect = onSelect;
        }

        void setSelected(boolean selected){
            this.selected = selected;
            repaint();
        }

        boolean isSelected(){
            return selected;
        }

        void setBadge(String text, Color color){
            this.badgeText = text == null ? "" : text;
            this.badgeColor = color == null ? MUTED : color;
            repaint();
        }

        void setTexts(String title, String subtitle){
            this.title = title == null ? "" : title;
            this.subtitle = subtitle == null ? "" : subtitle;
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g){
            Graphics2D g2 = (Graphics2D)g.create();
            applyHints(g2);
            int w = getWidth();
            int h = getHeight();
            Shape rr = new RoundRectangle2D.Float(1f, 1f, w - 2f, h - 2f, 12, 12);

            // Background fill
            g2.setColor(selected ? CARD_SELECTED : (hovered ? CARD_HOVER : CARD_BG));
            g2.fill(rr);

            // Subtle gold wash when selected
            if(selected){
                Shape oldClip = g2.getClip();
                g2.setClip(rr);
                g2.setPaint(new RadialGradientPaint(
                    new Point2D.Float(28f, 24f),
                    w * 0.85f,
                    new float[]{0f, 1f},
                    new Color[]{new Color(255, 211, 127, 34), new Color(255, 211, 127, 0)}
                ));
                g2.fillRect(0, 0, w, h);
                g2.setClip(oldClip);
            }

            // Border
            g2.setColor(selected ? GOLD : (hovered ? BORDER_STRONG : BORDER));
            g2.setStroke(new BasicStroke(selected ? 1.5f : 1f));
            g2.draw(rr);

            // Icon container
            int iconX = 14;
            int iconY = 14;
            int iconS = 32;
            g2.setColor(selected ? new Color(255, 211, 127, 32) : new Color(255, 255, 255, 10));
            g2.fill(new RoundRectangle2D.Float(iconX, iconY, iconS, iconS, 8, 8));
            g2.setColor(selected ? GOLD : MUTED);
            g2.setStroke(new BasicStroke(1.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            float icx = iconX + iconS / 2f;
            float icy = iconY + iconS / 2f;
            if(steamIcon){
                // Connected precision-link glyph
                g2.draw(new Ellipse2D.Float(icx - 7f, icy - 7f, 14f, 14f));
                g2.fill(new Ellipse2D.Float(icx + 0.5f, icy - 4.2f, 4.2f, 4.2f));
                g2.draw(new Line2D.Float(icx - 5.2f, icy + 3.8f, icx + 1.5f, icy - 1.5f));
                g2.fill(new Ellipse2D.Float(icx - 5.2f, icy + 1.4f, 3.6f, 3.6f));
            }else{
                // Standalone hex-core glyph
                Path2D hex = new Path2D.Float();
                for(int i = 0; i < 6; i++){
                    double a = Math.toRadians(60 * i - 30);
                    float px = icx + (float)(Math.cos(a) * 7.2);
                    float py = icy + (float)(Math.sin(a) * 7.2);
                    if(i == 0) hex.moveTo(px, py);
                    else hex.lineTo(px, py);
                }
                hex.closePath();
                g2.draw(hex);
                g2.fill(new Ellipse2D.Float(icx - 2.1f, icy - 2.1f, 4.2f, 4.2f));
            }

            // Radio indicator top-right
            int rx = w - 24;
            int ry = 16;
            if(selected){
                g2.setColor(GOLD);
                g2.fill(new Ellipse2D.Float(rx, ry, 12, 12));
                g2.setColor(GOLD_TEXT_DARK);
                g2.setStroke(new BasicStroke(1.8f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g2.draw(new Line2D.Float(rx + 3.2f, ry + 6.2f, rx + 5.2f, ry + 8.3f));
                g2.draw(new Line2D.Float(rx + 5.2f, ry + 8.3f, rx + 8.9f, ry + 4.1f));
            }else{
                g2.setColor(BORDER_STRONG);
                g2.setStroke(new BasicStroke(1.3f));
                g2.draw(new Ellipse2D.Float(rx, ry, 12, 12));
            }

            // Title & subtitle
            int tx = iconX + iconS + 11;
            int maxTitleW = rx - tx - 8;
            g2.setFont(font(Font.BOLD, 13.5f));
            g2.setColor(selected ? FG : new Color(212, 220, 232));
            g2.drawString(clipText(title, g2.getFontMetrics(), maxTitleW), tx, 28);

            g2.setFont(font(Font.PLAIN, 11f));
            g2.setColor(MUTED);
            g2.drawString(clipText(subtitle, g2.getFontMetrics(), w - tx - 12), tx, 44);

            // Bottom status pill line
            if(!badgeText.isEmpty()){
                int by = h - 16;
                g2.setColor(badgeColor);
                g2.fill(new Ellipse2D.Float(15, by - 6.5f, 6.5f, 6.5f));
                g2.setFont(font(Font.PLAIN, 11f));
                g2.setColor(new Color(
                    (badgeColor.getRed() * 2 + FG.getRed()) / 3,
                    (badgeColor.getGreen() * 2 + FG.getGreen()) / 3,
                    (badgeColor.getBlue() * 2 + FG.getBlue()) / 3
                ));
                g2.drawString(clipText(badgeText, g2.getFontMetrics(), w - 38), 26, by);
            }

            g2.dispose();
        }
    }

    /** Compact rounded telemetry chip (Build / CPU / Runtime). */
    static final class TelemetryPill extends JPanel{
        private String label;
        private String value = "";
        private Color dotColor = MUTED;

        TelemetryPill(String label){
            this.label = label;
            setOpaque(false);
            setPreferredSize(new Dimension(150, 44));
        }

        void setLabel(String label){
            this.label = label == null ? "" : label;
            repaint();
        }

        void setValue(String value, Color dotColor, String tooltip){
            this.value = value == null ? "" : value;
            this.dotColor = dotColor == null ? MUTED : dotColor;
            setToolTipText(tooltip);
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g){
            Graphics2D g2 = (Graphics2D)g.create();
            applyHints(g2);
            int w = getWidth();
            int h = getHeight();
            Shape rr = new RoundRectangle2D.Float(0.5f, 0.5f, w - 1f, h - 1f, 9, 9);
            g2.setColor(new Color(18, 22, 31));
            g2.fill(rr);
            g2.setColor(BORDER);
            g2.setStroke(new BasicStroke(1f));
            g2.draw(rr);

            g2.setFont(font(Font.BOLD, 9.5f));
            g2.setColor(SUBTLE);
            g2.drawString(label.toUpperCase(), 11, 16);

            g2.setColor(dotColor);
            g2.fill(new Ellipse2D.Float(11, 25, 6, 6));

            g2.setFont(font(Font.BOLD, 11.5f));
            g2.setColor(FG);
            FontMetrics fm = g2.getFontMetrics();
            String display = clipText(value, fm, w - 30);
            g2.drawString(display, 22, 32);

            g2.dispose();
        }
    }

    /** Sleek rounded dark text field with Surge Gold focus ring. */
    static final class ModernTextField extends JTextField{
        private boolean focused = false;

        ModernTextField(){
            setOpaque(false);
            setForeground(FG);
            setCaretColor(GOLD);
            setSelectionColor(new Color(255, 211, 127, 70));
            setSelectedTextColor(FG);
            setFont(font(Font.PLAIN, 12f));
            setBorder(new EmptyBorder(7, 10, 7, 10));
            setPreferredSize(new Dimension(260, 32));
            addFocusListener(new FocusAdapter(){
                @Override public void focusGained(FocusEvent e){ focused = true; repaint(); }
                @Override public void focusLost(FocusEvent e){ focused = false; repaint(); }
            });
        }

        @Override
        protected void paintComponent(Graphics g){
            Graphics2D g2 = (Graphics2D)g.create();
            applyHints(g2);
            int w = getWidth();
            int h = getHeight();
            Shape rr = new RoundRectangle2D.Float(0.5f, 0.5f, w - 1f, h - 1f, 8, 8);
            g2.setColor(FIELD_BG);
            g2.fill(rr);
            g2.setColor(focused ? GOLD : BORDER);
            g2.setStroke(new BasicStroke(focused ? 1.3f : 1f));
            g2.draw(rr);
            g2.dispose();
            super.paintComponent(g);
        }
    }

    /** Modern pill Toggle Switch with label + optional subtitle (replaces old JCheckBox). */
    static final class ToggleRow extends JPanel{
        private boolean selected;
        private boolean hovered;
        private final JLabel titleLabel;
        private final JLabel subLabel;
        private final SwitchPill pill;

        ToggleRow(String title, String subtitle, Color subtitleColor){
            super(new BorderLayout(12, 0));
            setOpaque(false);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            setBorder(new EmptyBorder(4, 2, 4, 2));

            JPanel textCol = new JPanel();
            textCol.setOpaque(false);
            textCol.setLayout(new BoxLayout(textCol, BoxLayout.Y_AXIS));

            titleLabel = new JLabel(title);
            titleLabel.setFont(font(Font.BOLD, 12f));
            titleLabel.setForeground(FG);
            textCol.add(titleLabel);

            subLabel = new JLabel(subtitle == null ? "" : subtitle);
            subLabel.setFont(font(Font.PLAIN, 10.8f));
            subLabel.setForeground(subtitleColor == null ? MUTED : subtitleColor);
            subLabel.setVisible(subtitle != null && !subtitle.isEmpty());
            textCol.add(subLabel);

            pill = new SwitchPill();
            JPanel pillWrap = new JPanel(new GridBagLayout());
            pillWrap.setOpaque(false);
            pillWrap.add(pill);

            add(textCol, BorderLayout.CENTER);
            add(pillWrap, BorderLayout.EAST);

            MouseAdapter clicker = new MouseAdapter(){
                @Override public void mouseEntered(MouseEvent e){ hovered = true; pill.repaint(); }
                @Override public void mouseExited(MouseEvent e){ hovered = false; pill.repaint(); }
                @Override public void mousePressed(MouseEvent e){
                    if(isEnabled()){
                        setSelected(!selected);
                    }
                }
            };
            addMouseListener(clicker);
            titleLabel.addMouseListener(clicker);
            subLabel.addMouseListener(clicker);
            pill.addMouseListener(clicker);
        }

        boolean isSelected(){
            return selected;
        }

        void setSelected(boolean selected){
            this.selected = selected;
            pill.repaint();
        }

        void setTitleText(String text){
            titleLabel.setFont(font(Font.BOLD, 12f));
            titleLabel.setText(text);
        }

        void setSubtitleText(String text, Color color){
            subLabel.setFont(font(Font.PLAIN, 10.8f));
            subLabel.setText(text == null ? "" : text);
            if(color != null) subLabel.setForeground(color);
            subLabel.setVisible(text != null && !text.isEmpty());
        }

        private final class SwitchPill extends JComponent{
            SwitchPill(){
                setPreferredSize(new Dimension(38, 21));
            }

            @Override
            protected void paintComponent(Graphics g){
                Graphics2D g2 = (Graphics2D)g.create();
                applyHints(g2);
                int w = getWidth();
                int h = getHeight();
                Shape track = new RoundRectangle2D.Float(0.5f, 0.5f, w - 1f, h - 1f, h - 1f, h - 1f);
                if(selected){
                    g2.setColor(hovered ? GOLD_BRIGHT : GOLD);
                    g2.fill(track);
                }else{
                    g2.setColor(hovered ? new Color(46, 55, 74) : new Color(34, 41, 56));
                    g2.fill(track);
                    g2.setColor(BORDER_STRONG);
                    g2.draw(track);
                }
                float knobD = h - 6f;
                float kx = selected ? (w - knobD - 3f) : 3f;
                g2.setColor(selected ? GOLD_TEXT_DARK : FG);
                g2.fill(new Ellipse2D.Float(kx, 3f, knobD, knobD));
                g2.dispose();
            }
        }
    }

    /** Thin glowing Surge Gold progress bar supporting both determinate % and smooth indeterminate sweep. */
    static final class ModernProgressBar extends JComponent{
        private boolean indeterminate = false;
        private int value = 0; // 0..100
        private float sweepPhase = 0f;
        private final Timer animTimer;

        ModernProgressBar(){
            setPreferredSize(new Dimension(460, 6));
            animTimer = new Timer(16, new ActionListener(){
                @Override
                public void actionPerformed(ActionEvent e){
                    sweepPhase = (sweepPhase + 0.022f) % 1.4f;
                    repaint();
                }
            });
        }

        void setIndeterminate(boolean indeterminate){
            this.indeterminate = indeterminate;
            if(indeterminate){
                if(!animTimer.isRunning()) animTimer.start();
            }else{
                if(animTimer.isRunning()) animTimer.stop();
            }
            repaint();
        }

        void setValue(int value){
            this.value = Math.max(0, Math.min(100, value));
            repaint();
        }

        void stopAnimation(){
            if(animTimer.isRunning()) animTimer.stop();
        }

        @Override
        protected void paintComponent(Graphics g){
            Graphics2D g2 = (Graphics2D)g.create();
            applyHints(g2);
            int w = getWidth();
            int h = getHeight();
            Shape track = new RoundRectangle2D.Float(0, 0, w, h, h, h);
            g2.setColor(new Color(24, 30, 42));
            g2.fill(track);

            Shape oldClip = g2.getClip();
            g2.setClip(track);
            if(indeterminate){
                float segW = w * 0.34f;
                float x = (sweepPhase - 0.34f) * w;
                g2.setPaint(new LinearGradientPaint(
                    x, 0, x + segW, 0,
                    new float[]{0f, 0.5f, 1f},
                    new Color[]{new Color(255, 211, 127, 0), GOLD, new Color(255, 211, 127, 0)}
                ));
                g2.fill(new RoundRectangle2D.Float(x, 0, segW, h, h, h));
            }else if(value > 0){
                float fw = w * (value / 100f);
                g2.setPaint(new GradientPaint(0, 0, GOLD_DEEP, fw, 0, GOLD_BRIGHT));
                g2.fill(new RoundRectangle2D.Float(0, 0, fw, h, h, h));
            }
            g2.setClip(oldClip);
            g2.dispose();
        }
    }

    static String clipText(String text, FontMetrics fm, int maxWidth){
        if(text == null || maxWidth <= 8) return "";
        if(fm.stringWidth(text) <= maxWidth) return text;
        String ellipsis = "...";
        int ellW = fm.stringWidth(ellipsis);
        int end = text.length();
        while(end > 0 && fm.stringWidth(text.substring(0, end)) + ellW > maxWidth){
            end--;
        }
        return text.substring(0, Math.max(0, end)) + ellipsis;
    }
}
