package core.web.plugin.impl;

import core.shell.ShellEntity;
import core.web.session.AsyncTaskManager;
import core.web.session.ShellSession;
import java.awt.Graphics2D;
import java.awt.Image;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.imageio.ImageIO;
import javax.swing.ImageIcon;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.JToggleButton;
import javax.swing.table.TableModel;
import javax.swing.text.JTextComponent;

/**
 * Shared headless driver for desktop {@code core.imp.Plugin} Swing classes so web adapters reuse
 * upstream plugin payloads without duplicating protocol/UI code.
 */
final class DesktopPluginDriver {

    private DesktopPluginDriver() {
    }

    static Map<String, Object> runActions(
            ShellSession session,
            String className,
            Map<String, Object> fieldValues,
            List<String> clickMethods,
            AsyncTaskManager.TaskHandle handle) throws Exception {
        if (handle != null && handle.isCancelled()) {
            Thread.currentThread().interrupt();
            throw new InterruptedException("任务已取消");
        }
        ShellEntity sh = session.ensureInitialized();
        Class<?> clazz = Class.forName(className, true, DesktopPluginDriver.class.getClassLoader());
        Object plugin = clazz.getDeclaredConstructor().newInstance();
        Method init = clazz.getMethod("init", ShellEntity.class);
        init.invoke(plugin, sh);

        if (fieldValues != null) {
            for (Map.Entry<String, Object> e : fieldValues.entrySet()) {
                if (e.getValue() == null) continue;
                setFieldValue(plugin, e.getKey(), e.getValue());
            }
        }

        List<String> actions = clickMethods == null ? Collections.<String>emptyList() : clickMethods;
        for (int i = 0; i < actions.size(); i++) {
            if ((handle != null && handle.isCancelled()) || Thread.currentThread().isInterrupted()) {
                Thread.currentThread().interrupt();
                throw new InterruptedException("任务已取消");
            }
            String methodName = actions.get(i);
            Method m = findClickMethod(clazz, methodName);
            if (m == null) {
                throw new IllegalStateException("插件缺少动作方法: " + className + "." + methodName);
            }
            m.setAccessible(true);
            try {
                m.invoke(plugin, new Object[]{null});
            } catch (InvocationTargetException ite) {
                Throwable cause = ite.getCause() != null ? ite.getCause() : ite;
                if (cause instanceof InterruptedException) {
                    throw (InterruptedException) cause;
                }
                if (cause instanceof Exception) {
                    throw (Exception) cause;
                }
                throw new RuntimeException(cause);
            }
        }

        String text = collectTextAndTables(plugin);
        String imgB64 = extractImageBase64(plugin);
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        if (imgB64 != null) {
            out.put("imageBase64", imgB64);
            if (text.isEmpty()) {
                text = "[*] 截图采集完成";
            }
        }
        out.put("output", text.isEmpty() ? "(执行完成，插件未返回文本输出)" : text);
        return out;
    }

    private static Field findFieldOf(Class<?> clazz, String name) {
        Class<?> c = clazz;
        while (c != null && c != Object.class) {
            try {
                return c.getDeclaredField(name);
            } catch (NoSuchFieldException ignored) {
                c = c.getSuperclass();
            }
        }
        return null;
    }

    private static Method findClickMethod(Class<?> clazz, String name) {
        Class<?> c = clazz;
        while (c != null && c != Object.class) {
            for (Method m : c.getDeclaredMethods()) {
                if (m.getName().equals(name) && m.getParameterTypes().length == 1) {
                    return m;
                }
            }
            c = c.getSuperclass();
        }
        return null;
    }

