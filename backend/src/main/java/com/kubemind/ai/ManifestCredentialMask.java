package com.kubemind.ai;

import com.kubemind.k8s.ManifestValidation;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.error.Mark;
import org.yaml.snakeyaml.error.MarkedYAMLException;
import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.NodeTuple;
import org.yaml.snakeyaml.nodes.ScalarNode;
import org.yaml.snakeyaml.nodes.SequenceNode;
import org.yaml.snakeyaml.nodes.Tag;

import java.io.StringReader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Hides the credentials in a Kubernetes manifest before it goes to the model,
 * without damaging the manifest — and, for the editing surface, reversibly.
 *
 * {@link Redactor#redactText} alone is the wrong tool for YAML, in three ways:
 * <ul>
 *   <li>It can't see structure. A container's {@code name: DB_PASSWORD} and
 *       {@code value: hunter2} are two lines that mean nothing to a text pattern
 *       until they are read together, and a Secret's {@code data} is credentials
 *       whatever its keys happen to be called.</li>
 *   <li>It reads across lines. A volume's {@code secret:} followed by
 *       {@code secretName: x} on the next line is, to it, a credential named
 *       "secret" whose value is {@code secretName:} — and what comes out,
 *       {@code secret:} then {@code [REDACTED] x}, is no longer YAML.</li>
 *   <li>Its mask is one-way. Edit-with-AI hands the model's output back to the
 *       editor, so a plain mask would sit where the real value was until Apply
 *       wrote it to the cluster.</li>
 * </ul>
 *
 * So the parsed node tree decides <em>what</em> to hide, and the original text is
 * where it gets hidden: each sensitive scalar's exact source range is swapped for
 * a numbered placeholder, every other character stays as it was, and
 * {@link Masked#restore} puts the original slices back. What counts as a
 * credential is still {@link Redactor}'s decision — this adds the structure, not
 * a second set of patterns.
 */
final class ManifestCredentialMask {

    private static final String PREFIX = ManifestValidation.MASK_PLACEHOLDER_PREFIX;
    private static final String SUFFIX = "__";
    private static final Pattern PLACEHOLDER = Pattern.compile(Pattern.quote(PREFIX) + "\\d+" + SUFFIX);

    /**
     * What {@code kubectl apply} leaves on an object: a JSON copy of the whole
     * manifest, credentials included, in a form no pattern here would recognise.
     * Nothing a model needs — the same content is in the manifest proper.
     */
    private static final String LAST_APPLIED = "kubectl.kubernetes.io/last-applied-configuration";

    /** A "#" that opens a comment: at the start of a line, or after whitespace. */
    private static final Pattern COMMENT = Pattern.compile("(?m)(?:^|(?<=[ \\t]))#.*$");

    private ManifestCredentialMask() {}

    /** A manifest that couldn't be inspected, and so can't be vouched for. Its message is safe to show. */
    static final class UnmaskableManifestException extends RuntimeException {
        UnmaskableManifestException(String message) {
            super(message);
        }
    }

    /**
     * @param yaml      the manifest with every credential replaced by a placeholder
     * @param originals placeholder → the exact source text it stands for. Holds
     *                  the credentials themselves: never log or store it.
     */
    record Masked(String yaml, Map<String, String> originals) {

        /** Puts the real values back into text the model produced from {@link #yaml}. */
        String restore(String text) {
            String out = text;
            for (var entry : originals.entrySet()) {
                out = out.replace(entry.getKey(), entry.getValue());
            }
            return out;
        }
    }

    /**
     * For surfaces where the model only reads the manifest (Explain, Analyze):
     * the same masking, with the plain {@link Redactor#MASK} in place of numbered
     * placeholders. Falls back to the text-only pass when the input isn't
     * parseable YAML — pasted, half-written manifests are exactly what Analyze is
     * for, and blunt redaction beats sending them raw.
     */
    static String redactForReading(String yaml) {
        if (yaml == null || yaml.isBlank()) return yaml;
        try {
            return PLACEHOLDER.matcher(mask(yaml).yaml()).replaceAll(Matcher.quoteReplacement(Redactor.MASK));
        } catch (UnmaskableManifestException e) {
            return Redactor.redactText(yaml);
        }
    }

    /**
     * @throws UnmaskableManifestException if the text can't be parsed or checked.
     *         Fails closed on purpose: the caller must not send it on unmasked.
     */
    static Masked mask(String yaml) {
        if (yaml.contains(PREFIX)) {
            // A leftover from an earlier round would collide with this round's
            // numbering, and restore() would then write one field's credential
            // into another.
            throw new UnmaskableManifestException(
                "The manifest still contains a " + PREFIX + "n" + SUFFIX + " placeholder from an earlier AI edit. "
                + "Put the real value back first.");
        }

        List<int[]> ranges = sensitiveRanges(yaml);
        StringBuilder out = new StringBuilder(yaml.length());
        Map<String, String> originals = new LinkedHashMap<>();
        int cursor = 0;
        for (int[] range : ranges) {
            String placeholder = PREFIX + (originals.size() + 1) + SUFFIX;
            originals.put(placeholder, yaml.substring(range[0], range[1]));
            out.append(yaml, cursor, range[0]).append(placeholder);
            cursor = range[1];
        }
        out.append(yaml, cursor, yaml.length());
        String masked = out.toString();

        // The ranges come from the parser's own offsets. Rather than trust that
        // they landed where intended, look at the result the way the model will:
        // it has to still be YAML, and nothing in it may still look sensitive.
        if (!ranges.isEmpty() && !sensitiveRanges(masked).isEmpty()) {
            throw new UnmaskableManifestException(
                "Credentials in this manifest couldn't be reliably hidden from the model. Edit it by hand instead.");
        }
        return new Masked(masked, Collections.unmodifiableMap(originals));
    }

    /** Source ranges {start, end} to hide, in document order and never overlapping. */
    private static List<int[]> sensitiveRanges(String yaml) {
        Finder finder = new Finder(yaml);
        try {
            for (Node document : new Yaml().composeAll(new StringReader(yaml))) {
                finder.visit(document, null, Scope.SCHEMA);
            }
        } catch (UnmaskableManifestException e) {
            throw e;
        } catch (MarkedYAMLException e) {
            // Only the parser's own description and a line number: its full
            // message quotes the offending source line, credentials and all.
            Mark at = e.getProblemMark();
            String where = at == null ? ""
                : " (line " + (at.getLine() + 1) + (e.getProblem() != null ? ": " + e.getProblem() : "") + ")";
            throw new UnmaskableManifestException("The YAML doesn't parse" + where
                + ", so credentials in it can't be hidden from the model. Fix the syntax first.");
        } catch (RuntimeException e) {
            throw new UnmaskableManifestException(
                "The YAML doesn't parse, so credentials in it can't be hidden from the model. Fix the syntax first.");
        }
        finder.addComments();

        List<int[]> ranges = finder.ranges;
        ranges.sort(Comparator.comparingInt(r -> r[0]));
        List<int[]> accepted = new ArrayList<>(ranges.size());
        int coveredUntil = 0;
        for (int[] range : ranges) {
            if (range[0] < coveredUntil) continue; // already inside a hidden scalar
            accepted.add(range);
            coveredUntil = range[1];
        }
        return accepted;
    }

    /** Where in the manifest a value sits, which decides how much its key can be trusted to say. */
    private enum Scope {
        /** Kubernetes' own field names: {@code secretName}, {@code tokenExpirationSeconds}. A
         *  credential-sounding word in one of those is the schema talking, not the user. */
        SCHEMA,
        /** Under {@code data}/{@code stringData}: the keys are the user's own names, read the
         *  way an env var's name is — {@code DB_PASSWORD} marks its value. */
        DATA,
        /** The same, inside a Secret: credentials by definition, whatever the keys say. */
        SECRET_DATA
    }

    private static final class Finder {

        private final String source;
        private final List<int[]> ranges = new ArrayList<>();
        private final Set<Node> seen = Collections.newSetFromMap(new IdentityHashMap<>());

        Finder(String source) {
            this.source = source;
        }

        /**
         * @param ownerKey the mapping key this node is the value of (carried
         *                 through sequences, so a list's items know their key)
         */
        void visit(Node node, String ownerKey, Scope scope) {
            if (node == null) return;
            if (!seen.add(node)) {
                // The composer hands back the same node for an alias. One piece
                // of text standing for a value in two places is more than a
                // text-range swap can keep track of — and nothing Kubernetes
                // emits uses them.
                throw new UnmaskableManifestException(
                    "YAML anchors and aliases (&name / *name) aren't supported by Edit with AI. Write the values out.");
            }
            if (node instanceof MappingNode mapping) {
                visitMapping(mapping, scope);
            } else if (node instanceof SequenceNode sequence) {
                for (Node item : sequence.getValue()) {
                    visit(item, ownerKey, scope);
                }
            } else if (node instanceof ScalarNode scalar && isCredential(ownerKey, scalar, scope)) {
                hide(scalar);
            }
        }

        private static boolean isCredential(String ownerKey, ScalarNode scalar, Scope scope) {
            if (scope == Scope.SECRET_DATA) return true;
            // `automountServiceAccountToken: false`: hiding a switch hides nothing,
            // and buries the setting a reader came for.
            if (Tag.BOOL.equals(scalar.getTag())) return false;
            // `registry/auth:1.2` is an image and its tag, but reads exactly like
            // `auth: 1.2` to a pattern looking for an assignment.
            if ("image".equals(ownerKey)) return false;
            return (scope == Scope.DATA && Redactor.isSensitiveName(ownerKey)) || looksSensitive(ownerKey, scalar);
        }

        private void visitMapping(MappingNode mapping, Scope scope) {
            boolean isSecret = "Secret".equals(scalarValueOf(mapping, "kind"));
            // `- name: DB_PASSWORD` / `value: hunter2`: the name is what marks the value.
            boolean credentialEntry = Redactor.isSensitiveName(scalarValueOf(mapping, "name"));

            for (NodeTuple tuple : mapping.getValue()) {
                String key = tuple.getKeyNode() instanceof ScalarNode k ? k.getValue() : null;
                Node value = tuple.getValueNode();
                boolean hideOutright = (credentialEntry && "value".equals(key)) || LAST_APPLIED.equals(key);
                if (hideOutright && value instanceof ScalarNode scalar) {
                    seen.add(scalar);
                    hide(scalar);
                    continue;
                }
                boolean dataBlock = "data".equals(key) || "stringData".equals(key);
                visit(value, key, scope == Scope.SECRET_DATA || (dataBlock && isSecret) ? Scope.SECRET_DATA
                    : dataBlock ? Scope.DATA : scope);
            }
        }

        /**
         * Asks Redactor about the entry as one line. Written with "=" because a
         * manifest entry is always an assignment: after ": " Redactor lets
         * status words through, as in a log's {@code token: expired}.
         */
        private static boolean looksSensitive(String ownerKey, ScalarNode scalar) {
            String line = ownerKey != null ? ownerKey + "=" + scalar.getValue() : scalar.getValue();
            return !Redactor.redactText(line).equals(line);
        }

        private void hide(ScalarNode scalar) {
            String value = scalar.getValue();
            if (value == null || value.isBlank() || Tag.NULL.equals(scalar.getTag())) return; // nothing there
            if (PLACEHOLDER.matcher(value).matches()) return;                                  // already hidden

            int start = offsetOf(scalar.getStartMark());
            int end = offsetOf(scalar.getEndMark());
            // A block scalar's end mark sits past its trailing line break; taking
            // that along would pull the next key up onto this line.
            while (end > start && Character.isWhitespace(source.charAt(end - 1))) end--;
            if (end > start) ranges.add(new int[] {start, end});
        }

        /**
         * Comments aren't nodes, so the walk above never sees them — but a
         * commented-out {@code # password: hunter2} is as real as a live one.
         * A "#" inside a quoted string can be mistaken for a comment here; that
         * only matters if what follows it looks like a credential, in which case
         * the scalar around it has already been hidden and this range is dropped
         * as overlapping.
         */
        void addComments() {
            Matcher comment = COMMENT.matcher(source);
            while (comment.find()) {
                int start = comment.start() + 1;
                while (start < comment.end() && source.charAt(start) == ' ') start++;
                String body = source.substring(start, comment.end());
                if (body.isBlank() || PLACEHOLDER.matcher(body.strip()).matches()) continue;
                if (!Redactor.redactText(body).equals(body)) {
                    ranges.add(new int[] {start, comment.end()});
                }
            }
        }

        private static String scalarValueOf(MappingNode mapping, String key) {
            for (NodeTuple tuple : mapping.getValue()) {
                if (tuple.getKeyNode() instanceof ScalarNode k && key.equals(k.getValue())
                    && tuple.getValueNode() instanceof ScalarNode v) {
                    return v.getValue();
                }
            }
            return null;
        }

        /** SnakeYAML counts code points; Java strings index UTF-16 units. */
        private int offsetOf(Mark mark) {
            return source.offsetByCodePoints(0, mark.getIndex());
        }
    }
}
