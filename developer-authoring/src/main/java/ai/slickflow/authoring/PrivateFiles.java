package ai.slickflow.authoring;

import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Set;

/** Workstation bootstrap custody, never exported to child processes. */
public class PrivateFiles {
    public String read(Path file) {
        try {
            verifyParent(file.getParent());
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
                    || !Files.getOwner(file).equals(Files.getOwner(Path.of(System.getProperty("user.home"))))
                    || !Files.getPosixFilePermissions(file).equals(PosixFilePermissions.fromString("rw-------"))
                    || Files.size(file) > 16_384) throw new IllegalStateException();
            return Files.readString(file).strip();
        } catch (Exception error) {
            throw new IllegalStateException("Bootstrap file must be an owned, nonsymlink 0600 file in a private directory.");
        }
    }

    public void verifyParent(Path directory) throws Exception {
        if (!directory.isAbsolute() || !directory.toRealPath().equals(directory)
                || !Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)
                || !Files.getOwner(directory).equals(Files.getOwner(Path.of(System.getProperty("user.home"))))
                || !Files.getPosixFilePermissions(directory).equals(PosixFilePermissions.fromString("rwx------"))) {
            throw new IllegalStateException("Private directory must be owned, nonsymlink and 0700.");
        }
    }

    public void write(Path file, String value) throws Exception {
        verifyParent(file.getParent());
        Files.createFile(file, PosixFilePermissions.asFileAttribute(Set.of(
                PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE)));
        Files.writeString(file, value);
    }
}
