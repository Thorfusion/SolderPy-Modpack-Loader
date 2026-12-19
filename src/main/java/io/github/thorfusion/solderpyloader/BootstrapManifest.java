package io.github.thorfusion.solderpyloader;

import com.google.gson.JsonObject;
import com.google.gson.annotations.SerializedName;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static io.github.thorfusion.solderpyloader.LoaderException.require;

final class BootstrapManifest {
    String schema;
    @SerializedName("schema_version") int schemaVersion;
    @SerializedName("manifest_hash") String manifestHash;
    Modpack modpack;
    Build build;
    String target, source;
    @SerializedName("optional_mode") OptionalMode optionalMode;
    @SerializedName("selection_policy") SelectionPolicy selectionPolicy;
    @SerializedName("update_policy") UpdatePolicy updatePolicy = new UpdatePolicy();
    List<Package> packages = new ArrayList<>();
    List<Group> groups = new ArrayList<>();

    static class Modpack {
        String slug, name;
    }

    static class Build {
        String version;
    }

    static class UpdatePolicy {
        @SerializedName("always_hash_files") boolean alwaysHashFiles;
        @SerializedName("remove_unlisted_mod_files") boolean removeUnlistedModFiles;
    }

    static class OptionalMode {
        String name;
    }

    static class SelectionPolicy {
        @SerializedName("required_memberships") List<Long> requiredMemberships = new ArrayList<>();
        @SerializedName("default_memberships") List<Long> defaultMemberships = new ArrayList<>();
    }

    static class Group {
        String key, name, description;
        @SerializedName("selection_type") String selectionType;
        int minimum;
        Integer maximum;
        List<Choice> choices = new ArrayList<>();

        boolean single() {
            return "single".equals(selectionType);
        }
    }

    static class Choice {
        @SerializedName("membership_id") long membershipId;
        String slug;
        @SerializedName("selected_by_default") boolean selectedByDefault;
    }

    static class Package {
        long id;
        @SerializedName("membership_id") long membershipId;
        @SerializedName("pretty_name") String prettyName;
        @SerializedName("install_owner") String installOwner;
        @SerializedName("bootstrap_managed") boolean bootstrapManaged;
        String name, version, description, side, type, modtype;
        Boolean enforce;
        Selection selection;
        Download download;
        List<Dependency> dependencies = new ArrayList<>();

        boolean loaderOwned() {
            return installOwner == null ? bootstrapManaged : "loader".equals(installOwner);
        }

        boolean launcherOwned() {
            return "launcher".equals(installOwner);
        }

        boolean enforcesOnLaunch() {
            return !Boolean.FALSE.equals(enforce);
        }

        String packageType() {
            return modtype == null ? type : modtype;
        }

        String label() {
            String title = LoaderConfig.trim(prettyName);
            if (title == null || title.equals(name)) return name + " " + version;
            return title + " " + version + " [" + name + "]";
        }

        void owner(String owner) {
            installOwner = owner;
            bootstrapManaged = "loader".equals(owner);
        }
    }

    static class Selection {
        int state;
        @SerializedName("group_key") String groupKey;
        @SerializedName("group_id") Long groupId;
        @SerializedName("selected_by_default") boolean selectedByDefault;
    }

    static class Dependency {
        @SerializedName("membership_id") Long membershipId;
        String name, version;
        boolean required, present;
    }

    static class Download {
        String format, path, url, md5;
        Long filesize;
        @SerializedName("extract_to") String extractTo;
        List<DownloadSource> sources = new ArrayList<>();

        boolean jar() {
            return "jar".equals(format);
        }

        String installKey() {
            return jar() ? "jar:" + PathSafety.normalizeRelative(path, false)
                : "solder_zip:" + PathSafety.normalizeRelative(extractTo == null ? "." : extractTo, true);
        }

        void validate(String name) {
            require(md5 != null && md5.matches("(?i)[0-9a-f]{32}"), "Missing or invalid MD5 for " + name);
            md5 = PathSafety.key(md5);
            require(filesize == null || filesize >= 0, "Invalid file size for " + name);
            require(jar() || "solder_zip".equals(format), "Unsupported download format for " + name);
            if (jar()) {
                path = PathSafety.normalizeRelative(path, false);
                require(PathSafety.key(path).endsWith(".jar"), "Invalid JAR path for " + name);
            } else {
                extractTo = PathSafety.normalizeRelative(extractTo == null ? "." : extractTo, true);
            }
        }
    }

    static class DownloadSource {
        String provider, url;
    }

    static BootstrapManifest read(JsonObject json, LoaderConfig config) {
        // An explicit empty list removes packages. A missing list is a broken response.
        require(json.has("packages") && json.get("packages").isJsonArray(), "Missing package list");
        BootstrapManifest manifest = JsonSupport.decode(json, BootstrapManifest.class);
        manifest.validate(config.modpack, config.target, config.source);
        manifest.applyConfiguredOwnership(config.launcherOwnedMemberships);
        return manifest;
    }

