package de.schliweb.sambalite.desktop.ui;

import static de.schliweb.sambalite.desktop.ui.Texts.text;

import de.schliweb.sambalite.desktop.core.Connection;
import de.schliweb.sambalite.desktop.core.Connections;
import de.schliweb.sambalite.desktop.core.Copier;
import de.schliweb.sambalite.desktop.core.Failure;
import de.schliweb.sambalite.desktop.core.Paths;
import de.schliweb.sambalite.desktop.core.Remote;
import de.schliweb.sambalite.desktop.core.Search;
import de.schliweb.sambalite.desktop.core.Transfer;
import de.schliweb.sambalite.desktop.core.Transfers;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Stream;
import javafx.application.ColorScheme;
import javafx.application.Platform;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.css.PseudoClass;
import javafx.geometry.Insets;
import javafx.geometry.Orientation;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Dialog;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.Menu;
import javafx.scene.control.MenuBar;
import javafx.scene.control.MenuItem;
import javafx.scene.control.PasswordField;
import javafx.scene.control.ProgressIndicator;
import javafx.scene.control.RadioMenuItem;
import javafx.scene.control.SelectionMode;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.control.SplitPane;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableRow;
import javafx.scene.control.TableView;
import javafx.scene.control.TextField;
import javafx.scene.control.TextInputDialog;
import javafx.scene.control.ToggleGroup;
import javafx.scene.control.Tooltip;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCombination;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseButton;
import javafx.scene.input.TransferMode;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.DirectoryChooser;
import javafx.stage.FileChooser;
import javafx.stage.Stage;

/**
 * The window: the connections on the left, the files of the open share in the middle, the
 * transfers below. Everything that talks to the network runs in {@link #work}; everything that
 * asks the user goes through {@link #ask}, {@link #show} and the choosers, which the tests replace.
 */
final class MainWindow {

    final Stage stage;
    final Settings settings;
    final Connections connections;
    final Sessions sessions;
    final Transfers transfers;
    final de.schliweb.sambalite.desktop.core.Syncs syncs;
    private SyncWindow syncWindow;
    /** Says which sync runs, in the status bar. */
    final Label syncing = new Label();
    private final java.util.Set<String> syncsRunning = new java.util.HashSet<>();
    final Work work = new Work();
    final BorderPane root = new BorderPane();

    // ---- What the tests replace

    /** Answers a question: the words and the buttons offered, the button chosen. */
    BiFunction<String, ButtonType[], ButtonType> answers;
    /** Shows a dialog and waits for it. */
    Function<Dialog<?>, Optional<?>> dialogs;
    /** Chooses files to upload, or {@code null}. */
    Function<String, List<Path>> chooseFiles = this::chooseFilesWithSystem;
    /** Chooses a folder, starting at the given one, or {@code null}. */
    BiFunction<String, Path, Path> chooseFolder = this::chooseFolderWithSystem;
    /** Chooses where to save a file of the given name, or {@code null}. */
    BiFunction<String, String, Path> saveAs = this::saveAsWithSystem;
    /** Chooses a file to open of the given kind, or {@code null}. */
    Function<String, Path> openFile = this::openFileWithSystem;
    /** Opens a downloaded file with the app the system has for it. */
    Consumer<Path> showFile = App::openFile;

    // ---- The parts

    final ObservableList<Connection> connectionItems = FXCollections.observableArrayList();
    final ListView<Connection> connectionList = new ListView<>(connectionItems);
    final ObservableList<Remote.Entry> items = FXCollections.observableArrayList();
    final TableView<Remote.Entry> table = new TableView<>(items);
    final HBox crumbs = new HBox();
    final TextField search = new TextField();
    final Label banner = new Label();
    final Label message = new Label();
    final Label security = new Label();
    final Label placeholder = new Label();
    final TransfersPane transfersPane;
    final Previews previews;
    final PreviewPane previewPane = new PreviewPane();
    /** The list, and the preview beside it when it is shown. */
    private final SplitPane filesAndPreview = new SplitPane();
    private final StackPane filesPane = new StackPane();
    /** Side of the small pictures in the list, in points; 0 when there are none. */
    private int thumbnails;
    /** The sizes to choose from, in points. */
    static final java.util.Map<String, Integer> THUMB_SIZES = new java.util.LinkedHashMap<>(
            java.util.Map.of());
    static {
        THUMB_SIZES.put("off", 0);
        THUMB_SIZES.put("small", 32);
        THUMB_SIZES.put("medium", 64);
        THUMB_SIZES.put("large", 96);
    }
    final SplitPane vertical = new SplitPane();
    final MenuBar menuBar = new MenuBar();
    private final Button back = new Button("‹");
    private final Button forward = new Button("›");
    private final Button upButton = new Button();
    private final Button refresh = new Button("⟳");
    private final Button uploadButton = new Button(text("toolbar.upload"));
    final Button downloadButton = new Button(text("toolbar.download"));
    private final Button newFolderButton = new Button(text("toolbar.newFolder"));

    // ---- Where the user is

    Connection current;
    Remote remote;
    String folder = "";
    /** The query of the search whose results are shown, or {@code null}. */
    String searching;
    private AtomicBoolean searchRun;
    private final Deque<String> backward = new ArrayDeque<>();
    private final Deque<String> onward = new ArrayDeque<>();
    private long listed;

    MainWindow(Stage stage, Settings settings, Connections connections, Sessions sessions, Transfers transfers,
            de.schliweb.sambalite.desktop.core.Syncs syncs) {
        this.syncs = syncs;
        this.stage = stage;
        this.settings = settings;
        this.connections = connections;
        this.sessions = sessions;
        this.transfers = transfers;
        this.transfersPane = new TransfersPane(this);
        this.previews = new Previews(settings.folder.resolve("thumbnails"));
        // "thumbnails": false is how version 1.0 said off
        this.thumbnails = THUMB_SIZES.getOrDefault(settings.get("thumbSize",
                settings.bool("thumbnails", true) ? "medium" : "off"), 64);

        root.getStyleClass().add("window");
        root.setTop(menus());
        BorderPane browser = new BorderPane();
        browser.setTop(new VBox(toolbar(), banner));
        filesPane.getChildren().setAll(table, placeholder);
        filesAndPreview.getStyleClass().add("files-and-preview");
        browser.setCenter(filesAndPreview);
        browser.getStyleClass().add("browser");
        SplitPane horizontal = new SplitPane(connectionsPane(), browser);
        horizontal.setDividerPositions(0.24);
        SplitPane.setResizableWithParent(horizontal.getItems().get(0), false);
        vertical.setOrientation(Orientation.VERTICAL);
        vertical.getItems().setAll(horizontal);
        root.setCenter(vertical);
        root.setBottom(statusBar());
        setUpTable();
        showTransfers(settings.bool("transfers", true));
        showPreview(settings.bool("preview", true));
        showThumbnails(thumbnails);
        banner.getStyleClass().add("banner");
        showBanner(null);

        Scene scene = new Scene(root, settings.number("width", 1100, 500, 10000),
                settings.number("height", 700, 350, 10000));
        scene.getStylesheets().add(MainWindow.class.getResource("app.css").toExternalForm());
        stage.setScene(scene);
        stage.setTitle("SambaLite");
        stage.setMinWidth(500);
        stage.setMinHeight(350);
        Platform.getPreferences().colorSchemeProperty().addListener((o, was, now) -> theme());
        theme();
        scene.addEventFilter(KeyEvent.KEY_PRESSED, this::keys);

        transfers.listen(t -> transfersPane.changed());
        syncs.listen(id -> Platform.runLater(() -> syncChanged(id)));
        reloadConnections();
        updateState();
    }

    // ---- Building

