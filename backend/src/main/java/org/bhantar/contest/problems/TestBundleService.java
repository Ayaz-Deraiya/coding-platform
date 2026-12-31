package org.bhantar.contest.problems;

import java.io.IOException;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.bhantar.contest.tenancy.SubscriptionService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import org.springframework.web.multipart.MultipartFile;

@org.springframework.stereotype.Service
public class TestBundleService {
    private static final int MAX_TEST_CASES = 20;
    public static final int CODING_TEST_LIMIT = 15;
    private final JdbcTemplate db;
    private final Path root;
    private final SubscriptionService subscriptions;
    public TestBundleService(JdbcTemplate db, @Value("${app.artifact-root}") String root,SubscriptionService subscriptions) {
        this.db = db; this.root = Path.of(root).toAbsolutePath().normalize();this.subscriptions=subscriptions;
    }
    public record Test(@NotNull String input, @NotNull String expected) {}
    public record Upload(@NotEmpty List<@Valid Test> tests) {}
    private static final Pattern TEST_FILE = Pattern.compile("(input|output)([1-9][0-9]*)\\.txt");
    public Map<String,Object> upload(Upload request, UUID workspace) throws Exception {
        return save(request.tests(), workspace);
    }

    private record Manifest(Path folder,List<String> lines) {}

    private Manifest manifest(UUID bundle,UUID workspace) throws Exception {
        var metadata=db.queryForMap("SELECT storage_key,manifest_sha256 FROM test_bundles WHERE id=? AND workspace_id IS NOT DISTINCT FROM ?::uuid",bundle,workspace);
        Path folder=root.resolve((String)metadata.get("storage_key")).normalize();
        if(!folder.startsWith(root))throw new IllegalArgumentException("Invalid test bundle path");
        byte[] manifest=Files.readAllBytes(folder.resolve("manifest.txt"));
        if(!hash(manifest).equals(metadata.get("manifest_sha256")))throw new IllegalStateException("Test bundle manifest verification failed");
        List<String> lines=new String(manifest,StandardCharsets.UTF_8).lines().toList();
        if(lines.isEmpty()||!lines.getFirst().equals("v1"))throw new IllegalStateException("Invalid test bundle manifest");
        return new Manifest(folder,lines.subList(1,lines.size()));
    }

    public int testCount(UUID bundle,UUID workspace) throws Exception {return manifest(bundle,workspace).lines().size();}

    public UUID limitedCodingBundle(UUID bundle,UUID workspace)throws Exception{
        Manifest manifest=manifest(bundle,workspace);
        int size=manifest.lines().size();
        if(size<=CODING_TEST_LIMIT)return bundle;
        List<Test> tests=new ArrayList<>(CODING_TEST_LIMIT);
        // Retain the first and last existing cases and sample the rest evenly.
        for(int index=0;index<CODING_TEST_LIMIT;index++){
            String[] fields=manifest.lines().get(index*(size-1)/(CODING_TEST_LIMIT-1)).split(" ");
            if(fields.length!=3||!fields[0].matches("[0-9]+"))throw new IllegalStateException("Invalid test manifest entry");
            byte[] input=Files.readAllBytes(manifest.folder().resolve(fields[0]+".in"));
            byte[] expected=Files.readAllBytes(manifest.folder().resolve(fields[0]+".out"));
            if(!hash(input).equals(fields[1])||!hash(expected).equals(fields[2]))throw new IllegalStateException("Test bundle case verification failed");
            tests.add(new Test(new String(input,StandardCharsets.UTF_8),new String(expected,StandardCharsets.UTF_8)));
        }
        return (UUID)save(tests,workspace).get("id");
    }

    public Map<String,Object> uploadZip(MultipartFile file, UUID workspace) throws Exception {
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
        return save(tests, workspace);
    }

    private Map<String,Object> save(List<Test> tests, UUID workspace) throws Exception {
        if (tests.size() > MAX_TEST_CASES)
            throw new IllegalArgumentException("A test bundle cannot contain more than " + MAX_TEST_CASES + " tests");
        long size=0;
        for(Test test:tests)size+=(long)test.input().getBytes(StandardCharsets.UTF_8).length+test.expected().getBytes(StandardCharsets.UTF_8).length;
        subscriptions.requireStorage(workspace,size);
        UUID id = UUID.randomUUID();
        Path folder = root.resolve("bundles").resolve(id.toString());
        Files.createDirectories(folder);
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
            db.update("INSERT INTO test_bundles(id,storage_key,manifest_sha256,byte_size,workspace_id) VALUES (?,?,?,?,?)",
                id,"bundles/" + id,hash(manifestBytes),size,workspace);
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
