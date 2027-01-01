package ai.slickflow.agent.session.adapter.in.http;

import ai.slickflow.agent.session.domain.AgentState.Event;
import ai.slickflow.agent.session.domain.ApiFailure;
import ai.slickflow.agent.session.domain.ApiFailure.Code;
import ai.slickflow.agent.session.domain.ApiState.HistoryPage;
import ai.slickflow.agent.session.domain.HistoryGap;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.LongFunction;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.reactivestreams.Subscription;
import org.springframework.http.codec.ServerSentEvent;
import reactor.core.publisher.BaseSubscriber;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AgentHistoryControllerTest {
    @Mock LongFunction<Mono<HistoryPage>> load;
    @Mock Clock clock;

    @Test
    void aSlowSubscriberDoesNotFetchTheNextPageWhileTheCurrentPageIsUndrained() {
        // Arrange
        var received = new ArrayList<ServerSentEvent<Object>>();
        var page = new HistoryPage(List.of(event(1), event(2)), 2, true);
        var client = new BaseSubscriber<ServerSentEvent<Object>>() {
            @Override protected void hookOnSubscribe(Subscription subscription) { request(1); }
            @Override protected void hookOnNext(ServerSentEvent<Object> frame) { received.add(frame); }
        };

        // Act
        AgentHistoryController.events(page, load).subscribe(client);
        client.dispose();

        // Assert
        assertThat(received).extracting(ServerSentEvent::id).containsExactly("1");
        verifyNoInteractions(load);
    }

    @Test
    void aGapAfterStreamingStartsEndsTheStreamWithAnUnnumberedRecoveryFrame() {
        // Arrange
        var page = new HistoryPage(List.of(event(1)), 1, true);
        when(load.apply(1)).thenReturn(Mono.error(new HistoryGap(4)));

        // Act
        var frames = AgentHistoryController.events(page, load).collectList().block(Duration.ofSeconds(3));

        // Assert
        assertThat(frames).extracting(ServerSentEvent::event).containsExactly("USER_INPUT", "history-gap");
        assertThat(frames.getLast().id()).isNull();
        assertThat(frames.getLast().data()).isEqualTo(Map.of("code", "HISTORY_GAP", "recoveryAfter", 4L));
    }

    @Test
    void aFailedAuthorizationOnTheNextReadClosesAnIdleConnection() {
        // Arrange
        var page = new HistoryPage(List.of(), 0, false);
        when(load.apply(0)).thenReturn(Mono.error(new ApiFailure(Code.NOT_FOUND)));

        // Act
        var frames = AgentHistoryController.events(page, load).collectList().block(Duration.ofSeconds(3));

        // Assert
        assertThat(frames).singleElement().satisfies(frame -> {
            assertThat(frame.comment()).isEqualTo("keepalive");
            assertThat(frame.id()).isNull();
        });
    }

    @Test
    void tokenExpiryStopsDeliveryOfAnAlreadyFetchedPage() {
        // Arrange
        var start = Instant.EPOCH;
        var expires = start.plusSeconds(30);
        when(clock.instant()).thenReturn(start, start, expires);
        var page = Flux.just(event(1), event(2));

        // Act
        var delivered = AgentHistoryController.withinTokenLifetime(page, expires, clock)
                .collectList().block(Duration.ofSeconds(3));

        // Assert
        assertThat(delivered).extracting(Event::sequence).containsExactly(1L);
    }

    @Test
    void expiredTokenDoesNotSubscribeToThePreparedResponseBody() {
        // Arrange
        var expires = Instant.EPOCH;
        var ended = Clock.fixed(expires, ZoneOffset.UTC);
        var body = Flux.<Event>error(new AssertionError("Expired response must not be subscribed"));

        // Act
        var delivered = AgentHistoryController.withinTokenLifetime(body, expires, ended)
                .collectList().block(Duration.ofSeconds(3));

        // Assert
        assertThat(delivered).isEmpty();
    }

    private static Event event(long sequence) { return new Event(sequence, null, "USER_INPUT", Map.of()); }
}
