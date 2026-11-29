package ca.searchlab;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

final class Json {
  static final ObjectMapper MAPPER =
      new ObjectMapper()
          .enable(SerializationFeature.INDENT_OUTPUT)
          .enable(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
          .enable(com.fasterxml.jackson.core.JsonParser.Feature.STRICT_DUPLICATE_DETECTION);

  static JsonNode read(Path path) throws IOException {
    return MAPPER.readTree(Files.readAllBytes(path));
  }

  static byte[] bytes(Object value) throws IOException {
    // Jackson's default pretty-printer follows the host newline. Retained hashes
    // must survive Windows/Linux checkouts with .gitattributes eol=lf.
    byte[] json =
        MAPPER
            .writeValueAsString(value)
            .replace("\r\n", "\n")
            .getBytes(java.nio.charset.StandardCharsets.UTF_8);
    byte[] result = java.util.Arrays.copyOf(json, json.length + 1);
    result[json.length] = '\n';
    return result;
  }

  static void write(Path path, Object value) throws IOException {
    Files.createDirectories(path.toAbsolutePath().getParent());
    Files.write(path, bytes(value));
  }

  static void atomicWrite(Path path, Object value) throws IOException {
    Path temp =
        path.resolveSibling(path.getFileName() + "." + java.util.UUID.randomUUID() + ".tmp");
    Files.write(temp, bytes(value), StandardOpenOption.CREATE_NEW);
    try (FileChannel channel = FileChannel.open(temp, StandardOpenOption.WRITE)) {
      channel.force(true);
    }
    // Fail rather than silently weakening the same-filesystem atomic publication contract.
    Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
  }

  static String sha(byte[] bytes) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch (NoSuchAlgorithmException e) {
      throw new AssertionError(e);
    }
  }

  static String sha(Path path) throws IOException {
    return sha(Files.readAllBytes(path));
  }

  static Path contained(Path root, String relative) {
    Path path = root.resolve(relative).normalize();
    if (Path.of(relative).isAbsolute() || !path.startsWith(root.normalize())) {
      throw new IllegalArgumentException("Path escapes root");
    }
    return path;
  }
}
