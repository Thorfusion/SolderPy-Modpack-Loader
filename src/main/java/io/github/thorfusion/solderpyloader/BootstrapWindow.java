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
import java.awt.GraphicsEnvironment;
import java.awt.Image;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.function.IntSupplier;
import java.util.function.LongSupplier;

final class BootstrapWindow implements AutoCloseable {
    private JFrame frame;
    private JLabel status;
    private JProgressBar progress;
    private Timer timer;
    private long lastTime, lastBytes;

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
        URL logo = getClass().getResource("/assets/solderpyloader/icon.png");
        if (logo != null) {
            Image image = new ImageIcon(logo).getImage();
            List<Image> icons = new ArrayList<>();
            for (int size : new int[]{16, 24, 32, 48, 64, 128, 256}) {
                icons.add(image.getScaledInstance(size, size, Image.SCALE_SMOOTH));
            }
            frame.setIconImages(icons);
        }
        JPanel body = new JPanel(new BorderLayout(0, 12));
        body.setBorder(BorderFactory.createEmptyBorder(20, 20, 20, 20));
        status = new JLabel("Starting updater");
        status.putClientProperty("html.disable", true);
        body.add(status, BorderLayout.CENTER);
        progress = new JProgressBar();
        progress.setIndeterminate(true);
        progress.setPreferredSize(new Dimension(480, 24));
        body.add(progress, BorderLayout.SOUTH);
        frame.setContentPane(body);
        frame.pack();
        frame.setLocationRelativeTo(null);
        frame.setVisible(true);
        return null;
    }

    void accept(String message) {
        System.out.println("[SolderPy] " + message);
        if (frame != null) SwingUtilities.invokeLater(() -> status.setText(message));
    }

    void downloads(int total, IntSupplier completed, LongSupplier received) {
        if (frame == null) return;
        SwingUtilities.invokeLater(() -> {
            progress.setIndeterminate(false);
            progress.setMaximum(total);
            progress.setStringPainted(true);
            lastTime = System.nanoTime();
            lastBytes = 0;
            timer = new Timer(500, event -> {
                long now = System.nanoTime();
                long bytes = received.getAsLong();
                long rate = (long) ((bytes - lastBytes) * 1e9 / (now - lastTime));
                progress.setValue(completed.getAsInt());
                progress.setString(progress.getValue() + " / " + total + " packages    "
                    + DiskSpace.size(bytes) + "    " + DiskSpace.size(rate) + "/s");
                lastTime = now;
                lastBytes = bytes;
            });
            timer.start();
        });
    }

    void downloadsFinished() {
        if (frame == null) return;
        SwingUtilities.invokeLater(() -> {
            timer.stop();
            progress.setStringPainted(false);
            progress.setIndeterminate(true);
        });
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
        if (frame != null) SwingUtilities.invokeLater(frame::dispose);
    }
}
