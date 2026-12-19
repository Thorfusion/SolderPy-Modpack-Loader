package io.github.thorfusion.solderpyloader;

import io.github.thorfusion.solderpyloader.BootstrapManifest.Choice;
import io.github.thorfusion.solderpyloader.BootstrapManifest.Dependency;
import io.github.thorfusion.solderpyloader.BootstrapManifest.Group;
import io.github.thorfusion.solderpyloader.BootstrapManifest.Package;
import io.github.thorfusion.solderpyloader.InstalledState.RememberedSelection;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static io.github.thorfusion.solderpyloader.LoaderException.require;

final class SelectionResolver {
    static boolean optional(Package item) {
        return item.loaderOwned() && (item.selection.groupKey != null || item.selection.state == 1);
    }

    static List<Package> resolve(BootstrapManifest manifest) {
        return resolve(manifest, manifest.selectionPolicy.defaultMemberships);
    }

    static List<Package> resolve(BootstrapManifest manifest, Collection<Long> choices) {
        Map<Long, Package> members = new HashMap<>();
        Set<Long> selected = new LinkedHashSet<>(choices);
        selected.addAll(manifest.selectionPolicy.requiredMemberships);
        for (Package item : manifest.packages) {
            members.put(item.membershipId, item);
            if (item.launcherOwned() || (item.loaderOwned() && item.selection.groupKey == null
                    && item.selection.state == 0)) {
                selected.add(item.membershipId);
            }
        }

        // A launcher-owned mod can still depend on a mod we need to install.
        ArrayDeque<Long> pending = new ArrayDeque<>(selected);
        while (!pending.isEmpty()) {
            Package item = members.get(pending.remove());
            require(item != null && (item.loaderOwned() || item.launcherOwned()), "Unknown or ignored selection");
            require(item.selection.state != 2 || item.selection.groupKey != null || item.launcherOwned(),
                "Excluded package " + item.name + " cannot be selected");
            for (Dependency dependency : item.dependencies) {
                require(dependency != null, "Invalid dependency of " + item.name);
                if (!dependency.required) continue;
                Package other = members.get(dependency.membershipId);
                require(dependency.present && other != null && other.name.equals(dependency.name)
                    && (dependency.version == null || other.version.equals(dependency.version)),
                    item.name + " needs " + dependency.name + " from the same build");
                if (selected.add(other.membershipId)) pending.add(other.membershipId);
            }
        }

        for (Group group : manifest.groups) {
            int n = count(group, selected);
            require(valid(group, n), "Check the selection for " + group.key
                + (group.single() ? ". Choose exactly one." : ". Selected " + n + "."));
        }
        List<Package> result = new ArrayList<>();
        for (Package item : manifest.packages) {
            if (item.loaderOwned() && selected.contains(item.membershipId)) result.add(item);
        }
        return result;
    }

    private static boolean valid(Group group, int n) {
        if (group.single()) return n == 1;
        return n >= group.minimum && (group.maximum == null || n <= group.maximum);
    }

    private static int count(Group group, Set<Long> selected) {
        int count = 0;
        for (Choice choice : group.choices) if (selected.contains(choice.membershipId)) count++;
        return count;
    }

    static List<RememberedSelection> remember(BootstrapManifest manifest, Collection<Long> ids) {
        List<RememberedSelection> result = new ArrayList<>();
        Set<Long> selected = new HashSet<>(ids);
        for (Package item : manifest.packages) {
            if (optional(item) && selected.contains(item.membershipId)) {
                result.add(new RememberedSelection(item.selection.groupKey, item.name));
            }
        }
        return result;
    }

    static Set<Long> restore(BootstrapManifest manifest, InstalledState previous) {
        Set<Long> defaults = new LinkedHashSet<>(manifest.selectionPolicy.defaultMemberships);
        if (previous.manifest == null || previous.selectedMemberships == null) return defaults;

        // Cloning a build in solder.py assigns new membership ids.
        Map<String, String> known = new HashMap<>();
        for (Package item : previous.manifest.packages) {
            if (optional(item)) known.put(item.name, item.selection.groupKey);
        }
        List<RememberedSelection> saved = previous.selectedOptions;
        if (saved == null) saved = remember(previous.manifest, previous.selectedMemberships);
        Map<String, String> chosen = new HashMap<>();
        for (RememberedSelection entry : saved) chosen.put(entry.packageName, entry.groupKey);

        Set<Long> result = new LinkedHashSet<>(defaults);
        Set<Long> restored = new HashSet<>();
        for (Package item : manifest.packages) {
            String key = item.selection.groupKey;
            if (!optional(item) || !known.containsKey(item.name) || !Objects.equals(key, known.get(item.name))) {
                continue;
            }
            if (chosen.containsKey(item.name) && Objects.equals(key, chosen.get(item.name))) {
                result.add(item.membershipId);
                restored.add(item.membershipId);
            } else {
                result.remove(item.membershipId);
            }
        }
        for (Group group : manifest.groups) {
            if (group.single() && count(group, restored) == 1) {
                for (Choice choice : group.choices) {
                    if (!restored.contains(choice.membershipId)) result.remove(choice.membershipId);
                }
            }
            if (!valid(group, count(group, result))) {
                for (Choice choice : group.choices) {
                    if (defaults.contains(choice.membershipId)) result.add(choice.membershipId);
                    else result.remove(choice.membershipId);
                }
            }
        }
        return result;
    }
}
