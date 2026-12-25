package alternera.pluginhost;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.camel.CamelContext;
import org.apache.camel.Component;
import org.apache.camel.model.CatchDefinition;
import org.apache.camel.model.ChoiceDefinition;
import org.apache.camel.model.ConvertBodyDefinition;
import org.apache.camel.model.ExpressionNode;
import org.apache.camel.model.FilterDefinition;
import org.apache.camel.model.FinallyDefinition;
import org.apache.camel.model.LogDefinition;
import org.apache.camel.model.ProcessorDefinition;
import org.apache.camel.model.RemoveHeaderDefinition;
import org.apache.camel.model.RemoveHeadersDefinition;
import org.apache.camel.model.RemovePropertiesDefinition;
import org.apache.camel.model.RemovePropertyDefinition;
import org.apache.camel.model.RouteDefinition;
import org.apache.camel.model.SetBodyDefinition;
import org.apache.camel.model.SetHeaderDefinition;
import org.apache.camel.model.SetPropertyDefinition;
import org.apache.camel.model.SetVariableDefinition;
import org.apache.camel.model.SplitDefinition;
import org.apache.camel.model.StopDefinition;
import org.apache.camel.model.ToDefinition;
import org.apache.camel.model.ToDynamicDefinition;
import org.apache.camel.model.TransformDefinition;
import org.apache.camel.model.TryDefinition;
import org.apache.camel.model.WhenDefinition;
import org.apache.camel.model.language.ExpressionDefinition;
import org.apache.camel.model.language.JsonPathExpression;
import org.apache.camel.model.language.SingleInputTypedExpressionDefinition;
import org.apache.camel.model.language.TypedExpressionDefinition;
import org.apache.camel.spi.PropertyConfigurerGetter;
import org.snakeyaml.engine.v2.api.LoadSettings;
import org.snakeyaml.engine.v2.api.lowlevel.Compose;
import org.snakeyaml.engine.v2.exceptions.Mark;
import org.snakeyaml.engine.v2.nodes.MappingNode;
import org.snakeyaml.engine.v2.nodes.Node;
import org.snakeyaml.engine.v2.nodes.NodeTuple;
import org.snakeyaml.engine.v2.nodes.ScalarNode;
import org.snakeyaml.engine.v2.nodes.SequenceNode;
import org.snakeyaml.engine.v2.nodes.Tag;
import org.snakeyaml.engine.v2.exceptions.MarkedYamlEngineException;
import org.snakeyaml.engine.v2.exceptions.YamlEngineException;

/**
 * The guard rails of a written route ({@link WrittenRoutes}): what a
 * document the proxy sends may hold, checked before Camel builds any of it
 * and again on the model it builds. A route written in the UI runs with the
 * host's credentials, so everything not listed here is refused:
 *
 * <ul>
 *   <li><b>Structure</b>, on the YAML before Camel reads it (Camel binds a
 *       {@code beans:} entry while it loads): a list of {@code route:}
 *       entries, each with {@code id}, {@code description} and {@code from}
 *       only, its {@code from} a {@code uri} and {@code steps}.
 *   <li><b>Placeholders</b>, over the whole text: {@code {{NAME}}} and
 *       {@code {{secret.NAME}}} whose key is in the definition's values, and
 *       nothing else, since Camel would read any other key from the host
 *       (its properties file, {@code env:}, {@code sys:}); checked on
 *       the text and on each scalar as YAML reads it ({@link #scalars}),
 *       since an escape spells one the text does not show. Camel fills a
 *       value in before it parses the expression or URI it is in, so a
 *       value the routes read holds no <code>${</code>, <code>$simple{</code> or
 *       <code>{{</code> ({@link #values}), and a URI is checked again
 *       with its values filled in ({@link #filled}).
 *   <li><b>Secrets</b>: a {@code {{secret.NAME}}} only where it connects,
 *       an option's value in the address of a {@code to} or {@code toD}
 *       (after its {@code ?}, or in its {@code parameters}) and a bean's
 *       properties ({@link #secretPlaces}).
 *       Anywhere else, an expression, a name, a log message, it would be
 *       the route's data, which whoever wrote the route could read back.
 *   <li><b>Steps</b>: the EIPs in {@link #STEPS} only; a split without an
 *       aggregation strategy, executor, onPrepare, resume strategy or
 *       watermark; a log without a logger bean, in simple; {@code
 *       convertBodyTo} to {@link #CONVERT_TYPES} only.
 *   <li><b>Names</b>: the header, exchange property or variable a step
 *       sets or reads by name is a plain name ({@link #PLAIN_NAME}): Camel
 *       evaluates a name that holds <code>${…}</code> as simple, and a
 *       variable's {@code global:} or {@code route:} prefix names a store
 *       all exchanges share. A header or exchange property a step sets is
 *       not one of Camel's own ({@link #camelName}), which its components
 *       read before a route's settings.
 *   <li><b>Endpoints</b>: a {@code from} at {@code direct:<name>}; every
 *       {@code to}/{@code toD} scheme literal and listed; a {@code direct:}
 *       target in the document or among the listed disk routes (and
 *       literal, so never in a {@code toD}); a {@code #bean} option among
 *       the listed disk beans, and no {@code #class:}, {@code #type:} or
 *       other {@code #…:} reference.
 *   <li><b>Languages</b>: listed, and no result type outside {@code
 *       java.lang}; no <code>${</code> in an expression that is neither
 *       simple nor a constant (camel-jsonpath evaluates a path that holds
 *       one as simple first, which is also turned off on the definition).
 *   <li><b>Simple</b>: every {@code ${…}} in an expression, a log message
 *       or a URI one of {@link #SIMPLE}: the body and its indexes, a header,
 *       property or variable by name, and a few functions that read nothing
 *       else. No {@code ${properties:…}}, {@code ${env…}}, {@code ${bean:…}},
 *       {@code ${type:…}} and no method or getter chains, which reach the
 *       host's own configuration or run code.
 * </ul>
 */
final class WrittenGuard {
    /** A document refused, with where in its text when that is known (1-based). */
    static final class Refused extends Exception {
        final Integer line;
        final Integer column;
        /** A secret read where it would be data ({@link #secretPlaces}, {@link #misplaced}). */
        final boolean secret;

        Refused(String message) {
            this(message, null, null);
        }

        Refused(String message, Integer line, Integer column) {
            this(message, line, column, false);
        }

