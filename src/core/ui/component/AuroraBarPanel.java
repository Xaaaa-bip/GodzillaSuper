package core.ui.component;

import core.ui.ModernUi;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Frame;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.LinearGradientPaint;
import java.awt.MultipleGradientPaint;
import java.awt.RenderingHints;
import java.awt.Window;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import javax.swing.Timer;

/**
 * Animated multi-stop gradient strip (aurora / iridescent) for status bar and log header.
 * Automatically binds/unbinds window lifecycle listeners via addNotify/removeNotify and
 * pauses animation when minimized/iconified or removed from display hierarchy.
 */
public class AuroraBarPanel extends JPanel {

    public enum Variant {
        /** Deep jewel tones, light text on top */
        STATUS_DARK,
        /** Pastel iridescent for light chrome */
        HEADER_LIGHT
    }

    private static final Color HEADER_SOLID = new Color(0xf4f4f5);

    /** 状态条极光色对：以用户状态栏底色为基调，第二色略提亮。 */
    private static Color[] statusColors() {
        Color a = ModernUi.statusBarBackground();
        Color b = a.brighter();
        return new Color[]{a, b, a, b, a, b};
    }

    private static final Color[] HEADER_COLORS = {
            new Color(0xf4f4f5),
            new Color(0xefefef),
            new Color(0xf4f4f5),
            new Color(0xefefef),
            new Color(0xf4f4f5),
            new Color(0xefefef)
    };

    private final Variant variant;
    private float phase;
    private Timer timer;
    private boolean auroraEnabled = true;
    private boolean animationRequested = false;
    private boolean windowIconified = false;
    private Window attachedWindow;
    private final WindowAdapter windowLifecycleListener = new WindowAdapter() {
        @Override
        public void windowClosed(WindowEvent e) {
            stopAuroraAnimation();
        }

        @Override
        public void windowClosing(WindowEvent e) {
            stopAuroraAnimation();
        }

        @Override
        public void windowIconified(WindowEvent e) {
            windowIconified = true;
            pauseTimerOnly();
        }

        @Override
        public void windowDeiconified(WindowEvent e) {
            windowIconified = false;
            if (auroraEnabled && animationRequested && isDisplayable()) {
                ensureTimerRunning();
            }
        }
    };

    public AuroraBarPanel(Variant variant) {
        super(new BorderLayout(0, 0));
        this.variant = variant;
        setOpaque(false);
    }

    public void setAuroraEnabled(boolean enabled) {
        boolean was = this.auroraEnabled;
        this.auroraEnabled = enabled;
        if (!enabled) {
            stopAuroraAnimation();
            phase = 0f;
        } else if (!was || timer == null) {
            startAuroraAnimation();
        }
        repaint();
    }

    public boolean isAuroraEnabled() {
        return auroraEnabled;
    }

    public void startAuroraAnimation() {
        animationRequested = true;
        if (!auroraEnabled) {
            return;
        }
        attachWindowHook();
        if (!isDisplayable() || windowIconified) {
            return;
        }
        ensureTimerRunning();
    }

    public void stopAuroraAnimation() {
        animationRequested = false;
        pauseTimerOnly();
    }

    public boolean isAnimationTimerRunning() {
        return timer != null && timer.isRunning();
    }

    private void ensureTimerRunning() {
        if (timer == null) {
            timer = new Timer(48, e -> {
                if (!isDisplayable() || windowIconified || !auroraEnabled) {
                    pauseTimerOnly();
                    return;
                }
                phase += 0.008f;
                if (phase > 1f) {
                    phase -= 1f;
                }
                repaint();
            });
            timer.setRepeats(true);
        }
        if (!timer.isRunning()) {
            timer.start();
        }
    }

    private void pauseTimerOnly() {
        if (timer != null) {
            timer.stop();
            timer = null;
        }
    }

    private void attachWindowHook() {
        Window w = SwingUtilities.getWindowAncestor(this);
        if (w == attachedWindow) {
            return;
        }
        detachWindowHook();
        if (w != null) {
            attachedWindow = w;
            w.addWindowListener(windowLifecycleListener);
            if (w instanceof Frame) {
                windowIconified = (((Frame) w).getExtendedState() & Frame.ICONIFIED) != 0;
            }
        }
    }

    private void detachWindowHook() {
        if (attachedWindow != null) {
            attachedWindow.removeWindowListener(windowLifecycleListener);
            attachedWindow = null;
        }
        windowIconified = false;
    }

    @Override
    public void addNotify() {
        super.addNotify();
        attachWindowHook();
        if (auroraEnabled && animationRequested && !windowIconified) {
            ensureTimerRunning();
        }
    }

    @Override
    public void removeNotify() {
        pauseTimerOnly();
        detachWindowHook();
        super.removeNotify();
    }

    @Override
    protected void paintComponent(Graphics g) {
        int w = Math.max(1, getWidth());
        int h = Math.max(1, getHeight());
        Graphics2D g2 = (Graphics2D) g.create();
        g2.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);

        if (!auroraEnabled) {
            g2.setColor(variant == Variant.STATUS_DARK ? ModernUi.statusBarBackground() : HEADER_SOLID);
            g2.fillRect(0, 0, w, h);
            g2.dispose();
            super.paintComponent(g);
            return;
        }

        Color[] colors = variant == Variant.STATUS_DARK ? statusColors() : HEADER_COLORS;
        int n = colors.length;
        float[] fractions = new float[n];
        for (int i = 0; i < n; i++) {
            fractions[i] = i / (float) (n - 1);
        }

        float shift = phase * w * 0.85f;
        LinearGradientPaint paint = new LinearGradientPaint(
                -shift,
                0,
                w * 2f - shift,
                0,
                fractions,
                colors,
                MultipleGradientPaint.CycleMethod.REPEAT);
        g2.setPaint(paint);
        g2.fillRect(0, 0, w, h);
        g2.dispose();
        super.paintComponent(g);
    }
}
