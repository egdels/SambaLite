package de.schliweb.sambalite.desktop.ui;

import static de.schliweb.sambalite.desktop.ui.Texts.text;

import de.schliweb.sambalite.desktop.core.Connection;
import de.schliweb.sambalite.desktop.core.Failure;
import de.schliweb.sambalite.desktop.core.Sync;
import de.schliweb.sambalite.desktop.core.Syncs;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import javafx.application.Platform;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;

/** The syncs set up, what they did last and what they do now; to add, change, start and stop them. */
final class SyncWindow {

    final Stage stage = new Stage();
    final TableView<Sync> table = new TableView<>();
    final Button add = new Button(text("sync.add"));
    final Button edit = new Button(text("sync.editButton"));
    final Button remove = new Button(text("sync.remove"));
    final Button now = new Button(text("sync.now"));
    final Button stop = new Button(text("sync.stop"));
    final Button log = new Button(text("sync.log"));
    private final MainWindow window;
    private final Syncs syncs;
    private final AtomicBoolean pending = new AtomicBoolean();

    SyncWindow(MainWindow window, Syncs syncs) {
        this.window = window;
        this.syncs = syncs;
        table.getStyleClass().add("syncs");
        table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        table.setPlaceholder(wrapped(text("sync.empty")));
        table.getColumns().setAll(List.of(
                column("sync.column.local", 150, s -> Path.of(s.local()).getFileName() == null ? s.local()
                        : Path.of(s.local()).getFileName().toString(), s -> s.local()),
                column("sync.column.direction", 150, s -> SyncDialog.direction(s.direction())
                        + (s.mirrors() ? " · " + text("sync.mirrorShort") : ""), null),
                column("sync.column.remote", 160, this::where, null),
                column("sync.column.when", 110, s -> s.enabled() ? SyncDialog.every(s.minutes())
                        : text("sync.off"), null),
                column("sync.column.state", 380, s -> says(s.id()), s -> says(s.id()))));
        table.getSelectionModel().selectedItemProperty().addListener((o, was, is) -> update());
        table.setRowFactory(t -> {
            var row = new javafx.scene.control.TableRow<Sync>();
            row.setOnMouseClicked(e -> {
                if (e.getClickCount() == 2 && !row.isEmpty()) {
                    edit();
                }
            });
            return row;
        });
        add.setOnAction(e -> add(null, null));
        edit.setOnAction(e -> edit());
        remove.setOnAction(e -> remove());
        now.setOnAction(e -> {
            Sync s = chosen();
            if (s != null) {
                syncs.runNow(s.id());
            }
        });
        stop.setOnAction(e -> {
            Sync s = chosen();
            if (s != null) {
                syncs.cancel(s.id());
            }
        });
        log.setOnAction(e -> showLog());
        Region space = new Region();
        HBox.setHgrow(space, Priority.ALWAYS);
        HBox buttons = new HBox(6, add, edit, remove, space, now, stop, log);
        buttons.setAlignment(Pos.CENTER_LEFT);
        buttons.setPadding(new Insets(8));
        BorderPane root = new BorderPane(table, null, null, buttons, null);
        root.getStyleClass().add("window");
        Scene scene = new Scene(root, 980, 360);
        scene.getStylesheets().setAll(window.stage.getScene().getStylesheets());
        stage.setScene(scene);
        stage.setTitle(text("sync.title"));
        if (window.stage.isShowing()) {
            stage.initOwner(window.stage);
        }
        syncs.listen(id -> changed());
        reload();
    }

    private static Label wrapped(String words) {
        Label l = new Label(words);
        l.setWrapText(true);
        l.setMaxWidth(520);
        return l;
    }

    private TableColumn<Sync, Sync> column(String key, double width, java.util.function.Function<Sync, String> says,
            java.util.function.Function<Sync, String> tip) {
        TableColumn<Sync, Sync> c = new TableColumn<>(text(key));
        c.setPrefWidth(width);
        c.setSortable(false);
        c.setCellValueFactory(v -> new ReadOnlyObjectWrapper<>(v.getValue()));
        c.setCellFactory(v -> new TableCell<>() {
            @Override
            protected void updateItem(Sync s, boolean empty) {
                super.updateItem(s, empty);
                setText(empty || s == null ? null : says.apply(s));
                setTooltip(empty || s == null || tip == null ? null
                        : new javafx.scene.control.Tooltip(tip.apply(s)));
            }
        });
        return c;
    }

