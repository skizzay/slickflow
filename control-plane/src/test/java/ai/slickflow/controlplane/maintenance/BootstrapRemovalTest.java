package ai.slickflow.controlplane.maintenance;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BootstrapRemovalTest {
    private static final String PRESERVATION = "sha256:" + "a".repeat(64);
    private static final String PLAN_PIN = "sha256:" + "b".repeat(64);

    private static BootstrapRemoval.Plan plan() {
        return new BootstrapRemoval.Plan(1, "slickflow", "slickflow", "flowable", 180006,
                611965511, "8.0.0.0", "bootstrap:1:fixture", "deployment-fixture",
                "resource-fixture", "c".repeat(64));
    }

    @Test
    void inspectIsReadOnlyAndReportsExactCurrentFingerprint() {
        var state = new AtomicReference<>(BootstrapRemoval.State.ORIGINAL);
        var modes = new ArrayList<Boolean>();
        var service = service(state, modes, new ArrayList<>(), null);

        assertThat(service.inspect(plan())).isEqualTo(new BootstrapRemoval.Snapshot(
                BootstrapRemoval.State.ORIGINAL, PRESERVATION));
        assertThat(modes).containsExactly(true);
    }

    @Test
    void removalRequiresOriginalStateAndFingerprintAndUsesNonCascadingOrder() {
        var state = new AtomicReference<>(BootstrapRemoval.State.ORIGINAL);
        var events = new ArrayList<String>();
        var service = service(state, new ArrayList<>(), events, null);

        service.remove(plan(), PRESERVATION);

        assertThat(events).containsExactly("lock-and-inspect", "delete-deployment-noncascading",
                "delete-registration", "verify-preserved-target");
    }

    @Test
    void staleFingerprintAndUnexpectedStateStopBeforeMutation() {
        for (var initial : List.of(BootstrapRemoval.State.ORIGINAL, BootstrapRemoval.State.TARGET)) {
            var state = new AtomicReference<>(initial);
            var events = new ArrayList<String>();
            var service = service(state, new ArrayList<>(), events, null);
            assertThatThrownBy(() -> service.remove(plan(), "sha256:" + "0".repeat(64)))
                    .isInstanceOf(IllegalStateException.class);
            assertThat(events).containsExactly("lock-and-inspect");
        }
    }

    @Test
    void deletionFailureKeepsTheTransitionUncommitted() {
        var state = new AtomicReference<>(BootstrapRemoval.State.ORIGINAL);
        var events = new ArrayList<String>();
        var service = service(state, new ArrayList<>(), events, new IllegalStateException("fixture failure"));

        assertThatThrownBy(() -> service.remove(plan(), PRESERVATION))
                .isInstanceOf(IllegalStateException.class).hasMessage("fixture failure");
        assertThat(state).hasValue(BootstrapRemoval.State.ORIGINAL);
        assertThat(events).containsExactly("lock-and-inspect", "delete-deployment-noncascading");
    }

    @Test
    void targetReadbackMustPreserveAllOtherState() {
        var state = new AtomicReference<>(BootstrapRemoval.State.ORIGINAL);
        var changedFingerprint = new AtomicReference<>(PRESERVATION);
        var events = new ArrayList<String>();
        var service = service(state, new ArrayList<>(), events, null, changedFingerprint, true);
        assertThatThrownBy(() -> service.remove(plan(), PRESERVATION))
                .isInstanceOf(IllegalStateException.class);
        assertThat(events).containsExactly("lock-and-inspect", "delete-deployment-noncascading",
                "delete-registration", "verify-preserved-target");
    }

    private static BootstrapRemoval service(AtomicReference<BootstrapRemoval.State> state,
                                            List<Boolean> transactionModes, List<String> events,
                                            RuntimeException deleteFailure) {
        return service(state, transactionModes, events, deleteFailure, new AtomicReference<>(PRESERVATION));
    }

    private static BootstrapRemoval service(AtomicReference<BootstrapRemoval.State> state,
                                            List<Boolean> transactionModes, List<String> events,
                                            RuntimeException deleteFailure, AtomicReference<String> fingerprint) {
        return service(state, transactionModes, events, deleteFailure, fingerprint, false);
    }

    private static BootstrapRemoval service(AtomicReference<BootstrapRemoval.State> state,
                                            List<Boolean> transactionModes, List<String> events,
                                            RuntimeException deleteFailure, AtomicReference<String> fingerprint,
                                            boolean corruptAfterDelete) {
        var store = new BootstrapRemoval.Store() {
            @Override
            public BootstrapRemoval.Snapshot inspect(BootstrapRemoval.Plan ignored, boolean lockWrites) {
                events.add(lockWrites ? "lock-and-inspect" : "verify-preserved-target");
                return new BootstrapRemoval.Snapshot(state.get(), fingerprint.get());
            }

            @Override
            public void deleteDeployment(String ignored) {
                events.add("delete-deployment-noncascading");
                if (deleteFailure != null) throw deleteFailure;
            }

            @Override
            public void deleteRegistration(BootstrapRemoval.Plan ignored) {
                events.add("delete-registration");
                state.set(BootstrapRemoval.State.TARGET);
                if (corruptAfterDelete) fingerprint.set("sha256:" + "0".repeat(64));
            }
        };
        var transactions = new BootstrapRemoval.Transactions() {
            @Override
            public <T> T execute(boolean readOnly, java.util.function.Supplier<T> work) {
                transactionModes.add(readOnly);
                var beforeState = state.get();
                var beforeFingerprint = fingerprint.get();
                try {
                    return work.get();
                } catch (RuntimeException error) {
                    state.set(beforeState);
                    fingerprint.set(beforeFingerprint);
                    throw error;
                }
            }
        };
        return new BootstrapRemoval(store, transactions);
    }
}
