package de.schliweb.sambalite.ui;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import androidx.arch.core.executor.testing.InstantTaskExecutorRule;
import de.schliweb.sambalite.cache.IntelligentCacheManager;
import de.schliweb.sambalite.data.background.BackgroundSmbManager;
import de.schliweb.sambalite.data.model.SmbConnection;
import de.schliweb.sambalite.data.model.SmbFileItem;
import de.schliweb.sambalite.data.repository.SmbRepository;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Date;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Delayed;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.MockitoJUnitRunner;

/** Unit tests for {@link FileListViewModel}. */
@RunWith(MockitoJUnitRunner.class)
public class FileListViewModelTest {

  @Rule public InstantTaskExecutorRule instantTaskExecutorRule = new InstantTaskExecutorRule();

  @Mock private SmbRepository smbRepository;

  @Mock private FileBrowserState state;

  @Mock private IntelligentCacheManager cacheManager;

  @Mock private BackgroundSmbManager backgroundSmbManager;

  private FileListViewModel viewModel;
  private SmbConnection testConnection;
  private List<SmbFileItem> testFiles;

  @Before
  public void setup() {
    // Create test data
    testConnection = new SmbConnection();
    testConnection.setId("test-connection-id");
    testConnection.setName("Test Connection");
    testConnection.setShare("test-share");

    testFiles =
        Arrays.asList(
            createTestFile("file1.txt", false),
            createTestFile("file2.txt", false),
            createTestFile("folder1", true));

    // Mock state behavior
    when(state.getConnection()).thenReturn(testConnection);
    when(state.getCurrentPathString()).thenReturn("");

    // Initialize the view model
    viewModel = new FileListViewModel(smbRepository, state, backgroundSmbManager);

    // Replace the executor with a direct executor that runs tasks immediately on the same thread
    // This ensures that our mocking of IntelligentCacheManager works correctly
    try {
      java.lang.reflect.Field executorField = FileListViewModel.class.getDeclaredField("executor");
      executorField.setAccessible(true);
      executorField.set(viewModel, new DirectExecutorService());

      java.lang.reflect.Field schedulerField = FileListViewModel.class.getDeclaredField("scheduler");
      schedulerField.setAccessible(true);
      schedulerField.set(viewModel, new DirectScheduledExecutorService());
    } catch (Exception e) {
      throw new RuntimeException("Failed to replace executor or scheduler", e);
    }
  }

  @Test
  public void testLoadFiles_fromRepository() throws Exception {
    // Arrange
    when(smbRepository.listFiles(any(SmbConnection.class), anyString())).thenReturn(testFiles);

    try (MockedStatic<IntelligentCacheManager> mockedStatic =
        mockStatic(IntelligentCacheManager.class)) {
      // Ensure the mock always returns our cacheManager instance without checking initialization
      mockedStatic.when(IntelligentCacheManager::getInstance).thenReturn(cacheManager);

      // Mock the behavior of our cache manager
      when(cacheManager.getCachedFileList(any(SmbConnection.class), anyString())).thenReturn(null);

      // Act
      viewModel.loadFiles();

      // Wait for background tasks to complete
      Thread.sleep(100);

      // Assert
      verify(state).setLoading(true);
      verify(smbRepository).listFiles(eq(testConnection), eq(""));
      verify(state).setFiles(eq(testFiles));
      verify(state).setLoading(false);
    }
  }

