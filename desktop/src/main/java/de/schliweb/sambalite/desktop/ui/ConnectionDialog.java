package de.schliweb.sambalite.desktop.ui;

import static de.schliweb.sambalite.desktop.ui.Texts.text;

import de.schliweb.sambalite.desktop.core.Connection;
import de.schliweb.sambalite.desktop.core.Failure;
import de.schliweb.sambalite.desktop.core.ConnectionFile;
import de.schliweb.sambalite.desktop.core.Remote;
import de.schliweb.sambalite.desktop.core.Scan;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.geometry.Insets;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.PasswordField;
import javafx.scene.control.TextField;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

/** Sets up a connection, or changes one: server, share, credentials, security. */
final class ConnectionDialog extends Dialog<ConnectionDialog.Result> {

    /** The connection as set up, and the password entered: {@code null} if left as it was. */
    record Result(Connection connection, String password) {
        @Override
        public String toString() {
            return "Result[" + connection + "]";
        }
    }

    static final ButtonType SAVE = new ButtonType(text("dialog.save"), ButtonBar.ButtonData.OK_DONE);

    final TextField name = new TextField();
    final TextField server = new TextField();
    final TextField port = new TextField();
    final ComboBox<String> share = new ComboBox<>();
    final TextField folder = new TextField();
    final TextField domain = new TextField();
    final TextField user = new TextField();
    final PasswordField password = new PasswordField();
    final CheckBox guest = new CheckBox(text("connection.guest"));
    final CheckBox encrypt = new CheckBox(text("connection.encrypt"));
    final CheckBox sign = new CheckBox(text("connection.sign"));
    final CheckBox async = new CheckBox(text("connection.async"));
    final Label message = new Label();
    final Button scan = new Button(text("connection.scan"));
    final Button shares = new Button(text("connection.shares"));
    final Button test = new Button(text("connection.test"));
    final ObservableList<Scan.Server> found = FXCollections.observableArrayList();
    final ListView<Scan.Server> servers = new ListView<>(found);
    private final MainWindow window;
    private final Connection old;
    private AtomicBoolean scanning;

