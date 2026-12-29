package org.egov.campaignconnector.config;

import org.egov.campaignconnector.config.ConfigFiles.IndicatorFile;
import org.egov.campaignconnector.config.ConfigFiles.IndicatorsFile;
import org.egov.campaignconnector.config.ConfigFiles.ProfileFile;
import org.egov.campaignconnector.config.ConfigFiles.RuleFile;
import org.egov.campaignconnector.config.ConfigFiles.RulesFile;
import org.egov.campaignconnector.config.ConfigFiles.SourceFile;
import org.egov.campaignconnector.config.ConfigFiles.SourcesFile;
import org.egov.campaignconnector.config.Profile.Checks;
import org.egov.campaignconnector.config.Profile.Code;
import org.egov.campaignconnector.config.Profile.Destination;
import org.egov.campaignconnector.config.Profile.Indicator;
import org.egov.campaignconnector.config.Profile.Measure;
import org.egov.campaignconnector.config.Profile.MeasureType;
import org.egov.campaignconnector.config.Profile.OnConflict;
import org.egov.campaignconnector.config.Profile.Rule;
import org.egov.campaignconnector.config.Profile.Schedule;
import org.egov.campaignconnector.config.Profile.Source;
import org.egov.campaignconnector.config.Profile.Time;
import org.egov.campaignconnector.config.Profile.When;
import org.egov.campaignconnector.model.Campaign;
import org.egov.campaignconnector.model.Issue.Severity;
import org.egov.campaignconnector.pipeline.RuleValidator;
import org.egov.campaignconnector.query.SourceQuery;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.dataformat.yaml.YAMLFactory;
import tools.jackson.dataformat.yaml.YAMLMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;

/**
 * Reads one campaign folder on top of its pack and checks it completely, so a mistake shows at startup and not in a run.
 * Merging: a campaign entry replaces the pack's settings of the same name one by one; a source's fields and scope are
 * merged too; an empty entry removes the pack's.
 */
public final class ProfileLoader {

    static final String PROFILE = "profile.yml", SOURCES = "sources.yml", INDICATORS = "indicators.yml",
            RULES = "validation-rules.yml", BOUNDARIES = "boundary-mapping.csv", CODES = "indicator-mapping.csv", TARGET_CODE = "targetCode";

