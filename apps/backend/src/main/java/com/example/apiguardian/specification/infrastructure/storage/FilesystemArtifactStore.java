package com.example.apiguardian.specification.infrastructure.storage;

import com.example.apiguardian.specification.application.ArtifactStore;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * LOCAL DEVELOPMENT ADAPTER: content-addressed artifact store on the local filesystem.
 * URIs look like {@code file-cas://ab/cd/<sha256>}. Paths are derived only from validated hex
 * hashes, never from user input, so traversal is impossible.
 */
public class FilesystemArtifactStore implements ArtifactStore {

    private static final String SCHEME = "file-cas://";
    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");

    private final Path root;

    public FilesystemArtifactStore(Path root) {
        this.root = root.toAbsolutePath().normalize();
    }

    @Override
    public String put(String sha256, byte[] content) {
        requireHash(sha256);
        Path target = pathFor(sha256);
        try {
            if (Files.exists(target)) {
                return uri(sha256);
            }
            Files.createDirectories(target.getParent());
            Path temp = Files.createTempFile(target.getParent(), sha256, ".tmp");
            Files.write(temp, content);
            try {
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            } catch (java.nio.file.FileAlreadyExistsException e) {
                Files.deleteIfExists(temp); // concurrent writer stored identical content
            }
            return uri(sha256);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to store artifact " + sha256, e);
        }
    }

    @Override
    public Optional<byte[]> get(String storageUri) {
        if (storageUri == null || !storageUri.startsWith(SCHEME)) {
            return Optional.empty();
        }
        String sha256 = storageUri.substring(storageUri.lastIndexOf('/') + 1);
        if (!SHA256.matcher(sha256).matches()) {
            return Optional.empty();
        }
        Path path = pathFor(sha256);
        try {
            return Files.exists(path) ? Optional.of(Files.readAllBytes(path)) : Optional.empty();
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to read artifact " + sha256, e);
        }
    }

    private Path pathFor(String sha256) {
        return root.resolve(sha256.substring(0, 2)).resolve(sha256.substring(2, 4)).resolve(sha256);
    }

    private static String uri(String sha256) {
        return SCHEME + sha256.substring(0, 2) + "/" + sha256.substring(2, 4) + "/" + sha256;
    }

    private static void requireHash(String sha256) {
        if (sha256 == null || !SHA256.matcher(sha256).matches()) {
            throw new IllegalArgumentException("Invalid SHA-256 hash");
        }
    }
}
