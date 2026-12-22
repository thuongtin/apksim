package com.android.i18n.timezone.internal;

import android.system.ErrnoException;
import android.system.OsConstants;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;

/**
 * apksim's copy of the framework's MemoryMappedFile (ahead of it on the class path): the framework's maps with Os.mmap,
 * which answers 0 here, and reads with the natives of {@code Memory}, which are not there. This one maps the file as a
 * ByteBuffer, read by the framework's own {@link ByteBufferIterator}.
 */
public final class MemoryMappedFile implements AutoCloseable {
  private ByteBuffer data;  // null once closed: the JDK unmaps it when nothing holds it

  private MemoryMappedFile(ByteBuffer data) {
    this.data = data;
  }

  public static MemoryMappedFile mmapRO(String path) throws ErrnoException {
    try (FileChannel file = FileChannel.open(Path.of(path))) {
      return new MemoryMappedFile(file.map(FileChannel.MapMode.READ_ONLY, 0, file.size()));
    } catch (NoSuchFileException e) {
      throw new ErrnoException("open", OsConstants.ENOENT, e);
    } catch (IOException e) {
      throw new ErrnoException("mmap", OsConstants.EIO, e);
    }
  }

  public void close() throws ErrnoException {
    data = null;
  }

  public boolean isClosed() {
    return data == null;
  }

  public BufferIterator bigEndianIterator() {
    return iterator(ByteOrder.BIG_ENDIAN);
  }

  public BufferIterator littleEndianIterator() {
    return iterator(ByteOrder.LITTLE_ENDIAN);
  }

  /** On a view of its own: the iterator's place is the buffer's position. */
  private BufferIterator iterator(ByteOrder order) {
    checkNotClosed();
    return new ByteBufferIterator(data.duplicate().order(order));
  }

  void checkNotClosed() {
    if (data == null) throw new IllegalStateException("MemoryMappedFile is closed");
  }

  public int size() {
    checkNotClosed();
    return data.capacity();
  }
}