        private Refused(String message, Integer line, Integer column, boolean secret) {
            super(message);
            this.line = line;
            this.column = column;
            this.secret = secret;
        }

        Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("type", "invalid_definition");
            map.put("message", getMessage());
            if (line != null) map.put("line", line);
            if (column != null) map.put("column", column);
            return map;
        }
    }

    /**
     * The installation's rules for one host: its {@code written_routes}
     * entry. {@code beans} are the disk beans a written route may name,
     * each a name or a pattern in which {@code *} is any run of letters,
     * digits and {@code _} ({@code erp_*}); a pattern {@code prefix*}
     * also lets a {@code toD} pick one of them by a header, property or
     * variable, {@code #prefix${header.name}}, checked as the call runs
     * ({@link DynamicUriCheck});
     * {@code beanTypes}, {@code jdbcUrls}, {@code maxPoolSize} and {@code
     * beanIdleSeconds} govern the beans a document defines ({@link
     * WrittenBeans}).
     */
    record Rules(Set<String> components, Set<String> languages, Set<String> beans, Set<String> calls,
            int maxDefinitions, int maxBytes, Set<String> beanTypes, List<Pattern> jdbcUrls, int maxPoolSize,
            int beanIdleSeconds) {
        static final Set<String> DEFAULT_LANGUAGES =
                Set.of("simple", "constant", "header", "exchangeProperty", "variable", "jsonpath");

        private static final Set<String> KEYS = Set.of("components", "languages", "beans", "calls",
                "max_definitions", "max_bytes", "bean_types", "jdbc_urls", "max_pool_size", "bean_idle_seconds");

        @SuppressWarnings("unchecked")
        static Rules parse(String json) throws Exception {
            Map<String, Object> map = PluginHost.JSON.readValue(json, Map.class);
            for (String key : map.keySet()) {
                if (!KEYS.contains(key)) throw new IllegalArgumentException("written routes: unknown key " + key);
            }
            Set<String> beans = names(map, "beans", Set.of());
            // A name is taken as it is, as before patterns; only a pattern
            // has a shape of its own.
            for (String bean : beans) {
                if (bean.contains("*") && !BEAN_ENTRY.matcher(bean).matches()) {
                    throw new IllegalArgumentException("written routes: the bean pattern " + bean + " is letters, "
                            + "digits and _, starting with a letter, with * for any run of those");
                }
            }
            return new Rules(
                    names(map, "components", Set.of()),
                    names(map, "languages", DEFAULT_LANGUAGES),
                    beans,
                    names(map, "calls", Set.of()),
                    number(map, "max_definitions", 200),
                    number(map, "max_bytes", 64 * 1024),
                    names(map, "bean_types", Set.of()),
                    names(map, "jdbc_urls", Set.of()).stream().sorted().map(Rules::glob).toList(),
                    number(map, "max_pool_size", 5),
                    number(map, "bean_idle_seconds", 600));
        }

        private static final Pattern BEAN_ENTRY = Pattern.compile("[A-Za-z][A-Za-z0-9_*]*");

        /**
         * Whether a written route may name the host's bean {@code name}: one
         * {@code beans} lists, whatever its characters, or one a listed
         * pattern matches (a pattern's {@code *} matches letters, digits and
         * {@code _} only).
         */
        boolean bean(String name) {
            if (name == null) return false;
            if (beans.contains(name)) return true;
            for (String entry : beans) {
                if (entry.contains("*") && beanGlob(entry).matcher(name).matches()) return true;
            }
            return false;
        }

        /**
         * The beans of {@code context} a written route may name, by name: the
         * listed names it holds and every name of it a pattern matches.
         */
        java.util.SortedMap<String, Object> listed(CamelContext context) {
            java.util.SortedMap<String, Object> out = new java.util.TreeMap<>();
            boolean patterns = false;
            for (String entry : beans) {
                if (entry.contains("*")) {
                    patterns = true;
                } else {
                    Object value = context.getRegistry().lookupByName(entry);
                    if (value != null) out.put(entry, value);
                }
            }
            if (patterns) {
                for (Map.Entry<String, Object> bound : context.getRegistry().findByTypeWithName(Object.class).entrySet()) {
                    if (bean(bound.getKey())) out.put(bound.getKey(), bound.getValue());
                }
            }
            return out;
        }

        /** The listed names and patterns, for a message. */
        String shown() {
            return String.join(", ", beans.stream().sorted().toList());
        }

        // A bean pattern: * is any run of letters, digits and _, the rest literal.
        static Pattern beanGlob(String entry) {
            return Pattern.compile(java.util.Arrays.stream(entry.split("\\*", -1))
                    .map(Pattern::quote).collect(java.util.stream.Collectors.joining("[A-Za-z0-9_]*")));
        }

        /** These rules with the document's own beans among the ones its URIs may name. */
        Rules withBeans(Set<String> written) {
            if (written.isEmpty()) return this;
            Set<String> all = new java.util.HashSet<>(beans);
            all.addAll(written);
            return new Rules(components, languages, Set.copyOf(all), calls, maxDefinitions, maxBytes, beanTypes,
                    jdbcUrls, maxPoolSize, beanIdleSeconds);
        }

        // A jdbc_urls pattern: * is any run of characters but ;, ?, & and
        // whitespace, the rest literal. A driver reads ;name=value, or
        // ?name=value&name=value, after the address as connection properties
        // (serverName, socketFactory among them), so a * never stretches over
        // one: each property a step may set is written in the pattern.
        private static Pattern glob(String pattern) {
            return Pattern.compile(java.util.Arrays.stream(pattern.split("\\*", -1))
                    .map(Pattern::quote).collect(java.util.stream.Collectors.joining("[^;?&\\s]*")));
        }

        private static Set<String> names(Map<String, Object> map, String key, Set<String> fallback) {
            Object value = map.get(key);
            if (value == null) return fallback;
            if (!(value instanceof List<?> list) || !list.stream().allMatch(String.class::isInstance)) {
                throw new IllegalArgumentException("written routes: " + key + " is a list of names");
            }
            return Set.copyOf(list.stream().map(String.class::cast).toList());
        }

        private static int number(Map<String, Object> map, String key, int fallback) {
            Object value = map.get(key);
            if (value == null) return fallback;
            if (!(value instanceof Integer n) || n < 1) {
                throw new IllegalArgumentException("written routes: " + key + " is a positive integer");
            }
            return n;
        }
    }

    /** The steps a written route may hold. */
    static final Set<Class<?>> STEPS = Set.of(
            ToDefinition.class, ToDynamicDefinition.class,
            SetBodyDefinition.class, SetHeaderDefinition.class, SetPropertyDefinition.class,
            SetVariableDefinition.class, TransformDefinition.class, ConvertBodyDefinition.class,
            RemoveHeaderDefinition.class, RemoveHeadersDefinition.class,
            RemovePropertyDefinition.class, RemovePropertiesDefinition.class,
            ChoiceDefinition.class,
            FilterDefinition.class, SplitDefinition.class, LogDefinition.class, StopDefinition.class,
            TryDefinition.class, CatchDefinition.class, FinallyDefinition.class);

    /**
     * What {@code convertBodyTo} may convert to: a name by class loads that
     * class. Each one a converter of the build makes; java.math.BigDecimal
     * and java.util.List are left out, since text converted to them in some
     * runs and not in others.
     */
    static final Set<String> CONVERT_TYPES = Set.of(
            "String", "java.lang.String", "byte[]", "Integer", "java.lang.Integer", "Long",
            "java.lang.Long", "Double", "java.lang.Double", "Boolean", "java.lang.Boolean",
            "java.util.Map");

    private static final Set<String> ROUTE_KEYS = Set.of("id", "description", "from");
    private static final Set<String> FROM_KEYS = Set.of("uri", "steps");
    private static final Set<String> BEAN_KEYS = Set.of("name", "type", "properties");

    // A route's name and an id the proxy may write: the direct name a step
    // names as its entry.
    static final Pattern NAME = Pattern.compile("[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}");
    /**
     * A header's, exchange property's or variable's name as a written route
     * may write it: no <code>${</code>, no placeholder, no {@code store:}
     * prefix.
     */
    static final Pattern PLAIN_NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_.-]{0,127}");
    // What a jsonpath (and its like) reads instead of the body.
    private static final Pattern SOURCE = Pattern.compile(
            "(?:(?:header|property|exchangeProperty|variable):)?" + PLAIN_NAME.pattern());
    /** A {@code {{…}}} placeholder, its key in group 1. */
    static final Pattern PLACEHOLDER = Pattern.compile("\\{\\{(.*?)}}");
    private static final Pattern PLACEHOLDER_KEY = Pattern.compile("(?:secret\\.)?[A-Z0-9_]+");
    private static final Pattern SCHEME = Pattern.compile("([a-z][a-z0-9+.-]*):.*", Pattern.DOTALL);
    private static final Pattern BEAN_OPTION = Pattern.compile("=\\s*#([^&]*)");
    // A toD's bean picked by a header, property or variable: #prefix${header.name}.
    static final Pattern DYNAMIC_BEAN = Pattern.compile(
            "([A-Za-z][A-Za-z0-9_]*)\\$\\{\\s*((?:header|exchangeProperty|variable)\\.[A-Za-z][A-Za-z0-9_]*)\\s*\\}");

    private static final String INDEX = "(?:\\[[^\\[\\]${}()]*\\])";
    private static final String KEY = "(?:\\.[A-Za-z_][A-Za-z0-9_-]*|" + INDEX + ")";

    /**
     * The simple-language tokens a written route may use, what is inside
     * {@code ${…}}: the body and its indexes, a header, property or variable
     * by name (and its indexes), the exchange's and route's ids and time, an
     * exception's message, a date and random number.
     */
    static final Pattern SIMPLE = Pattern.compile(String.join("|",
            "(?:in\\.)?body" + INDEX + "*",
            "bodyOneLine",
            "(?:in\\.)?headers?" + KEY + INDEX + "*",
            "(?:exchangeProperty|variables?)" + KEY + INDEX + "*",
            "exchangeId|id|messageTimestamp|routeId|stepId|uuid|null",
            "exception|exception\\.message|exception\\.stacktrace",
            "date(?:-with-timezone)?:[A-Za-z0-9_.:+ /'-]+",
            "random\\(\\s*\\d+\\s*(?:,\\s*\\d+\\s*)?\\)"));

    private WrittenGuard() {}

    /**
     * The checks on the text, before Camel reads it: size, placeholders,
     * structure. Returns the document's beans and the text Camel may read.
     */
    static Parsed text(String text, Map<String, String> values, Rules rules) throws Refused {
        size(text, rules);
        placeholders(text, values);
        Parsed parsed = structure(text);
        scalars(text, values);
        List<Refused> misplaced = secretPlaces(text);
        if (!misplaced.isEmpty()) throw misplaced.get(0);
        values(parsed.routes(), values);
        return parsed;
    }

    // How a secret's placeholder starts; its whole shape is PLACEHOLDER_KEY's.
    private static final String SECRET = "{{secret.";
    private static final Pattern SECRET_PLACEHOLDER = Pattern.compile("\\{\\{secret\\.[^{}]*}}");
    private static final String SECRET_RULE = "a written route reads a secret only where it connects: as the "
            + "value of an option in the address of a to or toD (after its ?, or in its parameters) and in a "
            + "bean's properties. Anywhere else it would be the route's data. Put it in the option that needs "
            + "it, wrapped in RAW(…), or read a variable, {{NAME}}, here";
    private static final String PATH_RULE = "a secret is the value of an option, after the address's ? or in "
            + "its parameters (…?password=RAW({{secret.NAME}})). Before the ? it is part of what the endpoint "
            + "runs or names (a query, a file, a logger), which the route could answer";

    // Where a YAML node is, for what a secret in it would be.
    private enum Place { OTHER, ENDPOINT, ADDRESS, PARAMETERS, BEANS, PROPERTIES }

    // Whether `uri` holds a secret before its options: in its path.
    private static boolean secretInPath(String uri) {
        int secret = uri.indexOf(SECRET);
        int question = uri.indexOf('?');
        return secret >= 0 && (question < 0 || secret < question);
    }

    /**
     * Every {@code {{secret.NAME}}} of the document that is not where a
     * secret connects, each with its line and column. A secret may be an
     * option's value in the address of a {@code to} or {@code toD}: after
     * the {@code ?} of the step's value or of its {@code uri}, or a value of
     * its {@code parameters}; and a value of a bean's {@code properties}.
     * Before the {@code ?} it is the address's path, what the endpoint runs
     * or names ({@code sql:select '…'}), which a route can answer. In any other scalar, an
     * expression, a name, a log message, an id, a key, Camel would fill it
     * in as the route's data: a body, a header or a branch taken, which
     * whoever wrote the route reads back.
     *
     * <p>Read from the YAML nodes, not the text, so a scalar is what Camel
     * gets: an escape that spells the braces, or an alias of an address
     * used in an expression, is seen where it is used. {@code text} is
     * YAML ({@link #structure} has read it); one that is not finds nothing.
     */
    static List<Refused> secretPlaces(String text) {
        List<Refused> found = new ArrayList<>();
        Node document;
        try {
            document = new Compose(LoadSettings.builder().setLabel("routes").build()).composeString(text).orElse(null);
        } catch (YamlEngineException e) {
            return found;
        }
        if (!(document instanceof SequenceNode entries)) return found;
        Map<Node, java.util.EnumSet<Place>> seen = new IdentityHashMap<>();
        for (Node entry : entries.getValue()) {
            boolean beans = entry instanceof MappingNode map && map.getValue().size() == 1
                    && "beans".equals(scalar(map.getValue().get(0).getKeyNode()));
            if (beans) {
                MappingNode map = (MappingNode) entry;
                secretPlaces(map.getValue().get(0).getKeyNode(), Place.OTHER, text, seen, found);
                secretPlaces(map.getValue().get(0).getValueNode(), Place.BEANS, text, seen, found);
            } else {
                secretPlaces(entry, Place.OTHER, text, seen, found);
            }
        }
        found.sort(java.util.Comparator.comparing((Refused r) -> r.line == null ? Integer.MAX_VALUE : r.line)
                .thenComparing(r -> r.column == null ? Integer.MAX_VALUE : r.column));
        return found;
    }

    // `place` is where `node` is. A node an alias repeats is read in each
    // place it is used, once.
    private static void secretPlaces(Node node, Place place, String text, Map<Node, java.util.EnumSet<Place>> seen,
            List<Refused> found) {
        if (node == null || !seen.computeIfAbsent(node, n -> java.util.EnumSet.noneOf(Place.class)).add(place)) return;
        if (node instanceof ScalarNode scalar) {
            // A scalar that is a parameter's or a property's value was
            // passed over by its map below.
            Matcher secret = SECRET_PLACEHOLDER.matcher(scalar.getValue());
            boolean address = place == Place.ADDRESS;
            if (address ? secretInPath(scalar.getValue()) : scalar.getValue().contains(SECRET)) {
                String name = secret.find() ? secret.group() : SECRET + "…}}";
                Position at = secretAt(text, scalar);
                found.add(new Refused(
                        name + (address ? " is in an address's path: " + PATH_RULE
                                : " is not in an address: " + SECRET_RULE),
                        at == null ? null : at.line, at == null ? null : at.column, true));
            }
        } else if (node instanceof SequenceNode list) {
            // A list of beans is beans; any other list holds no address.
            Place items = place == Place.BEANS ? Place.BEANS : Place.OTHER;
            for (Node item : list.getValue()) secretPlaces(item, items, text, seen, found);
        } else if (node instanceof MappingNode map) {
            for (NodeTuple tuple : map.getValue()) {
                String key = scalar(tuple.getKeyNode());
                Node value = tuple.getValueNode();
                secretPlaces(tuple.getKeyNode(), Place.OTHER, text, seen, found);
                boolean one = value instanceof ScalarNode;
                switch (place) {
                    case OTHER -> {
                        boolean endpoint = "to".equals(key) || "toD".equals(key);
                        secretPlaces(value, !endpoint ? Place.OTHER : one ? Place.ADDRESS : Place.ENDPOINT,
                                text, seen, found);
                    }
                    case ENDPOINT -> {
                        if ("parameters".equals(key)) {
                            secretPlaces(value, Place.PARAMETERS, text, seen, found);
                        } else {
                            secretPlaces(value, "uri".equals(key) && one ? Place.ADDRESS : Place.OTHER,
                                    text, seen, found);
                        }
                    }
                    case BEANS -> secretPlaces(value, "properties".equals(key) ? Place.PROPERTIES : Place.OTHER,
                            text, seen, found);
                    case PARAMETERS, PROPERTIES -> {
                        if (!one) secretPlaces(value, Place.OTHER, text, seen, found);
                    }
                    // A scalar: never a map.
                    case ADDRESS -> { }
                }
            }
        }
    }

    // Where the scalar's secret is in the text: the first one written out
    // inside it, else where the scalar starts (an escape spells it).
    private static Position secretAt(String text, ScalarNode scalar) {
        Mark start = scalar.getStartMark().orElse(null);
        if (start == null) return null;
        try {
            int from = text.offsetByCodePoints(0, start.getIndex());
            int to = scalar.getEndMark().map(end -> text.offsetByCodePoints(0, end.getIndex())).orElse(text.length());
            int at = text.indexOf(SECRET, from);
            if (at >= 0 && at < to) return position(text, at);
        } catch (IndexOutOfBoundsException e) {
            // The marks are not of this text: the scalar's own line stands.
        }
        return new Position(start.getLine() + 1, start.getColumn() + 1);
    }

    /**
     * The model's side of {@link #secretPlaces}: {@code text}, an
     * expression, a log message, an id, a description, a remove's name or
     * pattern, a split's delimiter or a choice's precondition as Camel
     * built it, holds no secret. Camel has not filled the placeholders in yet.
     */
    private static void misplaced(String where, String text) throws Refused {
        if (text == null || !text.contains(SECRET)) return;
        Matcher secret = SECRET_PLACEHOLDER.matcher(text);
        throw new Refused(where + ": " + (secret.find() ? secret.group() : SECRET + "…}}")
                + " is not in an address: " + SECRET_RULE, null, null, true);
    }

    /**
     * A bean a document defines: its {@code name}, {@code type} and {@code
     * properties} as written (placeholders unresolved), and the line of its
     * entry.
     */
    record BeanSpec(String name, String type, Map<String, String> properties, Integer line) {}

    /**
     * A document split for Camel: its beans, and the text with the lines of
     * its {@code beans:} entry blanked, which Camel reads with every route
     * on the line it was written on.
     */
    record Parsed(List<BeanSpec> beans, String routes) {
        Set<String> beanNames() {
            Set<String> names = new java.util.LinkedHashSet<>();
            for (BeanSpec bean : beans) names.add(bean.name());
            return names;
        }
    }

    /** The size limit, {@code max_bytes}. */
    static void size(String text, Rules rules) throws Refused {
        int bytes = text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
        if (bytes > rules.maxBytes()) {
            throw new Refused("the routes are " + bytes + " bytes, over this host's " + rules.maxBytes());
        }
    }

    /** The {@code {{…}}} placeholders: the step's values only. */
    static void placeholders(String text, Map<String, String> values) throws Refused {
        if (text.contains("$simple{")) {
            Position at = position(text, text.indexOf("$simple{"));
            throw new Refused("$simple{…} is not allowed in a written route", at.line, at.column);
        }
        Matcher m = PLACEHOLDER.matcher(text);
        while (m.find()) {
            String key = m.group(1);
            if (!PLACEHOLDER_KEY.matcher(key).matches() || !values.containsKey(key)) {
                Position at = position(text, m.start());
                throw new Refused("{{" + key + "}} is not a variable or secret of the step's tenant; "
                        + "a written route reads {{NAME}} and {{secret.NAME}} only", at.line, at.column);
            }
        }
    }

    /**
     * {@link #placeholders} again, on each scalar as YAML reads it, which
     * is what Camel gets: an escape or a folded line spells a placeholder
     * the text does not show (<code>"\x7b{env:HOME}}"</code>), and Camel
     * would fill it in from the host. The refusal is at the scalar's
     * start. {@code text} is YAML ({@link #structure} has read it).
     */
    static void scalars(String text, Map<String, String> values) throws Refused {
        Node document;
        try {
            document = new Compose(LoadSettings.builder().setLabel("routes").build()).composeString(text).orElse(null);
        } catch (YamlEngineException e) {
            return;
        }
        scalars(document, values, Collections.newSetFromMap(new IdentityHashMap<>()));
    }

    private static void scalars(Node node, Map<String, String> values, Set<Node> seen) throws Refused {
        if (node == null || !seen.add(node)) return;
        if (node instanceof ScalarNode scalar) {
            try {
                placeholders(scalar.getValue(), values);
            } catch (Refused refused) {
                Mark start = scalar.getStartMark().orElse(null);
                throw new Refused(refused.getMessage(), start == null ? null : start.getLine() + 1,
                        start == null ? null : start.getColumn() + 1);
            }
        } else if (node instanceof SequenceNode list) {
            for (Node item : list.getValue()) scalars(item, values, seen);
        } else if (node instanceof MappingNode map) {
            for (NodeTuple tuple : map.getValue()) {
                scalars(tuple.getKeyNode(), values, seen);
                scalars(tuple.getValueNode(), values, seen);
            }
        }
    }

    /**
     * The values the routes read (a bean's properties are not Camel's to
     * fill in, {@link WrittenBeans} does): none holds <code>${</code>,
     * <code>$simple{</code> or <code>{{</code>. Camel fills a {@code {{NAME}}} in
     * before it parses the expression, log message, name or URI it is in,
     * so a value with <code>${…}</code> would be simple the checks never
     * read, and Camel fills in a value's own <code>{{…}}</code> in turn,
     * from the host's properties, {@code env:} and {@code sys:}. {@code
     * routes} is {@link Parsed#routes}. The refusal names the placeholder,
     * never the value.
     */
    static void values(String routes, Map<String, String> values) throws Refused {
        Matcher m = PLACEHOLDER.matcher(routes);
        StringBuilder filled = new StringBuilder(routes.length());
        List<Span> spans = new ArrayList<>();
        int last = 0;
        while (m.find()) {
            String value = values.get(m.group(1));
            if (value == null) continue;
            if (MARKERS.stream().anyMatch(value::contains)) {
                Position at = position(routes, m.start());
                throw new Refused("the value of {{" + m.group(1) + "}} holds ${ or {{, which Camel would "
                        + "evaluate where a route reads it; a variable or secret a written route reads holds "
                        + "neither", at.line, at.column);
            }
            filled.append(routes, last, m.start());
            int start = filled.length();
            filled.append(value);
            spans.add(new Span(start, filled.length(), m.start(), m.group(1)));
            last = m.end();
        }
        filled.append(routes, last, routes.length());
        // No value holds a marker, but one may make one with the text or
        // value beside it: "$" before "{env:X}" is ${env:X} once filled in.
        for (String marker : MARKERS) {
            for (int i = filled.indexOf(marker); i >= 0; i = filled.indexOf(marker, i + 1)) {
                int end = i + marker.length();
                for (Span span : spans) {
                    boolean touches = span.start() == span.end()
                            ? i < span.start() && span.start() < end
                            : i < span.end() && span.start() < end;
                    if (touches) {
                        Position at = position(routes, span.offset());
                        throw new Refused("with the value of {{" + span.name() + "}} filled in, the text beside it "
                                + "makes " + marker + "…, which Camel would evaluate; a value and the text around "
                                + "it make neither ${ nor {{", at.line, at.column);
                    }
                }
            }
        }
    }

    private static final List<String> MARKERS = List.of("${", "$simple{", "{{");

    // A value's place in the filled-in text, and its placeholder's in the routes.
    private record Span(int start, int end, int offset, String name) {}

    // `text` with each {{NAME}} that has a value replaced by it.
    private static String fill(String text, Map<String, String> values) {
        return PLACEHOLDER.matcher(text).replaceAll(r -> {
            String value = values.get(r.group(1));
            return Matcher.quoteReplacement(value == null ? r.group() : value);
        });
    }

    private record Position(int line, int column) {}

    private static Position position(String text, int offset) {
        int line = 1;
        int column = 1;
        for (int i = 0; i < offset; i++) {
            if (text.charAt(i) == '\n') {
                line++;
                column = 1;
            } else {
                column++;
            }
        }
        return new Position(line, column);
    }

    // snakeyaml-engine builds plain maps and lists, never a class of the
    // document's choosing; aliases are capped by its defaults.
    /**
     * What the text may hold: route: entries, and one beans: entry (no
     * templates, rests …). The beans: entry is read here, as YAML, and its
     * lines blanked in the text Camel reads, since Camel would create its
     * beans while loading it.
     */
    static Parsed structure(String text) throws Refused {
        LoadSettings settings = LoadSettings.builder().setLabel("routes").build();
        Node document;
        try {
            document = new Compose(settings).composeString(text).orElse(null);
        } catch (MarkedYamlEngineException e) {
            var mark = e.getProblemMark().orElse(null);
            throw new Refused("the routes are not YAML: " + e.getProblem(),
                    mark == null ? null : mark.getLine() + 1, mark == null ? null : mark.getColumn() + 1);
        } catch (YamlEngineException e) {
            throw new Refused("the routes are not YAML: " + e.getMessage());
        }
        if (!(document instanceof SequenceNode entries) || entries.getValue().isEmpty()) {
            throw new Refused("the routes are a YAML list of route: entries");
        }
        List<BeanSpec> beans = null;
        String routes = text;
        int index = 0;
        for (Node entry : entries.getValue()) {
            index++;
            Integer line = line(entry);
            String key = entry instanceof MappingNode map && map.getValue().size() == 1
                    ? scalar(map.getValue().get(0).getKeyNode()) : null;
            if ("beans".equals(key)) {
                if (beans != null) throw new Refused("entry " + index + ": a document holds one beans: entry", line, null);
                beans = beans(((MappingNode) entry).getValue().get(0).getValueNode(), line);
                routes = blank(routes, entry);
                continue;
            }
            if (!"route".equals(key)) {
                String what = entry instanceof MappingNode map && !map.getValue().isEmpty()
                        ? String.valueOf(scalar(map.getValue().get(0).getKeyNode())) : "an entry that is not route:";
                throw new Refused("entry " + index + ": a written route document holds route: entries and one "
                        + "beans: entry only, not " + what, line, null);
            }
            Node route = ((MappingNode) entry).getValue().get(0).getValueNode();
            if (!(route instanceof MappingNode routeMap)) throw new Refused("entry " + index + ": route: is a map", line, null);
            keys("route " + index, routeMap, ROUTE_KEYS);
            Node from = value(routeMap, "from");
            if (!(from instanceof MappingNode fromMap)) {
                throw new Refused("route " + index + ": from: is a map with uri and steps", line, null);
            }
            keys("route " + index + " from", fromMap, FROM_KEYS);
        }
        return new Parsed(beans == null ? List.of() : List.copyOf(beans), routes);
    }

    // A beans: entry's list: each bean a map of name, type and properties,
    // a property's value one scalar.
    private static List<BeanSpec> beans(Node node, Integer entryLine) throws Refused {
        if (!(node instanceof SequenceNode list) || list.getValue().isEmpty()) {
            throw new Refused("beans: is a list of beans, each with name, type and properties", entryLine, null);
        }
        List<BeanSpec> beans = new ArrayList<>();
        Set<String> seen = new java.util.HashSet<>();
        for (Node item : list.getValue()) {
            Integer line = line(item);
            if (!(item instanceof MappingNode bean)) {
                throw new Refused("a bean is a map with name, type and properties", line, null);
            }
            keys("a bean", bean, BEAN_KEYS);
            String name = scalar(value(bean, "name"));
            String type = scalar(value(bean, "type"));
            if (name == null || !BEAN_NAME.matcher(name).matches()) {
                throw new Refused("a bean's name is a letter, then letters, digits and _ (" + name + ")", line, null);
            }
            if (!seen.add(name)) throw new Refused("two beans are named " + name, line, null);
            if (type == null) throw new Refused("the bean " + name + " has no type", line, null);
            Map<String, String> properties = new LinkedHashMap<>();
            Node props = value(bean, "properties");
            if (props != null && !(props instanceof MappingNode)) {
                throw new Refused("the bean " + name + "'s properties: is a map", line(props), null);
            }
            if (props instanceof MappingNode map) {
                for (NodeTuple tuple : map.getValue()) {
                    String key = scalar(tuple.getKeyNode());
                    String value = scalar(tuple.getValueNode());
                    if (key == null || value == null) {
                        throw new Refused("the bean " + name + "'s property " + key + " is one value",
                                line(tuple.getKeyNode()), null);
                    }
                    properties.put(key, value);
                }
            }
            beans.add(new BeanSpec(name, type, properties, line));
        }
        return beans;
    }

    /** A bean's name, as {@code #name} in an endpoint's options names it. */
    static final Pattern BEAN_NAME = Pattern.compile("[A-Za-z][A-Za-z0-9_]{0,63}");

    // The text with the lines of `entry` blanked: from its dash to the last
    // value in it. Refused unless it is a block entry on lines of its own.
    private static String blank(String text, Node entry) throws Refused {
        String[] lines = text.split("\n", -1);
        Mark start = entry.getStartMark().orElse(null);
        int last = lastLine(entry);
        if (start == null || last < 0) throw new Refused("the beans: entry could not be placed", null, null);
        String before = lines[start.getLine()].substring(0, Math.min(start.getColumn(), lines[start.getLine()].length()));
        if (!before.matches("\\s*-\\s*")) {
            throw new Refused("write beans: as a block entry of the list, \"- beans:\" on a line of its own",
                    start.getLine() + 1, null);
        }
        for (int i = start.getLine(); i <= last; i++) lines[i] = "";
        return String.join("\n", lines);
    }

    // The 0-based line of the last scalar under `node`, -1 for none.
    private static int lastLine(Node node) {
        if (node instanceof ScalarNode scalar) {
            // A block scalar (| or >) ends at column 0 of the line after it.
            return scalar.getEndMark()
                    .map(end -> end.getColumn() == 0 && end.getLine() > 0 ? end.getLine() - 1 : end.getLine())
                    .orElse(-1);
        }
        int last = -1;
        if (node instanceof SequenceNode list) for (Node item : list.getValue()) last = Math.max(last, lastLine(item));
        if (node instanceof MappingNode map) {
            for (NodeTuple tuple : map.getValue()) {
                last = Math.max(last, Math.max(lastLine(tuple.getKeyNode()), lastLine(tuple.getValueNode())));
            }
        }
        return last;
    }

    private static Integer line(Node node) {
        return node == null ? null : node.getStartMark().map(m -> m.getLine() + 1).orElse(null);
    }

    // A scalar's text; null for a null, a list or a map.
    private static String scalar(Node node) {
        if (!(node instanceof ScalarNode scalar) || scalar.getTag().equals(Tag.NULL)) return null;
        return scalar.getValue();
    }

    private static Node value(MappingNode map, String key) {
        for (NodeTuple tuple : map.getValue()) if (key.equals(scalar(tuple.getKeyNode()))) return tuple.getValueNode();
        return null;
    }

    private static void keys(String where, MappingNode map, Set<String> allowed) throws Refused {
        for (NodeTuple tuple : map.getValue()) {
            String key = scalar(tuple.getKeyNode());
            if (key == null || !allowed.contains(key)) {
                throw new Refused(where + ": " + key + " is not allowed in a written route (only "
                        + String.join(", ", allowed.stream().sorted().toList()) + ")", line(tuple.getKeyNode()), null);
            }
        }
    }

    /**
     * The checks on the model Camel built: every route's input, steps,
     * endpoints and expressions. Returns the routes' direct names in order;
     * refuses with the first problem ({@link #modelFindings} lists them all).
     */
    static List<String> model(List<RouteDefinition> routes, Rules rules) throws Refused {
        return model(routes, rules, Map.of());
    }

    /** {@link #model(List, Rules)}, each URI checked again with {@code values} filled in. */
    static List<String> model(List<RouteDefinition> routes, Rules rules, Map<String, String> values)
            throws Refused {
        List<Refused> found = new ArrayList<>();
        List<String> names = modelFindings(routes, rules, values, found);
        if (!found.isEmpty()) throw found.get(0);
        return names;
    }

    /**
     * Every problem of the model, each with the line of its route or step,
     * added to {@code found}, the steps under a refused step left out.
     * Returns the direct names of the routes that start at one.
     */
    static List<String> modelFindings(List<RouteDefinition> routes, Rules rules, List<Refused> found) {
        return modelFindings(routes, rules, Map.of(), found);
    }

    /** {@link #modelFindings(List, Rules, List)}, each URI checked again with {@code values} filled in. */
    static List<String> modelFindings(List<RouteDefinition> routes, Rules rules, Map<String, String> values,
            List<Refused> found) {
        List<String> names = new ArrayList<>();
        for (RouteDefinition route : routes) {
            String uri = route.getInput() == null ? null : route.getInput().getEndpointUri();
            Integer line = route.getInput() == null ? lineOf(route) : lineOf(route.getInput());
            String name = RouteInputs.direct(uri);
            try {
                misplaced("route " + label(route) + ", its id", route.getId());
                misplaced("route " + label(route) + ", its description", route.getDescriptionText());
            } catch (Refused refused) {
                found.add(at(refused, lineOf(route)));
            }
            if (name == null || name.startsWith("/")) {
                found.add(new Refused("a written route starts at direct:<name>, not " + uri, line, null));
            } else if (!NAME.matcher(name).matches()) {
                found.add(new Refused("direct:" + name + " is not a route name (letters, digits, _ . -)", line, null));
            } else if (names.contains(name)) {
                found.add(new Refused("two routes start at direct:" + name, line, null));
            } else {
                names.add(name);
            }
        }
        for (RouteDefinition route : routes) walk(label(route), route.getOutputs(), names, rules, values, found);
        return names;
    }

    /**
     * How a finding names a route: its direct name, or for one that does
     * not start at direct:<name> where it starts ({@code from timer:x}).
     */
    static String label(RouteDefinition route) {
        String uri = route.getInput() == null ? null : route.getInput().getEndpointUri();
        String name = RouteInputs.direct(uri);
        return name != null ? name : "from " + uri;
    }

    /** The 1-based line Camel read a model node from, if it knows it. */
    static Integer lineOf(Object node) {
        if (node instanceof org.apache.camel.LineNumberAware aware && aware.getLineNumber() > 0) {
            return aware.getLineNumber();
        }
        return null;
    }

    private static Refused at(Refused refused, Integer line) {
        return refused.line != null || line == null ? refused
                : new Refused(refused.getMessage(), line, null, refused.secret);
    }

    private static void walk(String route, List<ProcessorDefinition<?>> nodes, List<String> names, Rules rules,
            Map<String, String> values, List<Refused> found) {
        if (nodes == null) return;
        for (ProcessorDefinition<?> node : nodes) {
            try {
                step(route, node, names, rules, values, found);
            } catch (Refused refused) {
                found.add(at(refused, lineOf(node)));
            }
        }
    }

    private static void step(String route, ProcessorDefinition<?> node, List<String> names, Rules rules,
            Map<String, String> values, List<Refused> found) throws Refused {
        String where = "route " + route + ", " + node.getShortName();
        if (!STEPS.contains(node.getClass())) {
            throw new Refused(where + ": the step " + node.getShortName()
                    + " is not allowed in a written route");
        }
        // What a step says of itself is read back in a trace or an error.
        misplaced(where + ", its id", node.getId());
        misplaced(where + ", its description", node.getDescriptionText());
        if (node instanceof ExpressionNode expression) expression(where, expression.getExpression(), rules);
        if (node instanceof ToDefinition to) {
            endpoint(where, to.getUri(), false, names, rules, values);
            name(where, "variableSend", to.getVariableSend(), false);
            name(where, "variableReceive", to.getVariableReceive(), false);
        }
        if (node instanceof ToDynamicDefinition to) {
            endpoint(where, to.getUri(), true, names, rules, values);
            name(where, "variableSend", to.getVariableSend(), false);
            name(where, "variableReceive", to.getVariableReceive(), false);
        }
        // Camel's reifiers evaluate a name that holds ${…} as simple, and
        // its components read their own headers before a route's settings.
        if (node instanceof SetHeaderDefinition set) {
            String header = required(where, set.getName());
            name(where, "the header's name", header, true);
            // The host's names too: an answer leaves them out, and a call
            // of a host route takes them off (CamelRuntime.controlName).
            if (CamelRuntime.controlName(header)) {
                throw new Refused(where + ": " + header + " is a name of the host's own, which a written route "
                        + "may not set as a header: an answer leaves it out, and a call of a host route takes it off");
            }
        }
        if (node instanceof SetPropertyDefinition set) {
            name(where, "the exchange property's name", required(where, set.getName()), true);
        }
        if (node instanceof SetVariableDefinition set) {
            name(where, "the variable's name", required(where, set.getName()), false);
        }
        if (node instanceof FilterDefinition filter) {
            name(where, "statusPropertyName", filter.getStatusPropertyName(), true);
        }
        if (node instanceof LogDefinition log) {
            if (log.getLogger() != null) throw new Refused(where + ": a log step names no logger bean");
            // logLanguage names the language of the message: any the host
            // has, listed or not, the bean language among them.
            if (log.getLogLanguage() != null && !log.getLogLanguage().equals("simple")) {
                throw new Refused(where + ": a log's message is in simple; it names no logLanguage");
            }
            misplaced(where, log.getMessage());
            simple(where, log.getMessage());
        }
        // A watermark's expression is simple, its resume strategy a bean.
        if (node instanceof SplitDefinition split
                && (split.getAggregationStrategy() != null || split.getExecutorService() != null
                        || split.getOnPrepare() != null || split.getResumeStrategy() != null
                        || split.getWatermarkKey() != null || split.getWatermarkExpression() != null)) {
            throw new Refused(where + ": a split names no aggregation strategy, executor, onPrepare, "
                    + "resume strategy or watermark");
        }
        if (node instanceof RemoveHeaderDefinition remove) misplaced(where, remove.getName());
        if (node instanceof RemovePropertyDefinition remove) misplaced(where, remove.getName());
        if (node instanceof RemoveHeadersDefinition remove) {
            misplaced(where, remove.getPattern());
            misplaced(where, remove.getExcludePattern());
        }
        if (node instanceof RemovePropertiesDefinition remove) {
            misplaced(where, remove.getPattern());
            misplaced(where, remove.getExcludePattern());
        }
        if (node instanceof SplitDefinition split) misplaced(where, split.getDelimiter());
        if (node instanceof ChoiceDefinition choice) misplaced(where, choice.getPrecondition());
        // In another charset the answer's bytes are not text the scrub of
        // the body reads (Scrubber.scrubBody).
        if (node instanceof ConvertBodyDefinition convert && convert.getCharset() != null
                && !convert.getCharset().equalsIgnoreCase("UTF-8")) {
            throw new Refused(where + ": convertBodyTo converts in UTF-8 only, not " + RouteOutcome.cut(
                    convert.getCharset(), 40));
        }
        if (node instanceof ConvertBodyDefinition convert && !CONVERT_TYPES.contains(convert.getType())) {
            throw new Refused(where + ": convertBodyTo converts to " + String.join(", ",
                    CONVERT_TYPES.stream().sorted().toList()) + " only, not " + convert.getType());
        }
        if (node instanceof CatchDefinition doCatch && doCatch.getOnWhen() != null) {
            expression(where, doCatch.getOnWhen().getExpression(), rules);
        }

        if (node instanceof ChoiceDefinition choice) {
            for (WhenDefinition when : choice.getWhenClauses()) {
                try {
                    misplaced(where + " when, its id", when.getId());
                    misplaced(where + " when, its description", when.getDescriptionText());
                    expression(where + " when", when.getExpression(), rules);
                    walk(route, when.getOutputs(), names, rules, values, found);
                } catch (Refused refused) {
                    found.add(at(refused, lineOf(when)));
                }
            }
            if (choice.getOtherwise() != null) {
                try {
                    misplaced(where + " otherwise, its id", choice.getOtherwise().getId());
                    misplaced(where + " otherwise, its description", choice.getOtherwise().getDescriptionText());
                } catch (Refused refused) {
                    found.add(at(refused, lineOf(choice.getOtherwise())));
                }
                walk(route, choice.getOtherwise().getOutputs(), names, rules, values, found);
            }
        } else {
            walk(route, node.getOutputs(), names, rules, values, found);
        }
    }

    private static String required(String where, String name) throws Refused {
        if (name == null || name.isEmpty()) throw new Refused(where + ": no name");
        return name;
    }

    /**
     * A name a step sets or reads ({@link #PLAIN_NAME}); null, an option
     * left out, passes. With {@code set}, a header or exchange property a
     * step sets: not one of Camel's own ({@link #camelName}).
     */
    private static void name(String where, String what, String name, boolean set) throws Refused {
        if (name == null) return;
        if (!PLAIN_NAME.matcher(name).matches()) {
            throw new Refused(where + ": " + what + " is a plain name: letters, digits, _ . and -, starting "
                    + "with a letter or _, with no ${…}, {{…}} or prefix (" + RouteOutcome.cut(name, 60) + ")");
        }
        if (set && camelName(name)) {
            throw new Refused(where + ": " + name + " is a name of Camel's own, which a written route may "
                    + "not set: its components read their Camel… headers before a route's settings");
        }
    }

    /**
     * {@code Camel…} or {@code org.apache.camel.…}, in any case: a header a
     * component reads before its endpoint's settings ({@code CamelSqlQuery},
     * {@code CamelHttpUri}, {@code CamelFileName}), or Camel's own state
     * among the exchange properties. {@link CamelRuntime#controlName}
     * without the host's {@code Alternera…} names, which a route sets to
     * fail on purpose ({@link RouteOutcome}).
     */
    static boolean camelName(String name) {
        String lower = name.toLowerCase(java.util.Locale.ROOT);
        return lower.startsWith("camel") || lower.startsWith("org.apache.camel.");
    }

    private static void expression(String where, ExpressionDefinition expression, Rules rules) throws Refused {
        if (expression == null) return;
        String language = expression.getLanguage();
        if (language == null || !rules.languages().contains(language)) {
            throw new Refused(where + ": the language " + language + " is not allowed on this host (allowed: "
                    + String.join(", ", rules.languages().stream().sorted().toList()) + ")");
        }
        String type = expression instanceof TypedExpressionDefinition typed ? typed.getResultTypeName() : null;
        if (type != null && !type.matches("(?:java\\.lang\\.)?[A-Z][A-Za-z]*")) {
            throw new Refused(where + ": a result type is a java.lang type, not " + type);
        }
        String text = expression.getExpression();
        // A constant too: text as it is, with its placeholders filled in.
        misplaced(where, text);
        switch (language) {
            case "simple" -> simple(where, text);
            // Text as it is, never evaluated.
            case "constant" -> { }
            case "header", "exchangeProperty", "variable" -> name(where, "the " + language + " it reads", text, false);
            // Any other language may evaluate simple inside its own text,
            // as camel-jsonpath does with a path that holds ${…}, or in
            // another of its options, as tokenize does with its token,
            // endToken and groupDelimiter: none of them holds ${.
            default -> {
                for (Map.Entry<String, String> option : options(expression).entrySet()) {
                    misplaced(where, option.getValue());
                    if (option.getValue().contains("${")) {
                        String what = option.getKey().equals("expression") ? "" : " (its " + option.getKey() + ")";
                        throw new Refused(where + ": ${…} is simple's; a " + language + " expression holds none"
                                + what);
                    }
                }
            }
        }
        if (expression instanceof SingleInputTypedExpressionDefinition input && input.getSource() != null
                && !SOURCE.matcher(input.getSource()).matches()) {
            throw new Refused(where + ": source is header:<name>, exchangeProperty:<name> or variable:<name>, "
                    + "the name a plain one");
        }
        // Off on the definition too, so the engine evaluates no simple
        // even in a path the check above would have let through.
        if (expression instanceof JsonPathExpression path) path.setAllowSimple("false");
    }

    /**
     * Every text option of an expression, by name: its {@code expression}
     * and each other {@code get…} of its class that returns a String
     * ({@code token}, {@code endToken}, {@code groupDelimiter} on a
     * tokenize), so a language's option is checked without a list of its
     * own here.
     */
    static Map<String, String> options(ExpressionDefinition expression) {
        Map<String, String> options = new java.util.TreeMap<>();
        for (java.lang.reflect.Method method : expression.getClass().getMethods()) {
            String name = method.getName();
            if (!name.startsWith("get") || name.equals("getLabel") || method.getParameterCount() != 0
                    || method.getReturnType() != String.class
                    || java.lang.reflect.Modifier.isStatic(method.getModifiers())) {
                continue;
            }
            Object value;
            try {
                value = method.invoke(expression);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("reading " + name + " of " + expression.getClass().getName(), e);
            }
            if (value instanceof String text) {
                options.put(Character.toLowerCase(name.charAt(3)) + name.substring(4), text);
            }
        }
        return options;
    }

    /** {@link #endpoint(String, String, boolean, List, Rules)}, and the URI again with {@code values} filled in. */
    static void endpoint(String where, String uri, boolean dynamic, List<String> names, Rules rules,
            Map<String, String> values) throws Refused {
        endpoint(where, uri, dynamic, names, rules);
        if (uri != null && secretInPath(uri)) {
            Matcher secret = SECRET_PLACEHOLDER.matcher(uri);
            throw new Refused(where + ": " + (secret.find() ? secret.group() : SECRET + "…}}")
                    + " is in the address's path: " + PATH_RULE, null, null, true);
        }
        filled(where, uri, values);
    }

    /**
     * A URI as Camel reads it, its {@code {{NAME}}} values filled in: the
     * checks of {@link #endpoint} read the text as written, where a value
     * is still a placeholder. Filled in, the URI names the beans the text
     * names and no other (a value that is {@code #name}, encoded or inside
     * {@code RAW(…)} too), and has the options the text has: a value brings
     * none of its own with {@code &}, takes none out of Camel's sight inside
     * a {@code RAW(} it opens, and holds no {@code ?} before the text's own.
     * A URI the text gives no options may take them from a value ({@code
     * http:{{URL}}}). The refusal quotes no value.
     */
    static void filled(String where, String uri, Map<String, String> values) throws Refused {
        if (uri == null || values.isEmpty() || !PLACEHOLDER.matcher(uri).find()) return;
        String filled = fill(uri, values);
        Refused refused = new Refused(where + ": with its {{…}} values filled in, the uri names a bean or has "
                + "options it does not have as written; a value a uri reads is no #bean reference and holds "
                + "no ? or & that Camel would read as the uri's own (wrap a secret in RAW(…))");
        if (!beanOptions(filled).equals(beanOptions(uri))) throw refused;
        try {
            decodedBeans(where, filled);
        } catch (Refused e) {
            throw refused;
        }
        int question = uri.indexOf('?');
        if (question < 0) return;
        if (fill(uri.substring(0, question), values).indexOf('?') >= 0) throw refused;
        Map<String, Integer> written = optionCounts(PLACEHOLDER.matcher(uri).replaceAll("x"));
        if (written == null || !written.equals(optionCounts(filled))) throw refused;
    }

    // The #references of a URI's options, as written, in order.
    private static List<String> beanOptions(String uri) {
        List<String> out = new ArrayList<>();
        Matcher bean = BEAN_OPTION.matcher(uri);
        while (bean.find()) out.add(bean.group(1));
        return out;
    }

    /**
     * The options Camel reads from {@code uri}, each name (lower case) to
     * how many times it is given; empty without a {@code ?}, null when
     * Camel cannot read them.
     */
    static Map<String, Integer> optionCounts(String uri) {
        Map<String, Integer> counts = new java.util.TreeMap<>();
        int question = uri.indexOf('?');
        if (question < 0) return counts;
        try {
            Map<String, Object> options =
                    org.apache.camel.util.URISupport.parseQuery(uri.substring(question + 1), true, true);
            for (Map.Entry<String, Object> option : options.entrySet()) {
                counts.merge(option.getKey().toLowerCase(java.util.Locale.ROOT),
                        option.getValue() instanceof List<?> list ? list.size() : 1, Integer::sum);
            }
            return counts;
        } catch (Exception e) {
            return null;
        }
    }

    static void endpoint(String where, String uri, boolean dynamic, List<String> names, Rules rules)
            throws Refused {
        if (uri == null) throw new Refused(where + ": no uri");
        Matcher scheme = SCHEME.matcher(uri);
        if (!scheme.matches()) {
            throw new Refused(where + ": the uri " + uri + " starts with a literal component name");
        }
        String component = scheme.group(1);
        if (!component.equals("direct") && !rules.components().contains(component)) {
            throw new Refused(where + ": the component " + component + " is not allowed on this host (allowed: "
                    + String.join(", ", rules.components().stream().sorted().toList()) + ")");
        }
        if (component.equals("direct")) {
            if (dynamic) throw new Refused(where + ": a direct: call is a to, not a toD");
            String target = RouteInputs.direct(uri);
            if (target == null || target.startsWith("/")
                    || (!names.contains(target) && !rules.calls().contains(target))) {
                throw new Refused(where + ": direct:" + target + " is neither a route of this document "
                        + "nor a host route a written route may call");
            }
        }
        if (dynamic && (component.equals("sql") || component.equals("sql-stored"))) {
            int question = uri.indexOf('?');
            String query = uri.substring(component.length() + 1, question < 0 ? uri.length() : question);
            if (query.contains("${")) {
                throw new Refused(where + ": a toD fills each ${…} into its query as text; read a value "
                        + "as a parameter, :#name (a field of the body or a header), or use a to");
            }
        }
        decodedBeans(where, uri);
        Matcher bean = BEAN_OPTION.matcher(uri);
        while (bean.find()) {
            // As written, untrimmed: the name must be what WrittenRoutes
            // rewrites and Camel looks up, character for character.
            String ref = bean.group(1);
            String name = ref.startsWith("bean:") ? ref.substring("bean:".length()) : ref;
            Matcher picked = DYNAMIC_BEAN.matcher(name);
            if (picked.matches()) {
                // Which bean the call names is known only as it runs:
                // DynamicUriCheck refuses one the rules do not list.
                String pattern = picked.group(1) + "*";
                if (!dynamic) {
                    throw new Refused(where + ": #" + ref + " picks its bean as the call runs, which takes a toD");
                }
                if (!rules.beans().contains(pattern)) {
                    // Worded as the other refusals of a bean are, the
                    // group it needs named as the rules would list it.
                    throw new Refused(where + ": #" + ref + " picks a bean by ${" + picked.group(2)
                            + "} from " + pattern + ", which is not a group of beans a written route may use"
                            + " (allowed: " + rules.shown() + ")");
                }
                continue;
            }
            if (name.contains(":") || name.contains("(") || name.chars().anyMatch(Character::isWhitespace)
                    || !rules.bean(name)) {
                throw new Refused(where + ": #" + ref + " is not a bean a written route may use (allowed: "
                        + rules.shown() + ")");
            }
        }
        simple(where, uri);
    }

    /**
     * Refuses a bean reference only Camel's reading of {@code uri} shows.
     * Camel decodes each option's value and unwraps {@code RAW(…)} before
     * it takes one that starts with {@code #} as a bean's name, so {@code
     * %23name} or {@code RAW(#name)} names a bean as {@code #name} does. The
     * checks above read the text as written, and WrittenRoutes rewrites a
     * document's own bean names in that form only: every reference Camel
     * would see must be written out, {@code =#name}, character for character.
     */
    private static void decodedBeans(String where, String uri) throws Refused {
        int question = uri.indexOf('?');
        if (question < 0) return;
        java.util.Set<String> written = new java.util.HashSet<>();
        Matcher bean = BEAN_OPTION.matcher(uri);
        while (bean.find()) written.add(bean.group(1).strip());
        Map<String, Object> options;
        try {
            options = org.apache.camel.util.URISupport.parseQuery(uri.substring(question + 1), true, true);
            org.apache.camel.util.URISupport.resolveRawParameterValues(options);
        } catch (Exception e) {
            throw new Refused(where + ": the uri's options are not ones Camel can read");
        }
        for (Map.Entry<String, Object> option : options.entrySet()) {
            List<?> values = option.getValue() instanceof List<?> list ? list : List.of(option.getValue());
            for (Object value : values) {
                // As read, and decoded as Camel decodes a value outside RAW().
                String text = String.valueOf(value).strip();
                String decoded;
                try {
                    decoded = java.net.URLDecoder.decode(text, java.nio.charset.StandardCharsets.UTF_8).strip();
                } catch (IllegalArgumentException e) {
                    decoded = text;
                }
                if ((text.startsWith("#") && !written.contains(text.substring(1)))
                        || (decoded.startsWith("#") && !written.contains(decoded.substring(1)))) {
                    throw new Refused(where + ": the option " + option.getKey() + " names a bean as Camel "
                            + "decodes it; write a bean as #name, not encoded or inside RAW()");
                }
            }
        }
    }

    /**
     * The beans a component would bring to a written endpoint on its own.
     * Camel autowires a component's option (camel-sql's {@code dataSource},
     * say) from the registry's one bean of its type, and a host's
     * configuration may set one, so an endpoint that names none uses that
     * bean: a disk data source the rules do not list. For every autowired
     * option of a component the document's endpoints use and do not set,
     * the component's value must be none or a listed bean.
     */
    static void componentDefaults(CamelContext context, List<RouteDefinition> routes, Rules rules)
            throws Refused {
        List<Refused> found = new ArrayList<>();
        componentFindings(context, routes, rules, found);
        if (!found.isEmpty()) throw found.get(0);
    }

    /** {@link #componentDefaults}, every problem added to {@code found} with its step's line. */
    static void componentFindings(CamelContext context, List<RouteDefinition> routes, Rules rules,
            List<Refused> found) {
        Set<Object> listed = Collections.newSetFromMap(new IdentityHashMap<>());
        listed.addAll(rules.listed(context).values());
        for (Endpoint endpoint : endpoints(routes)) {
            Matcher scheme = SCHEME.matcher(endpoint.uri());
            if (!scheme.matches() || scheme.group(1).equals("direct")) continue;
            String name = scheme.group(1);
            if (!rules.components().contains(name)) continue;
            Component component = context.getComponent(name, true);
            if (component == null) {
                found.add(new Refused(endpoint.where() + ": this host has no component " + name, endpoint.line(), null));
                continue;
            }
            if (!(component.getComponentPropertyConfigurer() instanceof PropertyConfigurerGetter getter)) continue;
            String[] autowired = getter.getAutowiredNames();
            if (autowired == null) continue;
            // The options as Camel reads them: one inside another's RAW(…)
            // is text, not an option. Unreadable ones set nothing.
            Map<String, Integer> set = optionCounts(endpoint.uri());
            for (String option : autowired) {
                if (set != null && set.containsKey(option.toLowerCase(java.util.Locale.ROOT))) continue;
                Object value = getter.getOptionValue(component, option, true);
                if (value != null && !listed.contains(value)) {
                    found.add(new Refused(endpoint.where() + ": the " + name + " component's " + option
                            + " is a bean of this host's that a written route may not use; name one in the uri, "
                            + option + "=#<bean> (allowed: " + rules.shown() + ")",
                            endpoint.line(), null));
                }
            }
        }
    }

    /** A {@code to} or {@code toD} of a route: where it is, its uri and its line. */
    record Endpoint(String route, String where, String uri, Integer line) {}

    /** Every {@code to} and {@code toD} of the routes, in order. */
    static List<Endpoint> endpoints(List<RouteDefinition> routes) {
        List<Endpoint> out = new ArrayList<>();
        for (RouteDefinition route : routes) {
            String name = route.getInput() == null ? null : RouteInputs.direct(route.getInput().getEndpointUri());
            endpoints(name, label(route), route.getOutputs(), out);
        }
        return out;
    }

    private static void endpoints(String route, String label, List<ProcessorDefinition<?>> nodes,
            List<Endpoint> out) {
        if (nodes == null) return;
        for (ProcessorDefinition<?> node : nodes) {
            String where = "route " + label + ", " + node.getShortName();
            if (node instanceof ToDefinition to) out.add(new Endpoint(route, where, to.getUri(), lineOf(node)));
            if (node instanceof ToDynamicDefinition to) {
                out.add(new Endpoint(route, where, to.getUri(), lineOf(node)));
            }
            if (node instanceof ChoiceDefinition choice) {
                for (WhenDefinition when : choice.getWhenClauses()) endpoints(route, label, when.getOutputs(), out);
                if (choice.getOtherwise() != null) endpoints(route, label, choice.getOtherwise().getOutputs(), out);
            } else {
                endpoints(route, label, node.getOutputs(), out);
            }
        }
    }

    /** Every {@code ${…}} in {@code text} is one {@link #SIMPLE} allows. */
    static void simple(String where, String text) throws Refused {
        if (text == null) return;
        int from = 0;
        while (true) {
            int start = text.indexOf("${", from);
            if (start < 0) return;
            int end = text.indexOf('}', start);
            if (end < 0) throw new Refused(where + ": ${ without }");
            String inside = text.substring(start + 2, end).trim();
            if (inside.contains("${") || !SIMPLE.matcher(inside).matches()) {
                throw new Refused(where + ": ${" + inside + "} is not allowed in a written route: "
                        + "it may read the body and its [indexes], a header, exchangeProperty or "
                        + "variable by name, ids, an exception's message, date: and random()");
            }
            from = end + 1;
        }
    }
}
