/*
 * Copyright 2025 Christian Kierdorf
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package de.schliweb.sambalite.ui.views;

import android.content.Context;
import android.content.res.TypedArray;
import android.util.AttributeSet;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.recyclerview.widget.RecyclerView;

/**
 * A RecyclerView that keeps to {@code android:maxHeight}, which RecyclerView itself ignores.
 *
 * <p>Inside a scroll view a RecyclerView with {@code wrap_content} is measured without a limit, so
 * it lays out every item, and does so again on every layout pass of the window: in a dialog whose
 * texts change often, such as the network search with its progress, that kept slow devices busy for
 * seconds (ANR on a Nokia G10). With a maximum height it lays out only the items that fit and
 * scrolls the rest.
 */
public class MaxHeightRecyclerView extends RecyclerView {

  private int maxHeight;

  public MaxHeightRecyclerView(@NonNull Context context) {
    super(context);
  }

  public MaxHeightRecyclerView(@NonNull Context context, @Nullable AttributeSet attrs) {
    super(context, attrs);
    readMaxHeight(context, attrs);
  }

  public MaxHeightRecyclerView(
      @NonNull Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
    super(context, attrs, defStyleAttr);
    readMaxHeight(context, attrs);
  }

  private void readMaxHeight(Context context, @Nullable AttributeSet attrs) {
    TypedArray a = context.obtainStyledAttributes(attrs, new int[] {android.R.attr.maxHeight});
    try {
      maxHeight = a.getDimensionPixelSize(0, 0);
    } finally {
      a.recycle();
    }
  }

  /** The maximum height in pixels, 0 for none. */
  public int getMaxHeight() {
    return maxHeight;
  }

  @VisibleForTesting
  public void setMaxHeight(int maxHeight) {
    this.maxHeight = maxHeight;
    requestLayout();
  }

  @Override
  protected void onMeasure(int widthSpec, int heightSpec) {
    super.onMeasure(widthSpec, limit(heightSpec, maxHeight));
  }

  /** The height spec with at most {@code maxHeight}; an exact height is left as it is. */
  static int limit(int heightSpec, int maxHeight) {
    int mode = MeasureSpec.getMode(heightSpec);
    if (maxHeight <= 0 || mode == MeasureSpec.EXACTLY) {
      return heightSpec;
    }
    int size = MeasureSpec.getSize(heightSpec);
    int limit = mode == MeasureSpec.UNSPECIFIED ? maxHeight : Math.min(size, maxHeight);
    return MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST);
  }
}
