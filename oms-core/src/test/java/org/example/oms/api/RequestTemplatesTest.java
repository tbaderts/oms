package org.example.oms.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

/** SPEC-0145 AC-9: the request templates can be sent as they are, so each command carries the id the API asks for. */
class RequestTemplatesTest {

    private static final Pattern TYPE = Pattern.compile("\"type\"\\s*:\\s*\"(\\w+Cmd)\"");
    private static final Pattern COMMAND_ID = Pattern.compile("\"commandId\"\\s*:\\s*\"[^\"]+\"");

    @Test
    void everyTemplateCommandButACreateHasACommandId() throws IOException {
        List<String> checked = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        for (Path file : templates()) {
            // Requests are separated by a line that starts with ###.
            for (String request : Files.readString(file).split("(?m)^###.*$")) {
                Matcher type = TYPE.matcher(request);
                if (!type.find() || type.group(1).equals("OrderCreateCmd")) {
                    continue;
                }
                String name = file.getFileName() + ": " + type.group(1);
                checked.add(name);
                if (!COMMAND_ID.matcher(request).find()) {
                    missing.add(name);
                }
            }
        }
        assertThat(checked).as("commands found in the templates").hasSizeGreaterThanOrEqualTo(8);
        assertThat(missing).as("commands without a commandId").isEmpty();
    }

    private static List<Path> templates() throws IOException {
        try (Stream<Path> files = Files.list(Path.of("../tools/api-templates"))) {
            return Stream.concat(files.filter(file -> file.toString().endsWith(".http")), Stream.of(Path.of("rest.http")))
                    .toList();
        }
    }
}