    private String where(Sync s) {
        return SyncDialog.where(window.connections.get(s.connection()), s.remote());
    }

    /** What the sync does now, or what it did last. */
    String says(String id) {
        Syncs.Status st = syncs.status(id);
        if (st.running()) {
            return st.path() == null ? text("sync.state.running")
                    : text("sync.state.at", st.done(), st.path());
        }
        if (st.waiting()) {
            return text("sync.state.waiting");
        }
        Sync.Run r = syncs.last(id);
        if (r == null) {
            return text("sync.state.never");
        }
        String when = Texts.time(r.ended());
        if (r.problem() != null) {
            Failure kind;
            try {
                kind = Failure.valueOf(r.problem());
            } catch (IllegalArgumentException e) {
                kind = Failure.OTHER;
            }
            return text(kind == Failure.CANCELLED ? "sync.state.stopped" : "sync.state.problem", when,
                    Texts.failure(kind, r.message()));
        }
        StringBuilder b = new StringBuilder();
        if (r.uploaded() > 0) {
            b.append(Texts.count("sync.up", r.uploaded()));
        }
        if (r.downloaded() > 0) {
            b.append(b.isEmpty() ? "" : ", ").append(Texts.count("sync.down", r.downloaded()));
        }
        if (r.removed() > 0) {
            b.append(b.isEmpty() ? "" : ", ").append(Texts.count("sync.removed", r.removed()));
        }
        if (r.failed() > 0) {
            b.append(b.isEmpty() ? "" : ", ").append(Texts.count("sync.failed", r.failed()));
        }
        if (r.held() != null) {
            b.append(b.isEmpty() ? "" : ", ").append(text("sync.held"));
        }
        return text("sync.state.done", when, b.isEmpty() ? text("sync.same") : b.toString());
    }

    void show() {
        reload();
        stage.show();
        stage.toFront();
    }

    /**
     * Opens the dialog for a new sync with a folder of the share: the one given, else the one the
     * user is in. Without one, says how to get there.
     */
    void add(Connection c, String folder) {
        if (c == null) {
            c = window.current;
            folder = window.folder;
        }
        if (c == null) {
            window.ask(Alert.AlertType.INFORMATION, text("sync.openFirst"), ButtonType.OK);
            return;
        }
        // synced already: that sync is shown to be changed, and no second one is made
        String id = c.id();
        String at = de.schliweb.sambalite.desktop.core.Paths.normal(folder);
        Sync existing = syncs.all().stream().filter(s -> s.connection().equals(id) && s.remote().equals(at))
                .findFirst().orElse(null);
        if (existing != null) {
            reload();
            table.getItems().stream().filter(s -> s.id().equals(existing.id())).findFirst()
                    .ifPresent(s -> table.getSelectionModel().select(s));
            edit();
            return;
        }
        SyncDialog d = new SyncDialog(window, c, folder, null);
        owned(d);
        window.show(d).ifPresent(this::save);
    }

    void edit() {
        Sync s = chosen();
        if (s == null) {
            return;
        }
        SyncDialog d = new SyncDialog(window, window.connections.get(s.connection()), s.remote(), s);
        owned(d);
        window.show(d).ifPresent(this::save);
    }

    private void owned(Dialog<?> d) {
        if (stage.isShowing()) {
            d.initOwner(stage);
        }
    }

    private void save(Sync s) {
        try {
            syncs.put(s);
            reload();
            table.getSelectionModel().select(s);
            for (Sync one : table.getItems()) {
                if (one.id().equals(s.id())) {
                    table.getSelectionModel().select(one);
                }
            }
        } catch (IOException e) {
            window.ask(Alert.AlertType.ERROR, text("sync.saveFailed", Texts.failure(e)), ButtonType.OK);
        }
    }

