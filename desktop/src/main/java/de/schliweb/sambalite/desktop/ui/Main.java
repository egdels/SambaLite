package de.schliweb.sambalite.desktop.ui;

import java.io.IOException;

/**
 * Where the app begins. Not in {@link App}: on the class path, Java refuses to start a class that
 * is a JavaFX application itself.
 */
public final class Main {

    private Main() {}

    public static void main(String[] args) throws IOException {
        App.run(args);
    }
}
