package ai.slickflow.agent;

import ai.slickflow.agent.model.adapter.out.inference.HttpInferenceGateway;
import ai.slickflow.agent.model.adapter.out.registry.TrustedYamlRegistry;
import ai.slickflow.agent.model.adapter.out.security.EnvironmentSecrets;
import ai.slickflow.agent.model.domain.ModelDigests;
import ai.slickflow.agent.model.domain.ModelFailure;
import ai.slickflow.agent.model.domain.ModelFailure.Code;
import java.io.PrintStream;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import tools.jackson.databind.json.JsonMapper;

/** Explicit operator utility; never imports profiles, mutates approval or starts a service. */
public final class ModelQualifier {
    private ModelQualifier() {}
    public static void main(String[] args) { System.exit(run(args, System.getenv(), System.out, System.err)); }

    static int run(String[] args, Map<String, String> environment, PrintStream output, PrintStream errors) {
        try {
            if (args.length != 5 || !(args[0].equals("--inspect") || args[0].equals("--acknowledge-live-inference"))
                    || !args[1].equals("--registry") || !args[3].equals("--profile"))
                throw new IllegalArgumentException("Invalid qualification arguments");
            String localHttp = environment.getOrDefault("SLICKFLOW_AGENT_MODELS_ALLOW_HTTP_LOOPBACK", "false");
            if (!localHttp.equals("true") && !localHttp.equals("false")) throw new IllegalArgumentException("Invalid loopback setting");
            var registry = new TrustedYamlRegistry(Path.of(args[2]), Boolean.parseBoolean(localHttp));
            var id = UUID.fromString(args[4]);
            var profile = registry.profiles().stream().filter(candidate -> candidate.id().equals(id)).findFirst()
                    .orElseThrow(() -> new ModelFailure(Code.NOT_FOUND));
            var route = registry.endpoints().get(profile.endpointAlias());
            if (route == null) throw new ModelFailure(Code.INCOMPATIBLE);
            var json = new JsonMapper();
            if (args[0].equals("--inspect")) {
                output.println(json.writeValueAsString(Map.of("profileId", profile.id(), "fingerprint", profile.fingerprint(),
                        "endpointFingerprint", ModelDigests.sha256(route.toASCIIString()), "approved", false)));
            } else {
                var gateway = new HttpInferenceGateway(registry.endpoints(), registry, new EnvironmentSecrets(environment::get));
                output.println(json.writeValueAsString(gateway.qualify(profile)));
            }
            return 0;
        } catch (ModelFailure failure) {
            errors.println("Model qualification failed: " + failure.code());
            return 1;
        } catch (RuntimeException failure) {
            errors.println("Invalid qualification configuration or arguments");
            return 2;
        }
    }
}
