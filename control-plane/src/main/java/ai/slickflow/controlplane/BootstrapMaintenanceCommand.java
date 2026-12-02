package ai.slickflow.controlplane;

import ai.slickflow.controlplane.maintenance.BootstrapRemoval;
import ai.slickflow.controlplane.maintenance.BootstrapRemoval.Plan;
import ai.slickflow.controlplane.maintenance.persistence.JdbcBootstrapRemovalStore;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.cfg.CoercionAction;
import tools.jackson.databind.cfg.CoercionInputShape;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.type.LogicalType;

/** Composition and private file input for the standalone maintenance command. */
final class BootstrapMaintenanceCommand {
    private static final int MAX_PLAN = 8192;
    private static final JsonMapper PLAN_READER = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                    DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
                    DeserializationFeature.FAIL_ON_NULL_CREATOR_PROPERTIES,
                    DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES,
                    DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .withCoercionConfig(LogicalType.Integer,
                    config -> config.setCoercion(CoercionInputShape.String, CoercionAction.Fail))
            .withCoercionConfig(LogicalType.Textual, config -> config
                    .setCoercion(CoercionInputShape.Integer, CoercionAction.Fail)
                    .setCoercion(CoercionInputShape.Float, CoercionAction.Fail)
                    .setCoercion(CoercionInputShape.Boolean, CoercionAction.Fail))
            .build();

    record Request(Plan plan, String preservationSha256) { }

    private BootstrapMaintenanceCommand() { }

    static Request readRequest(String[] args) throws IOException, NoSuchAlgorithmException {
        boolean inspect = args.length == 3 && "--inspect-bootstrap".equals(args[0]);
        boolean remove = args.length == 4 && "--remove-bootstrap".equals(args[0]);
        if ((!inspect && !remove) || !args[2].matches("sha256:[0-9a-f]{64}")
                || (remove && !args[3].matches("sha256:[0-9a-f]{64}"))) {
            throw new IllegalArgumentException("Invalid bootstrap maintenance arguments");
        }
        byte[] content;
        try (var input = Files.newInputStream(Path.of(args[1]))) {
            content = input.readNBytes(MAX_PLAN + 1);
        }
        var pin = "sha256:" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        if (content.length > MAX_PLAN || !args[2].equals(pin)) {
            throw new IllegalArgumentException("Bootstrap plan differs from the trusted pin");
        }
        return new Request(PLAN_READER.readValue(content, Plan.class), remove ? args[3] : null);
    }

    static void run(Request request, DataSource source, DatabaseSchemas schemas) {
        var plan = request.plan();
        BootstrapRemoval.require(schemas.domainSchema().equals(plan.domainSchema())
                && schemas.engineSchema().equals(plan.engineSchema()));
        var operation = operation(source, schemas);
        if (request.preservationSha256() == null) {
            var snapshot = operation.inspect(plan);
            System.out.println("{\"state\":\"" + snapshot.state().name().toLowerCase(Locale.ROOT)
                    + "\",\"preservation_sha256\":\"" + snapshot.preservationSha256() + "\"}");
        } else {
            operation.remove(plan, request.preservationSha256());
            System.out.println("{\"state\":\"removed\"}");
        }
    }

    static BootstrapRemoval operation(DataSource source, DatabaseSchemas schemas) {
        var transactionManager = new JdbcTransactionManager(source);
        transactionManager.setEnforceReadOnly(true);
        return operation(source, transactionManager, deploymentId -> {
            var config = schemas.engine(source, transactionManager, false);
            var engine = config.buildProcessEngine();
            try {
                config.getDbSqlSessionFactory().setDatabaseSchema(null);
                engine.getRepositoryService().deleteDeployment(deploymentId, false);
            } finally {
                engine.close();
            }
        });
    }

    static BootstrapRemoval operation(DataSource source, JdbcTransactionManager transactionManager,
                                      Consumer<String> deleteDeployment) {
        return new BootstrapRemoval(new JdbcBootstrapRemovalStore(new JdbcTemplate(source), deleteDeployment),
                new BootstrapRemoval.Transactions() {
                    @Override
                    public <T> T execute(boolean readOnly, Supplier<T> work) {
                        var transaction = new TransactionTemplate(transactionManager);
                        transaction.setReadOnly(readOnly);
                        transaction.setIsolationLevel(readOnly ? TransactionDefinition.ISOLATION_REPEATABLE_READ
                                : TransactionDefinition.ISOLATION_READ_COMMITTED);
                        transaction.setTimeout(60);
                        return transaction.execute(status -> work.get());
                    }
                });
    }
}
