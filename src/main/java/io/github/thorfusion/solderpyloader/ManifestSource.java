package io.github.thorfusion.solderpyloader;

import java.io.IOException;

interface ManifestSource {
    BootstrapManifest load(InstalledState previous, InstalledState next) throws IOException;

    BootstrapManifest verify(InstalledState state) throws IOException;
}
