package io.github.thorfusion.solderpyloader;

import javax.swing.BorderFactory;
import javax.swing.ImageIcon;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.UIManager;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.GraphicsEnvironment;
import java.awt.GridLayout;
import java.awt.Image;
import java.awt.SystemColor;
import java.net.URL;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.function.IntSupplier;
import java.util.function.LongSupplier;

final class BootstrapWindow implements AutoCloseable {
    private static final int REFRESH_MS = 250;
    // The installer reuses a worker for its next package. Keep the other rows in place.
    private final Map<Thread, PackageProgress> slots = Collections.synchronizedMap(new LinkedHashMap<>());
    private JFrame frame;
    private JLabel status;
    private JProgressBar progress;
    private JScrollPane transfers;
    private Timer timer;
    private boolean downloading;
    private long lastUpdate;

    BootstrapWindow(boolean client) {
        if (client && !GraphicsEnvironment.isHeadless()) onEdt(this::open);
    }

    private Void open() {
        try {
            UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
        } catch (Exception ignored) {
            // Use the default Swing theme.
        }
        frame = new JFrame("SolderPy Modpack Loader");
        frame.setDefaultCloseOperation(JFrame.DO_NOTHING_ON_CLOSE);
        setIcon();
        JPanel body = new JPanel(new BorderLayout(0, 10));
        body.setBorder(BorderFactory.createEmptyBorder(16, 18, 16, 18));
        status = new JLabel("Starting updater");
        status.putClientProperty("html.disable", true);
        status.setFont(status.getFont().deriveFont(Font.BOLD, 16f));
        JPanel summary = new JPanel(new BorderLayout(0, 10));
        summary.add(status, BorderLayout.NORTH);
        progress = new JProgressBar();
        progress.setIndeterminate(true);
        progress.setPreferredSize(new Dimension(560, 24));
        summary.add(progress, BorderLayout.CENTER);
        body.add(summary, BorderLayout.NORTH);
        transfers = new JScrollPane();
        transfers.setBorder(null);
        transfers.setVisible(false);
        body.add(transfers, BorderLayout.CENTER);
        frame.setContentPane(body);
        frame.pack();
        frame.setLocationRelativeTo(null);
        frame.setVisible(true);
        return null;
    }

    private void setIcon() {
        SystemColor caption = SystemColor.activeCaption;
        boolean dark = caption.getRed() + caption.getGreen() + caption.getBlue() < 3 * 128;
        URL logo = getClass().getResource(dark ? "/spd.png" : "/spdb.png");
        if (logo == null) return;
        Image icon = new ImageIcon(logo).getImage();
        frame.setIconImage(icon);
        if (!RuntimePaths.MAC) return;
        // The macOS Dock uses the application icon. Java 8 predates java.awt.Taskbar.
        try {
            boolean legacy = "1.8".equals(System.getProperty("java.specification.version"));
            Class<?> type = Class.forName(legacy ? "com.apple.eawt.Application" : "java.awt.Taskbar");
            Object dock = type.getMethod(legacy ? "getApplication" : "getTaskbar").invoke(null);
            type.getMethod(legacy ? "setDockIconImage" : "setIconImage", Image.class).invoke(dock, icon);
        } catch (ReflectiveOperationException | SecurityException ignored) {
            // The updater can still run with the default Dock icon.
        }
    }

    void accept(String message) {
        System.out.println("[SolderPy] " + message);
        if (frame != null) SwingUtilities.invokeLater(() -> {
            status.setText(message);
            progress.setStringPainted(false);
            progress.setIndeterminate(true);
        });
    }

    void count(String title, int done, int total, String unit) {
        if (frame == null) return;
        long now = System.nanoTime();
        if (done > 0 && done < total && now - lastUpdate < REFRESH_MS * 1_000_000L) return;
        lastUpdate = now;
        SwingUtilities.invokeLater(() -> {
            status.setText(title);
            progress.setIndeterminate(false);
            progress.setMaximum(total);
            progress.setValue(done);
            progress.setString(String.format(Locale.ROOT, "%,d / %,d %s", done, total, unit));
            progress.setStringPainted(true);
        });
    }

    PackageProgress start(BootstrapManifest.Package item) {
        PackageProgress job = new PackageProgress(item.label());
        String action = downloading ? "Downloading " : item.download.jar() ? "Copying " : "Extracting ";
        System.out.println("[SolderPy] " + action + job.name);
        if (frame != null) slots.put(Thread.currentThread(), job);
        return job;
    }

