package de.schliweb.sambalite.desktop.ui;

import static de.schliweb.sambalite.desktop.ui.Texts.text;

import de.schliweb.sambalite.desktop.core.Connection;
import de.schliweb.sambalite.desktop.core.ConnectionFile;
import de.schliweb.sambalite.desktop.core.Store;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.VBox;

/** Imports and exports the connection files of the Android app, without passwords. */
final class Exchange {

    private Exchange() {}

    static void importFile(MainWindow window) {
        Path file = window.openFile.apply(text("import.title"));
        if (file == null) {
            return;
        }
        ConnectionFile.Result result;
        try {
            if (Files.size(file) > ConnectionFile.MAX_CHARS * 4L) {
                throw new ConnectionFile.RefusedException(ConnectionFile.Problem.TOO_LARGE, "");
            }
            result = ConnectionFile.parse(Files.readString(file, StandardCharsets.UTF_8));
        } catch (ConnectionFile.RefusedException e) {
            window.complain(text("import.refused." + e.problem.name()));
            return;
        } catch (IOException e) {
            window.complain(text("import.unreadable", Texts.failure(e)));
            return;
        }
        if (result.entries().isEmpty()) {
            window.complain(text("import.none"));
            return;
        }
        List<Connection> existing = window.connections.all();
        VBox box = new VBox(6);
        List<CheckBox> boxes = new ArrayList<>();
        for (ConnectionFile.Entry e : result.entries()) {
            Connection c = e.connection();
            boolean there = existing.stream().anyMatch(x -> x.samePlace(c));
            String line = c.title() + "  –  " + c.address()
                    + (there ? "  " + text("import.exists") : "")
                    + (c.credentialsNeeded() ? "  " + text("import.credentials") : "");
            CheckBox check = new CheckBox(line);
            check.setSelected(!there);
            boxes.add(check);
            box.getChildren().add(check);
        }
        for (ConnectionFile.Skipped s : result.skipped()) {
            Label l = new Label(text("import.skipped", s.position(), s.name() == null ? "" : s.name(),
                    text("import.skip." + s.reason().name())));
            l.getStyleClass().add("hint");
            box.getChildren().add(l);
        }
        if (result.hasPasswords()) {
            Label l = new Label(text("import.passwords"));
            l.setWrapText(true);
            l.getStyleClass().add("error");
            box.getChildren().add(l);
        }
        Dialog<List<ConnectionFile.Entry>> dialog = new Dialog<>();
        dialog.setTitle(text("import.title"));
        dialog.setHeaderText(text("import.header", file.getFileName()));
        ScrollPane scroll = new ScrollPane(box);
        scroll.setFitToWidth(true);
        scroll.setPrefSize(520, Math.min(400, 60 + 28 * (boxes.size() + result.skipped().size())));
        dialog.getDialogPane().setContent(scroll);
        ButtonType take = new ButtonType(text("import.do"), ButtonBar.ButtonData.OK_DONE);
        dialog.getDialogPane().getButtonTypes().setAll(take, ButtonType.CANCEL);
        dialog.setResultConverter(b -> {
            if (b != take) {
                return null;
            }
            List<ConnectionFile.Entry> chosen = new ArrayList<>();
            for (int i = 0; i < boxes.size(); i++) {
                if (boxes.get(i).isSelected()) {
                    chosen.add(result.entries().get(i));
                }
            }
            return chosen;
        });
        window.show(dialog).ifPresent(chosen -> {
            try {
                for (ConnectionFile.Entry e : chosen) {
                    window.connections.put(e.connection());
                    if (!e.password().isEmpty()) {
                        window.sessions.secrets.put(e.connection().id(), e.password());
                    }
                }
                window.say(Texts.count("import.done", chosen.size()));
            } catch (IOException e) {
                window.complain(Texts.failure(e));
            }
            window.reloadConnections();
            window.updateState();
        });
    }

    static void exportFile(MainWindow window) {
        List<Connection> all = window.connections.all();
        if (all.isEmpty()) {
            window.complain(text("export.none"));
            return;
        }
        VBox box = new VBox(6);
        List<CheckBox> boxes = new ArrayList<>();
        for (Connection c : all) {
            CheckBox check = new CheckBox(c.title() + "  –  " + c.address());
            check.setSelected(true);
            boxes.add(check);
            box.getChildren().add(check);
        }
        CheckBox users = new CheckBox(text("export.users"));
        Label note = new Label(text("export.note"));
        note.setWrapText(true);
        note.getStyleClass().add("hint");
        ScrollPane scroll = new ScrollPane(box);
        scroll.setFitToWidth(true);
        scroll.setPrefSize(480, Math.min(300, 40 + 28 * boxes.size()));
        Dialog<List<Connection>> dialog = new Dialog<>();
        dialog.setTitle(text("export.title"));
        dialog.setHeaderText(null);
        dialog.getDialogPane().setContent(new VBox(10, scroll, users, note));
        ButtonType save = new ButtonType(text("export.do"), ButtonBar.ButtonData.OK_DONE);
        dialog.getDialogPane().getButtonTypes().setAll(save, ButtonType.CANCEL);
        dialog.setResultConverter(b -> {
            if (b != save) {
                return null;
            }
            List<Connection> chosen = new ArrayList<>();
            for (int i = 0; i < boxes.size(); i++) {
                if (boxes.get(i).isSelected()) {
                    chosen.add(all.get(i));
                }
            }
            return chosen;
        });
        window.show(dialog).filter(list -> !list.isEmpty()).ifPresent(chosen -> {
            Path file = window.saveAs.apply(text("export.title"), ConnectionFile.FILE_NAME);
            if (file == null) {
                return;
            }
            try {
                Store.write(file, ConnectionFile.write(chosen, users.isSelected()));
                window.say(Texts.count("export.done", chosen.size()));
            } catch (IOException e) {
                window.complain(Texts.failure(e));
            }
        });
    }
}
