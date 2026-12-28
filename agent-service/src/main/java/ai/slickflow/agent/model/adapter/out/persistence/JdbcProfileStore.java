package ai.slickflow.agent.model.adapter.out.persistence;

import ai.slickflow.agent.model.application.port.out.ProfileStore;
import ai.slickflow.agent.model.domain.ModelFailure;
import ai.slickflow.agent.model.domain.ModelFailure.Code;
import ai.slickflow.agent.model.domain.ModelProfile;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** Immutable revision import; duplicate identical imports are safe and no model call occurs here. */
public final class JdbcProfileStore implements ProfileStore {
    private static final int MAX_PROFILE_JSON = 16_384;
    private static final TypeReference<Map<String, String>> CONFIGURATION = new TypeReference<>() {};
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final JsonMapper json = new JsonMapper();

    public JdbcProfileStore(JdbcTemplate jdbc, PlatformTransactionManager transactions) {
        this.jdbc = jdbc;
        this.transactions = new TransactionTemplate(transactions);
    }

    @Override
    public void installAll(List<ModelProfile> profiles) {
        if (profiles == null || profiles.size() > 64) throw new IllegalArgumentException("Invalid model profile batch");
        var snapshot = profiles.stream().sorted(Comparator.comparing(profile -> profile.id().toString())).toList();
        try {
            transactions.executeWithoutResult(status -> {
                for (var profile : snapshot) {
                    String encoded = encode(profile);
                    jdbc.update("""
                            insert into model_profile_revision(id,profile_key,revision,configuration,digest)
                            values (?,?,?,?::jsonb,?) on conflict do nothing
                            """, profile.id(), profile.key(), profile.revision(), encoded, profile.fingerprint());
                    var stored = read(profile.id());
                    if (stored.isEmpty() || !stored.get().equals(profile)) throw new ModelFailure(Code.CONFLICT);
                }
            });
        } catch (ModelFailure failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw new ModelFailure(Code.UNAVAILABLE);
        }
    }

    @Override
    public Optional<ModelProfile> find(UUID id) {
        if (id == null) throw new IllegalArgumentException("A model profile identity is required");
        try {
            return read(id);
        } catch (ModelFailure failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw new ModelFailure(Code.UNAVAILABLE);
        }
    }

    private Optional<ModelProfile> read(UUID id) {
        var rows = jdbc.query("select id,profile_key,revision,configuration,digest from model_profile_revision where id=?",
                (result, row) -> {
                    try {
                        Map<String, String> configuration = json.readValue(result.getString("configuration"), CONFIGURATION);
                        if (!configuration.keySet().equals(Set.of("profileJson"))) throw new ModelFailure(Code.UNAVAILABLE);
                        String encoded = configuration.get("profileJson");
                        if (encoded == null || encoded.length() > MAX_PROFILE_JSON) throw new ModelFailure(Code.UNAVAILABLE);
                        ModelProfile profile = json.readValue(encoded, ModelProfile.class);
                        if (!profile.id().equals(result.getObject("id", UUID.class))
                                || !profile.key().equals(result.getString("profile_key"))
                                || profile.revision() != result.getLong("revision")
                                || !profile.fingerprint().equals(result.getString("digest"))) {
                            throw new ModelFailure(Code.UNAVAILABLE);
                        }
                        return profile;
                    } catch (RuntimeException failure) {
                        throw new ModelFailure(Code.UNAVAILABLE);
                    }
                }, id);
        if (rows.size() > 1) throw new ModelFailure(Code.UNAVAILABLE);
        return rows.stream().findFirst();
    }

    private String encode(ModelProfile profile) {
        try {
            String encoded = json.writeValueAsString(profile);
            if (encoded.length() > MAX_PROFILE_JSON) throw new ModelFailure(Code.UNAVAILABLE);
            return json.writeValueAsString(Map.of("profileJson", encoded));
        } catch (RuntimeException failure) {
            throw new ModelFailure(Code.UNAVAILABLE);
        }
    }
}
