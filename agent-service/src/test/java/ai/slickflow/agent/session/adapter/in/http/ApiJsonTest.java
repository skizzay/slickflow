package ai.slickflow.agent.session.adapter.in.http;

import ai.slickflow.agent.session.domain.ApiFailure;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

class ApiJsonTest {
    @ParameterizedTest
    @ValueSource(strings = {"{\"projectId\":\"00000000-0000-0000-0000-000000000001\",\"title\":\"x\",\"ownerSubject\":\"spoof\"}",
            "{\"projectId\":\"00000000-0000-0000-0000-000000000001\",\"title\":\"x\",\"title\":\"y\"}",
            "{\"projectId\":\"00000000-0000-0000-0000-000000000001\",\"title\":\"x\"} {}",
            "{\"projectId\":\"00000000-0000-0000-0000-000000000001\",\"title\":1}", "[]", "null"})
    void rejectsSpoofedDuplicateTrailingOrWronglyTypedCreationFields(String source) {
        // Arrange
        var json = new ApiJson(65536);
        var bytes = source.getBytes(StandardCharsets.UTF_8);

        // Act
        var failure = catchThrowable(() -> json.create(bytes));

        // Assert
        assertThat(failure).isInstanceOf(ApiFailure.class);
        assertThat(failure.getMessage()).doesNotContain(source);
    }

    @Test
    void preservesMultilineUserInputWithoutTreatingItAsControlMetadata() {
        // Arrange
        var json = new ApiJson(65536);
        var bytes = "{\"profileId\":\"00000000-0000-0000-0000-000000000183\",\"input\":{\"message\":\"line one\\nline two\"}}".getBytes(StandardCharsets.UTF_8);

        // Act
        var request = json.submit(bytes);

        // Assert
        assertThat(request.input()).containsEntry("message", "line one\nline two");
    }
}
