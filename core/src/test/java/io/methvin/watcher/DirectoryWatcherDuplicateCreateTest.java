package io.methvin.watcher;

import io.methvin.watcher.visitor.FileTreeVisitor;
import org.apache.commons.io.FileUtils;
import org.junit.After;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class DirectoryWatcherDuplicateCreateTest {
  private Path tmpDir;
  private DirectoryWatcher watcher;

  @Before
  public void setUp() throws IOException {
    this.tmpDir = Files.createTempDirectory(null).toRealPath();
  }

  @After
  public void tearDown() throws IOException {
    if (watcher != null) {
      watcher.close();
    }
    try {
      FileUtils.deleteDirectory(this.tmpDir.toFile());
    } catch (Exception e) {
    }
  }

  /**
   * A file created in a new directory can be reported twice: by the watch service and by the walk
   * of the new directory. The second report is a duplicate and must be skipped when the hash of the
   * file did not change, not sent as MODIFY.
   *
   * <p>The directories are registered one by one, with a watch service of the file system, only
   * where the FILE_TREE modifier is not supported, so the test only runs on Linux.
   */
  @Test
  public void testDuplicateCreateOfUnchangedFileIsSkipped() throws Exception {
    Assume.assumeTrue(System.getProperty("os.name").toLowerCase().contains("linux"));

    Path dir = tmpDir.resolve("a");
    Path file = dir.resolve("file.txt");
    Path sentinel = dir.resolve("sentinel.txt");
    AtomicBoolean fileCreated = new AtomicBoolean();
    List<String> events = new CopyOnWriteArrayList<>();
    CountDownLatch sentinelReported = new CountDownLatch(1);

    // Creates the file once the new directory is registered, and before it is walked: the watch
    // service reports the file, and the walk of the directory that follows finds it too.
    FileTreeVisitor visitor =
        (start, onDirectory, onFile) -> {
          FileTreeVisitor.DEFAULT_FILE_TREE_VISITOR.recursiveVisitFiles(start, onDirectory, onFile);
          if (start.equals(dir) && fileCreated.compareAndSet(false, true)) {
            Files.createFile(file);
          }
        };

    watcher =
        DirectoryWatcher.builder()
            .path(tmpDir)
            .watchService(tmpDir.getFileSystem().newWatchService())
            .fileTreeVisitor(visitor)
            .fileHashing(true)
            .listener(
                event -> {
                  events.add(event.eventType() + " " + tmpDir.relativize(event.path()));
                  if (event.path().equals(sentinel)) {
                    sentinelReported.countDown();
                  }
                })
            .build();
    watcher.watchAsync();

    Files.createDirectory(dir);
    long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (!fileCreated.get() && System.nanoTime() < end) {
      Thread.sleep(10);
    }
    assertTrue("The file was not created", fileCreated.get());

    // The events are handled in order, so once the sentinel is reported, a duplicate of the file
    // would have been reported too.
    Files.createFile(sentinel);
    assertTrue(sentinelReported.await(10, TimeUnit.SECONDS));

    assertEquals(
        "The duplicate CREATE of the unchanged file must be skipped, not sent as MODIFY",
        Arrays.asList("CREATE a", "CREATE a/file.txt", "CREATE a/sentinel.txt"),
        events);
  }
}
