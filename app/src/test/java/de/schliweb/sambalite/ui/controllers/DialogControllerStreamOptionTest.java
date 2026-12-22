package de.schliweb.sambalite.ui.controllers;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

import android.os.Looper;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import de.schliweb.sambalite.R;
import de.schliweb.sambalite.data.model.SmbFileItem;
import java.util.Date;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowDialog;

/** The file action dialog offers "Open stream" only for videos, next to "Open". */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, application = de.schliweb.sambalite.SambaLiteApp.class)
public class DialogControllerStreamOptionTest {

  public static class HostActivity extends AppCompatActivity {
    @Override
    protected void onCreate(android.os.Bundle savedInstanceState) {
      setTheme(R.style.Theme_SambaLite);
      super.onCreate(savedInstanceState);
    }
  }

  private static SmbFileItem file(String name) {
    return new SmbFileItem(name, name, SmbFileItem.Type.FILE, 1024, new Date());
  }

  @Test
  public void videoDialog_showsOpenStreamDirectlyAfterOpen_andCallsStreamCallback() {
    HostActivity activity = Robolectric.buildActivity(HostActivity.class).setup().get();
    DialogController controller =
        new DialogController(activity, null, null, null, new FileBrowserUIState());
    AtomicBoolean openCalled = new AtomicBoolean();
    AtomicBoolean streamCalled = new AtomicBoolean();
    controller.setFileOpenCallback(
        new DialogController.FileOpenCallback() {
          @Override
          public void onOpenRequested(SmbFileItem ignored) {
            openCalled.set(true);
          }

          @Override
          public void onStreamRequested(SmbFileItem ignored) {
            streamCalled.set(true);
          }
        });

    controller.showFileOptionsDialog(file("movie.mkv"));
    shadowOf(Looper.getMainLooper()).idle();

    AlertDialog dialog = (AlertDialog) ShadowDialog.getLatestDialog();
    assertNotNull(dialog);
    assertEquals(5, dialog.getListView().getAdapter().getCount());
    assertEquals("Open", dialog.getListView().getAdapter().getItem(0).toString());
    assertEquals("Open stream", dialog.getListView().getAdapter().getItem(1).toString());

    dialog.getListView().performItemClick(null, 1, 1);
    assertTrue(streamCalled.get());
    assertFalse(openCalled.get());
  }

  @Test
  public void nonVideoDialog_doesNotShowOpenStream() {
    HostActivity activity = Robolectric.buildActivity(HostActivity.class).setup().get();
    DialogController controller =
        new DialogController(activity, null, null, null, new FileBrowserUIState());

    controller.showFileOptionsDialog(file("report.pdf"));
    shadowOf(Looper.getMainLooper()).idle();

    AlertDialog dialog = (AlertDialog) ShadowDialog.getLatestDialog();
    assertNotNull(dialog);
    assertEquals(4, dialog.getListView().getAdapter().getCount());
    assertEquals("Open", dialog.getListView().getAdapter().getItem(0).toString());
    assertEquals("Download", dialog.getListView().getAdapter().getItem(1).toString());
  }

  @Test
  public void videoDialog_downloadItemStillMapsToDownloadAction() {
    HostActivity activity = Robolectric.buildActivity(HostActivity.class).setup().get();
    DialogController controller =
        new DialogController(activity, null, null, null, new FileBrowserUIState());
    AtomicBoolean downloadCalled = new AtomicBoolean();
    controller.setFileOperationCallback(
        new DialogController.FileOperationCallback() {
          @Override
          public void onDownloadRequested(SmbFileItem ignored) {
            downloadCalled.set(true);
          }
        });

    controller.showFileOptionsDialog(file("clip.mp4"));
    shadowOf(Looper.getMainLooper()).idle();

    AlertDialog dialog = (AlertDialog) ShadowDialog.getLatestDialog();
    assertEquals("Download", dialog.getListView().getAdapter().getItem(2).toString());
    dialog.getListView().performItemClick(null, 2, 2);
    assertTrue(downloadCalled.get());
  }
}
