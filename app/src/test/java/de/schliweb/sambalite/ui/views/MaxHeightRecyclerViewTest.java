package de.schliweb.sambalite.ui.views;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.View.MeasureSpec;
import android.view.ViewGroup;
import androidx.annotation.NonNull;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.test.core.app.ApplicationProvider;
import de.schliweb.sambalite.R;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/**
 * The server list of the network search (ANR on a Nokia G10, 3.4.0) and the share list of the
 * connection dialog sit in a scroll view: without a maximum height they laid out every item on
 * every layout pass.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, application = de.schliweb.sambalite.SambaLiteApp.class)
public class MaxHeightRecyclerViewTest {

  private static final int ITEMS = 100;
  private static final int ITEM_HEIGHT = 50;

  private Context context;

  @Before
  public void setUp() {
    context = ApplicationProvider.getApplicationContext();
    context.setTheme(R.style.Theme_SambaLite);
  }

  private int dp(int dp) {
    return Math.round(dp * context.getResources().getDisplayMetrics().density);
  }

  /** A list of ITEMS rows of ITEM_HEIGHT pixels. */
  private static final class Rows extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
    @NonNull
    @Override
    public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
      View row = new View(parent.getContext());
      row.setLayoutParams(
          new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ITEM_HEIGHT));
      return new RecyclerView.ViewHolder(row) {};
    }

    @Override
    public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {}

    @Override
    public int getItemCount() {
      return ITEMS;
    }
  }

  /** Inflates the dialog, fills its list and lays it out as a dialog of 1000 x 2000 pixels. */
  private MaxHeightRecyclerView laidOut(int layout, int listId) {
    View dialog = LayoutInflater.from(context).inflate(layout, null);
    MaxHeightRecyclerView list = dialog.findViewById(listId);
    list.setLayoutManager(new LinearLayoutManager(context));
    list.setAdapter(new Rows());
    ((View) list.getParent()).setVisibility(View.VISIBLE);
    dialog.measure(
        MeasureSpec.makeMeasureSpec(1000, MeasureSpec.EXACTLY),
        MeasureSpec.makeMeasureSpec(2000, MeasureSpec.AT_MOST));
    dialog.layout(0, 0, dialog.getMeasuredWidth(), dialog.getMeasuredHeight());
    return list;
  }

  @Test
  public void theServerListOfTheNetworkSearchLaysOutOnlyTheRowsThatFit() {
    MaxHeightRecyclerView list =
        laidOut(R.layout.dialog_network_scan, R.id.servers_recycler_view);

    assertEquals(dp(300), list.getMaxHeight());
    assertEquals(dp(300), list.getMeasuredHeight());
    assertTrue(
        "rows laid out: " + list.getChildCount(),
        list.getChildCount() <= dp(300) / ITEM_HEIGHT + 1);
  }

  @Test
  public void theShareListOfTheConnectionDialogLaysOutOnlyTheRowsThatFit() {
    MaxHeightRecyclerView list = laidOut(R.layout.dialog_add_connection, R.id.shares_recycler_view);

    assertEquals(dp(150), list.getMaxHeight());
    assertEquals(dp(150), list.getMeasuredHeight());
    assertTrue(
        "rows laid out: " + list.getChildCount(),
        list.getChildCount() <= dp(150) / ITEM_HEIGHT + 1);
  }

  @Test
  public void withoutAMaximumHeightTheListInTheScrollViewLaysOutEveryRow() {
    View dialog = LayoutInflater.from(context).inflate(R.layout.dialog_network_scan, null);
    MaxHeightRecyclerView list = dialog.findViewById(R.id.servers_recycler_view);
    list.setMaxHeight(0); // as RecyclerView itself behaves
    list.setLayoutManager(new LinearLayoutManager(context));
    list.setAdapter(new Rows());
    dialog.measure(
        MeasureSpec.makeMeasureSpec(1000, MeasureSpec.EXACTLY),
        MeasureSpec.makeMeasureSpec(2000, MeasureSpec.AT_MOST));
    dialog.layout(0, 0, dialog.getMeasuredWidth(), dialog.getMeasuredHeight());

    assertEquals(ITEMS, list.getChildCount());
    assertEquals(ITEMS * ITEM_HEIGHT, list.getMeasuredHeight());
  }

  @Test
  public void aLimitIsAtMostTheMaximumAndAnExactHeightStays() {
    int max = 300;
    int unspecified = MaxHeightRecyclerView.limit(MeasureSpec.UNSPECIFIED, max);
    assertEquals(MeasureSpec.AT_MOST, MeasureSpec.getMode(unspecified));
    assertEquals(max, MeasureSpec.getSize(unspecified));

    int larger = MaxHeightRecyclerView.limit(MeasureSpec.makeMeasureSpec(900, MeasureSpec.AT_MOST), max);
    assertEquals(max, MeasureSpec.getSize(larger));

    int smaller = MaxHeightRecyclerView.limit(MeasureSpec.makeMeasureSpec(200, MeasureSpec.AT_MOST), max);
    assertEquals(200, MeasureSpec.getSize(smaller));

    int exact = MeasureSpec.makeMeasureSpec(900, MeasureSpec.EXACTLY);
    assertEquals(exact, MaxHeightRecyclerView.limit(exact, max));

    int any = MeasureSpec.makeMeasureSpec(900, MeasureSpec.AT_MOST);
    assertEquals(any, MaxHeightRecyclerView.limit(any, 0));
  }
}