    ConnectionDialog(MainWindow window, Connection old, boolean passwordKept) {
        this.window = window;
        this.old = old;
        setTitle(text(old == null ? "connection.new" : "connection.edit"));
        getDialogPane().getButtonTypes().setAll(SAVE, ButtonType.CANCEL);
        getDialogPane().getStyleClass().add("connection-dialog");

        GridPane grid = Forms.grid();

        port.setPrefColumnCount(5);
        share.setEditable(true);
        share.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(server, Priority.ALWAYS);
        HBox.setHgrow(share, Priority.ALWAYS);
        name.setPromptText(text("connection.name.prompt"));
        server.setPromptText(text("connection.server.prompt"));
        folder.setPromptText(text("connection.folder.prompt"));
        domain.setPromptText(text("connection.domain.prompt"));
        password.setPromptText(passwordKept ? text("connection.password.kept") : "");

        int row = 0;
        row = Forms.section(grid, row, text("connection.section.server"), true);
        grid.addRow(row++, label("connection.name", name), name);
        port.setPrefColumnCount(4);
        port.setMinWidth(64);
        grid.addRow(row++, label("connection.server", server), new HBox(6, server, new Label(":"), port));
        grid.add(scan, 1, row++);
        servers.setPrefHeight(110);
        servers.setVisible(false);
        servers.setManaged(false);
        servers.setCellFactory(list -> new javafx.scene.control.ListCell<>() {
            @Override
            protected void updateItem(Scan.Server s, boolean empty) {
                super.updateItem(s, empty);
                setText(empty || s == null ? null
                        : s.name().equals(s.address()) ? s.address() + (s.port() != 445 ? ":" + s.port() : "")
                        : s.name() + "  (" + s.address() + (s.port() != 445 ? ":" + s.port() : "") + ")");
            }
        });
        servers.getSelectionModel().selectedItemProperty().addListener((o, was, s) -> {
            if (s != null) {
                server.setText(s.address());
                port.setText(String.valueOf(s.port()));
                if (name.getText().isBlank()) {
                    name.setText(s.name());
                }
            }
        });
        grid.add(servers, 1, row++);
        // who logs in before which share: listing the shares often needs the login
        row = Forms.section(grid, row, text("connection.section.login"), false);
        grid.addRow(row++, label("connection.domain", domain), domain);
        grid.addRow(row++, label("connection.user", user), user);
        grid.addRow(row++, label("connection.password", password), password);
        grid.add(guest, 1, row++);
        row = Forms.section(grid, row, text("connection.section.share"), false);
        grid.addRow(row++, label("connection.share", share), new HBox(6, share, shares));
        grid.addRow(row++, label("connection.folder", folder), folder);
        row = Forms.section(grid, row, text("connection.section.options"), false);
        grid.add(new VBox(6, encrypt, sign, async), 1, row++);
        message.setWrapText(true);
        message.getStyleClass().add("hint");
        message.setMaxWidth(Forms.FIELDS);
        // A message that comes when the window is open takes no width from the button: it goes on
        // more lines instead, and the row grows with it.
        test.setMinWidth(Region.USE_PREF_SIZE);
        message.setMinWidth(0);
        message.setMinHeight(Region.USE_PREF_SIZE);
        HBox testing = new HBox(10, test, message);
        testing.setAlignment(javafx.geometry.Pos.CENTER_LEFT);
        HBox.setHgrow(message, Priority.ALWAYS);
        GridPane.setMargin(testing, new Insets(10, 0, 0, 0));
        grid.add(testing, 1, row);
        getDialogPane().setContent(grid);

        Connection c = old != null ? old : Connection.of("", "", Connection.PORT, "");
        name.setText(c.name());
        server.setText(c.server());
        port.setText(String.valueOf(c.port()));
        share.getEditor().setText(c.share());
        folder.setText(c.folder());
        domain.setText(c.domain());
        user.setText(c.user());
        guest.setSelected(c.guest());
        encrypt.setSelected(c.encrypt());
        sign.setSelected(c.sign());
        async.setSelected(c.async());
        if (c.credentialsNeeded()) {
            message.setText(text("connection.needed"));
        }
        user.disableProperty().bind(guest.selectedProperty());
        password.disableProperty().bind(guest.selectedProperty());

        Button save = (Button) getDialogPane().lookupButton(SAVE);
        save.disableProperty().bind(javafx.beans.binding.Bindings.createBooleanBinding(
                () -> problem() != null, server.textProperty(), port.textProperty(),
                share.getEditor().textProperty()));
        scan.setOnAction(e -> scan());
        shares.setOnAction(e -> listShares());
        test.setOnAction(e -> test());
        setResultConverter(button -> button == SAVE ? result() : null);
        setOnHidden(e -> stopScan());
    }

    private static Label label(String key, javafx.scene.Node field) {
        Label l = new Label(text(key) + ":");
        l.setLabelFor(field);
        l.setMinWidth(Label.USE_PREF_SIZE);
        return l;
    }

    /** What keeps it from being saved, or {@code null}. */
    String problem() {
        String s = ConnectionFile.server(server.getText().strip());
        if (s.isEmpty()) {
            return text("connection.problem.server");
        }
        for (char ch : s.toCharArray()) {
            if ("/\\*?\"<>| \t".indexOf(ch) >= 0) {
                return text("connection.problem.server");
            }
        }
        try {
            int p = Integer.parseInt(port.getText().strip());
            if (p < 1 || p > 65535) {
                return text("connection.problem.port");
            }
        } catch (NumberFormatException e) {
            return text("connection.problem.port");
        }
        for (char ch : shareText().toCharArray()) {
            if ("/\\:*?\"<>|".indexOf(ch) >= 0) {
                return text("connection.problem.share");
            }
        }
        return null;
    }

    private String shareText() {
        return share.getEditor().getText() == null ? "" : share.getEditor().getText().strip();
    }

