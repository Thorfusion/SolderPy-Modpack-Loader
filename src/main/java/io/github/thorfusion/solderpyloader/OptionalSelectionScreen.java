package io.github.thorfusion.solderpyloader;

import io.github.thorfusion.solderpyloader.BootstrapManifest.Choice;
import io.github.thorfusion.solderpyloader.BootstrapManifest.Group;
import io.github.thorfusion.solderpyloader.BootstrapManifest.Package;

import javax.swing.AbstractButton;
import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.ButtonGroup;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JRadioButton;
import javax.swing.JScrollPane;
import javax.swing.JTabbedPane;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

final class OptionalSelectionScreen {
    static final class Cancelled extends RuntimeException {}

    private final BootstrapManifest manifest;
    private final JTabbedPane tabs = new JTabbedPane(JTabbedPane.TOP, JTabbedPane.SCROLL_TAB_LAYOUT);
    private final Map<Long, AbstractButton> options = new LinkedHashMap<>();

    OptionalSelectionScreen(BootstrapManifest manifest, Collection<Long> initial) {
        this.manifest = manifest;
        Map<Long, Package> packages = new HashMap<>();
        int count = 0;
        JPanel page = null;
        for (Package item : manifest.packages) {
            packages.put(item.membershipId, item);
            if (!SelectionResolver.optional(item) || item.selection.groupKey != null) continue;
            if (count % 6 == 0) page = page("Optional " + (count / 6 + 1));
            add(page, item, null);
            count++;
        }
        for (Group group : manifest.groups) {
            String title = group.name == null ? group.key : group.name;
            page = page(title);
            String rule = group.single() ? "Choose one" : "Choose at least " + group.minimum
                + (group.maximum == null ? "" : " and at most " + group.maximum);
            row(page, new JLabel(rule), title, group.description);
            ButtonGroup radio = group.single() ? new ButtonGroup() : null;
            for (Choice choice : group.choices) add(page, packages.get(choice.membershipId), radio);
        }
        tabs.setPreferredSize(new Dimension(590, 345));
        setChoices(initial);
    }

    private JPanel page(String title) {
        JPanel page = new JPanel();
        page.setLayout(new BoxLayout(page, BoxLayout.Y_AXIS));
        page.setBorder(BorderFactory.createEmptyBorder(8, 10, 8, 10));
        JScrollPane scroll = new JScrollPane(page);
        scroll.getVerticalScrollBar().setUnitIncrement(20);
        tabs.addTab(" " + title, scroll);
        return page;
    }

    private void add(JPanel page, Package item, ButtonGroup radio) {
        AbstractButton option = radio == null ? new JCheckBox() : new JRadioButton();
        option.putClientProperty("html.disable", true);
        option.setText(item.label());
        option.setToolTipText(" " + item.label());
        if (radio != null) radio.add(option);
        options.put(item.membershipId, option);
        row(page, option, item.label(), item.description);
    }

    private void row(JPanel page, Component label, String title, String description) {
        JPanel row = new JPanel(new BorderLayout(10, 0));
        row.setBorder(BorderFactory.createEmptyBorder(5, 5, 5, 5));
        row.add(label, BorderLayout.CENTER);
        if (LoaderConfig.trim(description) != null) {
            JButton details = new JButton("Details");
            details.addActionListener(e -> BootstrapWindow.details(page, title, description));
            row.add(details, BorderLayout.EAST);
        }
        row.setMaximumSize(new Dimension(Integer.MAX_VALUE, Math.max(40, row.getPreferredSize().height)));
        page.add(row);
    }

    private void setChoices(Collection<Long> initial) {
        Set<Long> selected = new LinkedHashSet<>(initial);
        options.forEach((id, option) -> option.setSelected(selected.contains(id)));
    }

    Collection<Long> show(Component owner) {
        Object[] buttons = {"Continue", "Restore pack defaults", "Cancel launch"};
        String title = "Select optional content for " + manifest.modpack.slug + " " + manifest.build.version;
        while (true) {
            int answer = JOptionPane.showOptionDialog(owner, tabs, title, JOptionPane.DEFAULT_OPTION,
                JOptionPane.PLAIN_MESSAGE, null, buttons, buttons[0]);
            if (answer == 1) {
                setChoices(manifest.selectionPolicy.defaultMemberships);
                continue;
            }
            if (answer != 0) throw new Cancelled();
            Set<Long> selected = new LinkedHashSet<>(manifest.selectionPolicy.requiredMemberships);
            options.forEach((id, option) -> {
                if (option.isSelected()) selected.add(id);
            });
            try {
                SelectionResolver.resolve(manifest, selected);
                return selected;
            } catch (LoaderException invalid) {
                BootstrapWindow.details(owner, "Check your choices", invalid.getMessage());
            }
        }
    }
}
