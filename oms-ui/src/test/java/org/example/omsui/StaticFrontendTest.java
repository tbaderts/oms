package org.example.omsui;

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

    /** The two paths of the OMSLab flask: the glass and the contents (SPEC-0179). */
    private static final List<String> FLASK = List.of(
            "M23 8H41M26 8V20.97A19 19 0 1 0 38 20.97V8",
            "M20.46 46H26V40H37V34H44.54A13.5 13.5 0 0 1 20.46 46Z");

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

    /** SPEC-0179 AC-3: the browser tab shows OMSLab and the flask. */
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
        assertThat(icon.body()).contains(FLASK);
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
