package core.ui;

import core.Db;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.GraphicsDevice;
import java.awt.GraphicsEnvironment;
import java.awt.Window;
import javax.swing.UIManager;

/**
 * FlatLaf tweaks for a cleaner, more contemporary look (rounded controls, table density, accents).
 */
public final class ModernUi {

    /** 主窗口不透明度（1.0 完全不透明）；仅在系统支持 {@link java.awt.GraphicsDevice.WindowTranslucency#TRANSLUCENT} 且开启设置时生效 */
    public static final float WINDOW_OPACITY = 0.94f;

    public static final String SETTING_WINDOW_TRANSLUCENT = "ui-windowTranslucent";
    public static final String SETTING_AURORA_GRADIENT = "ui-auroraGradient";
    /** Absolute path to image file under {@code user.dir/wallpapers/} (imported copy) */
    public static final String SETTING_WALLPAPER_PATH = "ui-wallpaperPath";
    /** 主窗口开合动效开关（默认关闭） */
    public static final String SETTING_FOLD_ANIM = "ui-foldAnim";
    /** 动效时长（毫秒） */
    public static final String SETTING_FOLD_MS = "ui-foldMs";
    /** 动效延迟：窗口出现后等多久再开始（毫秒） */
    public static final String SETTING_FOLD_DELAY = "ui-foldDelay";
    /** 动效样式：rotate=绕竖轴 3D 旋转；fold=沿中缝对折 */
    public static final String SETTING_FOLD_STYLE = "ui-foldStyle";
    public static final int FOLD_MS_DEFAULT = 220;
    public static final int FOLD_DELAY_DEFAULT = 0;
    public static final String FOLD_STYLE_ROTATE = "rotate";
    public static final String FOLD_STYLE_FOLD = "fold";

    public static final Color ACCENT = new Color(0x3b82f6);
    public static final Color ACCENT_MUTED = new Color(0x60a5fa);
    /** 状态栏配色可由用户在「界面效果 → 自定义配色」里调整（见 {@link UiColors}）。 */
    public static Color statusBarBackground() { return UiColors.STATUS_BAR_BG.get(); }
    public static Color statusBarForeground() { return UiColors.STATUS_BAR_FG.get(); }

    /**
     * 用户可调色项（2026-11-26）。每项 = Db 键 + 仓库原版默认值；未设置时 get() 返回默认，
     * 所以默认外观与 GitHub 仓库完全一致。所有取色点经这里取色，不再各自硬编码。
     */
    public enum UiColors {
        TABLE_BACKGROUND("ui-color-tableBg", 0xffffff),
        TABLE_ALT_ROW("ui-color-tableAlt", 0xf8fafc),
        TABLE_GRID("ui-color-tableGrid", 0xd4d4d8),
        SELECTION_BG("ui-color-selBg", 0x3b82f6),
        SELECTION_FG("ui-color-selFg", 0xffffff),
        SELECTION_INACTIVE_BG("ui-color-selIBg", 0x94a3b8),
        SELECTION_INACTIVE_FG("ui-color-selIFg", 0xffffff),
        STATUS_BAR_BG("ui-color-statusBg", 0x1e293b),
        STATUS_BAR_FG("ui-color-statusFg", 0xf8fafc),
        LOG_BG("ui-color-logBg", 0x111317),
        LOG_FG("ui-color-logFg", 0xe4e4e7),
        LOG_SELECTION("ui-color-logSel", 0x8b5cf6);

        public final String key;
        public final int def;
        UiColors(String key, int def) { this.key = key; this.def = def; }
        public int defaultRgb() { return def; }
        /** 当前生效的 rgb（用户设置优先，否则默认）。 */
        public int rgb() {
            String s = Db.tryGetSetingValue(key, null);
            if (s != null) {
                try { return (int) Long.parseLong(s.trim(), 16); }
                catch (NumberFormatException ignore) { }
            }
            return def;
        }
        public Color get() { return new Color(rgb()); }
        public boolean isCustom() { return Db.tryGetSetingValue(key, null) != null; }
        public void set(int rgb) { Db.updateSetingKV(key, String.format("%06x", rgb & 0xffffff)); }
        public void reset() { try { Db.removeSetingK(key); } catch (Throwable ignore) { } }
    }

    private ModernUi() {
    }

    public static boolean isWindowTranslucentEnabled() {
        return Boolean.parseBoolean(Db.tryGetSetingValue(SETTING_WINDOW_TRANSLUCENT, "true"));
    }

