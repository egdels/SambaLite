package de.schliweb.sambalite.desktop.ui;

import static de.schliweb.sambalite.desktop.ui.Texts.text;

import de.schliweb.sambalite.desktop.core.Transfer;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javafx.application.Platform;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Label;
import javafx.scene.control.MenuItem;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.SelectionMode;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;

/** The queue: what is copied, how far, how fast, and what went wrong. */
final class TransfersPane {

    final ObservableList<Transfer> items = FXCollections.observableArrayList();
    final TableView<Transfer> table = new TableView<>(items);
    final Label summary = new Label();
    final Node node;
    private final MainWindow window;
    private final Map<String, Rate> rates = new HashMap<>();
    private final Map<String, Transfer.State> states = new HashMap<>();
    /** Whether the queue was looked at once, since the start: what is new after that is new. */
    private boolean looked;
    private boolean pending;

    TransfersPane(MainWindow window) {
        this.window = window;
        table.getStyleClass().add("transfers");
        table.getSelectionModel().setSelectionMode(SelectionMode.MULTIPLE);
        table.setPlaceholder(new Label(text("transfers.empty")));
        table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);

        TableColumn<Transfer, Transfer> name = column(text("transfers.name"), 280);
        name.setCellFactory(c -> new TableCell<>() {
            @Override
            protected void updateItem(Transfer t, boolean empty) {
                super.updateItem(t, empty);
                setText(empty || t == null ? null : t.name());
                setGraphic(empty || t == null ? null : t.up() ? Icons.up() : Icons.down());
                setTooltip(empty || t == null ? null : new javafx.scene.control.Tooltip(
                        (t.up() ? t.local() + "  →  " + t.remote() : t.remote() + "  →  " + t.local())));
            }
        });
        TableColumn<Transfer, Transfer> progress = column(text("transfers.progress"), 160);
        progress.setCellFactory(c -> new TableCell<>() {
            private final ProgressBar bar = new ProgressBar();

            @Override
            protected void updateItem(Transfer t, boolean empty) {
                super.updateItem(t, empty);
                if (empty || t == null) {
                    setGraphic(null);
                    return;
                }
                bar.setMaxWidth(Double.MAX_VALUE);
                bar.setProgress(t.state() == Transfer.State.DONE ? 1 : t.size() <= 0 ? 0 : (double) t.done() / t.size());
                setGraphic(bar);
            }
        });
        TableColumn<Transfer, Transfer> state = column(text("transfers.state"), 320);
        state.setCellFactory(c -> new TableCell<>() {
            @Override
            protected void updateItem(Transfer t, boolean empty) {
                super.updateItem(t, empty);
                getStyleClass().remove("error");
                if (empty || t == null) {
                    setText(null);
                    return;
                }
                setText(describe(t));
                if (t.state() == Transfer.State.FAILED) {
                    getStyleClass().add("error");
                }
            }
        });
        table.getColumns().setAll(List.of(name, progress, state));
        // Filled at the click itself: JavaFX shows no menu that is empty at that moment.
        ContextMenu menu = new ContextMenu();
        table.addEventFilter(javafx.scene.input.ContextMenuEvent.CONTEXT_MENU_REQUESTED,
                e -> menu.getItems().setAll(menu()));
        table.setContextMenu(menu);

