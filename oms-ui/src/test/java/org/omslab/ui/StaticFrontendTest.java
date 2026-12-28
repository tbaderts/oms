package org.omslab.ui;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

/**
 * The jar serves the Vite build (SPEC-0110 AC-3): {@code /} is the Vite {@code index.html}, and every
 * script and stylesheet it references answers 200. The build is on the classpath because
 * {@code processResources} depends on {@code copyReactBuild}.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class StaticFrontendTest {

    private static final Pattern SCRIPT_SRC = Pattern.compile("<script\\b[^>]*\\bsrc=\"([^\"]+)\"");
    private static final Pattern STYLESHEET_HREF =
            Pattern.compile("<link\\b(?=[^>]*\\brel=\"stylesheet\")[^>]*\\bhref=\"([^\"]+)\"");

    private static final Pattern ICON_HREF =
            Pattern.compile("<link\\b(?=[^>]*\\brel=\"icon\")[^>]*\\bhref=\"([^\"]+)\"");

    private static final Pattern DRAWN_PATH = Pattern.compile("<path\\s[^>]*?\\bd=\"([^\"]+)\"");

    /** The simplified OMSLab flask for small sizes: a heavier glass, and contents in two steps (SPEC-0181). */
    private static final List<String> SMALL_FLASK = List.of(
            "M22 7H42M26 8V20A20 20 0 1 0 38 20V8",
            "M17.5 44H32V34H46.5A15.6 15.6 0 0 1 17.5 44Z");

    @LocalServerPort
    private int port;

    private final HttpClient http = HttpClient.newHttpClient();

    @Test
    void indexAndEveryReferencedAssetAnswer200() throws Exception {
        HttpResponse<String> index = get("/");
        assertThat(index.statusCode()).isEqualTo(200);
        assertThat(index.headers().firstValue("Content-Type")).hasValueSatisfying(
                type -> assertThat(type).startsWith("text/html"));
        String html = index.body();
        assertThat(html).contains("<div id=\"root\">").contains("<script type=\"module\"");

        List<String> scripts = all(SCRIPT_SRC, html);
        List<String> stylesheets = all(STYLESHEET_HREF, html);
        assertThat(scripts).as("scripts referenced by index.html").isNotEmpty();
        assertThat(stylesheets).as("stylesheets referenced by index.html").isNotEmpty();

        for (String asset : concat(scripts, stylesheets)) {
            assertThat(get(asset).statusCode()).as("GET %s", asset).isEqualTo(200);
        }
    }

    /** SPEC-0179 AC-3, SPEC-0181 AC-4: the browser tab shows OMSLab and the simplified flask. */
    @Test
    void theTabIsOmsLab() throws Exception {
        String html = get("/").body();
        assertThat(html).contains("<title>OMSLab</title>");
        assertThat(html).containsPattern("<meta\\s+name=\"description\"\\s+content=\"[^\"]*OMSLab");

        List<String> icons = all(ICON_HREF, html);
        assertThat(icons).as("icons linked by index.html").hasSize(1);
        HttpResponse<String> icon = get(icons.getFirst());
        assertThat(icon.statusCode()).isEqualTo(200);
        assertThat(icon.headers().firstValue("Content-Type")).hasValueSatisfying(
                type -> assertThat(type).startsWith("image/svg+xml"));
        assertThat(all(DRAWN_PATH, icon.body())).isEqualTo(SMALL_FLASK);
    }

    private HttpResponse<String> get(String path) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).GET().build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private static List<String> all(Pattern pattern, String html) {
        List<String> found = new ArrayList<>();
        Matcher matcher = pattern.matcher(html);
        while (matcher.find()) {
            found.add(matcher.group(1));
        }
        return found;
    }

    private static List<String> concat(List<String> a, List<String> b) {
        List<String> all = new ArrayList<>(a);
        all.addAll(b);
        return all;
    }
}