  /**
   * The user opens a slow folder and goes back before its listing arrives. The listing must not be
   * shown under the folder the user is in by then, and must be cached for the folder it belongs to.
   */
  @Test
  public void aListingThatArrivesAfterTheUserLeftTheFolder_isNotShownAndCachedForItsOwnFolder()
      throws Exception {
    java.util.concurrent.atomic.AtomicReference<String> currentPath =
        new java.util.concurrent.atomic.AtomicReference<>("slow-folder");
    when(state.getCurrentPathString()).thenAnswer(invocation -> currentPath.get());
    when(smbRepository.listFiles(any(SmbConnection.class), anyString()))
        .thenAnswer(
            invocation -> {
              currentPath.set("parent"); // the user goes back while the server still answers
              return testFiles;
            });

    try (MockedStatic<IntelligentCacheManager> mockedStatic =
        mockStatic(IntelligentCacheManager.class)) {
      mockedStatic.when(IntelligentCacheManager::getInstance).thenReturn(cacheManager);
      when(cacheManager.getCachedFileList(any(SmbConnection.class), anyString())).thenReturn(null);

      viewModel.loadFiles();
      Thread.sleep(100);

      verify(smbRepository).listFiles(eq(testConnection), eq("slow-folder"));
      verify(state, never()).setFiles(any());
      verify(cacheManager).cacheFileList(eq(testConnection), eq("slow-folder"), eq(testFiles));
      verify(cacheManager, never()).cacheFileList(any(), eq("parent"), any());
    }
  }

  @Test
  public void testLoadFiles_fromCache() throws Exception {
    // Arrange
    try (MockedStatic<IntelligentCacheManager> mockedStatic =
        mockStatic(IntelligentCacheManager.class)) {
      // Ensure the mock always returns our cacheManager instance without checking initialization
      mockedStatic.when(IntelligentCacheManager::getInstance).thenReturn(cacheManager);

      // Mock the behavior of our cache manager
      when(cacheManager.getCachedFileList(any(SmbConnection.class), anyString()))
          .thenReturn(testFiles);
      // The server still has the same content
      when(smbRepository.listFiles(any(SmbConnection.class), anyString())).thenReturn(testFiles);

      // Act
      viewModel.loadFiles();

      // Wait for background tasks to complete
      Thread.sleep(100);

      // Assert: shown from the cache, checked against the server once, nothing replaced
      verify(state).setLoading(true);
      verify(smbRepository, times(1)).listFiles(any(SmbConnection.class), anyString());
      verify(state, times(1)).setFiles(any());
      verify(state).setFiles(eq(testFiles));
      verify(cacheManager, never()).cacheFileList(any(), anyString(), any());
      verify(state).setLoading(false);
    }
  }

  /**
   * A file was overwritten on the server (saved again from a PC). That does not change the time of
   * its folder, so the folder must be listed again: the listing shown from the cache has the old
   * size and time, from which "open" would take its old copy for current.
   */
  @Test
  public void aFileOverwrittenOnTheServer_replacesTheCachedListing() throws Exception {
    Date before = new Date(System.currentTimeMillis() - 3_600_000L);
    List<SmbFileItem> cached =
        Arrays.asList(new SmbFileItem("doc.txt", "doc.txt", SmbFileItem.Type.FILE, 100, before));
    List<SmbFileItem> onServer =
        Arrays.asList(
            new SmbFileItem("doc.txt", "doc.txt", SmbFileItem.Type.FILE, 250, new Date()));

    try (MockedStatic<IntelligentCacheManager> mockedStatic =
        mockStatic(IntelligentCacheManager.class)) {
      mockedStatic.when(IntelligentCacheManager::getInstance).thenReturn(cacheManager);
      when(cacheManager.getCachedFileList(any(SmbConnection.class), anyString()))
          .thenReturn(cached);
      when(smbRepository.listFiles(any(SmbConnection.class), anyString())).thenReturn(onServer);

      viewModel.loadFiles();
      Thread.sleep(100);

      verify(cacheManager).cacheFileList(eq(testConnection), eq(""), eq(onServer));
      org.mockito.InOrder inOrder = inOrder(state);
      inOrder.verify(state).setFiles(eq(cached));
      inOrder.verify(state).setFiles(eq(onServer));
    }
  }