    /** The connection as the fields say, under the old id. */
    Connection connection() {
        String s = ConnectionFile.server(server.getText().strip());
        int p;
        try {
            p = Integer.parseInt(port.getText().strip());
        } catch (NumberFormatException e) {
            p = Connection.PORT;
        }
        String n = name.getText().strip();
        return new Connection(old != null ? old.id() : UUID.randomUUID().toString(),
                n.isEmpty() ? s : n, s, p, shareText(), folder.getText().strip(),
                domain.getText().strip(), user.getText().strip(), guest.isSelected(), encrypt.isSelected(),
                sign.isSelected(), async.isSelected(), false);
    }

    private Result result() {
        Connection c = connection();
        String given = password.getText();
        // Without a password and without a user, nothing can be asked: that is a guest.
        if (!c.guest() && c.user().isEmpty() && given.isEmpty() && (old == null || old.user().isEmpty())) {
            c = c.withCredentials("", true, false);
        }
        return new Result(c, c.guest() || given.isEmpty() ? null : given);
    }

    /** The password to try with: the one entered, else the one kept. */
    private String tryPassword() {
        if (guest.isSelected()) {
            return "";
        }
        if (!password.getText().isEmpty() || old == null) {
            return password.getText();
        }
        try {
            String kept = window.sessions.secrets.get(old.id());
            return kept == null ? "" : kept;
        } catch (java.io.IOException e) {
            return "";
        }
    }

    private void listShares() {
        if (problem() != null && !problem().equals(text("connection.problem.share"))) {
            message.setText(problem());
            return;
        }
        Connection c = connection();
        String pw = tryPassword();
        message.setText(text("connection.listing"));
        window.work.run(null, cancel -> window.sessions.dialer.shares(c, pw), list -> {
            share.getItems().setAll(list);
            message.setText(list.isEmpty() ? text("connection.noShares") : text("connection.chooseShare"));
            if (shareText().isEmpty() && !list.isEmpty()) {
                share.show();
            }
        }, e -> message.setText(Failure.of(e) == Failure.LOGIN && user.getText().isBlank() && !guest.isSelected()
                ? text("connection.sharesNeedLogin") : Texts.failure(e)));
    }

    private void test() {
        if (problem() != null) {
            message.setText(problem());
            return;
        }
        if (shareText().isEmpty()) {
            listShares();
            return;
        }
        Connection c = connection();
        String pw = tryPassword();
        message.setText(text("connection.testing"));
        window.work.run(null, cancel -> {
            try (Remote r = window.sessions.dialer.dial(c, pw)) {
                r.list(c.folder());
                return r.describe();
            }
        }, how -> message.setText(text("connection.works", how)), e -> message.setText(Texts.failure(e)));
    }

    private void scan() {
        if (scanning != null) {
            stopScan();
            return;
        }
        found.clear();
        servers.setVisible(true);
        servers.setManaged(true);
        getDialogPane().getScene().getWindow().sizeToScene();
        scan.setText(text("connection.scan.stop"));
        message.setText(text("connection.scanning"));
        Map<String, Scan.Server> byAddress = new LinkedHashMap<>();
        scanning = window.work.run(null, cancel -> {
            Scan.run(s -> Platform.runLater(() -> {
                Scan.Server had = byAddress.get(s.address());
                // An announced one has a name and maybe a port of its own: it wins.
                if (had == null || s.announced() && !had.announced()) {
                    byAddress.put(s.address(), s);
                    List<Scan.Server> sorted = new ArrayList<>(byAddress.values());
                    sorted.sort((a, b) -> Boolean.compare(b.announced(), a.announced()));
                    Scan.Server chosen = servers.getSelectionModel().getSelectedItem();
                    found.setAll(sorted);
                    if (chosen != null) {
                        servers.getSelectionModel().select(byAddress.get(chosen.address()));
                    }
                }
            }), cancel::get);
            return null;
        }, done -> {
            scanning = null;
            scan.setText(text("connection.scan"));
            message.setText(found.isEmpty() ? text("connection.scan.none")
                    : Texts.count("connection.scan.found", found.size()));
        }, e -> {
            scanning = null;
            scan.setText(text("connection.scan"));
            message.setText(Texts.failure(e));
        });
    }

    private void stopScan() {
        if (scanning != null) {
            scanning.set(true);
            scanning = null;
            scan.setText(text("connection.scan"));
            message.setText("");
        }
    }
}