    private static void setFieldValue(Object owner, String name, Object value) throws Exception {
        Field f = findFieldOf(owner.getClass(), name);
        if (f == null) return;
        f.setAccessible(true);
        Object target = f.get(owner);
        if (target == null && value != null && f.getType().isInstance(value)
                && !(value instanceof String) && !(value instanceof Boolean) && !(value instanceof Number)) {
            f.set(owner, value);
            return;
        }
        String v = String.valueOf(value);
        if (target instanceof JTextComponent) {
            ((JTextComponent) target).setText(v);
            return;
        }
        if (target instanceof JComboBox) {
            JComboBox<?> cb = (JComboBox<?>) target;
            for (int i = 0; i < cb.getItemCount(); i++) {
                Object it = cb.getItemAt(i);
                if (it != null && v.equalsIgnoreCase(String.valueOf(it))) {
                    cb.setSelectedIndex(i);
                    return;
                }
            }
            return;
        }
        if (target instanceof JToggleButton) {
            ((JToggleButton) target).setSelected(Boolean.parseBoolean(v));
            return;
        }
        Class<?> ft = f.getType();
        if (ft == String.class) {
            f.set(owner, v);
        } else if (ft == boolean.class || ft == Boolean.class) {
            f.set(owner, Boolean.valueOf(Boolean.parseBoolean(v)));
        } else if (ft == int.class || ft == Integer.class) {
            f.set(owner, Integer.valueOf(Integer.parseInt(v.trim())));
        }
    }

    private static String collectTextAndTables(Object plugin) {
        StringBuilder areas = new StringBuilder();
        StringBuilder tables = new StringBuilder();
        Class<?> c = plugin.getClass();
        while (c != null && c != Object.class) {
            for (Field f : c.getDeclaredFields()) {
                f.setAccessible(true);
                Object v;
                try {
                    v = f.get(plugin);
                } catch (Throwable ignored) {
                    continue;
                }
                if (v instanceof JTextArea) {
                    String txt = ((JTextArea) v).getText();
                    if (txt != null && txt.trim().length() > 0) {
                        if (f.getName().toLowerCase().contains("result")) {
                            areas.insert(0, txt + "\n");
                        } else {
                            areas.append("[").append(f.getName()).append("]\n").append(txt).append("\n");
                        }
                    }
                } else if (v instanceof JTable) {
                    String tbl = dumpTable((JTable) v, f.getName());
                    if (!tbl.isEmpty()) tables.append(tbl).append("\n");
                }
            }
            c = c.getSuperclass();
        }
        if (areas.length() > 0 && tables.length() > 0) {
            return (areas.toString().trim() + "\n\n" + tables.toString().trim());
        }
        if (areas.length() > 0) return areas.toString().trim();
        return tables.toString().trim();
    }

    private static String dumpTable(JTable t, String name) {
        TableModel m = t.getModel();
        int rows = m.getRowCount();
        int cols = m.getColumnCount();
        if (rows == 0) return "";
        StringBuilder sb = new StringBuilder("[").append(name).append("]\n");
        for (int j = 0; j < cols; j++) {
            if (j > 0) sb.append('\t');
            sb.append(m.getColumnName(j));
        }
        sb.append('\n');
        for (int i = 0; i < rows; i++) {
            for (int j = 0; j < cols; j++) {
                if (j > 0) sb.append('\t');
                Object cv = m.getValueAt(i, j);
                sb.append(cv == null ? "" : String.valueOf(cv));
            }
            sb.append('\n');
        }
        return sb.toString().trim();
    }

    private static String extractImageBase64(Object plugin) {
        Class<?> c = plugin.getClass();
        while (c != null && c != Object.class) {
            for (Field f : c.getDeclaredFields()) {
                f.setAccessible(true);
                try {
                    Object v = f.get(plugin);
                    if (v instanceof JLabel) {
                        Object ico = ((JLabel) v).getIcon();
                        if (ico instanceof ImageIcon) {
                            Image img = ((ImageIcon) ico).getImage();
                            if (img != null && img.getWidth(null) > 0 && img.getHeight(null) > 0) {
                                BufferedImage bi = new BufferedImage(
                                        img.getWidth(null), img.getHeight(null), BufferedImage.TYPE_INT_ARGB);
                                Graphics2D g = bi.createGraphics();
                                try {
                                    g.drawImage(img, 0, 0, null);
                                } finally {
                                    g.dispose();
                                }
                                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                                ImageIO.write(bi, "png", baos);
                                return Base64.getEncoder().encodeToString(baos.toByteArray());
                            }
                        }
                    }
                } catch (Throwable ignored) {}
            }
            c = c.getSuperclass();
        }
        return null;
    }
}
