package core.ui;

import java.awt.Component;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Frame;
import java.awt.Window;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import util.Log;

/**
 * Unified Swing asynchronous task dispatcher, HiDPI sizing helper, and null-safe parent window resolver.
 * Replaces scattered raw {@code new Thread(...)} calls across {@code core.ui} with a bounded daemon pool,
 * EDT callback marshalling, cancelable futures, and graceful shutdown.
 */
public final class UiAsync {

    private static final int WORKER_CORE = 4;
    private static final int WORKER_MAX = 12;
    private static final int WORKER_QUEUE_CAP = 128;

    private static volatile ThreadPoolExecutor workerPool = createWorkerPool();
    private static volatile ScheduledExecutorService scheduler = createScheduler();

    private UiAsync() {
    }

    private static ThreadPoolExecutor createWorkerPool() {
        final AtomicInteger seq = new AtomicInteger(1);
        ThreadPoolExecutor exec = new ThreadPoolExecutor(
                WORKER_CORE,
                WORKER_MAX,
                60L, TimeUnit.SECONDS,
                new ArrayBlockingQueue<Runnable>(WORKER_QUEUE_CAP),
                new ThreadFactory() {
                    @Override
                    public Thread newThread(Runnable r) {
                        Thread t = new Thread(r, "gsl5-ui-worker-" + seq.getAndIncrement());
                        t.setDaemon(true);
                        return t;
                    }
                },
                new ThreadPoolExecutor.CallerRunsPolicy()
        );
        exec.allowCoreThreadTimeOut(true);
        return exec;
    }

    private static ScheduledExecutorService createScheduler() {
        final AtomicInteger seq = new AtomicInteger(1);
        return Executors.newScheduledThreadPool(2, new ThreadFactory() {
            @Override
            public Thread newThread(Runnable r) {
                Thread t = new Thread(r, "gsl5-ui-sched-" + seq.getAndIncrement());
                t.setDaemon(true);
                return t;
            }
        });
    }

    private static synchronized ThreadPoolExecutor activeWorkerPool() {
        ThreadPoolExecutor p = workerPool;
        if (p == null || p.isShutdown() || p.isTerminated()) {
            p = createWorkerPool();
            workerPool = p;
        }
        return p;
    }

    private static synchronized ScheduledExecutorService activeScheduler() {
        ScheduledExecutorService s = scheduler;
        if (s == null || s.isShutdown() || s.isTerminated()) {
            s = createScheduler();
            scheduler = s;
        }
        return s;
    }

    /** Ensure {@code action} executes on the Swing Event Dispatch Thread. */
    public static void runOnEdt(Runnable action) {
        if (action == null) return;
        if (SwingUtilities.isEventDispatchThread()) {
            action.run();
        } else {
            SwingUtilities.invokeLater(action);
        }
    }

    /** Submit a background task returning a cancelable Future. */
    public static Future<?> submit(final Runnable background) {
        return submit(background, null, null);
    }

    /** Submit a background task with optional EDT completion and error callbacks. */
    public static Future<?> submit(final Runnable background, final Runnable onDoneEdt,
                                   final Consumer<Throwable> onErrorEdt) {
        if (background == null) return null;
        try {
            return activeWorkerPool().submit(new Runnable() {
                @Override
                public void run() {
                    Throwable error = null;
                    try {
                        background.run();
                    } catch (Throwable t) {
                        error = t;
                        Log.error(t);
                    }
                    final Throwable captured = error;
                    if (captured != null && onErrorEdt != null) {
                        runOnEdt(() -> {
                            try {
                                onErrorEdt.accept(captured);
                            } catch (Throwable uiErr) {
                                Log.error(uiErr);
                            }
                        });
                    }
                    if (onDoneEdt != null) {
                        runOnEdt(() -> {
                            try {
                                onDoneEdt.run();
                            } catch (Throwable uiErr) {
                                Log.error(uiErr);
                            }
                        });
                    }
                }
            });
        } catch (RejectedExecutionException ree) {
            Log.error(ree);
            if (onErrorEdt != null) runOnEdt(() -> onErrorEdt.accept(ree));
            if (onDoneEdt != null) runOnEdt(onDoneEdt);
            return null;
        }
    }

