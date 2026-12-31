package org.bhantar.contest.repositories;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.apache.commons.compress.archivers.zip.ZipFile;
import org.apache.commons.compress.utils.SeekableInMemoryByteChannel;
import org.springframework.web.multipart.MultipartFile;

public final class RepositoryArchive {
    public static final int MAX_FILES=200;
    public static final int MAX_FILE_BYTES=128*1024;
    public static final int MAX_TOTAL_BYTES=2*1024*1024;
    private static final Set<String> EXTENSIONS=Set.of("py","md","txt","json","toml","cfg","ini","csv","yaml","yml","java","js","xml");
    private static final Set<String> BLOCKED=Set.of("node_modules","build","dist","target","__pycache__","venv","secrets","credentials");

    private RepositoryArchive() {}

    public static Map<String,String> read(MultipartFile archive) throws IOException {
        if(archive.isEmpty()||archive.getSize()>3L*1024*1024) throw new IllegalArgumentException("ZIP must be between 1 byte and 3 MB");
        Map<String,String> files=new LinkedHashMap<>();
        Set<String> directories=new HashSet<>(), seen=new HashSet<>();
        int total=0,entries=0;
        try(ZipFile zip=ZipFile.builder().setSeekableByteChannel(new SeekableInMemoryByteChannel(archive.getBytes())).get()) {
            var iterator=zip.getEntries();
            while(iterator.hasMoreElements()) {
                var entry=iterator.nextElement();
                if(++entries>MAX_FILES*2) throw new IllegalArgumentException("Too many archive entries");
                if(entry.isUnixSymlink()||!zip.canReadEntryData(entry)) throw new IllegalArgumentException("Unsupported or symbolic-link archive entry");
                int mode=entry.getUnixMode() & 0170000;
                if(mode!=0&&mode!=0100000&&mode!=0040000) throw new IllegalArgumentException("Unsupported archive file type");
                String name=entry.getName();
                if(entry.isDirectory()) {
                    String directory=path(name.endsWith("/")?name.substring(0,name.length()-1):name,false);
                    if(!seen.add(directory.toLowerCase(Locale.ROOT))) throw new IllegalArgumentException("Duplicate archive path");
                    directories.add(directory);
                    continue;
                }
                String file=path(name,true);
                if(!seen.add(file.toLowerCase(Locale.ROOT))||files.size()>=MAX_FILES||entry.getSize()>MAX_FILE_BYTES) throw new IllegalArgumentException("Duplicate, oversized, or excessive repository files");
                byte[] bytes;
                try(var stream=zip.getInputStream(entry)){bytes=stream.readNBytes(MAX_FILE_BYTES+1);}
                total+=bytes.length;
                if(bytes.length>MAX_FILE_BYTES||total>MAX_TOTAL_BYTES) throw new IllegalArgumentException("Expanded repository is too large");
                files.put(file,decode(bytes));
            }
        }
        validateTree(files.keySet());
        for(String directory:directories) if(files.containsKey(directory)) throw new IllegalArgumentException("Conflicting directory and file paths");
        if(files.isEmpty()) throw new IllegalArgumentException("Repository contains no supported text files");
        return files;
    }

    public static String path(String value,boolean file) {
        if(value==null||value.isBlank()||value.length()>240||value.contains("\\")||value.startsWith("/")||value.contains(":")) throw new IllegalArgumentException("Invalid repository path");
        for(String segment:value.split("/",-1)) {
            String lower=segment.toLowerCase(Locale.ROOT);
            if(!segment.matches("[A-Za-z0-9_][A-Za-z0-9_.-]{0,79}")||segment.endsWith(".")||BLOCKED.contains(lower)||lower.startsWith("credential")||lower.startsWith("secret")||lower.equals("environment")) throw new IllegalArgumentException("Restricted repository path");
        }
        if(file) {
            int dot=value.lastIndexOf('.');
            if(dot<value.lastIndexOf('/')||dot<0||!EXTENSIONS.contains(value.substring(dot+1).toLowerCase(Locale.ROOT))) throw new IllegalArgumentException("Only supported text source files may be uploaded");
        }
        return value;
    }

    public static String rule(String value) {
        if(value!=null&&value.endsWith("/")) return path(value.substring(0,value.length()-1),false)+"/";
        return path(value,true);
    }

    public static boolean editable(String file,List<String> permitted,List<String> restricted) {
        return permitted.stream().anyMatch(rule->matches(file,rule))&&!restricted.stream().anyMatch(rule->matches(file,rule));
    }

    private static boolean matches(String file,String rule) { return rule.endsWith("/")?file.startsWith(rule):file.equals(rule); }

    public static void validateTree(Set<String> files) {
        Set<String> lower=new HashSet<>();
        for(String file:files) if(!lower.add(file.toLowerCase(Locale.ROOT))) throw new IllegalArgumentException("Conflicting repository paths");
        for(String file:lower) {
            for(int slash=file.indexOf('/');slash>=0;slash=file.indexOf('/',slash+1)) if(lower.contains(file.substring(0,slash))) throw new IllegalArgumentException("A file conflicts with a directory path");
        }
    }

    private static String decode(byte[] bytes) {
        try {
            String value=StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
            if(value.indexOf('\0')>=0) throw new IllegalArgumentException("Binary files are not supported");
            return value;
        } catch(CharacterCodingException ex) { throw new IllegalArgumentException("Repository files must be UTF-8 text"); }
    }
}
