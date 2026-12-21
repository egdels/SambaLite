package de.schliweb.sambalite.desktop.ui;

import javafx.scene.Node;
import javafx.scene.shape.SVGPath;

/** The few pictures the app draws itself, coloured by the style sheet. */
final class Icons {

    private Icons() {}

    private static Node path(String d, String style) {
        SVGPath p = new SVGPath();
        p.setContent(d);
        p.getStyleClass().addAll("icon", style);
        return p;
    }

    /** An icon four times its size, for an empty place. */
    static Node big(Node icon) {
        icon.setScaleX(4);
        icon.setScaleY(4);
        javafx.scene.layout.StackPane box = new javafx.scene.layout.StackPane(icon);
        box.setMinSize(72, 72);
        box.setPrefSize(72, 72);
        box.getStyleClass().add("big-icon");
        return box;
    }

    static Node folder() {
        return path("M1 3.5 Q1 2.5 2 2.5 L6 2.5 L7.5 4 L14 4 Q15 4 15 5 L15 12.5 Q15 13.5 14 13.5 L2 13.5 "
                + "Q1 13.5 1 12.5 Z", "icon-folder");
    }

    static Node file() {
        return path("M3 1.5 L9.5 1.5 L13 5 L13 14.5 L3 14.5 Z M9.5 1.5 L9.5 5 L13 5", "icon-file");
    }

    static Node share() {
        return path("M1 4 L15 4 L15 12 L1 12 Z M3 10 L5 10", "icon-share");
    }

    static Node up() {
        return path("M8 3 L13 8 L10 8 L10 13 L6 13 L6 8 L3 8 Z", "icon-arrow");
    }

    static Node down() {
        return path("M8 13 L13 8 L10 8 L10 3 L6 3 L6 8 L3 8 Z", "icon-arrow");
    }
}