    private static final ObjectMapper YAML = YAMLMapper.builder(YAMLFactory.builder()
                    .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build())
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).build();

    /** Every mistake found in a folder, or the profile when there is none. @param tenantId null = not even that could be read */
    public record Result(Profile profile, List<String> problems, String tenantId) {}

    private final Path packs;
    private final Path folder;
    private final UnaryOperator<String> placeholders;
    private final Map<String, TargetCheck> targetTypes;
    private final List<String> problems = new ArrayList<>();
    private final Map<String, Set<String>> columns = new LinkedHashMap<>();
    private String tenantId;

    private ProfileLoader(Path packs, Path folder, UnaryOperator<String> placeholders, Map<String, TargetCheck> targetTypes) {
        this.packs = packs;
        this.folder = folder;
        this.placeholders = placeholders;
        this.targetTypes = targetTypes;
    }

    /**
     * @param placeholders resolves ${NAME} in the target's address
     * @param targetTypes  the kinds of outside systems this build can send to, with what they check
     */
    public static Result load(String id, Path packs, Path folder, UnaryOperator<String> placeholders, Map<String, TargetCheck> targetTypes) {
        ProfileLoader loader = new ProfileLoader(packs, folder, placeholders, targetTypes);
        Profile profile = null;
        try {
            profile = loader.read(id);
        } catch (ConfigException e) {
            loader.problems.add(e.getMessage());
        } catch (RuntimeException e) {
            // such as an empty entry in a list; one campaign's mistake must not stop the service
            loader.problems.add("can't be used, is an entry empty? " + e);
        }
        return new Result(loader.problems.isEmpty() ? profile : null, loader.problems, loader.tenantId);
    }

    public static CampaignTable campaignTable(Path file) {
        CampaignTable table = convert(file.getFileName().toString(), tree(file), CampaignTable.class);
        CampaignTable.Fields f = table.fields();
        if (table.table() == null || table.dates() == null || f == null || f.tenant() == null || f.campaign() == null
                || f.start() == null || f.end() == null) {
            throw new ConfigException(file.getFileName() + ": table, dates and the fields tenant, campaign, start and end are needed");
        }
        return table;
    }

    private Profile read(String id) {
        ProfileFile p = convert(PROFILE, tree(folder.resolve(PROFILE)), ProfileFile.class);
        tenantId = p.tenantId();
        Path pack = p.pack() == null ? null : packs.resolve(p.pack()).normalize();
        if (pack != null && !(pack.startsWith(packs) && Files.isDirectory(pack))) {
            throw new ConfigException(PROFILE + ": there is no pack '" + p.pack() + "'");
        }
        SourcesFile sources = merged(pack, SOURCES, 3, SourcesFile.class);
        IndicatorsFile indicators = merged(pack, INDICATORS, 2, IndicatorsFile.class);
        RulesFile rules = merged(pack, RULES, 2, RulesFile.class);

        need(p.tenantId(), "tenantId");
        need(p.campaignNumber(), "campaignNumber");
        need(p.boundaryField(), "boundaryField");
        if (p.time() == null || p.time().bucket() == null || p.time().periodType() == null) {
            problems.add(PROFILE + ": time needs bucket and periodType");
        }
        if (p.target() == null || p.target().type() == null || p.target().baseUrl() == null || p.target().credentials() == null) {
            problems.add(PROFILE + ": target needs type, baseUrl and credentials");
        } else if (!targetTypes.containsKey(p.target().type())) {
            problems.add(PROFILE + ": target.type must be one of " + new TreeSet<>(targetTypes.keySet()));
        }
        if (sources.sources() == null || indicators.indicators() == null) {
            problems.add("no sources or no indicators, in the pack or in the campaign folder");
        }
        if (!problems.isEmpty()) return null;

        Profile profile = new Profile(id, Boolean.TRUE.equals(p.enabled()), p.tenantId(), p.campaignNumber(), p.boundaryField(),
                attempt(PROFILE, () -> ZoneId.of(or(p.timeZone(), "UTC"))),
                new Time(p.time().bucket(), p.time().periodType()), destination(p), schedule(p), checks(p), cycles(p),
                sources(sources), or(indicators.fragments(), Map.of()), indicators(indicators), rules(rules),
                boundaries(), codes());
        if (problems.isEmpty()) crossCheck(profile);
        return problems.isEmpty() ? onlyChosen(profile) : null;
    }

    /** Drops what the campaign didn't choose, so a table that only an unused indicator needs is never read. */
    private static Profile onlyChosen(Profile p) {
        List<Rule> rules = p.rules().stream().filter(r -> p.codes().keySet().stream().anyMatch(k -> uses(r, k))).toList();
        Map<String, Indicator> indicators = new LinkedHashMap<>(p.indicators());
        indicators.keySet().removeIf(k -> !p.isChosen(k) && rules.stream().noneMatch(r -> uses(r, k)));
        return new Profile(p.id(), p.enabled(), p.tenantId(), p.campaignNumber(), p.boundaryField(), p.timeZone(), p.time(), p.target(), p.schedule(),
                p.checks(), p.cycles(), p.sources(), p.fragments(), indicators, rules, p.boundaries(), p.codes());
    }

    private static boolean uses(Rule rule, String indicator) {
        return Stream.concat(rule.left().stream(), rule.right().stream()).anyMatch(name -> RuleValidator.matches(name, indicator));
    }

    private Destination destination(ProfileFile p) {
        int chunkSize = or(p.target().chunkSize(), 1000);
        if (chunkSize < 1) problems.add(PROFILE + ": target.chunkSize must be at least 1");
        Map<String, Object> options = or(p.target().options(), Map.of());
        return new Destination(p.target().type(), attempt(PROFILE, () -> placeholders.apply(p.target().baseUrl())), p.target().credentials(), chunkSize,
                or(p.target().onConflict(), OnConflict.STOP), options);
    }

    private Schedule schedule(ProfileFile p) {
        ConfigFiles.ScheduleFile s = p.schedule();
        if (s == null || s.when() == null || s.when() == When.MANUAL) return new Schedule(When.MANUAL, 0);
        if (or(s.graceDays(), 0) < 0) problems.add(PROFILE + ": schedule.graceDays can't be negative");
        return new Schedule(s.when(), or(s.graceDays(), 0));
    }

    private static Checks checks(ProfileFile p) {
        ConfigFiles.ChecksFile c = or(p.checks(), new ConfigFiles.ChecksFile(null, null, null));
        return new Checks(or(c.blockOnError(), true), or(c.zeroFill(), true), c.maxDataAgeHours());
    }

    private Map<Integer, Campaign.Window> cycles(ProfileFile p) {
        Map<Integer, Campaign.Window> out = new LinkedHashMap<>();
        or(p.cycles(), Map.<Integer, ConfigFiles.WindowFile>of()).forEach((cycle, w) -> {
            if (w == null || w.start() == null) problems.add(PROFILE + ": cycle " + cycle + " has no start");
            else out.put(cycle, new Campaign.Window(date(w.start()), date(w.end())));
        });
        return out;
    }

    private Map<String, Source> sources(SourcesFile file) {
        Map<String, Source> out = new LinkedHashMap<>();
        file.sources().forEach((name, s) -> {
            if (s == null) return;
            if (s.table() == null || s.fields() == null) problems.add(SOURCES + ": " + name + ": table and fields are needed");
            else out.put(name, source(s));
        });
        return out;
    }

    private static Source source(SourceFile s) {
        return new Source(s.table(), Boolean.TRUE.equals(s.latestOnly()), s.fields(), s.scope());
    }

    private Map<String, Indicator> indicators(IndicatorsFile file) {
        Map<String, Indicator> out = new LinkedHashMap<>();
        file.indicators().forEach((key, i) -> {
            if (i == null) return;
            Measure measure = i.measure() == null ? new Measure(MeasureType.COUNT, null)
                    : new Measure(i.measure().type(), i.measure().field());
            if (measure.type() == null || (measure.type() != MeasureType.COUNT) == (measure.field() == null)) {
                problems.add(INDICATORS + ": " + key + ": COUNT takes no field; SUM, DISTINCT and MERGE need one");
            }
            out.put(key, new Indicator(key, or(i.name(), key), i.source(), i.filter(), measure,
                    Boolean.TRUE.equals(i.cumulative())));
        });
        return out;
    }

    private List<Rule> rules(RulesFile file) {
        List<Rule> out = new ArrayList<>();
        or(file.rules(), Map.<String, RuleFile>of()).forEach((id, r) -> {
            if (r == null) return;
            if (r.type() == null || r.left() == null || r.right() == null || r.severity() == null) {
                problems.add(RULES + ": " + id + ": type, left, right and severity are needed");
            } else {
                out.add(new Rule(id, r.type(), r.left(), r.right(), r.severity() == Severity.ERROR, or(r.tolerancePct(), 0.0)));
            }
        });
        return out;
    }

    private Map<String, Code> boundaries() {
        Map<String, Code> out = new LinkedHashMap<>();
        for (Map<String, String> row : csv(BOUNDARIES, "boundaryCode", TARGET_CODE)) {
            if (row.get(TARGET_CODE).isEmpty()) continue;
            if (out.putIfAbsent(row.get("boundaryCode"), code(row)) != null) {
                problems.add(BOUNDARIES + ": boundary " + row.get("boundaryCode") + " is listed twice");
            }
        }
        Set<String> seen = new HashSet<>();
        out.values().stream().map(Code::code).filter(c -> !seen.add(c))
                .forEach(c -> problems.add(BOUNDARIES + ": " + c + " is used for two boundaries, so one would overwrite the other"));
        return out;
    }

    private Map<String, Map<String, List<Code>>> codes() {
        Map<String, Map<String, List<Code>>> out = new LinkedHashMap<>();
        for (Map<String, String> row : csv(CODES, "indicator", "bucket", TARGET_CODE)) {
            // chosen but without a code yet: it is counted, and reported as NO_INDICATOR_CODE
            Map<String, List<Code>> byBucket = out.computeIfAbsent(row.get("indicator"), k -> new LinkedHashMap<>());
            if (!row.get(TARGET_CODE).isEmpty()) byBucket.computeIfAbsent(row.get("bucket").isEmpty() ? "*" : row.get("bucket"), k -> new ArrayList<>()).add(code(row));
        }
        if (out.isEmpty() && problems.isEmpty()) problems.add(CODES + ": no indicator is chosen");
        return out;
    }

    private static Code code(Map<String, String> row) {
        Map<String, String> extra = new LinkedHashMap<>(row);
        String code = extra.remove(TARGET_CODE);
        extra.values().removeIf(String::isBlank);
        return new Code(code, extra);
    }

    /** Names used in one file must exist in the others, and every query must be buildable. */
    private void crossCheck(Profile p) {
        targetTypes.get(p.target().type()).mistakes(p.target().options(), columns.get(BOUNDARIES), columns.get(CODES))
                .forEach(m -> problems.add("target " + p.target().type() + ": " + m));
        p.indicators().values().forEach(i -> {
            Source source = p.sources().get(i.source());
            if (source == null) {
                problems.add(INDICATORS + ": " + i.key() + ": unknown source '" + i.source() + "'");
                return;
            }
            attempt(INDICATORS + ": " + i.key(), () -> SourceQuery.build(p, source, List.of(i), "check"));
        });
        p.rules().forEach(r -> List.of(r.left(), r.right()).forEach(side -> side.stream()
                .filter(name -> p.indicators().keySet().stream().noneMatch(k -> RuleValidator.matches(name, k)))
                .forEach(name -> problems.add(RULES + ": " + r.id() + ": no indicator matches '" + name + "'"))));
        p.codes().keySet().stream().filter(k -> !p.indicators().containsKey(k))
                .forEach(k -> problems.add(CODES + ": unknown indicator '" + k + "'"));
    }

    private void need(String value, String name) {
        if (value == null || value.isBlank()) problems.add(PROFILE + ": " + name + " is missing");
    }

    private LocalDate date(String text) {
        return text == null ? null : attempt(PROFILE, () -> LocalDate.parse(text));
    }

    private <T> T attempt(String where, java.util.function.Supplier<T> work) {
        try {
            return work.get();
        } catch (ConfigException | java.time.DateTimeException | IllegalArgumentException e) {
            problems.add(where + ": " + e.getMessage());
            return null;
        }
    }

    private List<Map<String, String>> csv(String file, String... required) {
        try {
            Csv.Table table = Csv.read(folder.resolve(file), required);
            columns.put(file, Set.copyOf(table.columns()));
            return table.rows();
        } catch (IOException e) {
            problems.add(file + ": can't be read");
        } catch (ConfigException e) {
            problems.add(file + ": " + e.getMessage());
        }
        return List.of();
    }

    private <T> T merged(Path pack, String file, int depth, Class<T> type) {
        Map<String, Object> base = pack == null || !Files.exists(pack.resolve(file)) ? Map.of() : tree(pack.resolve(file));
        Map<String, Object> own = Files.exists(folder.resolve(file)) ? tree(folder.resolve(file)) : Map.of();
        return convert(file, merge(base, own, depth), type);
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> merge(Map<String, Object> base, Map<String, Object> own, int depth) {
        Map<String, Object> out = new LinkedHashMap<>(base);
        own.forEach((key, value) -> {
            if (value == null || "".equals(value)) {
                out.remove(key);
                return;
            }
            Object existing = base.get(key);
            boolean both = existing instanceof Map && value instanceof Map;
            out.put(key, both && depth > 0 ? merge((Map<String, Object>) existing, (Map<String, Object>) value, depth - 1) : value);
        });
        return out;
    }

    private static Map<String, Object> tree(Path file) {
        try {
            Map<String, Object> tree = YAML.readValue(Files.readString(file), new TypeReference<LinkedHashMap<String, Object>>() {});
            return tree == null ? Map.of() : tree;
        } catch (IOException e) {
            throw new ConfigException(file.getFileName() + ": can't be read");
        } catch (JacksonException e) {
            throw new ConfigException(file.getFileName() + ": " + e.getOriginalMessage() + where(e));
        }
    }

    private static <T> T convert(String file, Map<String, Object> tree, Class<T> type) {
        try {
            return Objects.requireNonNull(YAML.convertValue(tree, type));
        } catch (JacksonException e) {
            throw new ConfigException(file + ": " + e.getOriginalMessage() + " (at " + e.getPathReference().replaceAll("[\\w.$]+\\[\"(\\w+)\"]", "$1").replace("->", ".") + ")");
        }
    }

    private static String where(JacksonException e) {
        return e.getLocation() == null ? "" : " (line " + e.getLocation().getLineNr() + ")";
    }

    private static <T> T or(T value, T fallback) {
        return value == null ? fallback : value;
    }
}
