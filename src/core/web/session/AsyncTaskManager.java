package core.web.session;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Asynchronous background task manager with real-time progress events & cancellation.
 */
public final class AsyncTaskManager {

    public interface EventSink {
        void emit(String eventType, Object payload);
    }

    @FunctionalInterface
    public interface TaskWork {
        Object run(TaskHandle handle) throws Exception;
    }

    public static final class TaskHandle {
        private final AsyncTask task;
        private final AsyncTaskManager owner;

        private TaskHandle(AsyncTask task, AsyncTaskManager owner) {
            this.task = task;
            this.owner = owner;
        }

        public boolean isCancelled() {
            return task.cancelled.get();
        }

        public void updateProgress(int percent, String message) {
            if (task.cancelled.get()) return;
            task.progress = Math.max(0, Math.min(100, percent));
            task.message = message == null ? "" : message;
            task.updatedAt = System.currentTimeMillis();
            owner.emitTaskEvent("task.progress", task.toMap(false));
        }

        public void setPartialResult(Object partial) {
            if (task.cancelled.get()) return;
            task.result = partial;
            task.updatedAt = System.currentTimeMillis();
        }
    }

    public static final class AsyncTask {
        public final String id;
        public final String type;
        public final String owner;
        public final String shellId;
        public final String title;
        public final long createdAt;
        public volatile long updatedAt;
        public volatile String status = "PENDING";
        public volatile int progress = 0;
        public volatile String message = "";
        public volatile Object result;
        public volatile String error;
        public final AtomicBoolean cancelled = new AtomicBoolean(false);
        volatile Future<?> future;
        volatile Thread workerThread;

        private AsyncTask(String id, String type, String owner, String shellId, String title) {
            this.id = id;
            this.type = type;
            this.owner = owner;
            this.shellId = shellId;
            this.title = title;
            this.createdAt = System.currentTimeMillis();
            this.updatedAt = this.createdAt;
        }

        public Map<String, Object> toMap(boolean includeResult) {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("id", id);
            m.put("type", type);
            m.put("owner", owner);
            m.put("shellId", shellId);
            m.put("title", title);
            m.put("status", status);
            m.put("progress", progress);
            m.put("message", message);
            m.put("error", error);
            m.put("cancelled", cancelled.get());
            m.put("createdAt", createdAt);
            m.put("updatedAt", updatedAt);
            if (includeResult) {
                m.put("result", result);
            }
            return m;
        }
    }

    private final ConcurrentHashMap<String, AsyncTask> tasks = new ConcurrentHashMap<String, AsyncTask>();
    private final ExecutorService executor = Executors.newFixedThreadPool(16, r -> {
        Thread t = new Thread(r, "gsl5-web-task");
        t.setDaemon(true);
        return t;
    });
    private volatile EventSink eventSink;

    public void setEventSink(EventSink eventSink) {
        this.eventSink = eventSink;
    }

    public AsyncTask submit(String type, String owner, String shellId, String title, TaskWork work) {
        pruneOldTasks();
        String id = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        AsyncTask task = new AsyncTask(id, type, owner, shellId, title);
        tasks.put(id, task);
        emitTaskEvent("task.created", task.toMap(false));

        task.future = executor.submit(() -> {
            task.workerThread = Thread.currentThread();
            if (task.cancelled.get()) {
                task.status = "CANCELLED";
                task.workerThread = null;
                return;
            }
            task.status = "RUNNING";
            task.updatedAt = System.currentTimeMillis();
            emitTaskEvent("task.progress", task.toMap(false));
            try {
                Object res = work.run(new TaskHandle(task, this));
                task.result = res;
                if (task.cancelled.get() || Thread.currentThread().isInterrupted()) {
                    task.status = "CANCELLED";
                } else {
                    task.status = "COMPLETED";
                    task.progress = 100;
                }
            } catch (Throwable t) {
                if (task.cancelled.get() || t instanceof InterruptedException || t.getCause() instanceof InterruptedException) {
                    task.status = "CANCELLED";
                } else {
                    task.status = "FAILED";
                    task.error = t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
                }
            } finally {
                task.workerThread = null;
                Thread.interrupted();
                task.updatedAt = System.currentTimeMillis();
                emitTaskEvent("task.done", task.toMap(false));
            }
        });
        return task;
    }

    public AsyncTask get(String taskId) {
        return taskId == null ? null : tasks.get(taskId);
    }

    public boolean cancel(String taskId) {
        AsyncTask t = tasks.get(taskId);
        if (t == null) return false;
        t.cancelled.set(true);
        if ("PENDING".equals(t.status) || "RUNNING".equals(t.status)) {
            t.status = "CANCELLED";
            t.message = "Cancellation requested";
            t.updatedAt = System.currentTimeMillis();
            emitTaskEvent("task.done", t.toMap(false));
        }
        Future<?> f = t.future;
        if (f != null) {
            f.cancel(true);
        }
        Thread w = t.workerThread;
        if (w != null) {
            w.interrupt();
        }
        return true;
    }

    public List<Map<String, Object>> listRecent(int limit) {
        List<AsyncTask> list = new ArrayList<AsyncTask>(tasks.values());
        Collections.sort(list, Comparator.comparingLong((AsyncTask t) -> t.createdAt).reversed());
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        int max = Math.min(limit, list.size());
        for (int i = 0; i < max; i++) {
            out.add(list.get(i).toMap(false));
        }
        return out;
    }

    public void emitTaskEvent(String eventType, Object payload) {
        EventSink sink = this.eventSink;
        if (sink != null) {
            sink.emit(eventType, payload);
        }
    }

    private void pruneOldTasks() {
        if (tasks.size() <= 200) return;
        long cutoff = System.currentTimeMillis() - 3600_000L;
        for (Map.Entry<String, AsyncTask> e : tasks.entrySet()) {
            AsyncTask t = e.getValue();
            if (("COMPLETED".equals(t.status) || "FAILED".equals(t.status) || "CANCELLED".equals(t.status))
                    && t.updatedAt < cutoff) {
                tasks.remove(e.getKey());
            }
        }
    }

    public void shutdown() {
        executor.shutdownNow();
    }
}