    private Node menus() {
        Menu file = new Menu(text("menu.file"));
        file.getItems().setAll(
                item("menu.newConnection", "Shortcut+Shift+K", this::newConnection),
                item("menu.import", null, () -> Exchange.importFile(this)),
                item("menu.export", null, () -> Exchange.exportFile(this)),
                new SeparatorMenuItem(),
                item("menu.uploadFiles", "Shortcut+U", this::uploadChosen),
                item("menu.download", "Shortcut+D", this::downloadSelected),
                new SeparatorMenuItem(),
                item("menu.syncs", "Shortcut+Shift+S", this::showSyncs),
                new SeparatorMenuItem(),
                item("menu.quit", "Shortcut+Q", this::quit));
        Menu edit = new Menu(text("menu.edit"));
        edit.getItems().setAll(
                item("menu.newFolder", "Shortcut+Shift+N", this::newFolder),
                item("menu.rename", "F2", this::renameSelected),
                item("menu.delete", null, this::deleteSelected),
                new SeparatorMenuItem(),
                item("menu.selectAll", "Shortcut+A", () -> table.getSelectionModel().selectAll()),
                item("menu.find", "Shortcut+F", () -> search.requestFocus()));
        Menu go = new Menu(text("menu.go"));
        go.getItems().setAll(
                item("menu.back", "Shortcut+OPEN_BRACKET", this::goBack),
                item("menu.forward", "Shortcut+CLOSE_BRACKET", this::goForward),
                item("menu.up", "Shortcut+UP", this::goUp),
                item("menu.refresh", "Shortcut+R", this::refresh),
                new SeparatorMenuItem(),
                item("menu.disconnect", null, this::disconnect));
        Menu view = new Menu(text("menu.view"));
        MenuItem showTransfers = item("menu.transfers", "Shortcut+T",
                () -> showTransfers(vertical.getItems().size() < 2));
        Menu looks = new Menu(text("menu.looks"));
        ToggleGroup group = new ToggleGroup();
        for (String one : List.of("system", "light", "dark")) {
            RadioMenuItem r = new RadioMenuItem(text("looks." + one));
            r.setToggleGroup(group);
            r.setSelected(settings.get("looks", "system").equals(one));
            r.setOnAction(e -> {
                settings.set("looks", one);
                settings.save();
                theme();
            });
            looks.getItems().add(r);
        }
        javafx.scene.control.CheckMenuItem showPreview = new javafx.scene.control.CheckMenuItem(text("menu.preview"));
        showPreview.setAccelerator(javafx.scene.input.KeyCombination.keyCombination("Shortcut+Alt+P"));
        showPreview.setSelected(settings.bool("preview", true));
        showPreview.setOnAction(e -> showPreview(showPreview.isSelected()));
        Menu thumbs = new Menu(text("menu.thumbnails"));
        ToggleGroup thumbGroup = new ToggleGroup();
        for (var size : THUMB_SIZES.entrySet()) {
            RadioMenuItem r = new RadioMenuItem(text("thumbs." + size.getKey()));
            r.setToggleGroup(thumbGroup);
            r.setSelected(size.getValue() == thumbnails);
            r.setOnAction(e -> showThumbnails(size.getValue()));
            thumbs.getItems().add(r);
        }
        view.getItems().setAll(showTransfers, showPreview, thumbs, new SeparatorMenuItem(), looks);
        Menu help = new Menu(text("menu.help"));
        help.getItems().setAll(item("menu.about", null, this::about));
        menuBar.getMenus().setAll(file, edit, go, view, help);
        menuBar.setUseSystemMenuBar(System.getProperty("os.name", "").startsWith("Mac")
                && !Boolean.getBoolean("sambalite.trial"));
        return menuBar;
    }

    static MenuItem item(String key, String keys, Runnable action) {
        MenuItem item = new MenuItem(text(key));
        if (keys != null) {
            item.setAccelerator(KeyCombination.keyCombination(keys));
        }
        item.setOnAction(e -> action.run());
        return item;
    }

    private Node connectionsPane() {
        Label title = new Label(text("connections.title"));
        title.getStyleClass().add("pane-title");
        connectionList.getStyleClass().add("connections");
        connectionList.setCellFactory(list -> new ConnectionCell());
        connectionList.setPlaceholder(new Label(text("connections.empty")));
        connectionList.setOnMouseClicked(e -> {
            Connection c = connectionList.getSelectionModel().getSelectedItem();
            if (c != null && e.getButton() == MouseButton.PRIMARY && (e.getClickCount() == 2 || !c.equals(current))) {
                connect(c);
            }
        });
        connectionList.setOnKeyPressed(e -> {
            Connection c = connectionList.getSelectionModel().getSelectedItem();
            if (c != null && e.getCode() == KeyCode.ENTER) {
                connect(c);
            }
        });
        Button add = new Button("+");
        add.setTooltip(new Tooltip(text("menu.newConnection")));
        add.setOnAction(e -> newConnection());
        Button edit = new Button(text("connections.edit"));
        edit.setOnAction(e -> editSelectedConnection());
        edit.disableProperty().bind(connectionList.getSelectionModel().selectedItemProperty().isNull());
        HBox buttons = new HBox(6, add, edit);
        buttons.getStyleClass().add("pane-buttons");
        VBox box = new VBox(title, connectionList, buttons);
        VBox.setVgrow(connectionList, Priority.ALWAYS);
        box.getStyleClass().add("connections-pane");
        box.setMinWidth(170);

        ContextMenu menu = new ContextMenu(
                item("connections.connect", null, () -> selectedConnection().ifPresent(this::connect)),
                item("connections.edit", null, this::editSelectedConnection),
                item("connections.duplicate", null, this::duplicateConnection),
                new SeparatorMenuItem(),
                item("connections.moveUp", null, () -> moveConnection(-1)),
                item("connections.moveDown", null, () -> moveConnection(1)),
                new SeparatorMenuItem(),
                item("connections.forgetPassword", null, this::forgetPassword),
                item("connections.remove", null, this::removeConnection));
        connectionList.setContextMenu(menu);
        return box;
    }

    /** A connection with its name, and its address or what it still needs below. */
    private final class ConnectionCell extends ListCell<Connection> {
        private final Label name = new Label();
        private final Label below = new Label();
        private final HBox row;

        ConnectionCell() {
            name.getStyleClass().add("connection-name");
            row = new HBox(8, Icons.share(), new VBox(1, name, below));
            row.setAlignment(Pos.CENTER_LEFT);
        }

        @Override
        protected void updateItem(Connection c, boolean empty) {
            super.updateItem(c, empty);
            setText(null);
            if (empty || c == null) {
                setGraphic(null);
                pseudoClassStateChanged(PseudoClass.getPseudoClass("open"), false);
                return;
            }
            name.setText(c.title());
            below.setText(c.incomplete() ? text("connections.incomplete") : c.address());
            below.getStyleClass().setAll("label", c.incomplete() ? "connection-incomplete" : "connection-address");
            setGraphic(row);
            pseudoClassStateChanged(PseudoClass.getPseudoClass("open"), c.equals(current));
        }
    }

