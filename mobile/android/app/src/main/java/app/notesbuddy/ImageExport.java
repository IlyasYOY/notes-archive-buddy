package app.notesbuddy;

import android.content.ContentResolver;
import android.content.Intent;
import android.graphics.BitmapFactory;
import android.net.Uri;
import java.io.*;
import java.nio.file.Files;

// Media references are immutable. Bind the picker to this file, never to a viewer position.
record ImageExport(File source, String mime, String extension) {
  static ImageExport inspect(Store store, String name) throws IOException {
    File file = store.file(name);
    // Imported photos can have a .jpg storage name regardless of their encoding.
    if (!file.isFile() || !file.canRead()) throw new IOException();
    var bounds = new BitmapFactory.Options();
    bounds.inJustDecodeBounds = true;
    BitmapFactory.decodeFile(file.getPath(), bounds);
    if (
      bounds.outWidth <= 0 || bounds.outHeight <= 0 || bounds.outMimeType == null
    ) throw new IOException();
    return switch (bounds.outMimeType) {
      case "image/jpeg" -> new ImageExport(file, "image/jpeg", "jpg");
      case "image/png" -> new ImageExport(file, "image/png", "png");
      case "image/heif", "image/heic" -> {
        try (var in = new DataInputStream(new FileInputStream(file))) {
          // Android reports image/heif for HEIC too. Read the major brand from ftyp.
          byte[] header = new byte[12];
          in.readFully(header);
          String brand = new String(header, 8, 4, java.nio.charset.StandardCharsets.US_ASCII);
          yield brand.equals("heic") || brand.equals("heix")
            ? new ImageExport(file, "image/heic", "heic")
            : new ImageExport(file, "image/heif", "heif");
        }
      }
      default -> throw new IOException();
    };
  }

  Intent request(boolean original) {
    String prefix = original ? "Notes-Original-" : "Notes-Scan-";
    return new Intent(Intent.ACTION_CREATE_DOCUMENT)
      .addCategory(Intent.CATEGORY_OPENABLE)
      .setType(mime)
      .putExtra(Intent.EXTRA_TITLE, prefix + System.currentTimeMillis() + "." + extension);
  }

  void write(ContentResolver resolver, Uri destination) throws IOException {
    if (!"content".equals(destination.getScheme())) throw new IOException();
    long size = source.length();
    if (size <= 0) throw new IOException();
    try (var out = resolver.openOutputStream(destination, "wt")) {
      if (out == null || Files.copy(source.toPath(), out) != size) throw new IOException();
    }
  }
}
