package io.github.thorfusion.solderpyloader;

import java.io.IOException;

interface ManifestSource {
    BootstrapManifest load(InstalledState previous, InstalledState next, boolean compatible) throws IOException;

    BootstrapManifest previousManifest(InstalledState state) throws IOException;
}
