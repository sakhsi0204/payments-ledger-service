package com.sakshigautam.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import com.sakshigautam.ledger.common.ErrorCode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/** The front page is static and builds itself from the API description, so these are the parts that could drift. */
@IntegrationTest
class FrontPageIT {

    private static final Path STATIC = Path.of("src/main/resources/static");

    @Autowired
    MockMvcTester mvc;

    @Test
    void opensWithoutAKey() {
        assertThat(mvc.get().uri("/").accept(MediaType.TEXT_HTML)).hasStatus(200).hasForwardedUrl("index.html");
        assertThat(mvc.get().uri("/index.html")).hasStatus(200).bodyText().contains("Payments Ledger");
        assertThat(mvc.post().uri("/index.html")).hasStatus(401);
    }

    @Test
    void everyFileItNamesExistsAndIsPublic() throws IOException {
        try (Stream<Path> files = Files.walk(STATIC)) {
            for (Path file : files.filter(path -> path.toString().matches(".*\\.(html|css|js)")).toList()) {
                List<String> named = Pattern.compile("(?:href|src)=\"(console/[^\"]+)\"|(?:from|url\\() ?['\"]\\./([^'\"]+)['\"]")
                        .matcher(Files.readString(file)).results()
                        .map((MatchResult match) -> match.group(1) != null ? "/" + match.group(1) : "/console/" + match.group(2)).toList();
                for (String url : named) {
                    assertThat(mvc.get().uri(url)).as(file + " names " + url).hasStatus(200);
                }
            }
        }
    }

    @Test
    void loadsNothingFromOtherSites() throws IOException {
        assertThat(mvc.get().uri("/console/img/grafana.webp")).hasStatus(200);
        String page = Files.readString(STATIC.resolve("index.html")) + Files.readString(STATIC.resolve("console/console.css"));
        assertThat(page).doesNotContainPattern("(src=\"|url\\(\"|stylesheet\" href=\")https?:");
    }

    @Test
    void theTestResultsAreTheOnesInTheReadme() throws IOException {
        String results = Files.readString(Path.of("README.md")).split("## Results")[1];
        String evidence = Files.readString(STATIC.resolve("console/evidence.js"));
        List<String> figures = Pattern.compile("(?m)^  \\['([\\d,]+)'").matcher(evidence).results().map(match -> match.group(1)).toList();
        assertThat(figures).hasSize(3).allSatisfy(figure -> assertThat(results).contains(figure));

        List<String> speeds = Pattern.compile("(?m)^\\| (?:Steady|Full speed)[^|]*\\| (?:Row|Optimistic) \\| (\\d+) \\|").matcher(results)
                .results().map(match -> match.group(1)).toList();
        assertThat(Pattern.compile("(?m)^  \\['[^']+', (\\d+), (\\d+)\\],$").matcher(evidence).results()
                .flatMap(match -> Stream.of(match.group(1), match.group(2)))).hasSize(6).containsExactlyElementsOf(speeds);
    }

    @Test
    void explainsEveryErrorCodeWithItsStatus() throws IOException {
        String errors = Files.readString(STATIC.resolve("console/errors.js"));
        assertThat(Pattern.compile("(?m)^  (\\w+): \\[(\\d+), '.+'\\],$").matcher(errors).results()
                .collect(Collectors.toMap(match -> match.group(1), match -> Integer.valueOf(match.group(2)))))
                .isEqualTo(Arrays.stream(ErrorCode.values()).collect(Collectors.toMap(Enum::name, code -> code.status().value())));
    }

    @Test
    void theApiDescriptionHasWhatThePageReads() throws Exception {
        String docs = mvc.get().uri("/v3/api-docs").exchange().getResponse().getContentAsString();
        assertThat(JsonPath.<List<String>>read(docs, "$.components.schemas.Problem.properties.code.enum"))
                .hasSameSizeAs(ErrorCode.values());
        assertThat(JsonPath.<List<String>>read(docs, "$.paths[*][*].summary")).hasSize(15).doesNotContainNull();
        assertThat(JsonPath.<List<List<String>>>read(docs, "$.paths[*][*].tags").stream().flatMap(List::stream).distinct())
                .containsExactlyInAnyOrder("Accounts", "Holds", "Reconciliation", "Transfers and deposits");
    }
}
