package io.github.thorfusion.solderpyloader;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;

final class Http {
    static HttpURLConnection open(URI uri) throws IOException {
        HttpURLConnection http = (HttpURLConnection) uri.toURL().openConnection();
        http.setConnectTimeout(15000);
        http.setReadTimeout(30000);
        http.setUseCaches(false);
        http.setInstanceFollowRedirects(false);
        http.setRequestProperty("User-Agent", "SolderPy-Loader/" + Http.class.getPackage().getImplementationVersion());
        http.setRequestProperty("Accept-Encoding", "identity");
        return http;
    }
}
