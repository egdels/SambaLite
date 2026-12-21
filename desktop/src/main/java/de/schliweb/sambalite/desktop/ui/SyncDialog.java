package de.schliweb.sambalite.desktop.ui;

import static de.schliweb.sambalite.desktop.ui.Texts.text;

import de.schliweb.sambalite.desktop.core.Connection;
import de.schliweb.sambalite.desktop.core.Paths;
import de.schliweb.sambalite.desktop.core.Sync;
import java.nio.file.Files;
import java.nio.file.Path;
import javafx.beans.binding.Bindings;
import javafx.geometry.Insets;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.TextField;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.util.StringConverter;

/** Sets up a sync: which folder here, which there, which way, how often. */
final class SyncDialog extends Dialog<Sync> {

    static final ButtonType SAVE = new ButtonType(text("dialog.save"), ButtonBar.ButtonData.OK_DONE);

    /** Where it syncs with on the server: the connection and folder it was made from, fixed. */
    final Label there = new Label();
    private final Connection connection;
    private final String remote;
    final TextField local = new TextField();
    final Button choose = new Button(text("sync.choose"));
    final ComboBox<Sync.Direction> direction = new ComboBox<>();
    final ComboBox<Integer> interval = new ComboBox<>();
    final CheckBox enabled = new CheckBox(text("sync.enabled"));
    final CheckBox mirror = new CheckBox(text("sync.mirror"));
    final CheckBox trash = new CheckBox(text("sync.trash"));
    final Label explain = new Label();

    /**
     * @param connection the connection it syncs with, {@code null} when it is gone
     * @param remote the folder on the server, from the share's top
     */
    SyncDialog(MainWindow window, Connection connection, String remote, Sync old) {
        this.connection = connection;
        this.remote = Paths.normal(remote);
        setTitle(text(old == null ? "sync.new" : "sync.edit"));
        getDialogPane().getButtonTypes().setAll(SAVE, ButtonType.CANCEL);
        getDialogPane().getStyleClass().add("sync-dialog");

        there.setText(where(connection, this.remote));
        there.getStyleClass().add("fixed");
        direction.getItems().setAll(Sync.Direction.values());
        direction.setCellFactory(l -> new DirectionCell());
        direction.setButtonCell(new DirectionCell());
        direction.setMaxWidth(Double.MAX_VALUE);
        interval.getItems().setAll(Sync.INTERVALS);
        interval.setConverter(new StringConverter<>() {
            @Override
            public String toString(Integer m) {
                return m == null ? "" : every(m);
            }

            @Override
            public Integer fromString(String s) {
                return null;
            }
        });
        interval.setMaxWidth(Double.MAX_VALUE);
        local.setPromptText(text("sync.local.prompt"));
        HBox.setHgrow(local, Priority.ALWAYS);
        choose.setOnAction(e -> {
            Path start = local.getText().isBlank() ? Path.of(System.getProperty("user.home")) : Path.of(local.getText());
            Path chosen = window.chooseFolder.apply(text("sync.chooseTitle"), start);
            if (chosen != null) {
                local.setText(chosen.toString());
            }
            // back to the front: on macOS the system's chooser may leave another window there
            if (getDialogPane().getScene() != null
                    && getDialogPane().getScene().getWindow() instanceof javafx.stage.Stage own) {
                own.toFront();
                own.requestFocus();
            }
        });

        if (old != null) {
            local.setText(old.local());
            direction.setValue(old.direction());
            interval.setValue(old.minutes());
            enabled.setSelected(old.enabled());
            mirror.setSelected(old.mirror());
            trash.setSelected(old.trash());
        } else {
            direction.setValue(Sync.Direction.BOTH);
            interval.setValue(60);
            enabled.setSelected(true);
            trash.setSelected(true);
        }
        mirror.disableProperty().bind(direction.valueProperty().isEqualTo(Sync.Direction.BOTH));
        trash.disableProperty().bind(mirror.disableProperty().or(mirror.selectedProperty().not()));
        explain.textProperty().bind(Bindings.createStringBinding(this::explanation, direction.valueProperty(),
                mirror.selectedProperty(), trash.selectedProperty()));
        explain.setWrapText(true);
        explain.setPrefWidth(Forms.WIDTH);
        explain.setMinHeight(Region.USE_PREF_SIZE);
        explain.getStyleClass().add("hint");

        GridPane grid = Forms.grid();
        int row = 0;
        row = Forms.section(grid, row, text("sync.section.folders"), true);
        grid.addRow(row++, new Label(text("sync.local")), new HBox(6, local, choose));
        grid.addRow(row++, new Label(text("sync.there")), there);
        row = Forms.section(grid, row, text("sync.section.how"), false);
        grid.addRow(row++, new Label(text("sync.direction")), direction);
        grid.addRow(row++, new Label(text("sync.interval")), interval);
        grid.add(new javafx.scene.layout.VBox(6, enabled, mirror, trash), 1, row++);
        explain.getStyleClass().add("explain");
        explain.setMaxWidth(Double.MAX_VALUE);
        GridPane.setMargin(explain, new Insets(12, 0, 0, 0));
        grid.add(explain, 0, row, 2, 1);
        getDialogPane().setContent(grid);

        getDialogPane().lookupButton(SAVE).disableProperty().bind(Bindings.createBooleanBinding(
                () -> connection == null || !folderHere() || direction.getValue() == null,
                local.textProperty(), direction.valueProperty()));
        setResultConverter(b -> {
            if (b != SAVE) {
                return null;
            }
            Sync made = Sync.of(connection.id(), Path.of(local.getText().trim()).toString(), this.remote,
                    direction.getValue());
            return new Sync(old == null ? made.id() : old.id(), made.connection(), made.local(), this.remote,
                    direction.getValue(),
                    interval.getValue() == null ? 60 : interval.getValue(), enabled.isSelected(), mirror.isSelected(),
                    trash.isSelected());
        });
    }

    /** "NAS: /Fotos", or the connection alone for the whole share. */
    static String where(Connection c, String remote) {
        String name = c == null ? text("sync.gone") : c.title();
        return remote.isEmpty() ? text("sync.wholeShare", name) : name + ": /" + remote;
    }

    private boolean folderHere() {
        String t = local.getText() == null ? "" : local.getText().trim();
        try {
            return !t.isEmpty() && Path.of(t).isAbsolute() && Files.isDirectory(Path.of(t));
        } catch (RuntimeException e) {
            return false;
        }
    }

    private String explanation() {
        Sync.Direction d = direction.getValue();
        if (d == null) {
            return "";
        }
        String words = text("sync.explain." + d.name().toLowerCase(java.util.Locale.ROOT));
        if (d != Sync.Direction.BOTH && mirror.isSelected()) {
            words += " " + text(trash.isSelected() ? "sync.explain.mirrorTrash" : "sync.explain.mirrorDelete");
        }
        return words;
    }

    static String every(int minutes) {
        if (minutes <= 0) {
            return text("sync.every.manual");
        }
        if (minutes < 60) {
            return text("sync.every.minutes", minutes);
        }
        if (minutes == 60) {
            return text("sync.every.hour");
        }
        if (minutes == 1440) {
            return text("sync.every.day");
        }
        return text("sync.every.hours", minutes / 60);
    }

    static String direction(Sync.Direction d) {
        return text("sync.direction." + d.name().toLowerCase(java.util.Locale.ROOT));
    }

    private static final class DirectionCell extends ListCell<Sync.Direction> {
        @Override
        protected void updateItem(Sync.Direction d, boolean empty) {
            super.updateItem(d, empty);
            setText(empty || d == null ? null : direction(d));
        }
    }
}
