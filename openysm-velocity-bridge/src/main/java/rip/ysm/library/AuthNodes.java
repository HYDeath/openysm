package rip.ysm.library;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * The permissions that open private models: {@code openysm.auth.<model>} and {@code openysm.auth.folder.<folder>}, with the name in small
 * letters. Every sign outside a-z 0-9 _ . - used to count as "_", so that one permission opened all folders whose Chinese names are of the
 * same length. This short form, and the one with "_" for blanks, still count as long as they fit only one name of all that are there.
 */
public final class AuthNodes {

    private static final String MODEL = "openysm.auth.";
    private static final String FOLDER = "openysm.auth.folder.";
    private static final String ALL_FOLDERS = "openysm.auth.folder.*";
    private static final String NO_FOLDER = "openysm.auth.folder./"; // none can have this name
    private static final int MAX_NAMES_IN_A_LINE = 10;

    /** @param unclear short forms that fit others as well */
    private record Nodes(List<String> open, List<String> unclear) {
    }

    private final Object madeFor;
    private final boolean allSeen;
    private final Set<String> told;
    private final Map<String, Nodes> byModel = new HashMap<>();
    private final Map<String, Set<String>> modelsByForm = new HashMap<>();
    private final Map<String, Set<String>> foldersByForm = new HashMap<>();

    /**
     * @param madeFor  what {@link #isFor} knows it by
     * @param unusable private models that are there but cannot be used now: a short form that fits one of them as well opens nothing
     * @param allSeen  false: a private folder could not be read, so that nobody knows what else a short form fits
     * @param told     the permissions that were reported already
     */
    public AuthNodes(Object madeFor, Collection<String> privateModels, Collection<String> unusable, boolean allSeen, Set<String> told) {
        this.madeFor = madeFor;
        this.allSeen = allSeen;
        this.told = told;
        for (Collection<String> models : List.of(privateModels, unusable)) {
            for (String model : models) {
                collect(modelsByForm, model);
                collect(foldersByForm, folderOf(model));
            }
        }
        for (String model : privateModels) {
            Nodes nodes = new Nodes(new ArrayList<>(), new ArrayList<>());
            add(nodes, MODEL, model, modelsByForm);
            add(nodes, FOLDER, folderOf(model), foldersByForm);
            byModel.put(model, nodes);
        }
    }

    public boolean isFor(Object list) {
        return madeFor == list;
    }

    /** Whether the permissions open this model, which is a private one of the list. */
    public boolean allow(String model, Predicate<String> has, Consumer<String> warning) {
        Nodes nodes = byModel.get(model);
        if (has.test("openysm.auth.*")) {
            return true;
        }
        boolean expands = expands(has);
        if (has.test(ALL_FOLDERS) && !expands) {
            return true;
        }
        if (nodes == null) {
            return false;
        }
        if (expands && nodes.open().stream().filter(AuthNodes::isOfFolder).allMatch(has)) {
            return true; // one no, in whichever form, and the owner took this folder out
        }
        for (String node : nodes.open()) {
            if (!(expands && isOfFolder(node)) && has.test(node)) {
                return true;
            }
        }
        for (String node : nodes.unclear()) {
            if (expands && isOfFolder(node)) {
                continue;
            }
            String line = allSeen ? node : node + " unread"; // it may fit several once the folder can be read again
            if (!told.contains(line) && has.test(node) && told.add(line)) {
                warning.accept(explain(node));
            }
        }
        return false;
    }

    /** For a model that is not allowed: whether that is only so because the permission is a short form that fits others as well. */
    public boolean isUnclear(String model, Predicate<String> has) {
        Nodes nodes = byModel.get(model);
        boolean expands = expands(has);
        return nodes != null && nodes.unclear().stream().anyMatch(node -> !(expands && isOfFolder(node)) && has.test(node));
    }

    /** Whether the permission plugin itself, as LuckPerms does, says yes to every folder because of the "*", unless there is an entry for just this one. */
    private static boolean expands(Predicate<String> has) {
        return has.test(ALL_FOLDERS) && has.test(NO_FOLDER);
    }

    private static boolean isOfFolder(String node) {
        return node.startsWith(FOLDER);
    }

    private String explain(String node) {
        boolean folder = node.startsWith(FOLDER) && foldersByForm.containsKey(formIn(node, FOLDER));
        String prefix = folder ? FOLDER : MODEL;
        Set<String> names = (folder ? foldersByForm : modelsByForm).get(formIn(node, prefix));
        List<String> exact = names.stream().limit(MAX_NAMES_IN_A_LINE).map(name -> prefix + name).toList();
        return "The permission " + node + (names.size() > 1 ? " fits " + names.size() + " private " + (folder ? "folders" : "models")
                + (names.contains(formIn(node, prefix)) ? " and opens only the one of exactly this name." : " and opens none of them.")
                : " is a short form and opens nothing while a private folder cannot be read.") + " Give the exact one: "
                + String.join(", ", exact) + (names.size() > exact.size() ? ", ..." : "");
    }

    private static String formIn(String node, String prefix) {
        String form = node.substring(prefix.length());
        return prefix.equals(FOLDER) && form.endsWith(".*") ? form.substring(0, form.length() - 2) : form;
    }

    private static void collect(Map<String, Set<String>> byForm, String name) {
        for (String form : forms(name)) {
            byForm.computeIfAbsent(form, key -> new TreeSet<>()).add(name.toLowerCase(Locale.ROOT));
        }
    }

    private void add(Nodes nodes, String prefix, String name, Map<String, Set<String>> byForm) {
        boolean exact = true;
        for (String form : forms(name)) {
            List<String> list = exact || allSeen && byForm.get(form).size() == 1 ? nodes.open() : nodes.unclear();
            list.add(prefix + form);
            if (prefix.equals(FOLDER)) {
                list.add(prefix + form + ".*");
            }
            exact = false;
        }
    }

    /** The exact one first. */
    private static Set<String> forms(String name) {
        String exact = name.toLowerCase(Locale.ROOT);
        Set<String> forms = new LinkedHashSet<>();
        forms.add(exact);
        forms.add(exact.replaceAll("\\s", "_"));
        forms.add(exact.replaceAll("[^a-z0-9_.-]", "_"));
        return forms;
    }

    private static String folderOf(String model) {
        int slash = model.indexOf('/');
        return slash >= 0 ? model.substring(0, slash) : model;
    }
}
