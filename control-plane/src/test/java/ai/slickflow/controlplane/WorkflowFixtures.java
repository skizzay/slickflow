package ai.slickflow.controlplane;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import org.flowable.engine.ProcessEngine;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Explicitly provisions definitions in disposable databases for registry and execution tests. */
final class WorkflowFixtures {
    private WorkflowFixtures() { }

    record Definition(String id, String digest) { }

    static Definition bootstrap(ConfigurableApplicationContext context) throws IOException, NoSuchAlgorithmException {
        return register(context, "bootstrap");
    }

    static Definition approvedStory(ConfigurableApplicationContext context) throws IOException, NoSuchAlgorithmException {
        var fixture = register(context, "approved-story");
        context.getBean(JdbcTemplate.class).update("""
                insert into activity_definition(activity_key,registry_version,input_contract_version,output_contract_version)
                values ('develop-story',1,1,1)
                """);
        return fixture;
    }

    private static Definition register(ConfigurableApplicationContext context, String key)
            throws IOException, NoSuchAlgorithmException {
        String file = key + "-v1.bpmn20.xml";
        byte[] resource = new ClassPathResource("workflows/" + file).getContentAsByteArray();
        String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(resource));
        var repository = context.getBean(ProcessEngine.class).getRepositoryService();
        var jdbc = context.getBean(JdbcTemplate.class);
        var transaction = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
        return transaction.execute(status -> {
            var deployment = repository.createDeployment().name("slickflow-" + key + "-v1")
                    .addBytes(file, resource).deploy();
            String definition = repository.createProcessDefinitionQuery().deploymentId(deployment.getId()).singleResult().getId();
            jdbc.update("""
                    insert into workflow_definition(workflow_key,registry_version,content_sha256,definition_id)
                    values (?,1,?,?)
                    """, key, digest, definition);
            return new Definition(definition, digest);
        });
    }
}
