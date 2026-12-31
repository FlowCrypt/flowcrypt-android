/*
 * © 2016-present FlowCrypt a.s. Limitations apply. Contact human@flowcrypt.com
 */

package com.flowcrypt.email.providers;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.provider.OpenableColumns;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.OutputStream;

/**
 * Imitates a malicious app that shares attachments with FlowCrypt. The last path segment of a URI
 * selects the behavior.
 * <p>
 * It runs in the process of the test APK, which doesn't contain the Kotlin runtime. That's why it is
 * written in Java and uses only the Android framework.
 */
public class MaliciousAttachmentsProvider extends ContentProvider {
  public static final String AUTHORITY = "com.flowcrypt.email.test.malicious.attachments";
  /**
   * Reports a size that becomes negative when it is narrowed to an int.
   */
  public static final String OVERFLOWED_SIZE = "overflowed_size.bin";
  /**
   * Reports 1 byte, but sends data until the reader closes the stream.
   */
  public static final String ENDLESS_DATA = "endless_data.bin";
  /**
   * Opens a stream, but never writes to it and never closes it.
   */
  public static final String BLOCKED_READ = "blocked_read.bin";
  /**
   * Doesn't answer a query for a long time.
   */
  public static final String BLOCKED_QUERY = "blocked_query.bin";
  /**
   * Rejects the access, as if the URI wasn't granted.
   */
  public static final String ACCESS_DENIED = "access_denied.bin";

  private static final long BLOCKED_QUERY_DURATION_MS = 30_000;

  // keeps the write side open, otherwise the garbage collector would end the stream
  private static ParcelFileDescriptor blockedWriteSide;

  public static Uri uriFor(String behavior) {
    return new Uri.Builder().scheme("content").authority(AUTHORITY).appendPath(behavior).build();
  }

  @Override
  public boolean onCreate() {
    return true;
  }

  @Override
  public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs,
                      String sortOrder) {
    String behavior = uri.getLastPathSegment();
    if (ACCESS_DENIED.equals(behavior)) {
      throw new SecurityException("Permission Denial");
    }

    if (BLOCKED_QUERY.equals(behavior)) {
      SystemClock.sleep(BLOCKED_QUERY_DURATION_MS);
    }

    long size = OVERFLOWED_SIZE.equals(behavior) ? Integer.MAX_VALUE + 1L : 1L;
    MatrixCursor cursor =
        new MatrixCursor(new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE});
    cursor.addRow(new Object[]{behavior, size});
    return cursor;
  }

  @Override
  public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
    try {
      ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
      if (BLOCKED_READ.equals(uri.getLastPathSegment())) {
        blockedWriteSide = pipe[1];
      } else {
        new Thread(() -> writeUntilClosed(pipe[1])).start();
      }
      return pipe[0];
    } catch (IOException e) {
      throw new FileNotFoundException(e.getMessage());
    }
  }

  @Override
  public String getType(Uri uri) {
    return "application/octet-stream";
  }

  @Override
  public Uri insert(Uri uri, ContentValues values) {
    return null;
  }

  @Override
  public int delete(Uri uri, String selection, String[] selectionArgs) {
    return 0;
  }

  @Override
  public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
    return 0;
  }

  private static void writeUntilClosed(ParcelFileDescriptor writeSide) {
    byte[] buffer = new byte[64 * 1024];
    try (OutputStream output = new ParcelFileDescriptor.AutoCloseOutputStream(writeSide)) {
      while (true) {
        output.write(buffer);
      }
    } catch (IOException e) {
      // the reader has closed the stream
    }
  }
}