  @Test
  public void loadFiles_failure_postsLoadErrorWithCauseBeforeEmptyList() throws Exception {
    Exception failure =
        new RuntimeException(
            "Failed to execute share operation after 3 attempts",
            new java.net.ConnectException("Connection refused"));
    when(smbRepository.listFiles(any(SmbConnection.class), anyString())).thenThrow(failure);

    try (MockedStatic<IntelligentCacheManager> mockedStatic =
        mockStatic(IntelligentCacheManager.class)) {
      mockedStatic.when(IntelligentCacheManager::getInstance).thenReturn(cacheManager);
      when(cacheManager.getCachedFileList(any(SmbConnection.class), anyString())).thenReturn(null);

      viewModel.loadFiles();

      // The error must arrive before the empty list, so the list is shown as a load error
      org.mockito.InOrder inOrder = inOrder(state);
      inOrder
          .verify(state)
          .setLoadError(
              "Failed to execute share operation after 3 attempts: Connection refused");
      inOrder.verify(state).setFiles(eq(new ArrayList<>()));
      verify(state).setLoading(false);
    }
  }

  @Test
  public void refreshCurrentDirectory_success_clearsLoadError() throws Exception {
    when(smbRepository.listFiles(any(SmbConnection.class), anyString()))
        .thenReturn(new ArrayList<>(testFiles));

    try (MockedStatic<IntelligentCacheManager> mockedStatic =
        mockStatic(IntelligentCacheManager.class)) {
      mockedStatic.when(IntelligentCacheManager::getInstance).thenReturn(cacheManager);

      viewModel.refreshCurrentDirectory();

      org.mockito.InOrder inOrder = inOrder(state);
      inOrder.verify(state).setLoadError(null);
      inOrder.verify(state).setFiles(anyList());
    }
  }

  @Test
  public void refreshCurrentDirectory_failure_postsLoadError() throws Exception {
    when(smbRepository.listFiles(any(SmbConnection.class), anyString()))
        .thenThrow(new RuntimeException("STATUS_ACCESS_DENIED (0xc0000022)"));

    try (MockedStatic<IntelligentCacheManager> mockedStatic =
        mockStatic(IntelligentCacheManager.class)) {
      mockedStatic.when(IntelligentCacheManager::getInstance).thenReturn(cacheManager);

      viewModel.refreshCurrentDirectory();

      verify(state).setLoadError("STATUS_ACCESS_DENIED (0xc0000022)");
      verify(state).setFiles(eq(new ArrayList<>()));
    }
  }

  @Test
  public void isHiddenBelow_dotNameOrDotFolderBelowSearchFolder() {
    assertTrue(FileListViewModel.isHiddenBelow(item(".hidden.txt", ".hidden.txt"), ""));
    assertTrue(
        FileListViewModel.isHiddenBelow(item("settings.ini", ".config/settings.ini"), ""));
    assertTrue(
        FileListViewModel.isHiddenBelow(item("a.txt", "Docs/.cache/sub/a.txt"), "Docs"));
    assertFalse(FileListViewModel.isHiddenBelow(item("notes.txt", "Docs/notes.txt"), ""));
    // A search started inside a hidden folder shows what is below it
    assertFalse(
        FileListViewModel.isHiddenBelow(item("settings.ini", ".config/settings.ini"), ".config"));
  }

  @Test
  public void filterHiddenSearchResults_respectsShowHiddenSetting() {
    List<SmbFileItem> results =
        Arrays.asList(
            item(".hidden.txt", ".hidden.txt"),
            item("settings.ini", ".config/settings.ini"),
            item("readme.txt", "readme.txt"));

    when(state.isShowHiddenFiles()).thenReturn(false);
    List<SmbFileItem> visible = viewModel.filterHiddenSearchResults(results, "");
    assertEquals(1, visible.size());
    assertEquals("readme.txt", visible.get(0).getName());

    when(state.isShowHiddenFiles()).thenReturn(true);
    assertEquals(3, viewModel.filterHiddenSearchResults(results, "").size());
  }

  private static SmbFileItem item(String name, String path) {
    return new SmbFileItem(name, path, SmbFileItem.Type.FILE, 1, new Date());
  }

