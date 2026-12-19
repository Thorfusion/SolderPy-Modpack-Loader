package io.github.thorfusion.solderpyloader;

class LoaderException extends RuntimeException {
    LoaderException(String message) {
        super(message);
    }

    LoaderException(String message, Throwable cause) {
        super(message, cause);
    }

    static void require(boolean valid, String message) {
        if (!valid) throw new LoaderException(message);
    }
}