    /** Submit a background supplier and deliver its result to the EDT. */
    public static <T> Future<?> supply(final Callable<T> background,
                                       final Consumer<T> onSuccessEdt,
                                       final Consumer<Throwable> onErrorEdt,
                                       final Runnable onFinallyEdt) {
        if (background == null) return null;
        try {
            return activeWorkerPool().submit(new Runnable() {
                @Override
                public void run() {
                    T result = null;
                    Throwable error = null;
                    try {
                        result = background.call();
                    } catch (Throwable t) {
                        error = t;
                        Log.error(t);
                    }
                    final T finalResult = result;
                    final Throwable finalError = error;
                    runOnEdt(() -> {
                        try {
                            if (finalError != null) {
                                if (onErrorEdt != null) onErrorEdt.accept(finalError);
                            } else if (onSuccessEdt != null) {
                                onSuccessEdt.accept(finalResult);
                            }
                        } catch (Throwable uiErr) {
                            Log.error(uiErr);
                        } finally {
                            if (onFinallyEdt != null) {
                                try {
                                    onFinallyEdt.run();
                                } catch (Throwable finErr) {
                                    Log.error(finErr);
                                }
                            }
                        }
                    });
                }
            });
        } catch (RejectedExecutionException ree) {
            Log.error(ree);
            runOnEdt(() -> {
                if (onErrorEdt != null) onErrorEdt.accept(ree);
                if (onFinallyEdt != null) onFinallyEdt.run();
            });
            return null;
        }
    }

    /** Schedule a one-shot delayed background task (used for interruptible/cancelable jittered heartbeats). */
    public static ScheduledFuture<?> schedule(Runnable task, long delayMs) {
        return activeScheduler().schedule(task, Math.max(0L, delayMs), TimeUnit.MILLISECONDS);
    }

    /** Gracefully shut down UI worker and scheduler pools on application exit. */
    public static synchronized void shutdown() {
        if (workerPool != null) {
            try { workerPool.shutdownNow(); } catch (Throwable ignored) {}
        }
        if (scheduler != null) {
            try { scheduler.shutdownNow(); } catch (Throwable ignored) {}
        }
    }

    public static ThreadPoolExecutor getWorkerPool() {
        return activeWorkerPool();
    }

    // ==================== Null-safe parent window resolution ====================

    /**
     * Resolve parent window from a component's ancestor hierarchy, falling back to
     * {@link MainActivity#getFrame()} safely without NPE in headless/standalone/test contexts.
     */
    public static Window resolveParentWindow(Component anchor) {
        if (anchor instanceof Window) {
            return (Window) anchor;
        }
        if (anchor != null) {
            Window w = SwingUtilities.getWindowAncestor(anchor);
            if (w != null) return w;
        }
        return MainActivity.getFrame();
    }

    public static Frame resolveParentFrame(Component anchor) {
        Window w = resolveParentWindow(anchor);
        if (w instanceof Frame) {
            return (Frame) w;
        }
        return MainActivity.getFrame();
    }

    // ==================== HiDPI / Font-metric scaling helpers ====================

    /** Scale factor derived from current UI label font size relative to 12pt baseline. */
    public static float uiScaleFactor() {
        try {
            Font f = UIManager.getFont("Label.font");
            if (f != null && f.getSize2D() > 0f) {
                float factor = f.getSize2D() / 12.0f;
                return Math.max(1.0f, Math.min(2.5f, factor));
            }
        } catch (Throwable ignored) {
        }
        return 1.0f;
    }

    public static int scaledPx(int basePx) {
        if (basePx <= 0) return basePx;
        return Math.max(basePx, Math.round(basePx * uiScaleFactor()));
    }

    public static Dimension scaledDimension(int baseWidth, int baseHeight) {
        return new Dimension(scaledPx(baseWidth), scaledPx(baseHeight));
    }
}
