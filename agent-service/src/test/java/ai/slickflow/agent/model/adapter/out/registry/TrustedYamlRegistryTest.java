package ai.slickflow.agent.model.adapter.out.registry;

import ai.slickflow.agent.model.domain.ModelDigests;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

class TrustedYamlRegistryTest {
    @TempDir Path directory;

    @Test
    void exactSharedFixtureLoadsImmutableProfilesButDoesNotQualifyLiveInference() throws Exception {
        // Arrange
        Path fixture = sharedFixture();
        // Act
        var registry = new TrustedYamlRegistry(fixture, false);
        var profiles = registry.profiles();
        var deployment = registry.find(profiles.getFirst().id());
        var endpoints = registry.endpoints();
        Throwable endpointMutation = catchThrowable(() -> endpoints.put("other", URI.create("https://127.0.0.1")));
        Throwable profileMutation = catchThrowable(profiles::clear);
        // Assert
        assertThat(profiles).singleElement().satisfies(profile -> {
            assertThat(profile.key()).isEqualTo("fixture");
            assertThat(profile.identity().servedModel()).isEqualTo("fixture-model");
        });
        assertThat(deployment).isEmpty();
        assertThat(endpoints).containsEntry("fixture", URI.create("https://127.0.0.1:8443"));
        assertThat(endpointMutation).isInstanceOf(UnsupportedOperationException.class);
        assertThat(profileMutation).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void rejectsDuplicateUnknownTaggedAliasedAndCoercedConfigurationWithoutLeakingSource() throws Exception {
        // Arrange
        String valid = Files.readString(sharedFixture());
        var malformed = List.of(
                valid + "unknownField: fixture-value\n",
                valid.replace("    key: fixture", "    key: fixture\n    key: duplicate"),
                valid.replace("    revision: 1", "    revision: 1.0"),
                valid.replace("    revision: 1", "    revision: \"1\""),
                valid.replace("toolCalling: false", "toolCalling: \"false\""),
                valid.replace("secretReference: \"\"", "secretReference: literal-not-an-env-reference"),
                valid.replace("endpointAlias: fixture", "endpointAlias: https://caller.example"),
                valid.replace("openai-chat-v1", "unsupported-adapter"),
                valid.replace("      servedModel: fixture-model", "      servedModel: fixture-model\n      modelPath: /fixture/untrusted"),
                "endpoints: &endpoints {fixture: https://127.0.0.1}\nprofiles: *endpoints\ndeployments: []\n",
                "!!java.util.HashMap {}",
                valid + "profiles: []\n");
        var paths = new ArrayList<Path>();
        for (String input : malformed) paths.add(write(input));
        // Act
        var failures = paths.stream().map(path -> catchThrowable(() -> new TrustedYamlRegistry(path, false))).toList();
        // Assert
        assertThat(failures).hasSize(malformed.size()).allSatisfy(failure -> assertThat(failure)
                .isInstanceOf(IllegalArgumentException.class).hasMessage("Invalid trusted model registry").hasNoCause());
    }

    @Test
    void onlyExplicitPlaintextLiteralLoopbackIsAllowedAndPathsOrCredentialsAreNeverRoutingInputs() throws Exception {
        // Arrange
        String valid = Files.readString(sharedFixture());
        var forbidden = List.of("file:///fixture/model.gguf", "http://remote.example:8080", "https://127.0.0.1/models",
                "https://user:fixture@127.0.0.1", "https://127.0.0.1?key=fixture", "https://127.0.0.1#fragment",
                "http://localhost:8080", "https://127.0.0.1:70000", "https://127.0.0.1:0");
        Path plaintext = write(valid.replace("https://127.0.0.1:8443", "http://127.0.0.1:8443"));
        var paths = new ArrayList<Path>();
        for (String endpoint : forbidden) paths.add(write(valid.replace("https://127.0.0.1:8443", endpoint)));
        // Act
        var loopback = new TrustedYamlRegistry(plaintext, true);
        Throwable disabledPlaintext = catchThrowable(() -> new TrustedYamlRegistry(plaintext, false));
        var forbiddenFailures = paths.stream().map(path -> catchThrowable(() -> new TrustedYamlRegistry(path, true))).toList();
        // Assert
        assertThat(loopback.endpoints().get("fixture").getScheme()).isEqualTo("http");
        assertThat(disabledPlaintext).isInstanceOf(IllegalArgumentException.class);
        assertThat(forbiddenFailures).hasSize(forbidden.size()).allSatisfy(failure -> assertThat(failure)
                .isInstanceOf(IllegalArgumentException.class));
    }

    @Test
    void rejectsDuplicateRevisionIdentityAndOversizeFiles() throws Exception {
        // Arrange
        String valid = Files.readString(sharedFixture());
        String profile = valid.substring(valid.indexOf("  - id:"), valid.indexOf("deployments:"));
        Path duplicates = write(valid.replace("deployments: []", profile + "deployments: []"));
        Path oversized = write("#".repeat(1_048_577));
        // Act
        Throwable duplicateFailure = catchThrowable(() -> new TrustedYamlRegistry(duplicates, false));
        Throwable oversizedFailure = catchThrowable(() -> new TrustedYamlRegistry(oversized, false));
        // Assert
        assertThat(duplicateFailure).isInstanceOf(IllegalArgumentException.class);
        assertThat(oversizedFailure).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void deploymentAttestationMustMatchEveryPinnedProfileAndEndpointField() throws Exception {
        // Arrange
        String valid = Files.readString(sharedFixture());
        var profile = new TrustedYamlRegistry(sharedFixture(), false).profiles().getFirst();
        String identity = valid.substring(valid.indexOf("    identity:"), valid.indexOf("    limits:"));
        String capabilities = valid.substring(valid.indexOf("    capabilities:"), valid.indexOf("    secretReference:"));
        String manifest = "deployments:\n  - profileId: \"" + profile.id() + "\"\n"
                + "    fingerprint: " + profile.fingerprint() + "\n    endpointAlias: fixture\n"
                + "    endpointFingerprint: " + ModelDigests.sha256("https://127.0.0.1:8443") + "\n"
                + identity + capabilities + "    approved: false\n    evidenceReference: fixture-not-live-qualified\n";
        Path matched = write(valid.replace("deployments: []", manifest));
        Path mismatched = write(valid.replace("deployments: []", manifest.replace("    fingerprint: " + profile.fingerprint(),
                "    fingerprint: " + "c".repeat(64))));
        // Act
        var registry = new TrustedYamlRegistry(matched, false);
        var deployment = registry.find(profile.id());
        Throwable mismatch = catchThrowable(() -> new TrustedYamlRegistry(mismatched, false));
        // Assert
        assertThat(deployment).hasValueSatisfying(value -> assertThat(value.approved()).isFalse());
        assertThat(mismatch).isInstanceOf(IllegalArgumentException.class);
    }

    private Path sharedFixture() throws Exception {
        return Path.of(getClass().getResource("/model/trusted-registry-fixture.yaml").toURI());
    }
    private Path write(String contents) throws Exception {
        Path path = directory.resolve(UUID.randomUUID() + ".yaml");
        Files.writeString(path, contents);
        return path;
    }
}