  @Test
  public void testNavigateToDirectory() throws Exception {
    // Arrange
    SmbFileItem directory = createTestFile("folder1", true);
    directory.setPath("folder1");

    // Mock repository to return files for the directory
    List<SmbFileItem> directoryFiles =
        Arrays.asList(createTestFile("file3.txt", false), createTestFile("file4.txt", false));
    when(smbRepository.listFiles(any(SmbConnection.class), eq("folder1")))
        .thenReturn(directoryFiles);

    try (MockedStatic<IntelligentCacheManager> mockedStatic =
        mockStatic(IntelligentCacheManager.class)) {
      // Ensure the mock always returns our cacheManager instance without checking initialization
      mockedStatic.when(IntelligentCacheManager::getInstance).thenReturn(cacheManager);

      // Mock the behavior of our cache manager - explicitly return null to force repository call
      doReturn(null).when(cacheManager).getCachedFileList(any(SmbConnection.class), eq("folder1"));

      // Important: Update the mock to return "folder1" after setCurrentPath is called
      // This is crucial because the loadFiles method uses getCurrentPathString to determine the
      // path
      doAnswer(
              invocation -> {
                // After setCurrentPath("folder1") is called, getCurrentPathString should return
                // "folder1"
                when(state.getCurrentPathString()).thenReturn("folder1");
                return null; // setCurrentPath returns void
              })
          .when(state)
          .setCurrentPath(eq("folder1"));

      // Add debug verification to check if our mock is working
      System.out.println("[DEBUG_LOG] Before navigateToDirectory - cacheManager mock setup");

      // Act
      viewModel.navigateToDirectory(directory);

      // Verify state changes first
      verify(state).pushPath(eq(""));
      verify(state).setCurrentPath(eq("folder1"));
      verify(state).setLoading(true);

      // Verify cache manager was called with the correct path
      verify(cacheManager).getCachedFileList(any(SmbConnection.class), eq("folder1"));

      // Now verify repository was called
      verify(smbRepository).listFiles(eq(testConnection), eq("folder1"));
      verify(state).setFiles(eq(directoryFiles));
      verify(state).setLoading(false);
    }
  }

  @Test
  public void testNavigateUp() throws Exception {
    // Arrange
    when(state.hasParentDirectory()).thenReturn(true);
    when(state.popPath()).thenReturn("parent-path");

    // Mock repository to return files for the parent directory
    List<SmbFileItem> parentFiles =
        Arrays.asList(createTestFile("file5.txt", false), createTestFile("file6.txt", false));
    when(smbRepository.listFiles(any(SmbConnection.class), eq("parent-path")))
        .thenReturn(parentFiles);

    try (MockedStatic<IntelligentCacheManager> mockedStatic =
        mockStatic(IntelligentCacheManager.class)) {
      // Ensure the mock always returns our cacheManager instance without checking initialization
      mockedStatic.when(IntelligentCacheManager::getInstance).thenReturn(cacheManager);

      // Mock the behavior of our cache manager
      when(cacheManager.getCachedFileList(any(SmbConnection.class), eq("parent-path")))
          .thenReturn(null);

      // Important: Update the mock to return "parent-path" after setCurrentPath is called
      // This is crucial because the loadFiles method uses getCurrentPathString to determine the
      // path
      doAnswer(
              invocation -> {
                // After setCurrentPath("parent-path") is called, getCurrentPathString should return
                // "parent-path"
                when(state.getCurrentPathString()).thenReturn("parent-path");
                return null; // setCurrentPath returns void
              })
          .when(state)
          .setCurrentPath(eq("parent-path"));

      // Act
      boolean result = viewModel.navigateUp();

      // No need to wait for background tasks since we're using a direct executor

      // Assert
      assertTrue(result);
      verify(state).hasParentDirectory();
      verify(state).popPath();
      verify(state).setCurrentPath(eq("parent-path"));
      verify(state).setLoading(true);
      verify(smbRepository).listFiles(eq(testConnection), eq("parent-path"));
      verify(state).setFiles(eq(parentFiles));
      verify(state).setLoading(false);
    }
  }