    private void remove() {
        Sync s = chosen();
        if (s == null) {
            return;
        }
        ButtonType yes = MainWindow.choice("sync.removeDo", ButtonBar.ButtonData.OK_DONE);
        if (window.ask(Alert.AlertType.CONFIRMATION, text("sync.removeAsk", Path.of(s.local()).getFileName()),
                yes, ButtonType.CANCEL) != yes) {
            return;
        }
        try {
            syncs.remove(s.id());
            reload();
        } catch (IOException e) {
            window.ask(Alert.AlertType.ERROR, text("sync.saveFailed", Texts.failure(e)), ButtonType.OK);
        }
    }

    /** The lines of the last run, in words. */
    List<String> logLines(String id) {
        Sync.Run r = syncs.last(id);
        if (r == null) {
            return List.of();
        }
        List<String> out = new java.util.ArrayList<>();
        for (Sync.Line l : r.lines()) {
            out.add(switch (l.action()) {
                case UPLOADED -> "↑  " + l.path();
                case DOWNLOADED -> "↓  " + l.path();
                case FOLDER -> "+  " + l.path() + "/";
                case TRASHED -> text("sync.line.trashed", l.path());
                case DELETED -> text("sync.line.deleted", l.path());
                case BAD_NAME -> text("sync.line.badName", l.path(), l.detail());
                case TWINS -> text("sync.line.twins", l.path(), l.detail());
                case HELD -> text("sync.line.held." + String.valueOf(l.detail()).split(" ")[0],
                        String.valueOf(l.detail()).contains(" ") ? l.detail().split(" ", 2)[1] : "");
                case FAILED -> text("sync.line.failed", l.path(), failure(l.detail()));
            });
        }
        if (r.lines().size() >= Sync.Run.LINES) {
            out.add(text("sync.line.more"));
        }
        return out;
    }

    private static String failure(String detail) {
        if (detail == null) {
            return "";
        }
        String[] parts = detail.split(": ", 2);
        try {
            return Texts.failure(Failure.valueOf(parts[0]), parts.length > 1 ? parts[1] : null);
        } catch (IllegalArgumentException e) {
            return detail;
        }
    }

    private void showLog() {
        Sync s = chosen();
        if (s == null) {
            return;
        }
        Dialog<Void> d = new Dialog<>();
        d.setTitle(text("sync.logTitle", Path.of(s.local()).getFileName()));
        d.getDialogPane().getButtonTypes().setAll(ButtonType.CLOSE);
        List<String> lines = logLines(s.id());
        ListView<String> list = new ListView<>(javafx.collections.FXCollections.observableArrayList(lines));
        list.setPlaceholder(new Label(text("sync.logEmpty")));
        list.setPrefSize(640, 360);
        d.getDialogPane().setContent(new VBox(8, new Label(says(s.id())), list));
        d.setResizable(true);
        owned(d);
        window.dress(d);
        d.show();
    }

    Sync chosen() {
        return table.getSelectionModel().getSelectedItem();
    }

    /** Coalesces what the syncs' thread says into one look a little later. */
    private void changed() {
        if (pending.compareAndSet(false, true)) {
            Platform.runLater(() -> {
                pending.set(false);
                table.refresh();
                update();
            });
        }
    }

    void reload() {
        Sync was = chosen();
        table.getItems().setAll(syncs.all());
        if (was != null) {
            table.getItems().stream().filter(s -> s.id().equals(was.id())).findFirst()
                    .ifPresent(s -> table.getSelectionModel().select(s));
        }
        if (chosen() == null && !table.getItems().isEmpty()) {
            table.getSelectionModel().select(0);
        }
        update();
    }

    private void update() {
        Sync s = chosen();
        boolean running = s != null && (syncs.status(s.id()).running() || syncs.status(s.id()).waiting());
        edit.setDisable(s == null);
        remove.setDisable(s == null);
        now.setDisable(s == null || running);
        stop.setDisable(!running);
        log.setDisable(s == null || syncs.last(s.id()) == null);
    }
}