        Label title = new Label(text("transfers.title"));
        title.getStyleClass().add("pane-title");
        Button pauseAll = new Button(text("transfers.pauseAll"));
        pauseAll.setOnAction(e -> items.forEach(t -> window.transfers.pause(t.id())));
        Button resumeAll = new Button(text("transfers.resumeAll"));
        resumeAll.setOnAction(e -> items.forEach(t -> window.transfers.resume(t.id())));
        Button clear = new Button(text("transfers.clear"));
        clear.setOnAction(e -> window.transfers.clearFinished());
        clear.setTooltip(new javafx.scene.control.Tooltip(text("transfers.clearTip")));
        Button hide = new Button("✕");
        hide.setOnAction(e -> window.showTransfers(false));
        Region space = new Region();
        HBox.setHgrow(space, Priority.ALWAYS);
        HBox bar = new HBox(8, title, summary, space, pauseAll, resumeAll, clear, hide);
        bar.setAlignment(Pos.CENTER_LEFT);
        bar.getStyleClass().add("transfers-bar");
        BorderPane pane = new BorderPane(table);
        pane.setTop(bar);
        pane.setMinHeight(80);
        node = pane;
        refresh();
    }

    private static TableColumn<Transfer, Transfer> column(String title, double width) {
        TableColumn<Transfer, Transfer> c = new TableColumn<>(title);
        c.setCellValueFactory(x -> new ReadOnlyObjectWrapper<>(x.getValue()));
        c.setPrefWidth(width);
        c.setSortable(false);
        return c;
    }

    private List<MenuItem> menu() {
        List<Transfer> chosen = List.copyOf(table.getSelectionModel().getSelectedItems());
        if (chosen.isEmpty()) {
            return List.of();
        }
        List<MenuItem> list = new java.util.ArrayList<>();
        if (chosen.stream().anyMatch(t -> t.state() == Transfer.State.WAITING || t.state() == Transfer.State.RUNNING)) {
            list.add(MainWindow.item("transfers.pause", null, () -> chosen.forEach(t -> window.transfers.pause(t.id()))));
        }
        if (chosen.stream().anyMatch(t -> t.state() == Transfer.State.PAUSED || t.state() == Transfer.State.FAILED)) {
            list.add(MainWindow.item("transfers.resume", null, () -> chosen.forEach(t -> window.transfers.resume(t.id()))));
        }
        if (chosen.stream().anyMatch(t -> !t.state().finished())) {
            list.add(MainWindow.item("transfers.cancel", null, () -> chosen.forEach(t -> window.transfers.cancel(t.id()))));
        }
        if (chosen.size() == 1 && !chosen.get(0).up() && chosen.get(0).state() == Transfer.State.DONE) {
            Path file = Path.of(chosen.get(0).local());
            // marked as from elsewhere first, as when opened from the share's list
            list.add(MainWindow.item("transfers.open", null, () -> {
                Thread t = new Thread(() -> {
                    App.markFromElsewhere(file);
                    javafx.application.Platform.runLater(() -> window.showFile.accept(file));
                }, "mark");
                t.setDaemon(true);
                t.start();
            }));
            list.add(MainWindow.item("transfers.showFolder", null, () -> window.showFile.accept(file.getParent())));
        }
        return list;
    }

    /**
     * The queue changed: shown anew once, however many changes come at once, and at most five
     * times a second, so that thousands of files leave the window free.
     */
    void changed() {
        synchronized (this) {
            if (pending) {
                return;
            }
            pending = true;
        }
        LATER.schedule(() -> Platform.runLater(() -> {
            synchronized (this) {
                pending = false;
            }
            refresh();
        }), 200, java.util.concurrent.TimeUnit.MILLISECONDS);
    }

    private static final java.util.concurrent.ScheduledExecutorService LATER =
            java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "transfers-view");
                t.setDaemon(true);
                return t;
            });

    private boolean sameOrder(List<Transfer> all) {
        if (all.size() != items.size()) {
            return false;
        }
        for (int i = 0; i < all.size(); i++) {
            if (!all.get(i).id().equals(items.get(i).id())) {
                return false;
            }
        }
        return true;
    }

    void refresh() {
        List<Transfer> all = window.transfers.all();
        long now = System.nanoTime();
        int open = 0;
        int failed = 0;
        for (Transfer t : all) {
            Transfer.State was = states.put(t.id(), t.state());
            // Done since the last look, even if never seen before: a small file goes faster than
            // the list is shown anew. What was done before the start counts not.
            if (t.state() == Transfer.State.DONE && was != Transfer.State.DONE && (was != null || looked)) {
                window.finished(t);
            }
            if (t.state() == Transfer.State.RUNNING) {
                rates.computeIfAbsent(t.id(), id -> new Rate()).add(now, t.done());
            } else {
                rates.remove(t.id());
            }
            if (!t.state().finished() && t.state() != Transfer.State.FAILED) {
                open++;
            }
            if (t.state() == Transfer.State.FAILED) {
                failed++;
            }
        }
        looked = true;
        if (sameOrder(all)) { // as mostly: only the rows that changed are set anew
            for (int i = 0; i < all.size(); i++) {
                if (!items.get(i).equals(all.get(i))) {
                    items.set(i, all.get(i));
                }
            }
        } else {
            java.util.Set<String> chosen = new java.util.HashSet<>();
            table.getSelectionModel().getSelectedItems().forEach(t -> chosen.add(t.id()));
            items.setAll(all);
            for (int i = 0; i < items.size(); i++) {
                if (chosen.contains(items.get(i).id())) {
                    table.getSelectionModel().select(i);
                }
            }
        }
        summary.setText(open == 0 && failed == 0 ? ""
                : open > 0 && failed > 0 ? text("transfers.summaryBoth", Texts.number(open), Texts.number(failed))
                : open > 0 ? Texts.count("transfers.summaryOpen", open)
                : Texts.count("transfers.summaryFailed", failed));
    }

    String describe(Transfer t) {
        return switch (t.state()) {
            case WAITING -> t.problem() == null ? text("transfers.waiting")
                    : text("transfers.retrying", Texts.failure(t.problem(), t.message()));
            case RUNNING -> {
                Rate rate = rates.get(t.id());
                double perSecond = rate == null ? 0 : rate.perSecond();
                String done = text("transfers.of", Texts.size(t.done()), Texts.size(t.size()));
                if (perSecond < 1) {
                    yield done;
                }
                long left = (long) ((t.size() - t.done()) / perSecond);
                yield text("transfers.running", done, Texts.size((long) perSecond), Texts.duration(left));
            }
            case PAUSED -> text("transfers.paused", Texts.size(t.done()), Texts.size(t.size()));
            case FAILED -> text("transfers.failed", Texts.failure(t.problem(), t.message()));
            case DONE -> text("transfers.done", Texts.size(t.size()));
            case CANCELLED -> text("transfers.cancelled");
        };
    }

    /** The speed over the last few seconds. */
    private static final class Rate {
        private final Deque<long[]> points = new ArrayDeque<>();

        void add(long nanos, long bytes) {
            points.addLast(new long[] {nanos, bytes});
            while (points.size() > 2 && nanos - points.peekFirst()[0] > 5_000_000_000L) {
                points.removeFirst();
            }
        }

        double perSecond() {
            if (points.size() < 2) {
                return 0;
            }
            long[] a = points.peekFirst();
            long[] b = points.peekLast();
            double seconds = (b[0] - a[0]) / 1e9;
            return seconds < 0.5 ? 0 : (b[1] - a[1]) / seconds;
        }
    }
}
