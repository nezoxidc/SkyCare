package ru.skycare;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Правила структуры кода, проверяемые по импортам в исходниках (без ArchUnit — он требует отдельной зависимости):
 * слои не нарушают направление зависимостей, модули не образуют циклов.
 */
class ArchitectureTest {
    private static final Path ROOT = Path.of("src/main/java/ru/skycare");
    private static final Set<String> LAYERS = Set.of("domain", "application", "infra", "web");
    private static final Set<String> SHARED = Set.of("common", "config");
    private static final Pattern IMPORT = Pattern.compile("^import (?:static )?([\\w.]+);", Pattern.MULTILINE);
    private static final Pattern PACKAGE = Pattern.compile("^package ([\\w.]+);", Pattern.MULTILINE);

    private record Source(Path file, String pkg, List<String> imports) {
        String module() { return moduleOf(pkg); }
        String layer() { return layerOf(pkg); }
    }

    /** Модуль = первый сегмент после ru.skycare (для partner — два сегмента: partner.hotel). */
    static String moduleOf(String pkg) {
        String[] p = pkg.split("\\.");
        if (p.length < 3) return "";
        if (p[2].equals("partner")) return p.length > 3 ? "partner." + p[3] : "partner";
        return p[2];
    }

    static String layerOf(String pkg) {
        String[] p = pkg.split("\\.");
        int i = p.length > 2 && p[2].equals("partner") ? 4 : 3;
        return p.length > i && LAYERS.contains(p[i]) ? p[i] : "";
    }

    private static List<Source> sources() throws IOException {
        List<Source> out = new ArrayList<>();
        try (Stream<Path> files = Files.walk(ROOT)) {
            for (Path f : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                String text = Files.readString(f);
                Matcher pm = PACKAGE.matcher(text);
                if (!pm.find()) continue;
                List<String> imports = new ArrayList<>();
                Matcher im = IMPORT.matcher(text);
                while (im.find()) imports.add(im.group(1));
                out.add(new Source(f, pm.group(1), imports));
            }
        }
        return out;
    }

    private static boolean isOwn(String fqn) { return fqn.startsWith("ru.skycare."); }

    @Test
    void domainDoesNotKnowAboutWebInfraOrApplication() throws IOException {
        List<String> violations = new ArrayList<>();
        for (Source s : sources()) {
            if (!s.layer().equals("domain")) continue;
            for (String imp : s.imports()) {
                boolean upward = isOwn(imp) && Set.of("web", "infra", "application").contains(layerOf(pkgOf(imp)));
                boolean webFramework = imp.startsWith("org.springframework.web") || imp.startsWith("org.springframework.http");
                if (upward || webFramework) violations.add(s.file() + " -> " + imp);
            }
        }
        assertTrue(violations.isEmpty(), "domain зависит от внешних слоёв: " + violations);
    }

    @Test
    void applicationDoesNotKnowAboutWebOrInfra() throws IOException {
        List<String> violations = new ArrayList<>();
        for (Source s : sources()) {
            if (!s.layer().equals("application")) continue;
            for (String imp : s.imports()) {
                if (isOwn(imp) && Set.of("web", "infra").contains(layerOf(pkgOf(imp)))) {
                    violations.add(s.file() + " -> " + imp);
                }
            }
        }
        assertTrue(violations.isEmpty(), "application зависит от web/infra: " + violations);
    }

    @Test
    void controllersDoNotTouchRepositoriesOrInfra() throws IOException {
        List<String> violations = new ArrayList<>();
        for (Source s : sources()) {
            if (!s.layer().equals("web")) continue;
            for (String imp : s.imports()) {
                boolean infra = isOwn(imp) && layerOf(pkgOf(imp)).equals("infra");
                if (infra || imp.endsWith("Repository")) violations.add(s.file() + " -> " + imp);
            }
        }
        assertTrue(violations.isEmpty(), "web обращается к репозиториям/infra: " + violations);
    }

    @Test
    void infraIsPrivateToItsModule() throws IOException {
        List<String> violations = new ArrayList<>();
        for (Source s : sources()) {
            if (s.module().equals("config")) continue;   // конфигурация собирает приложение, ей можно
            for (String imp : s.imports()) {
                if (isOwn(imp) && layerOf(pkgOf(imp)).equals("infra") && !moduleOf(pkgOf(imp)).equals(s.module())) {
                    violations.add(s.file() + " -> " + imp);
                }
            }
        }
        assertTrue(violations.isEmpty(), "чужой infra: " + violations);
    }

    @Test
    void modulesHaveNoCycles() throws IOException {
        Map<String, Set<String>> graph = new HashMap<>();
        for (Source s : sources()) {
            String from = s.module();
            if (from.isEmpty() || SHARED.contains(from)) continue;
            for (String imp : s.imports()) {
                if (!isOwn(imp)) continue;
                String to = moduleOf(pkgOf(imp));
                if (to.isEmpty() || SHARED.contains(to) || to.equals(from)) continue;
                graph.computeIfAbsent(from, k -> new HashSet<>()).add(to);
            }
        }
        for (String start : graph.keySet()) {
            List<String> path = new ArrayList<>();
            assertTrue(!reaches(graph, start, start, new HashSet<>(), path),
                    "цикл между модулями: " + start + " -> " + path);
        }
    }

    private static boolean reaches(Map<String, Set<String>> g, String node, String target, Set<String> seen,
                                   List<String> path) {
        for (String next : g.getOrDefault(node, Set.of())) {
            path.add(next);
            if (next.equals(target)) return true;
            if (seen.add(next) && reaches(g, next, target, seen, path)) return true;
            path.remove(path.size() - 1);
        }
        return false;
    }

    /** Пакет класса из полного имени импорта: отрезаем имя класса (и имя вложенного класса, если есть). */
    private static String pkgOf(String fqn) {
        String[] p = fqn.split("\\.");
        int end = p.length;
        while (end > 0 && Character.isUpperCase(p[end - 1].charAt(0))) end--;
        return String.join(".", Arrays.copyOf(p, end));
    }
}