  @Test
  public void testNavigateUp_alreadyAtRoot() {
    // Arrange
    when(state.hasParentDirectory()).thenReturn(false);

    // Act
    boolean result = viewModel.navigateUp();

    // Assert
    assertFalse(result);
    verify(state).hasParentDirectory();
  }

  @Test
  public void testSetSortOption() throws Exception {
    // Arrange
    try (MockedStatic<IntelligentCacheManager> mockedStatic =
        mockStatic(IntelligentCacheManager.class)) {
      // Ensure the mock always returns our cacheManager instance without checking initialization
      mockedStatic.when(IntelligentCacheManager::getInstance).thenReturn(cacheManager);

      // Act
      viewModel.setSortOption(FileSortOption.DATE);

      // Assert
      verify(state).setSortOption(eq(FileSortOption.DATE));
      // No invalidateConnection check here as we optimized it away
    }
  }

  @Test
  public void testSetDirectoriesFirst() throws Exception {
    // Arrange
    try (MockedStatic<IntelligentCacheManager> mockedStatic =
        mockStatic(IntelligentCacheManager.class)) {
      // Ensure the mock always returns our cacheManager instance without checking initialization
      mockedStatic.when(IntelligentCacheManager::getInstance).thenReturn(cacheManager);

      // Act
      viewModel.setDirectoriesFirst(false);

      // Assert
      verify(state).setDirectoriesFirst(eq(false));
      // No invalidateConnection check here as we optimized it away
    }
  }

  @Test
  public void testSortFiles() {
    // Arrange
    List<SmbFileItem> unsortedFiles =
        new ArrayList<>(
            Arrays.asList(
                createTestFile("c.txt", false),
                createTestFile("a.txt", false),
                createTestFile("folder2", true),
                createTestFile("b.txt", false),
                createTestFile("folder1", true)));

    when(state.getCurrentSortOption()).thenReturn(FileSortOption.NAME);
    when(state.isDirectoriesFirst()).thenReturn(true);

    // Act
    viewModel.sortFiles(unsortedFiles);

    // Assert
    assertEquals("folder1", unsortedFiles.get(0).getName());
    assertEquals("folder2", unsortedFiles.get(1).getName());
    assertEquals("a.txt", unsortedFiles.get(2).getName());
    assertEquals("b.txt", unsortedFiles.get(3).getName());
    assertEquals("c.txt", unsortedFiles.get(4).getName());
  }

  private static SmbFileItem item(String name, boolean isDirectory, long lastModified) {
    SmbFileItem.Type type = isDirectory ? SmbFileItem.Type.DIRECTORY : SmbFileItem.Type.FILE;
    return new SmbFileItem(name, name, type, isDirectory ? 0 : 1024, new Date(lastModified));
  }

  private static List<String> names(List<SmbFileItem> files) {
    List<String> names = new ArrayList<>();
    for (SmbFileItem file : files) names.add(file.getName());
    return names;
  }

  @Test
  public void sortByDate_newestFirst() {
    List<SmbFileItem> files =
        new ArrayList<>(
            Arrays.asList(
                item("old.jpg", false, 1000),
                item("newest.jpg", false, 5000),
                item("middle.jpg", false, 3000)));
    when(state.getCurrentSortOption()).thenReturn(FileSortOption.DATE);
    when(state.isDirectoriesFirst()).thenReturn(true);

    when(state.getCurrentSortDirection()).thenReturn(SortDirection.DESCENDING);

    viewModel.sortFiles(files);

    assertEquals(Arrays.asList("newest.jpg", "middle.jpg", "old.jpg"), names(files));
  }

