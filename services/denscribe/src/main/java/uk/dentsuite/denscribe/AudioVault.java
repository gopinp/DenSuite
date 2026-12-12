package uk.dentsuite.denscribe;

import jakarta.enterprise.context.ApplicationScoped;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.Optional;

/**
 * Stores appointment audio encrypted with AES-256-GCM. Each file is bound to its recording id,
 * so a file cannot be swapped onto another recording.
 */
@ApplicationScoped
public class AudioVault {
    private static final Logger LOG = Logger.getLogger(AudioVault.class);
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;

    @ConfigProperty(name = "denscribe.audio.directory")
    String directory;

    @ConfigProperty(name = "denscribe.audio.key")
    Optional<String> encodedKey;

    private final SecureRandom random = new SecureRandom();

    public Path store(String recordingId, byte[] audio) {
        byte[] key = key();
        try {
            byte[] iv = new byte[IV_BYTES];
            random.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(TAG_BITS, iv));
            cipher.updateAAD(recordingId.getBytes(StandardCharsets.UTF_8));
            byte[] sealed = cipher.doFinal(audio);

            Path dir = Path.of(directory);
            Files.createDirectories(dir);
            Path file = dir.resolve(recordingId + ".audio");
            Files.write(file, concat(iv, sealed), StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING,
                    StandardOpenOption.WRITE);
            if (FileSystems.getDefault().supportedFileAttributeViews().contains("posix")) {
                Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
            }
            return file;
        } catch (GeneralSecurityException | IOException exception) {
            throw new ScribeException("The recording could not be stored. Try again.", exception);
        }
    }

    public byte[] read(String recordingId, String path) {
        byte[] key = key();
        try {
            byte[] stored = Files.readAllBytes(Path.of(path));
            if (stored.length <= IV_BYTES) {
                throw new ScribeException("The stored recording is damaged. Record the appointment again.");
            }
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"),
                    new GCMParameterSpec(TAG_BITS, Arrays.copyOfRange(stored, 0, IV_BYTES)));
            cipher.updateAAD(recordingId.getBytes(StandardCharsets.UTF_8));
            return cipher.doFinal(stored, IV_BYTES, stored.length - IV_BYTES);
        } catch (GeneralSecurityException exception) {
            throw new ScribeException("The stored recording could not be decrypted.", exception);
        } catch (IOException exception) {
            throw new ScribeException("The stored recording is no longer available. Record the appointment again.",
                    exception);
        }
    }

    public void delete(String path) {
        if (path == null || path.isBlank()) {
            return;
        }
        try {
            Files.deleteIfExists(Path.of(path));
        } catch (IOException exception) {
            LOG.errorf(exception, "Could not delete stored audio at %s.", path);
        }
    }

    private byte[] key() {
        String value = encodedKey.map(String::trim).orElse("");
        if (value.isEmpty()) {
            throw new ScribeException("Den Scribe is not configured: DENSCRIBE_AUDIO_KEY is missing.");
        }
        byte[] key;
        try {
            key = Base64.getDecoder().decode(value);
        } catch (IllegalArgumentException exception) {
            throw new ScribeException("Den Scribe is not configured: DENSCRIBE_AUDIO_KEY is not valid base64.");
        }
        if (key.length != 32) {
            throw new ScribeException("Den Scribe is not configured: DENSCRIBE_AUDIO_KEY must be 32 bytes.");
        }
        return key;
    }

    private static byte[] concat(byte[] first, byte[] second) {
        byte[] result = Arrays.copyOf(first, first.length + second.length);
        System.arraycopy(second, 0, result, first.length, second.length);
        return result;
    }
}
