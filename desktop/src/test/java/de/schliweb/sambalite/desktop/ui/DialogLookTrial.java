package de.schliweb.sambalite.desktop.ui;

import java.util.List;
import javafx.scene.control.Dialog;
import javafx.stage.Stage;
import org.junit.Test;

/** Pictures of dialogs as the user sees them: in their own window, at the size it opens with. */
public class DialogLookTrial extends Trial {

    static void shown(String name, Dialog<?> d) {
        run(() -> {
            Stage s = (Stage) d.getDialogPane().getScene().getWindow();
            s.setOpacity(0);
            d.show();
        });
        idle2();
        run(() -> {
            var scene = d.getDialogPane().getScene();
            System.out.println(name + ": window " + scene.getWindow().getWidth() + " x " + scene.getWindow().getHeight());
            picture(name, scene.snapshot(null));
            // nothing cut: each label shows its whole text, the form fits the window
            List<String> cut = cut(d.getDialogPane());
            org.junit.Assert.assertTrue(name + ": cut " + cut, cut.isEmpty());
            var content = d.getDialogPane().getContent();
            org.junit.Assert.assertTrue(name + ": too narrow",
                    content.getLayoutBounds().getWidth() + 1 >= content.prefWidth(-1));
            d.close();
        });
    }

    /** The texts of labels, buttons and boxes that are shown cut, with "…". */
    static List<String> cut(javafx.scene.Parent root) {
        root.applyCss();
        root.layout();
        List<String> out = new java.util.ArrayList<>();
        walk(root, out);
        return out;
    }

    private static void walk(javafx.scene.Node n, List<String> out) {
        if (!n.isVisible()) {
            return;
        }
        if (n instanceof javafx.scene.control.Labeled l && l.getText() != null && !l.getText().isEmpty()) {
            for (javafx.scene.Node t : l.getChildrenUnmodifiable()) {
                if (t instanceof javafx.scene.text.Text shown && !shown.getText().equals(l.getText())) {
                    out.add(l.getText());
                }
            }
        }
        if (n instanceof javafx.scene.Parent p) {
            for (javafx.scene.Node c : p.getChildrenUnmodifiable()) {
                walk(c, out);
            }
        }
    }

    @Test
    public void theCheckSeesWhatIsCut() {
        List<String> cut = get(() -> {
            javafx.scene.control.Label narrow = new javafx.scene.control.Label("Ein viel zu langer Text für das Feld");
            narrow.setMaxWidth(60);
            javafx.scene.layout.VBox box = new javafx.scene.layout.VBox(narrow,
                    new javafx.scene.control.Button("Passt"));
            new javafx.scene.Scene(box, 300, 100);
            return cut(box);
        });
        org.junit.Assert.assertEquals(List.of("Ein viel zu langer Text für das Feld"), cut);
    }

    static void idle2() {
        try {
            Thread.sleep(400);
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
    }

    @Test
    public void connectionDialog() throws Exception {
        run(() -> {
            window.stage.setOpacity(0);
            window.stage.show();
        });
        de.schliweb.sambalite.desktop.core.Connection nas = connection("NAS", "Daten", "");
        ConnectionDialog d = get(() -> {
            ConnectionDialog c = new ConnectionDialog(window, null, false);
            window.dress(c);
            return c;
        });
        shown("30-connection-real", d);
        // a long message, as after a scan, in the open window beside "Test connection": both whole,
        // the message on more lines
        ConnectionDialog m = get(() -> {
            ConnectionDialog c = new ConnectionDialog(window, null, false);
            window.dress(c);
            ((Stage) c.getDialogPane().getScene().getWindow()).setOpacity(0);
            c.show();
            return c;
        });
        idle2();
        // a failure as long as they come: four lines
        run(() -> m.message.setText(Texts.text("connection.scan.none") + " " + Texts.text("connection.scan.none")
                + " " + Texts.text("connection.scan.none")));
        idle2();
        run(() -> {
            picture("32-connection-message", m.getDialogPane().getScene().snapshot(null));
            List<String> cut = cut(m.getDialogPane());
            org.junit.Assert.assertTrue("32-connection-message: cut " + cut, cut.isEmpty());
            // and all of it above the buttons, inside the window
            javafx.scene.Node buttons = m.getDialogPane().lookup(".button-bar");
            double textBottom = m.message.localToScene(m.message.getBoundsInLocal()).getMaxY();
            double buttonsTop = buttons.localToScene(buttons.getBoundsInLocal()).getMinY();
            org.junit.Assert.assertTrue("32-connection-message: under the buttons " + textBottom + " > " + buttonsTop,
                    textBottom <= buttonsTop);
            m.close();
        });
        SyncDialog s = get(() -> {
            SyncDialog c = new SyncDialog(window, nas, "Musik/Neu", null);
            window.dress(c);
            return c;
        });
        shown("31-sync-real", s);
    }
}