  @Test
  public void sortByDate_identicalTimestampsSortedByName() {
    // Photos copied in one go often share the same timestamp
    List<SmbFileItem> files =
        new ArrayList<>(
            Arrays.asList(
                item("IMG_0003.jpg", false, 2000),
                item("img_0001.jpg", false, 2000),
                item("IMG_0002.jpg", false, 2000),
                item("newer.jpg", false, 3000)));
    when(state.getCurrentSortOption()).thenReturn(FileSortOption.DATE);
    when(state.isDirectoriesFirst()).thenReturn(true);

    when(state.getCurrentSortDirection()).thenReturn(SortDirection.DESCENDING);

    viewModel.sortFiles(files);

    assertEquals(
        Arrays.asList("newer.jpg", "img_0001.jpg", "IMG_0002.jpg", "IMG_0003.jpg"), names(files));
  }

  @Test
  public void sortByDate_isIndependentOfTheInputOrder() {
    List<SmbFileItem> files =
        new ArrayList<>(
            Arrays.asList(
                item("b.jpg", false, 2000), item("a.jpg", false, 2000), item("c.jpg", false, 2000)));
    List<SmbFileItem> reversed = new ArrayList<>(files);
    java.util.Collections.reverse(reversed);
    when(state.getCurrentSortOption()).thenReturn(FileSortOption.DATE);
    when(state.isDirectoriesFirst()).thenReturn(true);

    when(state.getCurrentSortDirection()).thenReturn(SortDirection.DESCENDING);

    viewModel.sortFiles(files);
    viewModel.sortFiles(reversed);

    assertEquals(names(files), names(reversed));
  }

  @Test
  public void sortByDate_directoriesFirst() {
    List<SmbFileItem> files =
        new ArrayList<>(
            Arrays.asList(
                item("new.jpg", false, 9000),
                item("oldFolder", true, 1000),
                item("old.jpg", false, 2000),
                item("newFolder", true, 8000)));
    when(state.getCurrentSortOption()).thenReturn(FileSortOption.DATE);
    when(state.isDirectoriesFirst()).thenReturn(true);

    when(state.getCurrentSortDirection()).thenReturn(SortDirection.DESCENDING);

    viewModel.sortFiles(files);

    assertEquals(Arrays.asList("newFolder", "oldFolder", "new.jpg", "old.jpg"), names(files));
  }

  @Test
  public void sortByDate_directoriesMixedIn() {
    List<SmbFileItem> files =
        new ArrayList<>(
            Arrays.asList(
                item("new.jpg", false, 9000),
                item("oldFolder", true, 1000),
                item("old.jpg", false, 2000),
                item("newFolder", true, 8000)));
    when(state.getCurrentSortOption()).thenReturn(FileSortOption.DATE);
    when(state.isDirectoriesFirst()).thenReturn(false);

    when(state.getCurrentSortDirection()).thenReturn(SortDirection.DESCENDING);

    viewModel.sortFiles(files);

    assertEquals(Arrays.asList("new.jpg", "newFolder", "old.jpg", "oldFolder"), names(files));
  }

  @Test
  public void sortBySize_equalSizesSortedByName() {
    List<SmbFileItem> files =
        new ArrayList<>(
            Arrays.asList(
                item("c.jpg", false, 1000), item("a.jpg", false, 3000), item("b.jpg", false, 2000)));
    when(state.getCurrentSortOption()).thenReturn(FileSortOption.SIZE);
    when(state.isDirectoriesFirst()).thenReturn(true);

    when(state.getCurrentSortDirection()).thenReturn(SortDirection.DESCENDING);

    viewModel.sortFiles(files);

    assertEquals(Arrays.asList("a.jpg", "b.jpg", "c.jpg"), names(files));
  }

  /** Sorts the given files with the given options and returns their names in order. */
  private List<String> sorted(
      FileSortOption option,
      SortDirection direction,
      boolean directoriesFirst,
      SmbFileItem... files) {
    when(state.getCurrentSortOption()).thenReturn(option);
    when(state.getCurrentSortDirection()).thenReturn(direction);
    when(state.isDirectoriesFirst()).thenReturn(directoriesFirst);
    List<SmbFileItem> list = new ArrayList<>(Arrays.asList(files));
    viewModel.sortFiles(list);
    return names(list);
  }

