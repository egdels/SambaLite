/*
 * Copyright 2025 Christian Kierdorf
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package de.schliweb.sambalite.support;

import android.content.Context;
import android.content.pm.PackageManager;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;
import androidx.annotation.DrawableRes;
import androidx.annotation.IdRes;
import androidx.annotation.NonNull;
import androidx.annotation.StringRes;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import de.schliweb.sambalite.R;

/**
 * The "Support SambaLite" sheet. It has the same structure for every installation; only the first
 * entry differs: installations from Google Play can rate the app there, all others are asked for a
 * star on GitHub. The app itself links to no donations, so the same build fits every store.
 */
public final class SupportSheet {

  private SupportSheet() {}

  /** Shows the sheet for this installation. */
  public static void show(@NonNull Context themedContext, @NonNull InstallSource source) {
    BottomSheetDialog dialog = new BottomSheetDialog(themedContext);
    dialog.setContentView(createContent(themedContext, source, dialog::dismiss));
    dialog.show();
  }

  /** Builds the content of the sheet; {@code onChosen} runs after an entry was opened. */
  @NonNull
  static View createContent(
      @NonNull Context context, @NonNull InstallSource source, @NonNull Runnable onChosen) {
    LayoutInflater inflater = LayoutInflater.from(context);
    View content = inflater.inflate(R.layout.dialog_support, null);
    ViewGroup rows = content.findViewById(R.id.support_rows);

    if (source == InstallSource.GOOGLE_PLAY) {
      addRow(
          inflater,
          rows,
          R.id.support_row_rate,
          R.drawable.ic_star,
          R.string.support_rate_title,
          R.string.support_primary_summary,
          () -> {
            RatingHint.markAnswered(context);
            SupportLinks.openStoreListing(context);
          },
          onChosen);
    } else {
      addRow(
          inflater,
          rows,
          R.id.support_row_star,
          R.drawable.ic_star,
          R.string.support_star_title,
          R.string.support_primary_summary,
          () -> SupportLinks.open(context, SupportLinks.SOURCE_CODE),
          onChosen);
    }
    addRow(
        inflater,
        rows,
        R.id.support_row_website,
        R.drawable.ic_public,
        R.string.support_website_title,
        R.string.support_website_summary,
        () -> SupportLinks.open(context, SupportLinks.WEBSITE),
        onChosen);
    if (source == InstallSource.GOOGLE_PLAY) {
      // Elsewhere the first entry already leads to the repository
      addRow(
          inflater,
          rows,
          R.id.support_row_source,
          R.drawable.ic_code,
          R.string.support_source_title,
          R.string.support_source_summary,
          () -> SupportLinks.open(context, SupportLinks.SOURCE_CODE),
          onChosen);
    }
    addRow(
        inflater,
        rows,
        R.id.support_row_issue,
        R.drawable.ic_feedback,
        R.string.support_issue_title,
        R.string.support_issue_summary,
        () -> SupportLinks.open(context, SupportLinks.ISSUES),
        onChosen);

    TextView version = content.findViewById(R.id.support_version);
    version.setText(versionLine(context, source));
    return content;
  }

  private static void addRow(
      @NonNull LayoutInflater inflater,
      @NonNull ViewGroup rows,
      @IdRes int id,
      @DrawableRes int icon,
      @StringRes int title,
      @StringRes int summary,
      @NonNull Runnable action,
      @NonNull Runnable onChosen) {
    View row = inflater.inflate(R.layout.item_support_row, rows, false);
    row.setId(id);
    ImageView iconView = row.findViewById(R.id.support_row_icon);
    iconView.setImageResource(icon);
    ((TextView) row.findViewById(R.id.support_row_title)).setText(title);
    ((TextView) row.findViewById(R.id.support_row_summary)).setText(summary);
    row.setOnClickListener(
        v -> {
          action.run();
          onChosen.run();
        });
    rows.addView(row);
  }

  @NonNull
  private static String versionLine(@NonNull Context context, @NonNull InstallSource source) {
    String versionName = "";
    try {
      String name =
          context.getPackageManager().getPackageInfo(context.getPackageName(), 0).versionName;
      if (name != null) versionName = name;
    } catch (PackageManager.NameNotFoundException | RuntimeException e) {
      // The line then shows no version number
    }
    String store = source.getDisplayName();
    return store != null
        ? context.getString(R.string.support_version_from, versionName, store)
        : context.getString(R.string.support_version, versionName);
  }
}
