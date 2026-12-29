package org.egov.campaignconnector.config;

import org.egov.campaignconnector.destination.Targets;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.stream.Stream;

/**
 * All profiles of the config folder: {@code campaigns.yml}, {@code packs/<pack>/} and
 * {@code countries/<country>/<project type>/}. A folder with mistakes switches off only itself.
 */
@Component
public class ProfileRepository {

    private static final Logger log = LoggerFactory.getLogger(ProfileRepository.class);

    private final Map<String, Profile> profiles = new TreeMap<>();
    private record Broken(String tenantId, List<String> problems) {}

    private final Map<String, Broken> broken = new TreeMap<>();
    private final CampaignTable campaignTable;

    public ProfileRepository(ConnectorProperties props, Environment environment, Targets targets) {
        Path root = Path.of(props.configDir()).toAbsolutePath().normalize();
        campaignTable = ProfileLoader.campaignTable(root.resolve("campaigns.yml"));
        for (Path folder : profileFolders(root.resolve("countries"))) {
            String id = folder.getParent().getFileName() + "-" + folder.getFileName();
            if (profiles.remove(id) != null || broken.containsKey(id)) {
                broken.put(id, new Broken(null, List.of("two folders give this same id, rename one")));
                log.error("Profile {} is switched off: two folders give this same id", id);
                continue;
            }
            ProfileLoader.Result result = ProfileLoader.load(id, root.resolve("packs"), folder, environment::resolveRequiredPlaceholders,
                    targets.types());
            if (result.profile() == null) {
                broken.put(id, new Broken(result.tenantId(), result.problems()));
                log.error("Profile {} is switched off, its config has mistakes: {}", id, result.problems());
            } else {
                profiles.put(id, result.profile());
                log.info("Profile {} loaded ({}): {} indicators, {} boundaries", id,
                        result.profile().enabled() ? "enabled" : "disabled", result.profile().indicators().size(),
                        result.profile().boundaries().size());
            }
        }
    }

    public Collection<Profile> all() {
        return profiles.values();
    }

    /** Profiles of this tenant that could not be loaded, with their mistakes. One whose tenant is unknown is shown to all. */
    public Map<String, List<String>> broken(String tenantId) {
        Map<String, List<String>> out = new TreeMap<>();
        broken.forEach((id, b) -> {
            if (b.tenantId() == null || b.tenantId().equals(tenantId)) out.put(id, b.problems());
        });
        return out;
    }

    public Optional<Profile> find(String tenantId, String id) {
        return Optional.ofNullable(profiles.get(id)).filter(p -> p.tenantId().equals(tenantId));
    }

    public CampaignTable campaignTable() {
        return campaignTable;
    }

    private static List<Path> profileFolders(Path countries) {
        try (Stream<Path> found = Files.find(countries, 3, (p, a) -> p.endsWith(ProfileLoader.PROFILE))) {
            return found.map(Path::getParent).filter(p -> p.getParent().getParent().equals(countries)).sorted().toList();
        } catch (IOException e) {
            throw new UncheckedIOException("Can't read the config folder " + countries, e);
        }
    }
}