  @Test
  public void sortByName_bothDirections() {
    SmbFileItem[] files = {item("b.txt", false, 1), item("C.txt", false, 1), item("a.txt", false, 1)};
    assertEquals(
        Arrays.asList("a.txt", "b.txt", "C.txt"),
        sorted(FileSortOption.NAME, SortDirection.ASCENDING, true, files));
    assertEquals(
        Arrays.asList("C.txt", "b.txt", "a.txt"),
        sorted(FileSortOption.NAME, SortDirection.DESCENDING, true, files));
  }

  @Test
  public void sortByDate_bothDirections() {
    SmbFileItem[] files = {
      item("middle.jpg", false, 2000), item("newest.jpg", false, 3000), item("oldest.jpg", false, 1000)
    };
    assertEquals(
        Arrays.asList("oldest.jpg", "middle.jpg", "newest.jpg"),
        sorted(FileSortOption.DATE, SortDirection.ASCENDING, true, files));
    assertEquals(
        Arrays.asList("newest.jpg", "middle.jpg", "oldest.jpg"),
        sorted(FileSortOption.DATE, SortDirection.DESCENDING, true, files));
  }

  @Test
  public void sortBySize_bothDirections() {
    SmbFileItem[] files = {
      new SmbFileItem("medium", "medium", SmbFileItem.Type.FILE, 200, new Date(1)),
      new SmbFileItem("large", "large", SmbFileItem.Type.FILE, 300, new Date(1)),
      new SmbFileItem("small", "small", SmbFileItem.Type.FILE, 100, new Date(1))
    };
    assertEquals(
        Arrays.asList("small", "medium", "large"),
        sorted(FileSortOption.SIZE, SortDirection.ASCENDING, true, files));
    assertEquals(
        Arrays.asList("large", "medium", "small"),
        sorted(FileSortOption.SIZE, SortDirection.DESCENDING, true, files));
  }

  @Test
  public void directoriesFirst_isKeptInBothDirections() {
    SmbFileItem[] files = {
      item("b.txt", false, 1), item("zFolder", true, 1), item("a.txt", false, 1), item("aFolder", true, 1)
    };
    assertEquals(
        Arrays.asList("aFolder", "zFolder", "a.txt", "b.txt"),
        sorted(FileSortOption.NAME, SortDirection.ASCENDING, true, files));
    assertEquals(
        Arrays.asList("zFolder", "aFolder", "b.txt", "a.txt"),
        sorted(FileSortOption.NAME, SortDirection.DESCENDING, true, files));
  }

  @Test
  public void equalValues_areOrderedByNameInBothDirections() {
    SmbFileItem[] files = {item("c.jpg", false, 1000), item("a.jpg", false, 1000), item("b.jpg", false, 1000)};
    assertEquals(
        Arrays.asList("a.jpg", "b.jpg", "c.jpg"),
        sorted(FileSortOption.DATE, SortDirection.ASCENDING, true, files));
    assertEquals(
        Arrays.asList("a.jpg", "b.jpg", "c.jpg"),
        sorted(FileSortOption.DATE, SortDirection.DESCENDING, true, files));
  }

  @Test
  public void filesWithoutDate_comeLastInBothDirections() {
    SmbFileItem undated = new SmbFileItem("undated.jpg", "undated.jpg", SmbFileItem.Type.FILE, 1, null);
    SmbFileItem[] files = {undated, item("new.jpg", false, 2000), item("old.jpg", false, 1000)};
    assertEquals(
        Arrays.asList("old.jpg", "new.jpg", "undated.jpg"),
        sorted(FileSortOption.DATE, SortDirection.ASCENDING, true, files));
    assertEquals(
        Arrays.asList("new.jpg", "old.jpg", "undated.jpg"),
        sorted(FileSortOption.DATE, SortDirection.DESCENDING, true, files));
  }

