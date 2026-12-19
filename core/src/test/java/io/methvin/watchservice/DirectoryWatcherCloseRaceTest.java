package io.methvin.watchservice;

import static org.junit.Assert.*;

import io.methvin.watcher.DirectoryWatcher;
import java.io.IOException;
import java.nio.file.ClosedWatchServiceException;
import java.nio.file.FileSystems;
import java.nio.file.Path;
import java.nio.file.WatchKey;
import java.nio.file.WatchService;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class DirectoryWatcherCloseRaceTest {

  @Rule public TemporaryFolder temporaryFolder = new TemporaryFolder();

  @Test
  public void closeMarksWatcherClosedBeforeClosingWatchService() throws Exception {
    FakeWatchService watchService = new FakeWatchService();
    DirectoryWatcher watcher = watcher(watchService);
    watchService.onClose =
        () ->
            assertTrue(
                "watcher must be marked closed before closing the watch service",
                watcher.isClosed());

    watcher.close();

    assertTrue("watch service close callback did not run", watchService.onCloseRan);
  }

  @Test
  public void registrationAfterCloseDoesNotLeakClosedWatchServiceException() throws Exception {
    WatchService watchService = FileSystems.getDefault().newWatchService();
    DirectoryWatcher watcher = watcher(watchService);

    watcher.close();
    CompletableFuture<Void> watchFuture = watcher.watchAsync();

    Throwable failure = null;
    try {
      watchFuture.get(5, TimeUnit.SECONDS);
    } catch (ExecutionException e) {
      failure = e.getCause();
    }

    assertNotNull("watchAsync on a closed watcher should fail", failure);
    assertFalse(
        "registration race leaked ClosedWatchServiceException",
        hasCause(failure, ClosedWatchServiceException.class));
    assertTrue(
        "watchAsync on a closed watcher should report IllegalStateException",
        hasCause(failure, IllegalStateException.class));
  }

  private DirectoryWatcher watcher(WatchService watchService) throws IOException {
    return DirectoryWatcher.builder()
        .path(temporaryFolder.getRoot().toPath())
        .watchService(watchService)
        .listener(event -> {})
        .build();
  }

  private static boolean hasCause(Throwable throwable, Class<? extends Throwable> type) {
    for (Throwable current = throwable; current != null; current = current.getCause()) {
      if (type.isInstance(current)) {
        return true;
      }
    }
    return false;
  }

  private static final class FakeWatchService implements WatchService {
    private volatile boolean closed;
    private volatile Runnable onClose;
    private volatile boolean onCloseRan;

    @Override
    public WatchKey poll() {
      if (closed) {
        throw new ClosedWatchServiceException();
      }
      return null;
    }

    @Override
    public WatchKey poll(long timeout, TimeUnit unit) {
      if (closed) {
        throw new ClosedWatchServiceException();
      }
      return null;
    }

    @Override
    public WatchKey take() {
      if (closed) {
        throw new ClosedWatchServiceException();
      }
      return null;
    }

    @Override
    public void close() {
      closed = true;
      try {
        Runnable callback = onClose;
        if (callback != null) {
          callback.run();
        }
      } finally {
        onCloseRan = true;
      }
    }
  }
}
