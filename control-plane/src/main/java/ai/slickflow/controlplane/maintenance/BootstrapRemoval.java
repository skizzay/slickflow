package ai.slickflow.controlplane.maintenance;

import java.util.function.Supplier;

/** The approved one-time removal of the unused bootstrap v1 registration. */
public final class BootstrapRemoval {
    public static final String KEY = "bootstrap";
    public static final int VERSION = 1;
    public static final String DEPLOYMENT_NAME = "slickflow-bootstrap-v1";
    public static final String RESOURCE_NAME = "bootstrap-v1.bpmn20.xml";

    public record Plan(int schemaVersion, String database, String domainSchema, String engineSchema,
                       int postgresqlVersion, int flywayV1Checksum, String flowableSchemaVersion,
                       String definitionId, String deploymentId, String resourceId, String contentSha256) {
        public Plan {
            if (schemaVersion != 1 || !matches(database, "[a-z][a-z0-9_]{0,62}")
                    || !matches(domainSchema, "[a-z][a-z0-9_]{0,62}")
                    || !matches(engineSchema, "[a-z][a-z0-9_]{0,62}")
                    || postgresqlVersion <= 0 || !matches(flowableSchemaVersion, "[0-9]+([.][0-9]+){1,3}")
                    || !matches(definitionId, "bootstrap:1:[a-zA-Z0-9_-]{1,64}")
                    || !matches(deploymentId, "[a-zA-Z0-9_-]{1,64}")
                    || !matches(resourceId, "[a-zA-Z0-9_-]{1,64}")
                    || !matches(contentSha256, "[0-9a-f]{64}")) {
                throw new IllegalArgumentException("Invalid approved bootstrap plan");
            }
        }
    }

    public enum State {
        ORIGINAL, TARGET
    }

    public record Snapshot(State state, String preservationSha256) { }

    public interface Store {
        Snapshot inspect(Plan plan, boolean lockWrites);

        void deleteDeployment(String deploymentId);

        void deleteRegistration(Plan plan);
    }

    public interface Transactions {
        <T> T execute(boolean readOnly, Supplier<T> work);
    }

    private final Store store;
    private final Transactions transactions;

    public BootstrapRemoval(Store store, Transactions transactions) {
        this.store = store;
        this.transactions = transactions;
    }

    public Snapshot inspect(Plan plan) {
        return transactions.execute(true, () -> store.inspect(plan, false));
    }

    public void remove(Plan plan, String preservationSha256) {
        if (!matches(preservationSha256, "sha256:[0-9a-f]{64}")) {
            throw new IllegalArgumentException("Invalid preservation fingerprint");
        }
        transactions.execute(false, () -> {
            var before = store.inspect(plan, true);
            require(before.state() == State.ORIGINAL && preservationSha256.equals(before.preservationSha256()));
            store.deleteDeployment(plan.deploymentId());
            store.deleteRegistration(plan);
            var after = store.inspect(plan, false);
            require(after.state() == State.TARGET && preservationSha256.equals(after.preservationSha256()));
            return null;
        });
    }

    public static void require(boolean condition) {
        if (!condition) throw new IllegalStateException("Bootstrap removal precondition or preservation check failed");
    }

    private static boolean matches(String value, String pattern) {
        return value != null && value.matches(pattern);
    }
}
