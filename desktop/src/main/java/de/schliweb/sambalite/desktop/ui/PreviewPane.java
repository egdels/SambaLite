package de.schliweb.sambalite.desktop.ui;

import static de.schliweb.sambalite.desktop.ui.Texts.text;

import de.schliweb.sambalite.desktop.core.Pdf;
import de.schliweb.sambalite.desktop.core.Remote;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressIndicator;
import javafx.scene.control.TextArea;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.util.Duration;

/**
 * The file chosen in the list, shown beside it: a picture, the pages of a PDF, the start of a text.
 * What it shows is read in the background; a new choice drops what the last one still reads.
 */
final class PreviewPane {

    /** Pictures are read up to this size, PDFs up to the next. */
    static final long IMAGE_MOST = 64L * 1024 * 1024;
    static final long PDF_MOST = 128L * 1024 * 1024;
    /** Of a text, so much is shown. */
    static final int TEXT_MOST = 256 * 1024;

    final BorderPane node = new BorderPane();
    final Label name = new Label();
    final Label details = new Label();
    final Label message = new Label();
    final ImageView picture = new ImageView();
    final TextArea textArea = new TextArea();
    final Label pageLabel = new Label();
    final Button previous = new Button("‹");
    final Button next = new Button("›");
    private final HBox pager;
    private final StackPane content = new StackPane();
    private final ProgressIndicator spinner = new ProgressIndicator();
    private final ExecutorService reader = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "preview");
        t.setDaemon(true);
        return t;
    });
    private final PauseTransition settle = new PauseTransition(Duration.millis(180));
    private final PauseTransition resized = new PauseTransition(Duration.millis(250));

    /** Counts the choices: what was read for an older one is dropped. */
    private long shown;
    private Remote remote;
    private Remote.Entry entry;
    private List<Remote.Entry> chosen = List.of();
    /** The PDF shown, kept for turning its pages. */
    private byte[] pdf;
    int pageIndex;
    int pages;

    PreviewPane() {
        node.getStyleClass().add("preview");
        name.getStyleClass().add("preview-name");
        name.setWrapText(true);
        details.getStyleClass().add("preview-details");
        message.getStyleClass().add("preview-message");
        message.setWrapText(true);
        message.setMaxWidth(Double.MAX_VALUE);
        message.setAlignment(Pos.CENTER);
        VBox head = new VBox(2, name, details);
        head.setPadding(new Insets(8, 10, 8, 10));
        node.setTop(head);
        picture.setPreserveRatio(true);
        picture.setSmooth(true);
        picture.fitWidthProperty().bind(content.widthProperty().subtract(16));
        picture.fitHeightProperty().bind(content.heightProperty().subtract(16));
        textArea.setEditable(false);
        textArea.setWrapText(true);
        textArea.getStyleClass().add("preview-text");
        spinner.setMaxSize(32, 32);
        content.setMinSize(0, 0);
        content.getStyleClass().add("preview-content");
        node.setCenter(content);
        previous.setOnAction(e -> turn(-1));
        next.setOnAction(e -> turn(1));
        Region space = new Region();
        Region space2 = new Region();
        HBox.setHgrow(space, Priority.ALWAYS);
        HBox.setHgrow(space2, Priority.ALWAYS);
        pager = new HBox(8, space, previous, pageLabel, next, space2);
        pager.setAlignment(Pos.CENTER);
        pager.setPadding(new Insets(6));
        settle.setOnFinished(e -> load());
        resized.setOnFinished(e -> {
            if (pdf != null) {
                drawPage();
            }
        });
        content.widthProperty().addListener((o, was, now) -> resized.playFromStart());
        content.heightProperty().addListener((o, was, now) -> resized.playFromStart());
        showNothing();
    }

    /** Shows the files chosen in the list: one file is shown, more are counted. */
    void show(Remote remote, List<Remote.Entry> chosen) {
        this.remote = remote;
        this.chosen = List.copyOf(chosen);
        shown++;
        pdf = null;
        node.setBottom(null);
        settle.playFromStart();
    }

    /** Shows nothing: no connection, or nothing chosen. */
    void clear() {
        show(null, List.of());
    }

    private void load() {
        long ticket = shown;
        Remote r = remote;
        if (r == null || chosen.isEmpty()) {
            showNothing();
            return;
        }
        if (chosen.size() > 1) {
            entry = null;
            name.setText(text("preview.many", Texts.number(chosen.size())));
            details.setText("");
            say(null);
            return;
        }
        Remote.Entry e = chosen.get(0);
        entry = e;
        name.setText(e.name());
        details.setText(e.folder() ? text("preview.folder") + " · " + Texts.time(e.modified())
                : Texts.size(e.size()) + " · " + Texts.time(e.modified()));
        if (e.folder()) {
            say(null);
            content.getChildren().setAll(Icons.big(Icons.folder()));
            return;
        }
        Previews.Kind kind = Previews.Kind.of(e.name());
        long most = switch (kind) {
            case IMAGE -> IMAGE_MOST;
            case PDF -> PDF_MOST;
            case TEXT -> Long.MAX_VALUE;
            case NONE -> -1;
        };
        if (most < 0) {
            content.getChildren().setAll(new VBox(10, Icons.big(Icons.file()), message));
            ((VBox) content.getChildren().get(0)).setAlignment(Pos.CENTER);
            message.setText(text("preview.none"));
            return;
        }
        if (e.size() > most) {
            say(text("preview.tooBig", Texts.size(e.size())));
            return;
        }
        content.getChildren().setAll(spinner);
        double width = Math.max(200, content.getWidth());
        double height = Math.max(200, content.getHeight());
        double scale = scale();
        reader.execute(() -> {
            Object result;
            try {
                if (ticket != shown) {
                    return;
                }
                switch (kind) {
                    case IMAGE -> {
                        byte[] bytes = Previews.readAll(r, e.path(), IMAGE_MOST);
                        // as big as the pane may become on this screen, not more: photos are big
                        int side = (int) Math.min(4096, Math.max(width, height) * scale * 1.5);
                        Image image = Previews.image(bytes, side);
                        result = image == null ? new IOException(text("preview.noImage")) : image;
                    }
                    case PDF -> {
                        byte[] bytes = Previews.readAll(r, e.path(), PDF_MOST);
                        Pdf.Page page = Pdf.get().render(bytes, 0, (int) ((width - 16) * scale), (int) ((height - 16) * scale));
                        result = new Object[] {bytes, page};
                    }
                    default -> {
                        byte[] bytes = Previews.readAll(r, e.path(), TEXT_MOST);
                        result = Previews.text(bytes);
                    }
                }
            } catch (IOException | RuntimeException x) {
                result = x;
            }
            Object done = result;
            Platform.runLater(() -> {
                if (ticket == shown) {
                    showResult(e, done);
                }
            });
        });
    }

    private void showResult(Remote.Entry e, Object result) {
        switch (result) {
            case Image image -> {
                picture.setImage(image);
                content.getChildren().setAll(picture);
            }
            case Object[] doc -> {
                pdf = (byte[]) doc[0];
                showPage((Pdf.Page) doc[1]);
            }
            case String s -> {
                textArea.setText(e.size() > TEXT_MOST ? s + "\n\n" + text("preview.cut", Texts.size(TEXT_MOST)) : s);
                textArea.positionCaret(0);
                textArea.setScrollTop(0);
                content.getChildren().setAll(textArea);
            }
            case Pdf.Locked _ -> say(text("preview.locked"));
            case Pdf.Unavailable _ -> say(text("preview.noPdf"));
            case Throwable x -> say(text("preview.failed", Texts.failure(x)));
            default -> say(null);
        }
    }

    private void showPage(Pdf.Page page) {
        pageIndex = page.index();
        pages = page.pages();
        picture.setImage(Previews.page(page));
        content.getChildren().setAll(picture);
        pageLabel.setText(text("preview.page", Texts.number(pageIndex + 1), Texts.number(pages)));
        previous.setDisable(pageIndex == 0);
        next.setDisable(pageIndex >= pages - 1);
        node.setBottom(pages > 1 ? pager : null);
    }

    /** Turns the page of the PDF shown. */
    void turn(int by) {
        if (pdf == null) {
            return;
        }
        int to = Math.max(0, Math.min(pages - 1, pageIndex + by));
        if (to != pageIndex) {
            pageIndex = to;
            drawPage();
        }
    }

    /** Counts the pages asked for: only the last one asked is shown. */
    private long drawn;

    private void drawPage() {
        long ticket = shown;
        long draw = ++drawn;
        byte[] doc = pdf;
        int at = pageIndex;
        double scale = scale();
        int width = (int) (Math.max(100, content.getWidth() - 16) * scale);
        int height = (int) (Math.max(100, content.getHeight() - 16) * scale);
        reader.execute(() -> {
            Object result;
            try {
                result = Pdf.get().render(doc, at, width, height);
            } catch (IOException | RuntimeException x) {
                result = x;
            }
            Object done = result;
            Platform.runLater(() -> {
                if (ticket == shown && pdf == doc && draw == drawn) {
                    if (done instanceof Pdf.Page p) {
                        showPage(p);
                    } else {
                        showResult(entry, done);
                    }
                }
            });
        });
    }

    /** Pixels per point on the screen the pane is on: 2 on a Retina display. */
    private double scale() {
        return node.getScene() == null || node.getScene().getWindow() == null ? 1
                : Math.max(1, node.getScene().getWindow().getOutputScaleX());
    }

    private void showNothing() {
        entry = null;
        name.setText("");
        details.setText("");
        say(text("preview.nothing"));
    }

    private void say(String words) {
        message.setText(words == null ? "" : words);
        content.getChildren().setAll(message);
    }

    /** The file shown, if one is. */
    Remote.Entry entry() {
        return entry;
    }

    /** What the pane says, if it says something. */
    String says() {
        return content.getChildren().contains(message) || content.getChildren().stream()
                .anyMatch(n -> n instanceof VBox v && v.getChildren().contains(message)) ? message.getText() : null;
    }

    /** What it shows: a picture, a text, a word, or the spinner while it reads. */
    Node showing() {
        return content.getChildren().isEmpty() ? null : content.getChildren().get(0);
    }

    void close() {
        reader.shutdownNow();
    }
}