    public static boolean isAuroraGradientEnabled() {
        return Boolean.parseBoolean(Db.tryGetSetingValue(SETTING_AURORA_GRADIENT, "false"));
    }

    /** 开合动效，默认关闭（只有显式存过 "true" 才开启）。 */
    public static boolean isFoldAnimEnabled() {
        return Boolean.parseBoolean(Db.tryGetSetingValue(SETTING_FOLD_ANIM, "false"));
    }

    public static int getFoldDurationMs() {
        return core.ui.component.FoldTransition.clampDuration(readInt(SETTING_FOLD_MS, FOLD_MS_DEFAULT));
    }

    public static int getFoldDelayMs() {
        return core.ui.component.FoldTransition.clampDelay(readInt(SETTING_FOLD_DELAY, FOLD_DELAY_DEFAULT));
    }

    private static int readInt(String key, int fallback) {
        try {
            return Integer.parseInt(Db.tryGetSetingValue(key, String.valueOf(fallback)).trim());
        } catch (Exception e) {
            return fallback;
        }
    }

    public static String getFoldStyle() {
        String s = Db.tryGetSetingValue(SETTING_FOLD_STYLE, FOLD_STYLE_ROTATE);
        return FOLD_STYLE_FOLD.equalsIgnoreCase(s) ? FOLD_STYLE_FOLD : FOLD_STYLE_ROTATE;
    }

    /** true = 绕竖轴 3D 旋转（默认）；false = 沿中缝对折。 */
    public static boolean isFoldRotate() {
        return !FOLD_STYLE_FOLD.equals(getFoldStyle());
    }

    public static void applyWindowOpacityTo(Window w) {
        if (w == null) {
            return;
        }
        try {
            if (!isWindowTranslucentEnabled()) {
                w.setOpacity(1f);
                return;
            }
            if (WINDOW_OPACITY >= 0.999f) {
                w.setOpacity(1f);
                return;
            }
            GraphicsEnvironment env = GraphicsEnvironment.getLocalGraphicsEnvironment();
            GraphicsDevice gd = env.getDefaultScreenDevice();
            if (gd.isWindowTranslucencySupported(GraphicsDevice.WindowTranslucency.TRANSLUCENT)) {
                w.setOpacity(WINDOW_OPACITY);
            } else {
                w.setOpacity(1f);
            }
        } catch (Exception ignored) {
        }
    }

    public static void installBeforeTheme() {
        System.setProperty("awt.useSystemAAFontSettings", "on");
        System.setProperty("swing.aatext", "true");
        UIManager.put("Component.arc", 10);
        UIManager.put("Button.arc", 10);
        UIManager.put("TextComponent.arc", 8);
        UIManager.put("ScrollBar.width", 12);
        UIManager.put("ScrollBar.thumbArc", 999);
        UIManager.put("ScrollBar.trackArc", 999);
        UIManager.put("Table.showHorizontalLines", true);
        UIManager.put("Table.showVerticalLines", true);
        UIManager.put("Table.intercellSpacing", new Dimension(1, 1));
        UIManager.put("Table.rowHeight", 28);
        // 表格配色经 UiColors 读取（用户可在界面效果里自定义，默认即仓库原值）
        UIManager.put("Table.background", UiColors.TABLE_BACKGROUND.get());
        UIManager.put("Table.alternateRowColor", UiColors.TABLE_ALT_ROW.get());
        UIManager.put("Table.gridColor", UiColors.TABLE_GRID.get());
        UIManager.put("Table.selectionBackground", UiColors.SELECTION_BG.get());
        UIManager.put("Table.selectionForeground", UiColors.SELECTION_FG.get());
        UIManager.put("Table.selectionInactiveBackground", UiColors.SELECTION_INACTIVE_BG.get());
        UIManager.put("Table.selectionInactiveForeground", UiColors.SELECTION_INACTIVE_FG.get());
        UIManager.put("TableHeader.height", 30);
        UIManager.put("TableHeader.separatorColor", UiColors.TABLE_GRID.get());
        UIManager.put("TableHeader.bottomSeparatorColor", UiColors.TABLE_GRID.get());
        UIManager.put("MenuBar.borderColor", new Color(0xe2e8f0));
        UIManager.put("Separator.stripeWidth", 1);
        UIManager.put("TabbedPane.showTabSeparators", true);
        UIManager.put("TabbedPane.tabSeparatorsFullHeight", true);
        UIManager.put("Component.focusWidth", 1);
    }
}