    private Node toolbar() {
        for (Button b : List.of(back, forward, refresh)) {
            b.getStyleClass().add("nav");
        }
        back.setTooltip(new Tooltip(text("menu.back")));
        forward.setTooltip(new Tooltip(text("menu.forward")));
        upButton.setGraphic(Icons.up());
        upButton.setTooltip(new Tooltip(text("menu.up")));
        refresh.setTooltip(new Tooltip(text("menu.refresh")));
        back.setOnAction(e -> goBack());
        forward.setOnAction(e -> goForward());
        upButton.setOnAction(e -> goUp());
        refresh.setOnAction(e -> refresh());
        uploadButton.setOnAction(e -> uploadChosen());
        downloadButton.setOnAction(e -> downloadSelected());
        downloadButton.setDisable(true);
        table.getSelectionModel().getSelectedItems().addListener(
                (javafx.collections.ListChangeListener<Remote.Entry>) c -> {
                    updateState();
                    if (filesAndPreview.getItems().size() > 1) {
                        previewPane.show(remote, selected());
                    }
                });
        newFolderButton.setOnAction(e -> newFolder());
        crumbs.getStyleClass().add("crumbs");
        crumbs.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(crumbs, Priority.ALWAYS);
        search.setPromptText(text("search.prompt"));
        search.setPrefColumnCount(16);
        search.setOnAction(e -> search(search.getText()));
        search.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ESCAPE) {
                search.clear();
                endSearch();
                table.requestFocus();
            }
        });
        HBox bar = new HBox(4, back, forward, upButton, refresh, crumbs, newFolderButton, uploadButton, downloadButton, search);
        bar.setAlignment(Pos.CENTER_LEFT);
        bar.getStyleClass().add("toolbar");
        return bar;
    }

    private Node statusBar() {
        ProgressIndicator spinner = new ProgressIndicator();
        spinner.setPrefSize(14, 14);
        spinner.visibleProperty().bind(work.busy());
        Label what = new Label();
        what.textProperty().bind(work.what());
        message.getStyleClass().add("message");
        message.setMinWidth(0);
        security.getStyleClass().add("security");
        Region space = new Region();
        HBox.setHgrow(space, Priority.ALWAYS);
        syncing.getStyleClass().add("syncing");
        syncing.setMinWidth(Region.USE_PREF_SIZE);
        HBox bar = new HBox(8, spinner, what, message, space, syncing, security);
        bar.setAlignment(Pos.CENTER_LEFT);
        bar.setPadding(new Insets(3, 8, 3, 8));
        bar.getStyleClass().add("status");
        return bar;
    }

    private void setUpTable() {
        table.getStyleClass().add("files");
        table.getSelectionModel().setSelectionMode(SelectionMode.MULTIPLE);
        table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        TableColumn<Remote.Entry, Remote.Entry> name = new TableColumn<>(text("column.name"));
        name.setCellValueFactory(c -> new ReadOnlyObjectWrapper<>(c.getValue()));
        name.setCellFactory(c -> new javafx.scene.control.TableCell<>() {
            private final Node folderIcon = Icons.folder();
            private final Node fileIcon = Icons.file();
            /** With small pictures, the icons take as much room, so that the names stand in line. */
            private final StackPane folderBox = wide(Icons.folder());
            private final StackPane fileBox = wide(Icons.file());
            private final javafx.scene.image.ImageView thumb = new javafx.scene.image.ImageView();
            private final StackPane thumbBox = new StackPane(thumb);
            /** A folder that is synced: its icon with a badge that says which way, as in the Android app. */
            private final Label badge = new Label();
            private final StackPane syncedFolder = new StackPane(Icons.folder(), badge);
            private final Label bigBadge = new Label();
            /** The same, in the room of a small picture: the badge stays at the icon's corner. */
            private final StackPane syncedFolderBox = wide(marked(Icons.folder(), bigBadge));
            private final javafx.scene.control.Tooltip syncTip = new javafx.scene.control.Tooltip();

            {
                thumb.setPreserveRatio(true);
                thumb.setSmooth(true);
                thumbBox.getStyleClass().add("thumb");
                for (Label b : List.of(badge, bigBadge)) {
                    b.getStyleClass().add("sync-badge");
                    b.setMinSize(Region.USE_PREF_SIZE, Region.USE_PREF_SIZE);
                    StackPane.setAlignment(b, Pos.BOTTOM_RIGHT);
                }
                syncedFolder.setMaxSize(Region.USE_PREF_SIZE, Region.USE_PREF_SIZE);
            }

            /** The boxes as big as the small pictures are now. */
            private void sized() {
                double side = Math.max(16, thumbnails);
                if (thumb.getFitWidth() != side) {
                    thumb.setFitWidth(side);
                    thumb.setFitHeight(side);
                    for (StackPane box : List.of(thumbBox, folderBox, fileBox, syncedFolderBox)) {
                        box.setMinWidth(side);
                        box.setPrefWidth(side);
                    }
                    thumbBox.setMinHeight(side);
                    thumbBox.setPrefHeight(side);
                }
            }

            @Override
            protected void updateItem(Remote.Entry e, boolean empty) {
                super.updateItem(e, empty);
                setText(empty || e == null ? null : searching != null ? e.path() : e.name());
                sized();
                List<de.schliweb.sambalite.desktop.core.Sync> synced = empty || e == null || !e.folder()
                        ? List.of() : syncsOf(e.path());
                if (!synced.isEmpty()) {
                    String arrow = arrow(synced);
                    badge.setText(arrow);
                    bigBadge.setText(arrow);
                    syncTip.setText(syncedWith(synced));
                    setTooltip(syncTip);
                    setGraphic(thumbnails > 0 ? syncedFolderBox : syncedFolder);
                } else {
                    setTooltip(null);
                    setGraphic(empty || e == null ? null : thumbnails > 0 ? (e.folder() ? folderBox : fileBox)
                            : e.folder() ? folderIcon : fileIcon);
                }
                if (!empty && e != null && thumbnails > 0 && remote != null && current != null && Previews.pictured(e)) {
                    Remote r = remote;
                    previews.picture(r, current.id(), e, () -> getItem() == e && thumbnails > 0 && remote == r, image -> {
                        if (getItem() == e && thumbnails > 0) {
                            thumb.setImage(image);
                            setGraphic(thumbBox);
                        }
                    });
                }
            }
        });
        name.setComparator(Comparator.comparing((Remote.Entry e) -> e.name().toLowerCase(Locale.ROOT)));
        name.setPrefWidth(380);
        TableColumn<Remote.Entry, Remote.Entry> size = new TableColumn<>(text("column.size"));
        size.setCellValueFactory(c -> new ReadOnlyObjectWrapper<>(c.getValue()));
        size.setCellFactory(c -> new javafx.scene.control.TableCell<>() {
            @Override
            protected void updateItem(Remote.Entry e, boolean empty) {
                super.updateItem(e, empty);
                setText(empty || e == null || e.folder() ? null : Texts.size(e.size()));
            }
        });
        size.setComparator(Comparator.comparingLong(Remote.Entry::size));
        size.getStyleClass().add("number");
        size.setPrefWidth(90);
        TableColumn<Remote.Entry, Remote.Entry> modified = new TableColumn<>(text("column.modified"));
        modified.setCellValueFactory(c -> new ReadOnlyObjectWrapper<>(c.getValue()));
        modified.setCellFactory(c -> new javafx.scene.control.TableCell<>() {
            @Override
            protected void updateItem(Remote.Entry e, boolean empty) {
                super.updateItem(e, empty);
                setText(empty || e == null ? null : Texts.time(e.modified()));
            }
        });
        modified.setComparator(Comparator.comparingLong(Remote.Entry::modified));
        modified.setPrefWidth(150);
        table.getColumns().setAll(List.of(name, size, modified));
        table.getSortOrder().setAll(List.of(name));
        // Folders first, whatever the order.
        table.setSortPolicy(t -> {
            Comparator<Remote.Entry> by = t.getComparator();
            Comparator<Remote.Entry> folders = Comparator.comparing((Remote.Entry e) -> !e.folder());
            FXCollections.sort(items, by == null ? folders.thenComparing(e -> e.name().toLowerCase(Locale.ROOT))
                    : folders.thenComparing(by));
            return true;
        });
        table.setRowFactory(t -> {
            TableRow<Remote.Entry> row = new TableRow<>();
            row.setOnMouseClicked(e -> {
                if (e.getButton() == MouseButton.PRIMARY && e.getClickCount() == 2 && row.getItem() != null) {
                    open(row.getItem());
                }
            });
            return row;
        });
        table.setOnKeyPressed(e -> {
            Remote.Entry chosen = table.getSelectionModel().getSelectedItem();
            if (e.getCode() == KeyCode.ENTER && chosen != null) {
                open(chosen);
                e.consume();
            } else if (e.getCode() == KeyCode.BACK_SPACE && !e.isShortcutDown()) {
                goUp();
                e.consume();
            } else if (e.getCode() == KeyCode.DELETE || e.getCode() == KeyCode.BACK_SPACE && e.isShortcutDown()) {
                deleteSelected();
                e.consume();
            }
        });
        // Filled at the click itself: JavaFX shows no menu that is empty at that moment.
        ContextMenu menu = new ContextMenu();
        table.addEventFilter(javafx.scene.input.ContextMenuEvent.CONTEXT_MENU_REQUESTED,
                e -> menu.getItems().setAll(contextItems()));
        table.setContextMenu(menu);
        table.setOnDragOver(e -> {
            if (remote != null && searching == null && e.getDragboard().hasFiles() && e.getGestureSource() == null) {
                e.acceptTransferModes(TransferMode.COPY);
            }
            e.consume();
        });
        table.setOnDragDropped(e -> {
            boolean done = false;
            if (remote != null && e.getDragboard().hasFiles()) {
                List<Path> files = e.getDragboard().getFiles().stream().map(File::toPath).toList();
                Platform.runLater(() -> upload(files));
                done = true;
            }
            e.setDropCompleted(done);
            e.consume();
        });
        placeholder.getStyleClass().add("placeholder");
        placeholder.setWrapText(true);
        placeholder.setMouseTransparent(true);
        table.setPlaceholder(new Label(""));
    }

    List<MenuItem> contextItems() {
        List<Remote.Entry> chosen = selected();
        List<MenuItem> list = new ArrayList<>();
        if (remote == null) {
            return list;
        }
        if (chosen.size() == 1) {
            list.add(item("menu.open", null, () -> open(chosen.get(0))));
        }
        if (searching != null && chosen.size() == 1) {
            list.add(item("menu.showFolder", null, () -> {
                String path = chosen.get(0).path();
                endSearch();
                go(Paths.parent(path), true, Paths.name(path));
            }));
        }
        if (!chosen.isEmpty()) {
            list.add(item("menu.download", null, this::downloadSelected));
        }
        if (searching == null) {
            list.add(item("menu.uploadFiles", null, this::uploadChosen));
            list.add(item("menu.uploadFolder", null, this::uploadFolderChosen));
            list.add(item("menu.newFolder", null, this::newFolder));
            String at = chosen.size() == 1 && chosen.get(0).folder() ? chosen.get(0).path() : folder;
            // a folder that is synced already: its sync, not a second one
            list.add(item(syncsOf(at).isEmpty() ? "menu.syncFolder" : "menu.syncEdit", null, () -> {
                showSyncs();
                syncWindow().add(current, at);
            }));
        }
        if (chosen.size() == 1) {
            list.add(item("menu.rename", null, this::renameSelected));
        }
        if (!chosen.isEmpty()) {
            list.add(new SeparatorMenuItem());
            list.add(item("menu.copyPath", null, this::copyPath));
            list.add(item("menu.delete", null, this::deleteSelected));
        }
        return list;
    }

    // ---- Looks

    boolean isDark() {
        String looks = settings.get("looks", "system");
        return looks.equals("system") ? Platform.getPreferences().getColorScheme() == ColorScheme.DARK
                : looks.equals("dark");
    }

    private void theme() {
        root.pseudoClassStateChanged(PseudoClass.getPseudoClass("dark"), isDark());
    }

    /** Gives a dialog the window's look, dark as well. */
    void dress(Dialog<?> dialog) {
        var pane = dialog.getDialogPane();
        pane.getStylesheets().setAll(stage.getScene().getStylesheets());
        if (!pane.getStyleClass().contains("window")) {
            pane.getStyleClass().add("window");
        }
        pane.pseudoClassStateChanged(PseudoClass.getPseudoClass("dark"), isDark());
        if (stage.isShowing() && dialog.getOwner() == null) {
            // the window the user works in: one owned by the main window would show behind it,
            // and wait there unseen
            javafx.stage.Window owner = front();
            dialog.initOwner(owner.isShowing() ? owner : stage);
        }
    }

    // ---- Syncs

    SyncWindow syncWindow() {
        if (syncWindow == null) {
            syncWindow = new SyncWindow(this, syncs);
        }
        return syncWindow;
    }

    void showSyncs() {
        syncWindow().show();
    }

    /** The syncs of the connection open now that sync this folder of the share. */
    List<de.schliweb.sambalite.desktop.core.Sync> syncsOf(String path) {
        if (current == null) {
            return List.of();
        }
        String p = Paths.normal(path);
        List<de.schliweb.sambalite.desktop.core.Sync> out = new ArrayList<>();
        for (var s : syncs.all()) {
            if (s.connection().equals(current.id()) && s.remote().equals(p)) {
                out.add(s);
            }
        }
        return out;
    }

    /** ↑ up only, ↓ down only, ⇅ both ways, or more syncs going different ways. */
    static String arrow(List<de.schliweb.sambalite.desktop.core.Sync> synced) {
        var ways = synced.stream().map(de.schliweb.sambalite.desktop.core.Sync::direction).distinct().toList();
        if (ways.size() != 1) {
            return "⇅";
        }
        return switch (ways.get(0)) {
            case UP -> "↑";
            case DOWN -> "↓";
            case BOTH -> "⇅";
        };
    }

    private static String syncedWith(List<de.schliweb.sambalite.desktop.core.Sync> synced) {
        StringBuilder b = new StringBuilder();
        for (var s : synced) {
            b.append(b.isEmpty() ? "" : "\n").append(text("sync.tip", s.local(), SyncDialog.direction(s.direction())));
        }
        return b.toString();
    }

    /** What the list's badges show; it is drawn anew only when that changes, not at each synced file. */
    private String syncsShown = "";

    /** Shows in the status bar what syncs; when one ended that touched the folder shown, lists it anew. */
    private void syncChanged(String id) {
        String shown = syncs.all().stream().map(x -> x.connection() + "/" + x.remote() + "/" + x.direction() + "/" + x.local())
                .sorted().toList().toString();
        if (!shown.equals(syncsShown)) {
            syncsShown = shown;
            table.refresh();
        }
        boolean runs = syncs.status(id).running();
        boolean ended = !runs && syncsRunning.remove(id);
        if (runs) {
            syncsRunning.add(id);
        }
        de.schliweb.sambalite.desktop.core.Sync running = syncsRunning.isEmpty() ? null
                : syncs.get(syncsRunning.iterator().next());
        syncing.setText(running == null ? "" : text("sync.status",
                Path.of(running.local()).getFileName() == null ? running.local()
                        : Path.of(running.local()).getFileName().toString()));
        var s = syncs.get(id);
        var r = syncs.last(id);
        if (ended && s != null && r != null && current != null && searching == null
                && s.connection().equals(current.id()) && r.uploaded() + r.removed() > 0
                && (Paths.within(folder, s.remote()) || Paths.within(s.remote(), folder))) {
            refresh();
        }
    }

    // ---- Asking

    /** Asks the user; the button chosen, {@link ButtonType#CANCEL} if the dialog was closed. */
    ButtonType ask(Alert.AlertType type, String words, ButtonType... buttons) {
        if (answers != null) {
            return answers.apply(words, buttons);
        }
        Alert alert = new Alert(type, words, buttons);
        alert.setHeaderText(null);
        alert.setTitle("SambaLite");
        alert.getDialogPane().setMinHeight(Region.USE_PREF_SIZE);
        dress(alert);
        return alert.showAndWait().orElse(ButtonType.CANCEL);
    }

    static ButtonType choice(String key, ButtonBar.ButtonData data) {
        return new ButtonType(text(key), data);
    }

    @SuppressWarnings("unchecked")
    <T> Optional<T> show(Dialog<T> dialog) {
        dress(dialog);
        if (dialogs != null) {
            return (Optional<T>) dialogs.apply(dialog);
        }
        return dialog.showAndWait();
    }

    void say(String words) {
        message.getStyleClass().remove("error");
        message.setText(words);
    }

    void complain(String words) {
        if (!message.getStyleClass().contains("error")) {
            message.getStyleClass().add("error");
        }
        message.setText(words);
    }

    private List<Path> chooseFilesWithSystem(String title) {
        FileChooser chooser = new FileChooser();
        chooser.setTitle(title);
        File start = new File(settings.get("uploadFrom", System.getProperty("user.home")));
        if (start.isDirectory()) {
            chooser.setInitialDirectory(start);
        }
        List<File> files = chooser.showOpenMultipleDialog(front());
        if (files == null || files.isEmpty()) {
            return null;
        }
        settings.set("uploadFrom", files.get(0).getParent());
        settings.save();
        return files.stream().map(File::toPath).toList();
    }

    /**
     * The window the user works in: a chooser belongs to it, so that it comes back to the front when
     * the chooser closes, and not the main window over a dialog.
     */
    java.util.function.Supplier<javafx.stage.Window> front = this::focused;

    javafx.stage.Window front() {
        return front.get();
    }

    private javafx.stage.Window focused() {
        return javafx.stage.Window.getWindows().stream().filter(javafx.stage.Window::isFocused).findFirst()
                .orElse(stage);
    }

    private Path chooseFolderWithSystem(String title, Path start) {
        DirectoryChooser chooser = new DirectoryChooser();
        chooser.setTitle(title);
        if (start != null && Files.isDirectory(start)) {
            chooser.setInitialDirectory(start.toFile());
        }
        File f = chooser.showDialog(front());
        return f == null ? null : f.toPath();
    }

    private Path saveAsWithSystem(String title, String name) {
        FileChooser chooser = new FileChooser();
        chooser.setTitle(title);
        chooser.setInitialFileName(name);
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("JSON", "*.json"));
        File f = chooser.showSaveDialog(front());
        return f == null ? null : f.toPath();
    }

    private Path openFileWithSystem(String title) {
        FileChooser chooser = new FileChooser();
        chooser.setTitle(title);
        chooser.getExtensionFilters().addAll(new FileChooser.ExtensionFilter("JSON", "*.json"),
                new FileChooser.ExtensionFilter(text("chooser.all"), "*"));
        File f = chooser.showOpenDialog(front());
        return f == null ? null : f.toPath();
    }

    // ---- Keys

    private void keys(KeyEvent e) {
        if (e.getCode() == KeyCode.ESCAPE && work.isBusy() && !search.isFocused()) {
            work.cancel();
        }
    }

    // ---- Connections

    void reloadConnections() {
        Connection chosen = connectionList.getSelectionModel().getSelectedItem();
        connectionItems.setAll(connections.all());
        if (chosen != null) {
            connectionItems.stream().filter(c -> c.id().equals(chosen.id())).findFirst()
                    .ifPresent(c -> connectionList.getSelectionModel().select(c));
        }
        connectionList.refresh();
    }

    private Optional<Connection> selectedConnection() {
        return Optional.ofNullable(connectionList.getSelectionModel().getSelectedItem());
    }

    void newConnection() {
        ConnectionDialog dialog = new ConnectionDialog(this, null, false);
        show(dialog).ifPresent(r -> {
            save(r.connection(), r.password());
            select(r.connection());
            connect(r.connection());
        });
    }

    private void editSelectedConnection() {
        selectedConnection().ifPresent(this::editConnection);
    }

    void editConnection(Connection c) {
        boolean kept;
        try {
            kept = !c.guest() && sessions.secrets.get(c.id()) != null;
        } catch (IOException e) {
            kept = false;
        }
        ConnectionDialog dialog = new ConnectionDialog(this, c, kept);
        show(dialog).ifPresent(r -> {
            boolean wasOpen = c.equals(current);
            save(r.connection(), r.password());
            sessions.forget(c.id());
            if (wasOpen) {
                disconnect();
            }
            select(r.connection());
            connect(r.connection());
        });
    }

    private void save(Connection c, String password) {
        try {
            if (c.guest()) {
                sessions.secrets.remove(c.id());
            } else if (password != null) {
                sessions.secrets.put(c.id(), password);
            }
            connections.put(c);
            if (!sessions.secrets.lasting() && password != null) {
                say(text("passwords.notKept"));
            }
        } catch (IOException e) {
            complain(Texts.failure(e));
        }
        reloadConnections();
    }

    private void select(Connection c) {
        connectionItems.stream().filter(x -> x.id().equals(c.id())).findFirst()
                .ifPresent(x -> connectionList.getSelectionModel().select(x));
    }

    private void duplicateConnection() {
        selectedConnection().ifPresent(c -> {
            Connection copy = c.withNewId().withName(text("connections.copyOf", c.title()));
            try {
                String pw = c.guest() ? null : sessions.secrets.get(c.id());
                save(copy, pw);
            } catch (IOException e) {
                save(copy, null);
            }
            select(copy);
        });
    }

    private void moveConnection(int by) {
        selectedConnection().ifPresent(c -> {
            try {
                connections.move(c.id(), by);
            } catch (IOException e) {
                complain(Texts.failure(e));
            }
            reloadConnections();
        });
    }

    private void forgetPassword() {
        selectedConnection().ifPresent(c -> {
            try {
                sessions.secrets.remove(c.id());
                sessions.forget(c.id());
                if (c.equals(current)) {
                    disconnect();
                }
                say(text("connections.passwordForgotten", c.title()));
            } catch (IOException e) {
                complain(Texts.failure(e));
            }
        });
    }

    private void removeConnection() {
        selectedConnection().ifPresent(c -> {
            if (ask(Alert.AlertType.CONFIRMATION, text("connections.removeAsk", c.title()),
                    choice("connections.remove", ButtonBar.ButtonData.OK_DONE), ButtonType.CANCEL)
                    .getButtonData() != ButtonBar.ButtonData.OK_DONE) {
                return;
            }
            try {
                if (c.equals(current)) {
                    disconnect();
                }
                sessions.forget(c.id());
                sessions.secrets.remove(c.id());
                connections.remove(c.id());
            } catch (IOException e) {
                complain(Texts.failure(e));
            }
            reloadConnections();
        });
    }

    /** Opens a connection's share, asking for what is missing. */
    void connect(Connection c) {
        if (c.incomplete()) {
            editConnection(c);
            return;
        }
        if (c.equals(current) && remote != null) {
            return;
        }
        disconnect();
        current = c;
        connectionList.refresh();
        updateState();
        work.run(text("busy.connecting", c.title()), cancel -> sessions.open(c.id()),
                r -> opened(c, r), e -> connectFailed(c, e));
    }

    private void connectFailed(Connection c, Throwable e) {
        if (!c.equals(current)) {
            return;
        }
        if (Failure.of(e) == Failure.LOGIN && !c.guest()) {
            Optional<String> password = askPassword(c, e instanceof Failure.PasswordNeeded ? null : Texts.failure(e));
            if (password.isPresent()) {
                work.run(text("busy.connecting", c.title()), cancel -> sessions.open(c, password.get()),
                        r -> {
                            try {
                                sessions.secrets.put(c.id(), password.get());
                            } catch (IOException x) {
                                complain(Texts.failure(x));
                            }
                            opened(c, r);
                        }, x -> connectFailed(c, x));
                return;
            }
        }
        current = null;
        connectionList.refresh();
        updateState();
        if (Failure.of(e) != Failure.LOGIN || c.guest()) {
            complain(text("connect.failed", c.title(), Texts.failure(e)));
        }
    }

    /** Asks for the password of a connection; empty if the user does not give one. */
    Optional<String> askPassword(Connection c, String why) {
        Dialog<String> dialog = new Dialog<>();
        dialog.setTitle(text("password.title"));
        PasswordField field = new PasswordField();
        Label words = new Label(text("password.words", c.user(), c.title()));
        words.setWrapText(true);
        VBox box = new VBox(8, words, field);
        if (why != null) {
            Label problem = new Label(why);
            problem.getStyleClass().add("error");
            box.getChildren().add(1, problem);
        }
        box.setPrefWidth(360);
        dialog.getDialogPane().setContent(box);
        ButtonType ok = new ButtonType(text("password.connect"), ButtonBar.ButtonData.OK_DONE);
        dialog.getDialogPane().getButtonTypes().setAll(ok, ButtonType.CANCEL);
        dialog.setResultConverter(b -> b == ok ? field.getText() : null);
        Platform.runLater(field::requestFocus);
        return show(dialog);
    }

    private void opened(Connection c, Remote r) {
        if (!c.equals(current)) {
            return;
        }
        remote = r;
        security.setText(r.describe());
        backward.clear();
        onward.clear();
        say("");
        go(c.folder(), false, null);
    }

    void disconnect() {
        cancelSearch();
        previews.forget();
        previewPane.clear();
        current = null;
        remote = null;
        folder = "";
        searching = null;
        items.clear();
        backward.clear();
        onward.clear();
        security.setText("");
        connectionList.refresh();
        showBanner(null);
        updateState();
    }

    // ---- Moving around

    /** Shows a folder of the share; {@code mark} is selected in it if it is there. */
    void go(String path, boolean remember, String mark) {
        if (remote == null) {
            return;
        }
        // a search still going would add what it finds to this folder's list
        cancelSearch();
        String to = Paths.normal(path);
        Remote r = remote;
        Connection c = current;
        long ticket = ++listed;
        previews.forget();
        work.run(text("busy.listing"), cancel -> r.list(to), list -> {
            if (ticket != listed || r != remote) {
                return;
            }
            if (remember && !to.equals(folder)) {
                backward.push(folder);
                onward.clear();
            }
            folder = to;
            searching = null;
            showBanner(null);
            items.setAll(list.stream().filter(e -> !Copier.isPart(e.name())).toList());
            table.sort();
            table.getSelectionModel().clearSelection();
            if (mark != null) {
                items.stream().filter(e -> e.name().equals(mark)).findFirst().ifPresent(e -> {
                    table.getSelectionModel().select(e);
                    table.scrollTo(e);
                });
            }
            security.setText(r.describe());
            updateState();
        }, e -> {
            if (ticket != listed) {
                return;
            }
            if (Failure.of(e) == Failure.MISSING && !to.isEmpty() && to.equals(c.folder()) && folder.isEmpty()) {
                complain(text("browse.startMissing", to));
                go("", false, null);
                return;
            }
            complain(text("browse.failed", to.isEmpty() ? "/" : to, Texts.failure(e)));
            updateState();
        });
    }

    void goUp() {
        if (remote == null) {
            return;
        }
        if (searching != null) {
            endSearch();
            return;
        }
        if (!folder.isEmpty()) {
            go(Paths.parent(folder), true, Paths.name(folder));
        }
    }

    void goBack() {
        if (remote != null && !backward.isEmpty()) {
            onward.push(folder);
            String to = backward.pop();
            go(to, false, null);
        }
    }

    void goForward() {
        if (remote != null && !onward.isEmpty()) {
            backward.push(folder);
            go(onward.pop(), false, null);
        }
    }

    void refresh() {
        if (searching != null) {
            search(searching);
        } else if (remote != null) {
            Remote.Entry chosen = table.getSelectionModel().getSelectedItem();
            go(folder, false, chosen == null ? null : chosen.name());
        }
    }

    void open(Remote.Entry e) {
        if (e.folder()) {
            if (searching != null) {
                searching = null;
            }
            go(e.path(), true, null);
        } else {
            openFile(e);
        }
    }

    /** Downloads a file into a folder of the app's and opens it with the system's app for it. */
    private void openFile(Remote.Entry e) {
        Remote r = remote;
        work.run(text("busy.opening", e.name()), cancel -> {
            Path target = Paths.local(settings.folder.resolve("open").resolve(UUID.randomUUID().toString()), e.name());
            Copier.download(r, e.path(), target, false, (d, s) -> { }, cancel::get);
            App.markFromElsewhere(target);
            // a copy, deleted after a week: read-only, so that an editor asks where to save changes
            // rather than keeping them where they are lost
            target.toFile().setReadOnly();
            return target;
        }, showFile, x -> complain(text("open.failed", e.name(), Texts.failure(x))));
    }

    List<Remote.Entry> selected() {
        return List.copyOf(table.getSelectionModel().getSelectedItems());
    }

    // ---- Changing the share

    void newFolder() {
        if (remote == null || searching != null) {
            return;
        }
        TextInputDialog dialog = new TextInputDialog();
        dialog.setTitle(text("newFolder.title"));
        dialog.setHeaderText(null);
        dialog.setContentText(text("newFolder.name"));
        Optional<String> name = show(dialog).map(String::strip).filter(s -> !s.isEmpty());
        if (name.isEmpty()) {
            return;
        }
        String problem = Names.problem(name.get());
        if (problem != null) {
            complain(problem);
            return;
        }
        Remote r = remote;
        String path = Paths.join(folder, name.get());
        work.run(text("busy.working"), cancel -> {
            r.makeFolder(path);
            return null;
        }, done -> go(folder, false, name.get()), x -> complain(text("newFolder.failed", name.get(), Texts.failure(x))));
    }

    void renameSelected() {
        List<Remote.Entry> chosen = selected();
        if (remote == null || chosen.size() != 1) {
            return;
        }
        Remote.Entry e = chosen.get(0);
        TextInputDialog dialog = new TextInputDialog(e.name());
        dialog.setTitle(text("rename.title"));
        dialog.setHeaderText(null);
        dialog.setContentText(text("rename.name"));
        Optional<String> name = show(dialog).map(String::strip).filter(s -> !s.isEmpty() && !s.equals(e.name()));
        if (name.isEmpty()) {
            return;
        }
        String problem = Names.problem(name.get());
        if (problem != null) {
            complain(problem);
            return;
        }
        Remote r = remote;
        String to = Paths.join(Paths.parent(e.path()), name.get());
        work.run(text("busy.working"), cancel -> {
            r.rename(e.path(), to, false);
            return null;
        }, done -> {
            if (searching != null) {
                search(searching);
            } else {
                go(folder, false, name.get());
            }
        }, x -> complain(text("rename.failed", e.name(), Texts.failure(x))));
    }

    void deleteSelected() {
        List<Remote.Entry> chosen = selected();
        if (remote == null || chosen.isEmpty()) {
            return;
        }
        String words = chosen.size() == 1
                ? text(chosen.get(0).folder() ? "delete.askFolder" : "delete.askFile", chosen.get(0).name())
                : text("delete.askMany", Texts.number(chosen.size()));
        if (ask(Alert.AlertType.CONFIRMATION, words, choice("delete.do", ButtonBar.ButtonData.OK_DONE),
                ButtonType.CANCEL).getButtonData() != ButtonBar.ButtonData.OK_DONE) {
            return;
        }
        Remote r = remote;
        work.run(text("busy.deleting"), cancel -> {
            List<String> failed = new ArrayList<>();
            Throwable first = null;
            for (Remote.Entry e : chosen) {
                if (cancel.get()) {
                    break;
                }
                try {
                    r.delete(e.path());
                } catch (IOException x) {
                    failed.add(e.name());
                    first = first == null ? x : first;
                }
            }
            if (first != null) {
                throw new IOException(String.join(", ", failed) + ": " + Texts.failure(first), first);
            }
            return null;
        }, done -> refresh(), x -> {
            complain(text("delete.failed", x.getMessage()));
            refresh();
        });
    }

    private void copyPath() {
        List<Remote.Entry> chosen = selected();
        if (current == null || chosen.isEmpty()) {
            return;
        }
        String host = current.server();
        StringBuilder text = new StringBuilder();
        for (Remote.Entry e : chosen) {
            text.append(text.isEmpty() ? "" : "\n").append("\\\\").append(host).append('\\')
                    .append(current.share()).append('\\').append(e.path().replace('/', '\\'));
        }
        javafx.scene.input.ClipboardContent content = new javafx.scene.input.ClipboardContent();
        content.putString(text.toString());
        javafx.scene.input.Clipboard.getSystemClipboard().setContent(content);
        say(text("copyPath.done"));
    }

    // ---- Search

    void search(String query) {
        if (remote == null || query == null || query.isBlank()) {
            endSearch();
            return;
        }
        cancelSearch();
        String q = query.strip();
        Remote r = remote;
        String in = searching != null ? searchFolder : folder;
        searchFolder = in;
        searching = q;
        items.clear();
        showBanner(text("search.running", q, in.isEmpty() ? "/" : in));
        updateState();
        List<Remote.Entry> batch = new ArrayList<>();
        AtomicBoolean[] own = new AtomicBoolean[1];
        own[0] = work.run(text("busy.searching"), cancel -> {
            new Search(q, Search.Kind.ALL, true).run(r, in, e -> {
                synchronized (batch) {
                    batch.add(e);
                    if (batch.size() == 1) {
                        Platform.runLater(() -> take(batch, own[0]));
                    }
                }
            }, skipped -> { }, cancel::get);
            return null;
        }, done -> {
            if (own[0].get()) {
                return; // left meanwhile
            }
            take(batch, own[0]);
            searchRun = null;
            showBanner(items.isEmpty() ? text("search.none", q) : text("search.done", q, Texts.number(items.size())));
        }, x -> {
            searchRun = null;
            showBanner(text("search.failed", q));
            complain(Texts.failure(x));
        });
        searchRun = own[0];
    }

    private String searchFolder = "";

    private void take(List<Remote.Entry> batch, AtomicBoolean run) {
        List<Remote.Entry> copy;
        synchronized (batch) {
            copy = List.copyOf(batch);
            batch.clear();
        }
        if (run != null && run.get() || searching == null) {
            return;
        }
        items.addAll(copy);
    }

    private void cancelSearch() {
        if (searchRun != null) {
            searchRun.set(true);
            searchRun = null;
        }
    }

    void endSearch() {
        if (searching == null) {
            return;
        }
        cancelSearch();
        searching = null;
        search.clear();
        go(searchFolder, false, null);
    }

    private void showBanner(String words) {
        banner.setText(words);
        banner.setVisible(words != null);
        banner.setManaged(words != null);
    }

    // ---- Transfers

    void showTransfers(boolean show) {
        if (show && vertical.getItems().size() < 2) {
            vertical.getItems().add(transfersPane.node);
            vertical.setDividerPositions(0.72);
        } else if (!show && vertical.getItems().size() > 1) {
            vertical.getItems().remove(transfersPane.node);
        }
        settings.set("transfers", show);
        settings.save();
    }

    /** An icon with a badge at its corner, as big as the icon. */
    private static StackPane marked(Node icon, Node badge) {
        StackPane p = new StackPane(icon, badge);
        p.setMaxSize(Region.USE_PREF_SIZE, Region.USE_PREF_SIZE);
        return p;
    }

    private static StackPane wide(Node icon) {
        return new StackPane(icon);
    }

    /** Shows or hides the preview beside the list. */
    void showPreview(boolean show) {
        if (show) {
            filesAndPreview.getItems().setAll(filesPane, previewPane.node);
            filesAndPreview.setDividerPositions(settings.number("previewAt", 62, 20, 85) / 100.0);
            filesAndPreview.getDividers().get(0).positionProperty().addListener((o, was, now) ->
                    settings.set("previewAt", Math.round(now.doubleValue() * 100)));
            previewPane.show(remote, selected());
        } else {
            filesAndPreview.getItems().setAll(filesPane);
            previewPane.clear();
        }
        settings.set("preview", show);
        settings.save();
    }

    /** Shows small pictures of pictures and PDFs in the list, {@code size} points a side; 0 for none. */
    void showThumbnails(int size) {
        thumbnails = size;
        for (var one : THUMB_SIZES.entrySet()) {
            table.pseudoClassStateChanged(PseudoClass.getPseudoClass("thumbs-" + one.getKey()),
                    one.getValue() == size && size > 0);
            if (one.getValue() == size) {
                settings.set("thumbSize", one.getKey());
            }
        }
        table.refresh();
        settings.save();
    }

    void downloadSelected() {
        List<Remote.Entry> chosen = selected();
        if (remote == null || chosen.isEmpty()) {
            return;
        }
        Path start = Path.of(settings.get("downloadTo", downloads().toString()));
        Path to = chooseFolder.apply(text("download.title"), start);
        if (to == null) {
            return;
        }
        settings.set("downloadTo", to.toString());
        settings.save();
        download(chosen, to);
    }

    static Path downloads() {
        Path d = Path.of(System.getProperty("user.home"), "Downloads");
        return Files.isDirectory(d) ? d : Path.of(System.getProperty("user.home"));
    }

    /** Puts files and folders of the share in the queue, to be copied into a local folder. */
    void download(List<Remote.Entry> chosen, Path to) {
        Set<String> taken = new HashSet<>();
        for (Remote.Entry e : chosen) {
            try {
                if (Files.exists(Paths.local(to, e.name()))) {
                    taken.add(e.name());
                }
            } catch (java.nio.file.AccessDeniedException x) {
                // not a name here: it fails in the queue, with the reason
            }
        }
        Boolean replace = conflicts(taken);
        if (replace == null) {
            return;
        }
        Remote r = remote;
        Connection c = current;
        List<String> skipped = new ArrayList<>();
        work.run(text("busy.preparing"), cancel -> {
            List<Transfer> list = new ArrayList<>();
            for (Remote.Entry e : chosen) {
                if (!replace && taken.contains(e.name())) {
                    continue;
                }
                try {
                    if (e.folder()) {
                        walkRemote(r, e.path(), Paths.local(to, e.name()), c, replace, list, skipped, cancel, 0);
                    } else {
                        list.add(Transfer.of(c.id(), false, e.path(), Paths.local(to, e.name()).toString(),
                                e.size(), replace));
                    }
                } catch (Failure.Cancelled x) {
                    throw x;
                } catch (IOException x) {
                    skipped.add(e.path());
                }
            }
            return list;
        }, list -> {
            queued(list);
            tellSkipped(skipped);
        }, x -> complain(text("download.failed", Texts.failure(x))));
    }

    /** Folders deeper than this are taken for a loop of links on the server. */
    static final int DEEPEST = 64;

    /**
     * Puts the files of a folder of the share in the queue. A folder below that cannot be read, or
     * cannot be made here, is left out and added to {@code skipped}; the rest goes.
     */
    private static void walkRemote(Remote r, String path, Path local, Connection c, boolean replace,
            List<Transfer> list, List<String> skipped, AtomicBoolean cancel, int depth) throws IOException {
        if (depth > DEEPEST) {
            throw new java.nio.file.FileSystemLoopException(path);
        }
        Files.createDirectories(local);
        for (Remote.Entry e : r.list(path)) {
            if (cancel.get()) {
                throw new Failure.Cancelled();
            }
            if (Copier.isPart(e.name())) {
                continue;
            }
            try {
                if (e.folder()) {
                    walkRemote(r, e.path(), Paths.local(local, e.name()), c, replace, list, skipped, cancel,
                            depth + 1);
                } else {
                    list.add(Transfer.of(c.id(), false, e.path(), Paths.local(local, e.name()).toString(),
                            e.size(), replace));
                }
            } catch (Failure.Cancelled x) {
                throw x;
            } catch (IOException x) {
                skipped.add(e.path());
            }
        }
    }

    /** Says which folders were left out, as far as they fit. */
    private void tellSkipped(List<String> skipped) {
        if (skipped.isEmpty()) {
            return;
        }
        List<String> shown = skipped.stream().limit(10).toList();
        complain(text("transfers.skipped", Texts.number(skipped.size()), String.join("\n", shown)
                + (skipped.size() > shown.size() ? "\n…" : "")));
    }

    void uploadChosen() {
        if (remote == null || searching != null) {
            return;
        }
        List<Path> files = chooseFiles.apply(text("upload.title"));
        if (files != null) {
            upload(files);
        }
    }

    void uploadFolderChosen() {
        if (remote == null || searching != null) {
            return;
        }
        Path f = chooseFolder.apply(text("upload.folderTitle"), Path.of(settings.get("uploadFrom",
                System.getProperty("user.home"))));
        if (f != null) {
            upload(List.of(f));
        }
    }

    /** Puts files and folders of this computer in the queue, to be copied into the folder shown. */
    void upload(List<Path> files) {
        if (remote == null || searching != null) {
            return;
        }
        Set<String> names = new HashSet<>();
        items.forEach(e -> names.add(e.name().toLowerCase(Locale.ROOT)));
        Set<String> taken = new HashSet<>();
        for (Path p : files) {
            if (names.contains(p.getFileName().toString().toLowerCase(Locale.ROOT))) {
                taken.add(p.getFileName().toString());
            }
        }
        Boolean replace = conflicts(taken);
        if (replace == null) {
            return;
        }
        Remote r = remote;
        Connection c = current;
        String into = folder;
        List<String> skipped = new ArrayList<>();
        work.run(text("busy.preparing"), cancel -> {
            List<Transfer> list = new ArrayList<>();
            for (Path p : files) {
                String name = p.getFileName().toString();
                if (!replace && taken.contains(name)) {
                    continue;
                }
                try {
                    if (Files.isDirectory(p)) {
                        walkLocal(r, p, Paths.join(into, name), c, replace, list, skipped, cancel);
                    } else if (Files.isRegularFile(p)) {
                        list.add(Transfer.of(c.id(), true, Paths.join(into, name), p.toString(), Files.size(p),
                                replace));
                    }
                } catch (Failure.Cancelled x) {
                    throw x;
                } catch (IOException x) {
                    skipped.add(p.toString());
                }
            }
            return list;
        }, list -> {
            queued(list);
            tellSkipped(skipped);
            refresh(); // the folders made for them
        }, x -> complain(text("upload.failed", Texts.failure(x))));
    }

    /** As {@link #walkRemote}, from this computer to the share. */
    private static void walkLocal(Remote r, Path local, String path, Connection c, boolean replace,
            List<Transfer> list, List<String> skipped, AtomicBoolean cancel) throws IOException {
        Remote.Entry there = r.find(path);
        if (there == null) {
            r.makeFolder(path);
        } else if (!there.folder()) {
            throw new java.nio.file.FileAlreadyExistsException(path);
        }
        try (Stream<Path> all = Files.list(local)) {
            for (Path p : all.sorted().toList()) {
                if (cancel.get()) {
                    throw new Failure.Cancelled();
                }
                String name = p.getFileName().toString();
                if (Files.isSymbolicLink(p)) {
                    // as a sync does: a link to a folder above would go round for ever
                    continue;
                }
                try {
                    if (Files.isDirectory(p, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                        walkLocal(r, p, Paths.join(path, name), c, replace, list, skipped, cancel);
                    } else if (Files.isRegularFile(p, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                        list.add(Transfer.of(c.id(), true, Paths.join(path, name), p.toString(), Files.size(p),
                                replace));
                    }
                } catch (Failure.Cancelled x) {
                    throw x;
                } catch (IOException x) {
                    skipped.add(p.toString());
                }
            }
        }
    }

    /** Asks what to do with names that are taken: true to replace, false to skip, null to stop. */
    private Boolean conflicts(Set<String> taken) {
        if (taken.isEmpty()) {
            return false;
        }
        String words = taken.size() == 1 ? text("conflict.one", taken.iterator().next())
                : text("conflict.many", Texts.number(taken.size()));
        ButtonType replace = choice("conflict.replace", ButtonBar.ButtonData.OK_DONE);
        ButtonType skip = choice("conflict.skip", ButtonBar.ButtonData.NO);
        ButtonType answer = ask(Alert.AlertType.CONFIRMATION, words, replace, skip, ButtonType.CANCEL);
        return answer == replace ? Boolean.TRUE : answer == skip ? Boolean.FALSE : null;
    }

    private void queued(List<Transfer> list) {
        if (list.isEmpty()) {
            say(text("transfers.nothing"));
            return;
        }
        transfers.add(list);
        showTransfers(true);
        say(Texts.count("transfers.added", list.size()));
    }

    /** A transfer finished: if it went into the folder shown, the list is read again. */
    void finished(Transfer t) {
        if (t.up() && current != null && t.connection().equals(current.id()) && searching == null
                && Paths.parent(t.remote()).equals(folder)) {
            refreshSoon();
        }
    }

    private boolean refreshing;

    private void refreshSoon() {
        if (refreshing) {
            return;
        }
        refreshing = true;
        javafx.animation.PauseTransition pause = new javafx.animation.PauseTransition(javafx.util.Duration.millis(400));
        pause.setOnFinished(e -> {
            refreshing = false;
            refresh();
        });
        pause.play();
    }

    // ---- State

    void updateState() {
        boolean open = remote != null;
        back.setDisable(!open || backward.isEmpty());
        forward.setDisable(!open || onward.isEmpty());
        upButton.setDisable(!open || folder.isEmpty() && searching == null);
        refresh.setDisable(!open);
        search.setDisable(!open);
        uploadButton.setDisable(!open || searching != null);
        newFolderButton.setDisable(!open || searching != null);
        downloadButton.setDisable(!open || table.getSelectionModel().getSelectedItems().isEmpty());
        crumbs();
        if (current == null) {
            placeholder.setText(connectionItems.isEmpty() ? text("browse.start") : text("browse.choose"));
        } else if (!open) {
            placeholder.setText(text("browse.connecting", current.title()));
        } else if (items.isEmpty() && searching == null) {
            placeholder.setText(text("browse.empty"));
        } else {
            placeholder.setText("");
        }
        placeholder.setVisible(!placeholder.getText().isEmpty());
        stage.setTitle(current == null ? "SambaLite" : current.title() + " – SambaLite");
    }

    private void crumbs() {
        crumbs.getChildren().clear();
        if (current == null) {
            return;
        }
        Hyperlink top = new Hyperlink(current.share().isEmpty() ? current.title() : current.share());
        top.setOnAction(e -> {
            endSearchQuietly();
            go("", true, null);
        });
        crumbs.getChildren().add(top);
        String path = "";
        for (String part : folder.isEmpty() ? new String[0] : folder.split("/")) {
            path = Paths.join(path, part);
            Label slash = new Label("›");
            slash.getStyleClass().add("crumb-separator");
            Hyperlink link = new Hyperlink(part);
            String to = path;
            link.setOnAction(e -> {
                endSearchQuietly();
                go(to, true, null);
            });
            crumbs.getChildren().addAll(slash, link);
        }
    }

    private void endSearchQuietly() {
        cancelSearch();
        searching = null;
        search.clear();
    }

    // ---- Help

    private void about() {
        String version = MainWindow.class.getPackage().getImplementationVersion();
        ask(Alert.AlertType.INFORMATION, text("about.text", version == null ? "dev" : version,
                System.getProperty("java.version"), System.getProperty("javafx.runtime.version", "?")), ButtonType.OK);
    }

    void restoreWindow() {
        double x = settings.number("x", Long.MIN_VALUE, -100000, 100000);
        double y = settings.number("y", Long.MIN_VALUE, -100000, 100000);
        if (x != Long.MIN_VALUE && y != Long.MIN_VALUE
                && !javafx.stage.Screen.getScreensForRectangle(x, y, 100, 100).isEmpty()) {
            stage.setX(x);
            stage.setY(y);
        }
        stage.setMaximized(settings.bool("maximized", false));
    }

    /**
     * Ends the app: also when a dialog waits, which would keep it alive without a window if it only
     * closed its window and left the end to JavaFX.
     */
    void quit() {
        keepWindow();
        if (quitting != null) {
            quitting.run();
        } else {
            Platform.exit();
        }
    }

    /** What ends the app; the trials put their own, so as not to end JavaFX for the next ones. */
    Runnable quitting;

    void keepWindow() {
        settings.set("maximized", stage.isMaximized());
        if (!stage.isMaximized()) {
            settings.set("x", (long) stage.getX());
            settings.set("y", (long) stage.getY());
            settings.set("width", (long) stage.getScene().getWidth());
            settings.set("height", (long) stage.getScene().getHeight());
        }
        settings.save();
    }
}