    void begin(int total, int workers, IntSupplier completed, LongSupplier received) {
        downloading = received != null;
        if (frame == null) return;
        onEdt(() -> {
            status.setText(downloading ? "Downloading and verifying packages" : "Preparing packages");
            progress.setIndeterminate(false);
            progress.setValue(0);
            progress.setMaximum(total);
            progress.setString("0 / " + total + " packages");
            progress.setStringPainted(true);
            JPanel panel = new JPanel(new GridLayout(0, 1, 0, 12));
            Row[] rows = new Row[workers];
            for (int i = 0; i < workers; i++) panel.add(rows[i] = new Row());
            transfers.setViewportView(panel);
            int height = rows[0].getPreferredSize().height + 12;
            transfers.setPreferredSize(new Dimension(0, height * Math.min(4, workers) - 12));
            transfers.getVerticalScrollBar().setUnitIncrement(height);
            transfers.setVisible(true);
            frame.pack();
            frame.setLocationRelativeTo(null);

            PackageProgress.Rate rate = new PackageProgress.Rate(0);
            timer = new Timer(REFRESH_MS, event -> {
                int count = completed.getAsInt();
                String text = count + " / " + total + " packages ";
                if (received != null) {
                    long bytes = received.getAsLong();
                    text += "verified    " + DiskSpace.size(bytes) + " received    "
                        + DiskSpace.size(rate.sample(bytes)) + "/s";
                } else {
                    text += "prepared";
                }
                progress.setValue(count);
                progress.setString(text);
                int index = 0;
                for (PackageProgress job : slots.values().toArray(new PackageProgress[0])) {
                    rows[index++].display(job, received != null);
                }
                while (index < rows.length) rows[index++].setVisible(false);
            });
            timer.setInitialDelay(0);
            timer.start();
            return null;
        });
    }

    void finish() {
        if (frame == null) return;
        onEdt(() -> {
            timer.stop();
            slots.clear();
            transfers.setVisible(false);
            transfers.setViewportView(null);
            progress.setStringPainted(false);
            progress.setIndeterminate(true);
            frame.pack();
            return null;
        });
    }

    private static final class Row extends JPanel {
        private final JLabel label = new JLabel(" ");
        private final JProgressBar bar = new JProgressBar(0, 1000);

        Row() {
            super(new BorderLayout(0, 4));
            label.putClientProperty("html.disable", true);
            label.setPreferredSize(new Dimension(0, label.getPreferredSize().height));
            add(label, BorderLayout.NORTH);
            bar.setPreferredSize(new Dimension(0, 21));
            bar.setStringPainted(true);
            add(bar, BorderLayout.CENTER);
        }

        void display(PackageProgress job, boolean download) {
            setVisible(true);
            boolean complete = job.complete;
            PackageProgress.Step step = job.current;
            String title = complete ? (download ? "Verified " : "Prepared ") + job.name
                : step == null ? job.name : step.title;
            label.setText(title);
            label.setToolTipText(" " + title);
            long total = step == null ? -1 : step.total;
            long done = step == null ? 0 : step.done;
            bar.setIndeterminate(!complete && total < 0);
            bar.setValue(complete ? 1000 : total > 0 ? (int) (done * 1000 / total) : 0);
            String text = "";
            if (complete && download) {
                text = DiskSpace.size(total) + " verified";
            } else if (step != null && download) {
                text = DiskSpace.size(done);
                if (total >= 0) text += " / " + DiskSpace.size(total);
                if (step.rate != null) text += "    " + DiskSpace.size(step.rate.sample(done)) + "/s";
                else text += " checked";
            } else if (total >= 0) {
                text = String.format(Locale.ROOT, "%,d / %,d files extracted", done, total);
            }
            bar.setString(text);
        }
    }

    Collection<Long> choose(BootstrapManifest manifest, Collection<Long> initial) {
        if (frame == null || manifest.packages.stream().noneMatch(SelectionResolver::optional)) return initial;
        accept("Waiting for optional content selection");
        return onEdt(() -> new OptionalSelectionScreen(manifest, initial).show(frame));
    }

    void error(String message) {
        if (frame != null) onEdt(() -> {
            details(frame, "Modpack update failed", message);
            return null;
        });
    }

    static void details(Component owner, String title, String text) {
        JTextArea body = new JTextArea(text, 10, 48);
        body.setEditable(false);
        body.setWrapStyleWord(true);
        body.setLineWrap(true);
        body.setCaretPosition(0);
        JOptionPane.showMessageDialog(owner, new JScrollPane(body), title, JOptionPane.PLAIN_MESSAGE);
    }

    private static <T> T onEdt(Callable<T> action) {
        FutureTask<T> task = new FutureTask<>(action);
        if (SwingUtilities.isEventDispatchThread()) task.run();
        else SwingUtilities.invokeLater(task);
        try {
            return task.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new LoaderException("Interrupted while waiting for the updater");
        } catch (ExecutionException e) {
            if (e.getCause() instanceof RuntimeException) throw (RuntimeException) e.getCause();
            throw new LoaderException("Could not open the updater", e.getCause());
        }
    }

    @Override
    public void close() {
        if (frame != null) SwingUtilities.invokeLater(() -> {
            if (timer != null) timer.stop();
            frame.dispose();
        });
    }
}
