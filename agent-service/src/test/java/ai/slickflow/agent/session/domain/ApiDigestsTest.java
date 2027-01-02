package ai.slickflow.agent.session.domain;

import ai.slickflow.agent.session.domain.ApiFailure.Code;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

class ApiDigestsTest {
    @Test
    void canonicalSubmissionDigestIgnoresMapIterationOrderButPinsVersionProfileAndSession() {
        // Arrange
        UUID session = UUID.randomUUID();
        UUID profile = UUID.randomUUID();
        var firstOrder = new LinkedHashMap<String, String>();
        firstOrder.put("a", "bc"); firstOrder.put("ab", "c");
        var secondOrder = new LinkedHashMap<String, String>();
        secondOrder.put("ab", "c"); secondOrder.put("a", "bc");
        // Act
        String first = ApiDigests.submit(session, profile, firstOrder, 0);
        String reordered = ApiDigests.submit(session, profile, secondOrder, 0);
        String changedVersion = ApiDigests.submit(session, profile, firstOrder, 1);
        String changedProfile = ApiDigests.submit(session, UUID.randomUUID(), firstOrder, 0);
        String changedSession = ApiDigests.submit(UUID.randomUUID(), profile, firstOrder, 0);
        String framedDifferent = ApiDigests.submit(session, profile, Map.of("ab", "c", "abc", ""), 0);
        // Assert
        assertThat(first).matches("[a-f0-9]{64}").isEqualTo(reordered);
        assertThat(first).isNotEqualTo(changedVersion).isNotEqualTo(changedProfile).isNotEqualTo(changedSession).isNotEqualTo(framedDifferent);
    }

    @Test
    void createDigestPinsExactProjectAndTitleWithoutAcceptingCallerDigests() {
        // Arrange
        UUID project = UUID.randomUUID();
        // Act
        String original = ApiDigests.create(project, "fixture");
        String replay = ApiDigests.create(project, "fixture");
        String changedTitle = ApiDigests.create(project, "fixture ");
        String changedProject = ApiDigests.create(UUID.randomUUID(), "fixture");
        // Assert
        assertThat(original).isEqualTo(replay).isNotEqualTo(changedTitle).isNotEqualTo(changedProject);
    }

    @Test
    void inputSnapshotIsBoundedAndImmutableBeforeDigesting() {
        // Arrange
        var input = new HashMap<>(Map.of("text", "fixture"));
        // Act
        var snapshot = ApiDigests.input(input);
        input.put("text", "changed");
        Throwable oversized = catchThrowable(() -> ApiDigests.input(Map.of("text", "x".repeat(16385))));
        Throwable nul = catchThrowable(() -> ApiDigests.input(Map.of("text", "\0")));
        Throwable missing = catchThrowable(() -> ApiDigests.input(null));
        Throwable malformedUnicode = catchThrowable(() -> ApiDigests.create(UUID.randomUUID(), String.valueOf((char) 0xD800)));
        // Assert
        assertThat(snapshot).containsEntry("text", "fixture");
        assertThat(((ApiFailure) oversized).code()).isEqualTo(Code.INVALID_REQUEST);
        assertThat(((ApiFailure) nul).code()).isEqualTo(Code.INVALID_REQUEST);
        assertThat(((ApiFailure) missing).code()).isEqualTo(Code.INVALID_REQUEST);
        assertThat(((ApiFailure) malformedUnicode).code()).isEqualTo(Code.INVALID_REQUEST);
    }
}