  @Test
  public void sortBySizeWithoutDirectoriesFirst_keepsDirectoriesBeforeFiles() {
    SmbFileItem[] files = {
      new SmbFileItem("big", "big", SmbFileItem.Type.FILE, 500, new Date(1)),
      item("bFolder", true, 1),
      new SmbFileItem("tiny", "tiny", SmbFileItem.Type.FILE, 5, new Date(1)),
      item("aFolder", true, 1)
    };
    assertEquals(
        Arrays.asList("aFolder", "bFolder", "tiny", "big"),
        sorted(FileSortOption.SIZE, SortDirection.ASCENDING, false, files));
    assertEquals(
        Arrays.asList("aFolder", "bFolder", "big", "tiny"),
        sorted(FileSortOption.SIZE, SortDirection.DESCENDING, false, files));
  }

  /** Helper method to create a test file. */
  private SmbFileItem createTestFile(String name, boolean isDirectory) {
    String path = name;
    SmbFileItem.Type type = isDirectory ? SmbFileItem.Type.DIRECTORY : SmbFileItem.Type.FILE;
    long size = isDirectory ? 0 : 1024; // Default size for files
    Date lastModified = new Date(); // Current date

    return new SmbFileItem(name, path, type, size, lastModified);
  }

  /**
   * A direct executor service that runs tasks immediately on the same thread.
   */
  private static class DirectExecutorService implements ExecutorService {
    @Override public void shutdown() {}
    @Override public List<Runnable> shutdownNow() { return new ArrayList<>(); }
    @Override public boolean isShutdown() { return false; }
    @Override public boolean isTerminated() { return false; }
    @Override public boolean awaitTermination(long timeout, TimeUnit unit) { return true; }
    @Override public <T> Future<T> submit(Callable<T> task) { throw new UnsupportedOperationException(); }
    @Override public <T> Future<T> submit(Runnable task, T result) { throw new UnsupportedOperationException(); }
    @Override public Future<?> submit(Runnable task) { task.run(); return null; }
    @Override public <T> List<Future<T>> invokeAll(Collection<? extends Callable<T>> tasks) { throw new UnsupportedOperationException(); }
    @Override public <T> List<Future<T>> invokeAll(Collection<? extends Callable<T>> tasks, long timeout, TimeUnit unit) { throw new UnsupportedOperationException(); }
    @Override public <T> T invokeAny(Collection<? extends Callable<T>> tasks) { throw new UnsupportedOperationException(); }
    @Override public <T> T invokeAny(Collection<? extends Callable<T>> tasks, long timeout, TimeUnit unit) { throw new UnsupportedOperationException(); }
    @Override public void execute(Runnable command) { command.run(); }
  }

  /**
   * A direct scheduled executor service that runs scheduled tasks immediately on the same thread.
   */
  private static class DirectScheduledExecutorService extends DirectExecutorService implements ScheduledExecutorService {
    @Override
    public ScheduledFuture<?> schedule(Runnable command, long delay, TimeUnit unit) {
      command.run();
      return new ImmediateScheduledFuture<>();
    }

    @Override public <V> ScheduledFuture<V> schedule(Callable<V> callable, long delay, TimeUnit unit) { throw new UnsupportedOperationException(); }
    @Override public ScheduledFuture<?> scheduleAtFixedRate(Runnable command, long initialDelay, long period, TimeUnit unit) { throw new UnsupportedOperationException(); }
    @Override public ScheduledFuture<?> scheduleWithFixedDelay(Runnable command, long initialDelay, long delay, TimeUnit unit) { throw new UnsupportedOperationException(); }
  }

  private static class ImmediateScheduledFuture<V> implements ScheduledFuture<V> {
    @Override public long getDelay(TimeUnit unit) { return 0; }
    @Override public int compareTo(Delayed o) { return 0; }
    @Override public boolean cancel(boolean mayInterruptIfRunning) { return false; }
    @Override public boolean isCancelled() { return false; }
    @Override public boolean isDone() { return true; }
    @Override public V get() { return null; }
    @Override public V get(long timeout, TimeUnit unit) { return null; }
  }
}
