package org.bhantar.contest.problems;

import java.io.IOException;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1/admin/test-bundles")
public class TestBundleController {
    private static final int MAX_TEST_CASES = 500;
    private final JdbcTemplate db;
    private final Path root;
    public TestBundleController(JdbcTemplate db, @Value("${app.artifact-root}") String root) {
        this.db = db; this.root = Path.of(root).toAbsolutePath().normalize();
    }
    public record Test(@NotNull String input, @NotNull String expected) {}
    public record Upload(@NotEmpty List<@Valid Test> tests) {}
    private static final Pattern TEST_FILE = Pattern.compile("(input|output)([1-9][0-9]*)\\.txt");
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAnyRole('AUTHOR','PLATFORM_ADMIN')")
    public Map<String,Object> upload(@Valid @RequestBody Upload request) throws Exception {
        return save(request.tests());
    }

    @PostMapping(path="/zip", consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAnyRole('AUTHOR','PLATFORM_ADMIN')")
    public Map<String,Object> uploadZip(@RequestPart("file") MultipartFile file) throws Exception {
        if (file.isEmpty() || file.getSize() > 10_000_000L)
            throw new IllegalArgumentException("ZIP must be non-empty and no larger than 10 MB");
        Map<String,byte[]> entries = new HashMap<>();
        long expandedSize = 0;
        try (ZipInputStream zip = new ZipInputStream(file.getInputStream(),StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (entry.isDirectory()) {
                    String directory = entry.getName();
                    if (!directory.equals("input/") && !directory.equals("output/"))
                        throw new IllegalArgumentException("ZIP may only contain input/ and output/ folders");
                    continue;
                }
                String name = entry.getName();
                int slash = name.indexOf('/');
                if (slash <= 0 || slash != name.lastIndexOf('/'))
                    throw new IllegalArgumentException("Each test file must be directly inside input/ or output/");
                String folder = name.substring(0,slash);
                Matcher match = TEST_FILE.matcher(name.substring(slash+1));
                if ((!folder.equals("input") && !folder.equals("output")) || !match.matches()
                    || !folder.equals(match.group(1)))
                    throw new IllegalArgumentException("ZIP files must be named inputN.txt and outputN.txt in their matching folders");
                int caseNumber;
                try { caseNumber = Integer.parseInt(match.group(2)); }
                catch (NumberFormatException ex) { throw new IllegalArgumentException("Test file number is too large",ex); }
                if (caseNumber < 1 || caseNumber > MAX_TEST_CASES)
                    throw new IllegalArgumentException("ZIP must contain between 1 and " + MAX_TEST_CASES + " test cases");
                String key = folder + "/" + match.group(2);
                if (entries.containsKey(key)) throw new IllegalArgumentException("ZIP contains a duplicate test file: " + name);
                ByteArrayOutputStream content = new ByteArrayOutputStream();
                byte[] buffer = new byte[8192];
                int read;
                while ((read=zip.read(buffer))!=-1) {
                    expandedSize += read;
                    if (expandedSize > 5_000_000L) throw new IllegalArgumentException("Uncompressed test bundle cannot exceed 5 MB");
                    content.write(buffer,0,read);
                }
                entries.put(key,content.toByteArray());
            }
        } catch (java.util.zip.ZipException ex) {
            throw new IllegalArgumentException("The uploaded file is not a valid ZIP archive",ex);
        }
        if (entries.isEmpty()) throw new IllegalArgumentException("ZIP contains no test files");
        int count = entries.keySet().stream().filter(key->key.startsWith("input/")).mapToInt(key->1).sum();
        if (count < 1 || count > MAX_TEST_CASES || entries.size() != count*2)
            throw new IllegalArgumentException("Every inputN.txt needs a matching outputN.txt");
        List<Test> tests = new java.util.ArrayList<>(count);
        for (int i=1;i<=count;i++) {
            byte[] input = entries.get("input/"+i);
            byte[] output = entries.get("output/"+i);
            if (input==null || output==null)
                throw new IllegalArgumentException("Test files must be numbered continuously from 1 with matching input/output files");
            tests.add(new Test(new String(input,StandardCharsets.UTF_8),new String(output,StandardCharsets.UTF_8)));
        }
        return save(tests);
    }

    private Map<String,Object> save(List<Test> tests) throws Exception {
        if (tests.size() > MAX_TEST_CASES)
            throw new IllegalArgumentException("A test bundle cannot contain more than " + MAX_TEST_CASES + " tests");
        UUID id = UUID.randomUUID();
        Path folder = root.resolve("bundles").resolve(id.toString());
        Files.createDirectories(folder);
        long size = 0;
        StringBuilder manifest = new StringBuilder("v1\n");
        try {
            for (int i = 0; i < tests.size(); i++) {
                Test test = tests.get(i);
                byte[] input = test.input().getBytes(StandardCharsets.UTF_8);
                byte[] expected = test.expected().getBytes(StandardCharsets.UTF_8);
                size += input.length + expected.length;
                if (size > 5_000_000L) throw new IllegalArgumentException("Bundle too large");
                String stem = String.format("%03d",i + 1);
                Files.write(folder.resolve(stem + ".in"),input);
                Files.write(folder.resolve(stem + ".out"),expected);
                manifest.append(stem).append(' ').append(hash(input)).append(' ').append(hash(expected)).append('\n');
            }
            byte[] manifestBytes = manifest.toString().getBytes(StandardCharsets.UTF_8);
            Files.write(folder.resolve("manifest.txt"),manifestBytes);
            db.update("INSERT INTO test_bundles(id,storage_key,manifest_sha256,byte_size) VALUES (?,?,?,?)",
                id,"bundles/" + id,hash(manifestBytes),size);
            return Map.of("id",id,"testCount",tests.size(),"manifestSha256",hash(manifestBytes));
        } catch (Exception ex) {
            try (var paths = Files.list(folder)) { paths.forEach(path -> { try { Files.deleteIfExists(path); } catch (IOException ignored) {} }); }
            Files.deleteIfExists(folder);
            throw ex;
        }
    }
    private static String hash(byte[] value) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value));
    }
}
