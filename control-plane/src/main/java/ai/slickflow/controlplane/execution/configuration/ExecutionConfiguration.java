package ai.slickflow.controlplane.execution.configuration;

import ai.slickflow.controlplane.execution.adapter.in.flowable.ApprovedActivityDelegate;
import ai.slickflow.controlplane.execution.adapter.out.flowable.FlowableWorkflowStart;
import ai.slickflow.controlplane.execution.adapter.out.persistence.JdbcExecutionStore;
import ai.slickflow.controlplane.execution.application.ApprovedExecutionService;
import ai.slickflow.controlplane.execution.application.InitialActivityService;
import ai.slickflow.controlplane.execution.application.port.in.QueueInitialActivity;
import ai.slickflow.controlplane.execution.application.port.in.StartApprovedExecution;
import ai.slickflow.controlplane.lifecycle.adapter.out.persistence.SpringLifecycleTransactions;
import ai.slickflow.controlplane.lifecycle.application.port.in.PrepareApprovedStory;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;
import java.util.function.Supplier;
import org.flowable.engine.ProcessEngine;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "slickflow.execution", name = "enabled", havingValue = "true")
class ExecutionConfiguration {
    @Bean StartApprovedExecution startApprovedExecution(PrepareApprovedStory preparation, JdbcTemplate jdbc,
            PlatformTransactionManager transactions, ProcessEngine engine, Supplier<UUID> identifiers)
            throws IOException, NoSuchAlgorithmException {
        // The dispatcher depends on this starter and can schedule only after validation.
        validateApprovedWorkflow(jdbc, engine);
        return new ApprovedExecutionService(preparation, new SpringLifecycleTransactions(transactions),
                new JdbcExecutionStore(jdbc), new FlowableWorkflowStart(engine), identifiers);
    }
    @Bean QueueInitialActivity queueInitialActivity(JdbcTemplate jdbc, PlatformTransactionManager transactions) {
        return new InitialActivityService(new JdbcExecutionStore(jdbc), new SpringLifecycleTransactions(transactions));
    }
    @Bean ApprovedActivityDelegate enqueueApprovedActivity(QueueInitialActivity activity) { return new ApprovedActivityDelegate(activity); }

    private static void validateApprovedWorkflow(JdbcTemplate jdbc, ProcessEngine engine)
            throws IOException, NoSuchAlgorithmException {
        var rows = jdbc.queryForList("""
                select definition_id, content_sha256 from workflow_definition
                where workflow_key='approved-story' and registry_version=1
                """);
        if (rows.isEmpty()) {
            throw new IllegalStateException("Approved execution requires a registered approved-story v1 workflow");
        }
        var registered = rows.getFirst();
        byte[] resource = new ClassPathResource("workflows/approved-story-v1.bpmn20.xml").getContentAsByteArray();
        String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(resource));
        if (!digest.equals(registered.get("content_sha256"))) {
            throw new IllegalStateException("Approved workflow registry incompatible with approved-story v1");
        }
        String definition = (String) registered.get("definition_id");
        if (engine.getRepositoryService().createProcessDefinitionQuery().processDefinitionId(definition).count() != 1) {
            throw new IllegalStateException("Approved workflow registry references a missing Flowable definition");
        }
        if (!Boolean.TRUE.equals(jdbc.queryForObject("""
                select exists(select 1 from activity_definition where activity_key='develop-story'
                    and registry_version=1 and input_contract_version=1 and output_contract_version=1)
                """, Boolean.class))) {
            throw new IllegalStateException("Approved activity registry requires develop-story v1 with v1 input and output contracts");
        }
    }
}
