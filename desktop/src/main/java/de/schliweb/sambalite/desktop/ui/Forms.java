package de.schliweb.sambalite.desktop.ui;

import javafx.geometry.HPos;
import javafx.geometry.Insets;
import javafx.scene.control.Label;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.Priority;

/** The look of the dialogs' forms: labels on the right of their column, fields wide, in sections. */
final class Forms {

    /** Room for the fields, so that their examples show whole. */
    static final double FIELDS = 400;
    /** The width of a whole form. */
    static final double WIDTH = 530;

    private Forms() {}

    static GridPane grid() {
        GridPane grid = new GridPane();
        grid.getStyleClass().add("form");
        grid.setHgap(10);
        grid.setVgap(7);
        ColumnConstraints labels = new ColumnConstraints();
        labels.setHalignment(HPos.RIGHT);
        labels.setMinWidth(javafx.scene.layout.Region.USE_PREF_SIZE);
        ColumnConstraints fields = new ColumnConstraints();
        fields.setHgrow(Priority.ALWAYS);
        fields.setMinWidth(FIELDS);
        fields.setFillWidth(true);
        grid.getColumnConstraints().setAll(labels, fields);
        return grid;
    }

    /** A heading over the rows that follow; the next row. */
    static int section(GridPane grid, int row, String title, boolean first) {
        Label l = new Label(title);
        l.getStyleClass().add("form-section");
        GridPane.setMargin(l, new Insets(first ? 0 : 12, 0, 0, 0));
        GridPane.setHalignment(l, HPos.LEFT);
        grid.add(l, 0, row, 2, 1);
        return row + 1;
    }
}