    void validate(String expectedModpack, String expectedTarget, String expectedSource) {
        require("solder.py/bootstrap".equals(schema) && schemaVersion == 1, "Unsupported bootstrap schema");
        if (source == null) source = "hybrid";
        require(modpack != null && expectedModpack.equals(modpack.slug), "Wrong modpack");
        require(expectedTarget.equals(target) && expectedSource.equals(source), "Wrong manifest target or source");
        require(build != null && LoaderConfig.trim(build.version) != null, "Missing build version");
        require(optionalMode != null && ("advanced".equals(optionalMode.name) || "basic".equals(optionalMode.name)),
            "Unsupported optional mode");
        require(packages != null && groups != null && selectionPolicy != null
            && selectionPolicy.defaultMemberships != null && selectionPolicy.requiredMemberships != null,
            "Missing selection information");
        if (updatePolicy == null) updatePolicy = new UpdatePolicy();

        Map<Long, Package> members = new HashMap<>();
        Set<String> slugs = new HashSet<>();
        for (Package item : packages) {
            require(item != null && item.membershipId > 0 && members.put(item.membershipId, item) == null,
                "Invalid or duplicate membership");
            require(LoaderConfig.trim(item.name) != null && slugs.add(item.name)
                && LoaderConfig.trim(item.version) != null, "Missing or duplicate package name or version");
            require(item.side == null || "BOTH".equalsIgnoreCase(item.side) || target.equalsIgnoreCase(item.side),
                "Package " + item.name + " is for " + item.side + " on a " + target + " build");
            require(item.dependencies != null && item.selection != null
                && item.selection.state >= 0 && item.selection.state <= 2, "Invalid package " + item.name);
            if (item.installOwner == null) item.owner(item.bootstrapManaged ? "loader" : "ignored");
            require(Arrays.asList("loader", "launcher", "ignored").contains(item.installOwner),
                "Unknown package owner for " + item.name);
            item.bootstrapManaged = item.loaderOwned();
            require(!item.launcherOwned() || item.selection.groupKey == null,
                "Launcher package cannot belong to an optional group " + item.name);
            if (item.loaderOwned() || item.launcherOwned()) {
                require(item.download != null, "No download for " + item.name);
                item.download.validate(item.name);
            }
        }
        require(members.keySet().containsAll(selectionPolicy.requiredMemberships)
            && members.keySet().containsAll(selectionPolicy.defaultMemberships), "Unknown membership in selection policy");
        checkGroups(members);
    }

    private void checkGroups(Map<Long, Package> members) {
        Set<String> keys = new HashSet<>();
        Set<Long> options = new HashSet<>();
        require(groups.isEmpty() || "advanced".equals(optionalMode.name), "Basic manifests cannot contain groups");
        for (Group group : groups) {
            require(group != null && LoaderConfig.trim(group.key) != null && keys.add(group.key),
                "Missing or duplicate group key");
            require(group.choices != null && (group.single() || "multiple".equals(group.selectionType))
                && group.minimum >= 0 && (group.maximum == null || group.maximum >= group.minimum),
                "Invalid selection rules for " + group.key);
            for (Choice choice : group.choices) {
                Package item = choice == null ? null : members.get(choice.membershipId);
                require(item != null && options.add(item.membershipId) && group.key.equals(item.selection.groupKey)
                    && (choice.slug == null || choice.slug.equals(item.name)), "Invalid choice in " + group.key);
            }
        }
        for (Package item : packages) {
            require(item.selection.groupKey == null || options.contains(item.membershipId),
                "Missing group for " + item.name);
        }
    }

    void applyConfiguredOwnership(List<Long> nativeIds) {
        if (nativeIds == null) return;
        Set<Long> remaining = new HashSet<>(nativeIds);
        for (Package item : packages) {
            if ("ignored".equals(item.installOwner)) continue;
            boolean nativeFile = remaining.remove(item.membershipId);
            require(!nativeFile || item.selection.groupKey == null,
                "The launcher cannot choose a group option for " + item.name);
            require(!nativeFile || item.launcherOwned() || !"PLUGIN".equals(item.packageType()),
                "A native mod list cannot install " + item.name + " under plugins/");
            item.owner(nativeFile ? "launcher" : "loader");
        }
        require(remaining.isEmpty(), "Unknown launcher-owned membership");
    }

    // Older Technic endpoints fail when a MOD only has a Solder ZIP.
    // Reconstruct native delivery from the full, signed build in that case.
    boolean applyTechnicZipFallback() {
        boolean zipMod = false;
        Set<Long> nativeIds = new HashSet<>();
        for (Package item : packages) {
            if ("ignored".equals(item.installOwner) || item.selection.groupKey != null
                    || item.selection.state != 0) continue;
            boolean needsZip = "MOD".equals(item.packageType()) && !item.download.jar();
            if (needsZip) zipMod = true;
            item.owner(needsZip ? "loader" : "launcher");
            if (!needsZip) nativeIds.add(item.membershipId);
        }
        selectionPolicy.requiredMemberships.removeAll(nativeIds);
        selectionPolicy.defaultMemberships.removeAll(nativeIds);
        return zipMod;
    }
}
